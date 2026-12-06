package org.sipdroid.sipua.rosenweg;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Build;
import android.util.Log;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;
import com.wireguard.config.Interface;
import com.wireguard.config.Peer;
import com.wireguard.crypto.KeyPair;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * VPN ins Haus fuer geteilte Telefone ausser Haus (Stefan 6.12.2026): Ist das Telefon im
 * Mobilfunk oder in einem fremden WLAN, baut Geraet einen WireGuard-Tunnel zum Haus auf
 * (wg-control, CT 113). Im Hausnetz (WLAN mit einer Adresse aus 100.64.0.0/16) bleibt er zu.
 *
 * Durch den Tunnel geht nur das Hausnetz ("ziele" der Anlage, 100.64.0.0/16); die Namen loest
 * das Telefon dann im Haus auf (DNS der Anlage), damit die Rosenweg-Dienste dieselben Adressen
 * haben wie daheim. Auf der Hausseite liegt das Telefon im selben Netz wie im WLAN "Rosenweg":
 * abgemeldet RK-Clients, angemeldet das Haus der Person - das stellt die Anlage beim An- und
 * Abmelden um, der Tunnel bleibt dabei stehen.
 *
 * Die Anlage sagt im Status, wie es steht ("vpn"):
 *   neu       noch kein Zugang: eigenes Schluesselpaar erzeugen, oeffentlichen Teil melden
 *   bereit    Zugang steht; kennt die Anlage einen anderen Schluessel, neu melden
 *   gesperrt  Technik hat den Zugang auf /smartphones gesperrt: Tunnel zu, Zugang vergessen
 * Fehlt das Feld (Anlage ohne wg-control), aendert sich nichts.
 *
 * Die Zustimmung "VPN-Verbindung erlauben" gibt Geraet sich als Device Owner selbst
 * (setAlwaysOnVpnPackage, gleich wieder zurueckgenommen: sonst meldet Android im Haus dauernd
 * "Durchgehend aktives VPN getrennt"). Privater Schluessel und Preshared Key liegen nur in
 * noBackupFilesDir und werden nie geloggt.
 */
public final class Vpn {
	static final String TAG = "RosenwegVpn";
	private static final String DATEI = "vpn_wg.json";
	/** Zugang hoechstens alle 10 Min. neu holen (Anlage nicht erreichbar, Zugang abgelehnt). */
	private static final long MELDEN_MS = 10 * 60_000L;

	private static final ExecutorService FADEN = Executors.newSingleThreadExecutor(r -> new Thread(r, "RosenwegVpn"));
	private static final Tunnel TUNNEL = new Tunnel() {
		@Override public String getName() { return "rosenweg"; }
		@Override public void onStateChange(Tunnel.State s) { Log.i(TAG, "Tunnel " + s); }
	};
	private static GoBackend backend;
	private static boolean beobachtet;

	private Vpn() {}

	private static SharedPreferences prefs(Context c) {
		return c.getSharedPreferences("rosenweg_vpn", Context.MODE_PRIVATE);
	}

	// ─── Schluessel und Zugang (eine Datei, nur fuer diese App lesbar) ───────────────────────

	private static synchronized JSONObject lesen(Context c) {
		File f = new File(c.getNoBackupFilesDir(), DATEI);
		if (!f.exists()) return new JSONObject();
		try (FileInputStream in = new FileInputStream(f)) {
			byte[] b = new byte[(int) f.length()];
			int n = 0;
			while (n < b.length) {
				int r = in.read(b, n, b.length - n);
				if (r < 0) break;
				n += r;
			}
			return new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8));
		} catch (Exception e) {
			Log.w(TAG, "Zugang nicht lesbar: " + e.getClass().getSimpleName());
			return new JSONObject();
		}
	}

	private static synchronized void schreiben(Context c, JSONObject o) throws Exception {
		File f = new File(c.getNoBackupFilesDir(), DATEI);
		try (FileOutputStream out = new FileOutputStream(f)) {
			out.write(o.toString().getBytes(StandardCharsets.UTF_8));
		}
		f.setReadable(false, false);
		f.setReadable(true, true);
	}

	/** Eigenes WireGuard-Paar, einmal erzeugt. */
	private static JSONObject mitSchluessel(Context c) throws Exception {
		JSONObject o = lesen(c);
		if (o.optString("privat").isEmpty() || o.optString("oeffentlich").isEmpty()) {
			KeyPair k = new KeyPair();
			o = new JSONObject().put("privat", k.getPrivateKey().toBase64()).put("oeffentlich", k.getPublicKey().toBase64());
			schreiben(c, o);
			Log.i(TAG, "eigener VPN-Schluessel erzeugt: " + o.getString("oeffentlich").substring(0, 8) + "…");
		}
		return o;
	}

	private static boolean vollstaendig(JSONObject k) {
		return k != null && !k.optString("adresse").isEmpty() && !k.optString("peer_public").isEmpty()
				&& !k.optString("endpoint").isEmpty() && !k.optString("ziele").isEmpty();
	}

	// ─── Stand von der Anlage ───────────────────────────────────────────────────

	/** Aus Anlage.status (Hintergrund-Faden). */
	public static void anlageStand(Context c, JSONObject vpn) {
		final Context app = c.getApplicationContext();
		if (!Sperre.istDeviceOwner(app)) return;   // nur geteilte Telefone
		String stand = vpn.optString("stand", "");
		try {
			switch (stand) {
				case "gesperrt":
					if (!"gesperrt".equals(prefs(app).getString("stand", ""))) Log.w(TAG, "Zugang gesperrt: Tunnel zu");
					prefs(app).edit().putString("stand", "gesperrt").apply();
					synchronized (Vpn.class) {
						new File(app.getNoBackupFilesDir(), DATEI).delete();
					}
					break;
				case "neu":
					melden(app);
					break;
				case "bereit": {
					JSONObject o = mitSchluessel(app);
					if (!o.getString("oeffentlich").equals(vpn.optString("pubkey")) || !vollstaendig(o.optJSONObject("konfig"))) {
						// Anlage kennt einen anderen Schluessel, oder der Zugang fehlt hier (zurueckgesetzt)
						melden(app);
					} else {
						prefs(app).edit().putString("stand", "bereit").apply();
					}
					break;
				}
				default:
					Log.w(TAG, "unbekannter Stand " + stand);
					return;
			}
		} catch (Exception e) {
			Log.w(TAG, "Stand " + stand + ": " + e.getClass().getSimpleName() + " " + e.getMessage());
		}
		beobachten(app);
		pruefen(app);
	}

	private static void melden(Context c) throws Exception {
		if (System.currentTimeMillis() - prefs(c).getLong("gemeldet_um", 0) < MELDEN_MS) return;
		prefs(c).edit().putLong("gemeldet_um", System.currentTimeMillis()).apply();
		JSONObject o = mitSchluessel(c);
		JSONObject r = Anlage.vpnMelden(c, o.getString("oeffentlich"));
		if (!"bereit".equals(r.optString("stand"))) {
			Log.w(TAG, "Zugang nicht bekommen, Stand " + r.optString("stand"));
			return;
		}
		JSONObject k = new JSONObject();
		for (String n : new String[]{"adresse", "dns", "peer_public", "psk", "ziele", "endpoint"}) k.put(n, r.optString(n, ""));
		k.put("keepalive", r.optInt("keepalive", 25));
		if (!vollstaendig(k)) throw new Exception("Zugang unvollstaendig");
		schreiben(c, o.put("konfig", k));
		prefs(c).edit().putString("stand", "bereit").apply();
		Log.i(TAG, "Zugang bekommen: " + k.optString("adresse") + ", Ziele " + k.optString("ziele"));
		// neuer Zugang (neue Adresse, neuer Preshared Key): ein stehender Tunnel muss neu aufgebaut werden
		FADEN.execute(() -> {
			try {
				runter(c);
			} catch (Exception e) {
				Log.w(TAG, "Tunnel zu (neuer Zugang): " + e.getClass().getSimpleName());
			}
		});
	}

	/** Nach Neustart und Update (StartReceiver). */
	public static void nachStart(Context c) {
		final Context app = c.getApplicationContext();
		if (!Sperre.istDeviceOwner(app) || !"bereit".equals(prefs(app).getString("stand", ""))) return;
		beobachten(app);
		pruefen(app);
	}

	// ─── Wo ist das Telefon? ──────────────────────────────────────────────────

	/** Im Hausnetz: ein WLAN (oder Kabel) mit einer Adresse aus 100.64.0.0/16. Mobilfunk zaehlt nie. */
	static boolean imHaus(Context c) {
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return false;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities nc = cm.getNetworkCapabilities(n);
			if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
			if (!nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
			LinkProperties lp = cm.getLinkProperties(n);
			if (lp == null) continue;
			for (LinkAddress la : lp.getLinkAddresses()) {
				InetAddress a = la.getAddress();
				if (!(a instanceof Inet4Address)) continue;
				byte[] b = a.getAddress();
				if ((b[0] & 0xff) == 100 && (b[1] & 0xff) == 64) return true;
			}
		}
		return false;
	}

	/** Irgendein Netz mit Internet, das kein VPN ist. */
	private static boolean netz(Context c) {
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return false;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities nc = cm.getNetworkCapabilities(n);
			if (nc != null && !nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
					&& nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return true;
		}
		return false;
	}

	private static synchronized void beobachten(Context c) {
		if (beobachtet) return;
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return;
		try {
			// Standard-Anfrage: Netze mit Internet, ohne VPN - der eigene Tunnel loest hier nichts aus
			cm.registerNetworkCallback(new NetworkRequest.Builder().build(), new ConnectivityManager.NetworkCallback() {
				@Override public void onAvailable(Network n) { pruefen(c); }
				@Override public void onLost(Network n) { pruefen(c); }
				@Override public void onLinkPropertiesChanged(Network n, LinkProperties lp) { pruefen(c); }
			});
			GoBackend.setAlwaysOnCallback(() -> pruefen(c));
			beobachtet = true;
		} catch (Exception e) {
			Log.w(TAG, "Netze beobachten: " + e);
		}
	}

	// ─── Tunnel ────────────────────────────────────────────────────────────

	/** Tunnel auf, wenn das Telefon ausser Haus ist und einen Zugang hat; sonst zu. */
	static void pruefen(Context c) {
		final Context app = c.getApplicationContext();
		FADEN.execute(() -> {
			try {
				boolean soll = "bereit".equals(prefs(app).getString("stand", "")) && netz(app) && !imHaus(app);
				if (soll) hoch(app);
				else runter(app);
			} catch (Exception e) {
				Log.w(TAG, "Tunnel: " + e.getClass().getSimpleName() + " " + e.getMessage());
			}
		});
	}

	private static boolean steht() {
		return backend != null && backend.getState(TUNNEL) == Tunnel.State.UP;
	}

	private static void hoch(Context c) throws Exception {
		if (steht()) return;
		JSONObject o = lesen(c);
		JSONObject k = o.optJSONObject("konfig");
		if (o.optString("privat").isEmpty() || !vollstaendig(k)) return;
		if (VpnService.prepare(c) != null && !erlauben(c)) {
			Log.w(TAG, "VPN nicht erlaubt (kein Device Owner?)");
			return;
		}
		Interface.Builder ib = new Interface.Builder().parsePrivateKey(o.getString("privat")).parseAddresses(k.getString("adresse"));
		if (!k.optString("dns").isEmpty()) ib.parseDnsServers(k.getString("dns"));
		Peer.Builder pb = new Peer.Builder().parsePublicKey(k.getString("peer_public")).parseAllowedIPs(k.getString("ziele"))
				.parseEndpoint(k.getString("endpoint")).setPersistentKeepalive(k.optInt("keepalive", 25));
		if (!k.optString("psk").isEmpty()) pb.parsePreSharedKey(k.getString("psk"));
		Config cfg = new Config.Builder().setInterface(ib.build()).addPeer(pb.build()).build();
		if (backend == null) backend = new GoBackend(c);
		backend.setState(TUNNEL, Tunnel.State.UP, cfg);
		Log.i(TAG, "ausser Haus: Tunnel ins Hausnetz auf (" + k.optString("ziele") + ")");
		org.sipdroid.sipua.ui.Receiver.vpnGeaendert(c, true);
	}

	private static void runter(Context c) throws Exception {
		if (!steht()) return;
		backend.setState(TUNNEL, Tunnel.State.DOWN, null);
		Log.i(TAG, "Tunnel ins Hausnetz zu");
		org.sipdroid.sipua.ui.Receiver.vpnGeaendert(c, false);
	}

	/** Zustimmung zum VPN als Device Owner selbst geben. */
	private static boolean erlauben(Context c) {
		if (Build.VERSION.SDK_INT < 24 || !Sperre.istDeviceOwner(c)) return false;
		DevicePolicyManager d = Sperre.dpm(c);
		try {
			d.setAlwaysOnVpnPackage(Sperre.admin(c), c.getPackageName(), false);
		} catch (Exception e) {
			Log.w(TAG, "VPN erlauben: " + e);
			return false;
		}
		try {
			d.setAlwaysOnVpnPackage(Sperre.admin(c), null, false);
		} catch (Exception e) {
			Log.w(TAG, "Durchgehend aktives VPN zuruecknehmen: " + e);
		}
		return VpnService.prepare(c) == null;
	}
}
