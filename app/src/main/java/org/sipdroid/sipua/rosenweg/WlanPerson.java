package org.sipdroid.sipua.rosenweg;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * WLAN ausser Haus (Entscheide Stefan 11.12.2026, GETEILTE-TELEFONE.md): Die geteilten Telefone
 * haben keine SIM. Abgemeldet waehlt man am Sperrbildschirm ein WLAN (WlanAuswahlActivity), Geraet
 * richtet es als Device Owner ein.
 *
 * Das WLAN gehoert der Person: Nach der ersten Anmeldung ueber dieses WLAN meldet Geraet es der
 * Anlage (POST /api/telefon/wlan/person). Beim Abmelden nimmt Geraet es vom Telefon; bei der
 * naechsten Anmeldung der Person an irgendeinem geteilten Telefon richtet es es wieder ein.
 * Passwoerter stehen nur in den privaten Einstellungen dieser App und auf der Anlage, nie im Protokoll.
 */
final class WlanPerson {
	private static final String TAG = "RosenwegWlanPerson";
	private static final String PREF = "rosenweg_wlan_person";
	/** Am Sperrbildschirm eingetragen, gehoert noch niemandem: {ssid, passwort, sicherheit, id}. */
	private static final String AUSSTEHEND = "ausstehend";
	/** Namen der WLANs der angemeldeten Person auf diesem Telefon (JSON-Liste). */
	private static final String PERSON = "person";
	/** Das Rosenweg-WLAN heisst immer genau so (Stefan 14.12.2026: Unterschied nur per PPSK). */
	static final String HAUS_WLAN = "Rosenweg";
	/** Beim Abmelden voruebergehend eingetragen (weg beim Abbrechen, sonst mit [aufraeumen]). */
	private static final String ABMELDEN = "abmelden";

	static final String WPA = "wpa", OFFEN = "offen";

	private WlanPerson() {}

	private static SharedPreferences prefs(Context c) {
		return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
	}

	/**
	 * Sicherheit eines gefundenen Netzes aus ScanResult.capabilities: "wpa", "offen" oder null
	 * (Firmen-WLAN mit Benutzername, WEP, OWE: nicht unterstuetzt).
	 */
	static String sicherheit(String faehigkeiten) {
		String f = faehigkeiten == null ? "" : faehigkeiten.toUpperCase(java.util.Locale.ROOT);
		if (f.contains("EAP") || f.contains("WEP") || f.contains("OWE")) return null;
		if (f.contains("PSK") || f.contains("SAE")) return WPA;
		return OFFEN;
	}

	/** Passt die Eingabe zu dem, was die Anlage annimmt? null = ja, sonst der Hinweis. */
	static String pruefen(String ssid, String passwort, String sicherheit) {
		if (ssid == null || ssid.isEmpty() || ssid.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32) {
			return "Der WLAN-Name braucht 1 bis 32 Zeichen.";
		}
		if (WlanDebug.SSID.equals(ssid)) return "Das WLAN Rosenweg richtet das Telefon selbst ein.";
		if (WPA.equals(sicherheit) && (passwort == null || passwort.length() < 8 || passwort.length() > 63)) {
			return "Das WLAN-Passwort braucht 8 bis 63 Zeichen.";
		}
		return null;
	}

	/**
	 * Ausser Haus: kein WLAN (oder Kabel) verbunden, oder die Haus-Erkennung (TXT "location." bzw. "location.rosenweg4303.ch", wie
	 * beim VPN) sagt "nicht im Haus". Blockiert bis zu einigen Sekunden: nicht im Hauptfaden.
	 */
	static boolean ausserHaus(Context c) {
		if (wlanNetz(c) == null && !kabel(c)) return true;
		return !Vpn.imHaus(c);
	}

	/** Das verbundene WLAN (mit Adresse), sonst null. */
	static Network wlanNetz(Context c) {
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return null;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities nc = cm.getNetworkCapabilities(n);
			if (nc == null || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
					|| !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
			LinkProperties lp = cm.getLinkProperties(n);
			if (lp != null && !lp.getLinkAddresses().isEmpty()) return n;
		}
		return null;
	}

	private static boolean kabel(Context c) {
		ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
		if (cm == null) return false;
		for (Network n : cm.getAllNetworks()) {
			NetworkCapabilities nc = cm.getNetworkCapabilities(n);
			if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return true;
		}
		return false;
	}

	private static WifiManager wm(Context c) {
		return c.getApplicationContext().getSystemService(WifiManager.class);
	}

	/** Gespeichertes Netz mit diesem Namen, sonst null. */
	static WifiConfiguration gespeichert(Context c, String ssid) {
		try {
			List<WifiConfiguration> liste = wm(c).getConfiguredNetworks();
			if (liste != null) for (WifiConfiguration k : liste) {
				if (("\"" + ssid + "\"").equals(k.SSID)) return k;
			}
		} catch (Exception e) {
			Log.w(TAG, "gespeicherte Netze: " + e.getClass().getSimpleName());
		}
		return null;
	}

	/**
	 * Netz einrichten (neu oder mit neuem Passwort). verbinden = jetzt dorthin wechseln.
	 * @return Netz-Kennung von Android, -1 wenn es nicht ging
	 */
	static int eintragen(Context c, String ssid, String passwort, String sicherheit, boolean verbinden) {
		try {
			WifiManager wm = wm(c);
			WifiConfiguration k = new WifiConfiguration();
			k.SSID = "\"" + ssid + "\"";
			if (WPA.equals(sicherheit)) {
				k.preSharedKey = "\"" + passwort + "\"";
				k.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
			} else {
				k.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
			}
			WifiConfiguration alt = gespeichert(c, ssid);
			int id;
			if (alt != null) {
				k.networkId = alt.networkId;
				id = wm.updateNetwork(k);
				if (id < 0) {
					// fremder Eintrag laesst sich nicht aendern: entfernen und neu anlegen
					wm.removeNetwork(alt.networkId);
					k.networkId = -1;
					id = wm.addNetwork(k);
				}
			} else {
				id = wm.addNetwork(k);
			}
			if (id < 0) {
				Log.w(TAG, "WLAN nicht eingerichtet");
				return -1;
			}
			wm.enableNetwork(id, verbinden);
			if (verbinden) wm.reconnect();
			return id;
		} catch (Exception e) {
			Log.w(TAG, "eintragen: " + e.getClass().getSimpleName());
			return -1;
		}
	}

	/** Netz vom Telefon nehmen. */
	static void vergessen(Context c, String ssid) {
		try {
			WifiConfiguration k = gespeichert(c, ssid);
			if (k != null) wm(c).removeNetwork(k.networkId);
		} catch (Exception e) {
			Log.w(TAG, "vergessen: " + e.getClass().getSimpleName());
		}
	}

	// ─── am Sperrbildschirm eingetragen, gehoert noch niemandem ─────────────

	/** Nach erfolgreicher Verbindung am Sperrbildschirm. Ein frueheres, nie benutztes Netz geht weg. */
	static synchronized void ausstehendMerken(Context c, String ssid, String passwort, String sicherheit, int id) {
		JSONObject alt = ausstehend(c);
		if (alt != null && !ssid.equals(alt.optString("ssid"))) vergessen(c, alt.optString("ssid"));
		try {
			prefs(c).edit().putString(AUSSTEHEND, new JSONObject().put("ssid", ssid)
					.put("passwort", passwort == null ? "" : passwort).put("sicherheit", sicherheit).put("id", id)
					.toString()).apply();
		} catch (Exception e) {
			Log.w(TAG, "merken: " + e.getClass().getSimpleName());
		}
	}

	static synchronized JSONObject ausstehend(Context c) {
		String roh = prefs(c).getString(AUSSTEHEND, null);
		if (roh == null) return null;
		try {
			return new JSONObject(roh);
		} catch (Exception e) {
			return null;
		}
	}

	private static synchronized List<String> person(Context c) {
		List<String> l = new java.util.ArrayList<>();
		try {
			JSONArray a = new JSONArray(prefs(c).getString(PERSON, "[]"));
			for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
		} catch (Exception ignored) {
		}
		return l;
	}

	private static synchronized void personDazu(Context c, String ssid) {
		List<String> l = person(c);
		if (l.contains(ssid)) return;
		l.add(ssid);
		prefs(c).edit().putString(PERSON, new JSONArray(l).toString()).apply();
	}

	/**
	 * Beim Abmelden eingetragen (Anlage nicht erreichbar): wie ein WLAN der Person behandeln, damit
	 * [aufraeumen] es nach der Abmeldung wieder entfernt. Der Anlage wird es nicht gemeldet.
	 */
	static synchronized void voruebergehend(Context c, String ssid) {
		personDazu(c, ssid);
		List<String> l = liste(c, ABMELDEN);
		if (!l.contains(ssid)) l.add(ssid);
		prefs(c).edit().putString(ABMELDEN, new JSONArray(l).toString()).apply();
		Log.i(TAG, "WLAN fuer die Abmeldung voruebergehend eingetragen");
	}

	/**
	 * Abmelden abgebrochen: die dafuer eingetragenen WLANs wieder vom Telefon nehmen. Der Schirm
	 * steht ohne PIN ueber dem Sperrbildschirm; so bleibt kein fremdes Netz zurueck.
	 */
	static synchronized void voruebergehendEntfernen(Context c) {
		List<String> weg = liste(c, ABMELDEN);
		if (weg.isEmpty()) return;
		List<String> p = person(c);
		for (String ssid : weg) {
			vergessen(c, ssid);
			p.remove(ssid);
		}
		prefs(c).edit().putString(PERSON, new JSONArray(p).toString()).remove(ABMELDEN).apply();
		Log.i(TAG, weg.size() + " WLAN(s) vom abgebrochenen Abmelden entfernt");
	}

	/** Abmelden bestaetigt: die WLANs bleiben bis [aufraeumen] (wie die der Person). */
	static synchronized void voruebergehendBehalten(Context c) {
		prefs(c).edit().remove(ABMELDEN).apply();
	}

	private static synchronized List<String> liste(Context c, String schluessel) {
		List<String> l = new java.util.ArrayList<>();
		try {
			JSONArray a = new JSONArray(prefs(c).getString(schluessel, "[]"));
			for (int i = 0; i < a.length(); i++) l.add(a.getString(i));
		} catch (Exception ignored) {
		}
		return l;
	}

	// ─── Anmelden und Abmelden ──────────────────────────────────────────────

	/**
	 * Beim Anmelden, sobald die Anlage die Anmeldung kennt (blockierend, im Ablauf "WLAN"):
	 * 1. Ein am Sperrbildschirm eingetragenes WLAN gehoert jetzt dieser Person - wenn die Anmeldung
	 *    darueber lief. Sonst geht es weg.
	 * 2. Die uebrigen WLANs der Person einrichten (ohne dorthin zu wechseln).
	 */
	static void nachAnmeldung(Context c) {
		if (!Sperre.istDeviceOwner(c)) return;
		JSONObject a = ausstehend(c);
		if (a != null) {
			String ssid = a.optString("ssid");
			if (anderesNetz(c, ssid, a.optInt("id", -1))) {
				vergessen(c, ssid);
				Log.i(TAG, "eingetragenes WLAN nicht benutzt, entfernt");
			} else {
				personDazu(c, ssid);   // geht beim Abmelden weg, auch wenn die Anlage es nicht annimmt
				try {
					Anlage.wlanPersonMerken(c, ssid, a.optString("passwort"), a.optString("sicherheit", WPA));
					Log.i(TAG, "WLAN der Person gemeldet");
				} catch (Exception e) {
					Log.w(TAG, "WLAN melden: " + (e instanceof Anlage.AnlageFehler ? e.getMessage() : e.getClass().getSimpleName()));
				}
			}
			prefs(c).edit().remove(AUSSTEHEND).apply();
		}
		try {
			JSONArray wlans = Anlage.wlanPerson(c).optJSONArray("wlans");
			int neu = 0;
			for (int i = 0; wlans != null && i < wlans.length(); i++) {
				JSONObject w = wlans.optJSONObject(i);
				if (w == null) continue;
				String ssid = w.optString("ssid"), sich = w.optString("sicherheit", WPA);
				if (pruefen(ssid, w.optString("passwort"), sich) != null) continue;
				if (gespeichert(c, ssid) == null) {
					if (eintragen(c, ssid, w.optString("passwort"), sich, false) < 0) continue;
					neu++;
				} else if (!person(c).contains(ssid)) {
					continue;   // von Hand in den Einstellungen eingetragen: bleibt, wie es ist
				}
				personDazu(c, ssid);
			}
			if (neu > 0) Log.i(TAG, neu + " WLAN(s) der Person eingerichtet");
		} catch (Exception e) {
			Log.w(TAG, "WLANs der Person: " + (e instanceof Anlage.AnlageFehler ? e.getMessage() : e.getClass().getSimpleName()));
		}
	}

	/**
	 * Ist das Telefon sicher ueber ein anderes Netz verbunden als das eingetragene? Android nennt den
	 * WLAN-Namen nur mit eingeschaltetem Standort; ist nichts zu erfahren, gilt das eingetragene.
	 */
	private static boolean anderesNetz(Context c, String ssid, int id) {
		try {
			WifiInfo i = wm(c).getConnectionInfo();
			if (i == null) return false;
			String name = WlanDebug.wlanName(i.getSSID());
			if (!name.isEmpty()) return !name.equals(ssid);
			return i.getNetworkId() >= 0 && id >= 0 && i.getNetworkId() != id;
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Abgemeldet: alle gespeicherten WLANs entfernen, die nicht Rosenweg sind (Stefan 14.12.2026),
	 * auch von Hand oder vor der Einrichtung eingetragene. Es bleiben nur das WLAN "Rosenweg" (exakt;
	 * das Haus unterscheidet Netze per PPSK, nie per Name) und das am Sperrbildschirm gewaehlte
	 * (ausstehend, fuer die naechste Anmeldung). Gleiche Bedingungen wie [aufraeumen]. Ohne bekanntes
	 * Rosenweg-WLAN nichts, damit das Telefon nicht alle Netze verliert.
	 */
	static void fremdeAufraeumen(Context c) {
		if (!Sperre.istDeviceOwner(c)) return;
		if (Anlage.prefs(c).getBoolean(Anlage.PREF_ANGEMELDET, false) || Neustart.offen(c)
				|| Nachlauf.aktiv(c) || Sperre.abmeldungOffen(c)) return;
		String haus = Wlan.hausSsid(c);
		if (haus.isEmpty()) return;
		JSONObject a = ausstehend(c);
		String offen = a == null ? "" : a.optString("ssid");
		try {
			WifiManager wm = wm(c);
			List<WifiConfiguration> liste = wm.getConfiguredNetworks();
			if (liste == null) return;
			int weg = 0;
			for (WifiConfiguration k : liste) {
				String ssid = k.SSID == null ? "" : k.SSID.replaceAll("^\"|\"$", "");
				if (ssid.isEmpty() || ssid.equals(HAUS_WLAN) || ssid.equals(haus) || ssid.equals(offen)) continue;
				if (wm.removeNetwork(k.networkId)) weg++;
			}
			if (weg > 0) Log.i(TAG, weg + " fremde(s) WLAN(s) entfernt");
		} catch (Exception e) {
			Log.w(TAG, "fremde WLANs: " + e.getClass().getSimpleName());
		}
	}

	/**
	 * Abgemeldet: die WLANs der Person vom Telefon nehmen. Erst wenn nichts mehr hochzuladen ist und
	 * die Abmeldung an der Anlage durch ist - das Telefon ist danach ausser Haus ohne Netz.
	 */
	static void aufraeumen(Context c) {
		if (!Sperre.istDeviceOwner(c)) return;
		List<String> l = person(c);
		if (l.isEmpty()) return;
		if (Anlage.prefs(c).getBoolean(Anlage.PREF_ANGEMELDET, false) || Neustart.offen(c)
				|| Nachlauf.aktiv(c) || Sperre.abmeldungOffen(c)) return;
		for (String ssid : l) vergessen(c, ssid);
		prefs(c).edit().remove(PERSON).apply();
		Log.i(TAG, l.size() + " WLAN(s) der Person entfernt");
	}
}
