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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * VPN ins Haus fuer geteilte Telefone ausser Haus (Stefan 6.12.2026): Ist das Telefon im
 * Mobilfunk oder in einem fremden WLAN, baut Geraet einen WireGuard-Tunnel zum Haus auf
 * (wg-control, CT 113). Im Hausnetz bleibt er zu - das ist ein WLAN, dessen Namensdienst den
 * TXT-Eintrag "location." = "Rosenweg GBT" kennt (lokale TLD, gibt es nur im Haus; wie die Laptops).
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
	/**
	 * Woran das Haus erkannt wird: TXT-Eintrag der lokalen TLD "location." = "Rosenweg GBT" -
	 * derselbe Anker wie bei den Laptops (os-stationen, tunnel-schalter.sh). Eine TLD, die es
	 * oeffentlich nicht gibt, kann niemand versehentlich veroeffentlichen; und sie liegt in
	 * keiner Zone, die durch den Tunnel laeuft.
	 */
	private static final String ORT_TEXT = "Rosenweg";
	/**
	 * Beide Namen fragen, einer genuegt (Stefan 13.12.2026: Telefone zeigten "WLAN wählen", obwohl
	 * location.rosenweg4303.ch im Haus aufloest). Die lokale TLD reicht nicht jeder Namensdienst weiter.
	 */
	private static final String[] ORT_NAMEN = {"location", "location.rosenweg4303.ch"};
	/** Antwort je Netz (nur vom Tunnel-Faden benutzt). */
	private static final Map<String, Boolean> ORT = new HashMap<>();
	/** Seit wann ORT "ausser Haus" sagt: nach ORT_NEIN_MS neu fragen (Namensdienst beim Verbinden noch nicht bereit). */
	private static final Map<String, Long> ORT_NEIN = new HashMap<>();
	private static final long ORT_NEIN_MS = 2 * 60 * 1000L;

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

	/**
	 * Im Hausnetz: Der Namensdienst eines WLANs (oder Kabels) kennt den TXT-Eintrag
	 * "location." oder "location.rosenweg4303.ch" = "Rosenweg GBT" - den gibt es nur im Haus.
	 * Mobilfunk zaehlt nie. Gefragt wird am Tunnel und an "Privates DNS" vorbei direkt der
	 * Namensdienst, den das Netz selbst nennt. Antwortet er gar nicht, entscheidet die Adresse
	 * (100.64.0.0/16) - sonst bauten bei einem Ausfall des Namensdienstes alle Telefone im Haus
	 * einen Tunnel auf. Blockiert bis zu einigen Sekunden: nicht im Hauptfaden aufrufen.
	 */
	static boolean imHaus(Context c) {
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return false;
		Set<String> da = new HashSet<>();
		boolean haus = false;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities nc = cm.getNetworkCapabilities(n);
			if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
			if (!nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
			LinkProperties lp = cm.getLinkProperties(n);
			if (lp == null) continue;
			// Dasselbe Netz nicht bei jeder Meldung neu fragen
			String merk = n + "|" + lp.getLinkAddresses() + "|" + lp.getDnsServers();
			da.add(merk);
			Boolean b = ORT.get(merk);
			Long nein = ORT_NEIN.get(merk);
			if (Boolean.FALSE.equals(b) && nein != null && System.currentTimeMillis() - nein > ORT_NEIN_MS) b = null;
			if (b == null) {
				b = ort(n, lp);
				if (b != null) {
					ORT.put(merk, b);
					if (b) ORT_NEIN.remove(merk); else ORT_NEIN.put(merk, System.currentTimeMillis());
				} else b = hausadresse(lp);
				Log.i(TAG, "Netz " + n + ": " + (b ? "im Haus" : "ausser Haus"));
			}
			if (b) haus = true;
		}
		ORT.keySet().retainAll(da);
		ORT_NEIN.keySet().retainAll(da);
		return haus;
	}

	private static boolean hausadresse(LinkProperties lp) {
		for (LinkAddress la : lp.getLinkAddresses()) {
			InetAddress a = la.getAddress();
			if (!(a instanceof Inet4Address)) continue;
			byte[] b = a.getAddress();
			if ((b[0] & 0xff) == 100 && (b[1] & 0xff) == 64) return true;
		}
		return false;
	}

	/**
	 * true: ein Namensdienst des Netzes kennt einen der ORT_NAMEN; false: geantwortet, aber ohne
	 * Eintrag; null: keiner hat geantwortet. Eine leere Antwort entscheidet nicht allein - nennt das
	 * Netz zuerst einen oeffentlichen Namensdienst (kennt den Eintrag nie), fragt es die naechsten.
	 */
	private static Boolean ort(Network n, LinkProperties lp) {
		if (Build.VERSION.SDK_INT < 22) return null;   // Network.bindSocket(DatagramSocket)
		boolean geantwortet = false;
		int versuche = 0;
		for (InetAddress dns : lp.getDnsServers()) {
			if (versuche++ >= 3) break;
			for (String name : ORT_NAMEN) {
				try {
					if (txt(n, dns, name).startsWith(ORT_TEXT)) return true;
					geantwortet = true;
				} catch (Exception e) {
					break;   // dieser Namensdienst antwortet nicht: den naechsten fragen
				}
			}
		}
		return geantwortet ? Boolean.FALSE : null;
	}

	/** TXT-Eintrag ueber genau dieses Netz erfragen; "" wenn es keinen gibt. Wirft, wenn keine Antwort kommt. */
	private static String txt(Network n, InetAddress dns, String name) throws Exception {
		ByteArrayOutputStream f = new ByteArrayOutputStream();
		int id = new SecureRandom().nextInt(0x10000);
		f.write(id >> 8); f.write(id);
		f.write(1); f.write(0);                     // Rekursion erwuenscht
		f.write(0); f.write(1);                     // eine Frage
		f.write(new byte[6]);
		for (String teil : name.split("\\.")) {
			byte[] t = teil.getBytes(StandardCharsets.US_ASCII);
			f.write(t.length); f.write(t);
		}
		f.write(0);
		f.write(0); f.write(16);                    // TXT
		f.write(0); f.write(1);                     // IN
		byte[] frage = f.toByteArray();
		try (DatagramSocket s = new DatagramSocket()) {
			n.bindSocket(s);
			s.setSoTimeout(1500);
			s.send(new DatagramPacket(frage, frage.length, dns, 53));
			byte[] r = new byte[1500];
			DatagramPacket p = new DatagramPacket(r, r.length);
			s.receive(p);
			int len = p.getLength();
			if (len < 12 || (r[0] & 0xff) != (id >> 8) || (r[1] & 0xff) != (id & 0xff)) throw new IOException("fremde Antwort");
			if ((r[3] & 0x0f) != 0) return "";       // NXDOMAIN u. ae.: geantwortet, aber kein Eintrag
			int fragen = (r[4] & 0xff) << 8 | (r[5] & 0xff), antworten = (r[6] & 0xff) << 8 | (r[7] & 0xff);
			int i = 12;
			for (int q = 0; q < fragen; q++) i = nachName(r, i, len) + 4;
			for (int a = 0; a < antworten; a++) {
				i = nachName(r, i, len);
				if (i + 10 > len) break;
				int typ = (r[i] & 0xff) << 8 | (r[i + 1] & 0xff);
				int rd = (r[i + 8] & 0xff) << 8 | (r[i + 9] & 0xff);
				i += 10;
				if (i + rd > len) break;
				if (typ == 16) {
					StringBuilder sb = new StringBuilder();
					for (int j = i; j < i + rd; ) {
						int l = r[j] & 0xff;
						if (j + 1 + l > i + rd) break;
						sb.append(new String(r, j + 1, l, StandardCharsets.UTF_8));
						j += 1 + l;
					}
					return sb.toString();
				}
				i += rd;
			}
			return "";
		}
	}

	/** Stelle hinter einem Namen in einer DNS-Antwort (Marken oder Verweis). */
	private static int nachName(byte[] r, int i, int len) throws IOException {
		while (i < len) {
			int l = r[i] & 0xff;
			if (l == 0) return i + 1;
			if ((l & 0xc0) == 0xc0) return i + 2;
			i += 1 + l;
		}
		throw new IOException("Antwort abgeschnitten");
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
		// Die Nebenstelle des Telefons (21xx) darf sich ueber den Tunnel anmelden, auch im Mobilfunk
		android.preference.PreferenceManager.getDefaultSharedPreferences(c).edit()
				.putBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN, true).apply();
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
