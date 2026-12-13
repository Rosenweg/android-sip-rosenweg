package org.sipdroid.sipua.rosenweg;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Hängt das Telefon an einem Rosenweg-Access-Point im Tunnelbetrieb ("Spezialrouter", z.B. der
 * Testrouter)? Dann gibt es eine Web-App "Router", die genau auf dessen Oberfläche zeigt
 * (Stefan 13.12.2026) – als Kachel bei den Apps. Auf dem Sperrbildschirm gibt es keinen Knopf
 * dafür; hat der Access Point aber keinen Uplink, geht seine Oberfläche dort von selbst auf, wie
 * eine Anmeldeseite im Hotel-WLAN: ohne Uplink kann sich niemand anmelden, und genau dann
 * braucht man die Oberfläche, um den Uplink einzurichten.
 *
 * Erkannt wird er am Netz, ohne etwas zu fragen: Ein solcher Access Point gibt jedem VLAN ein
 * eigenes Netz 100.65.<vlan>.0/24 und ist dort selbst Gateway (100.65.<vlan>.1) und
 * Namensdienst. Der Bereich ist im Netzplan dafür reserviert (Website docs/ip-zuordnung.md);
 * 100.65.0.0/24 gehört nicht dazu, und in der Siedlung gibt es dort keine Client-Netze.
 *
 * Die Oberfläche hat ein selbst ausgestelltes Zertifikat. WebAppActivity nimmt es nur für
 * genau diesen Namen und nur, solange das Telefon an einem solchen Router hängt.
 */
final class Spezialrouter {
	static final String HOST = "router.rosenweg";
	static final String URL = "https://" + HOST + "/rosenweg/";
	static final String TITEL = "Router";

	private Spezialrouter() {}

	/**
	 * Gateway 100.65.<vlan>.1 (vlan ab 1), und derselbe Rechner ist Namensdienst.
	 * Adressen als 4 Byte; alles andere (IPv6, leer) zählt nicht.
	 */
	static boolean erkannt(byte[] gateway, List<byte[]> namensdienste) {
		if (gateway == null || gateway.length != 4) return false;
		if ((gateway[0] & 0xff) != 100 || (gateway[1] & 0xff) != 65 || (gateway[2] & 0xff) == 0 || (gateway[3] & 0xff) != 1) return false;
		if (namensdienste == null) return false;
		for (byte[] d : namensdienste) {
			if (d != null && java.util.Arrays.equals(d, gateway)) return true;
		}
		return false;
	}

	/**
	 * Ohne Uplink beantwortet der Access Point jeden Namen mit seiner eigenen Adresse
	 * (rosenweg-stats auf dem Router). Daran ist "kein Uplink" abzulesen.
	 */
	static boolean umgeleitet(byte[] gateway, byte[] antwort) {
		return gateway != null && gateway.length == 4 && java.util.Arrays.equals(gateway, antwort);
	}

	/**
	 * Hängt das Telefon an einem Access Point ohne Uplink? Fragt den Namensdienst nach einem
	 * Namen, den es nicht gibt (jedes Mal ein anderer, damit kein Zwischenspeicher antwortet):
	 * mit Uplink bleibt die Antwort aus. Blockiert - nicht im Hauptfaden aufrufen.
	 */
	static boolean ohneUplink(Context c) {
		byte[] g = gateway(c);
		if (g == null) return false;
		try {
			InetAddress a = InetAddress.getByName("uplink-" + Long.toHexString(System.nanoTime()) + ".pruefung.invalid");
			return umgeleitet(g, a.getAddress());
		} catch (Exception e) {
			return false;
		}
	}

	/** Liest nur die Eigenschaften der verbundenen Netze: blockiert nicht, darf in den Hauptfaden. */
	static boolean verbunden(Context c) {
		return gateway(c) != null;
	}

	/** Adresse des Access Points, an dem das Telefon hängt; null, wenn es an keinem hängt. */
	static byte[] gateway(Context c) {
		try {
			ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
			if (cm == null) return null;
			for (Network n : cm.getAllNetworks()) {
				NetworkCapabilities nc = cm.getNetworkCapabilities(n);
				if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
				if (!nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
				LinkProperties lp = cm.getLinkProperties(n);
				if (lp == null) continue;
				List<byte[]> dns = new ArrayList<>();
				for (InetAddress d : lp.getDnsServers()) {
					if (d instanceof Inet4Address) dns.add(d.getAddress());
				}
				for (RouteInfo r : lp.getRoutes()) {
					InetAddress g = r.getGateway();
					if (r.isDefaultRoute() && g instanceof Inet4Address && erkannt(g.getAddress(), dns)) return g.getAddress();
				}
			}
		} catch (Exception ignored) { }
		return null;
	}
}
