package org.sipdroid.sipua.rosenweg;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.preference.PreferenceManager;
import android.util.Base64;

import org.json.JSONObject;
import org.sipdroid.sipua.ui.Settings;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Verbindung zur PBX-API der Rosenweg-Anlage (pbx.rosenweg4303.ch).
 *
 * Das Geraet weist sich mit seinen SIP-Zugangsdaten aus (HTTP Basic,
 * Nebenstelle:Passwort) — die stehen ohnehin in den App-Einstellungen. Die API
 * nimmt nur Nebenstellen an, die als "geteilt" gefuehrt sind.
 *
 * Alle Methoden blockieren: nie im UI-Thread aufrufen.
 */
public final class Anlage {
	public static final String API_STANDARD = "https://pbx.rosenweg4303.ch";
	/** Ueberschreibbar in den Einstellungen (Import-Datei), z.B. fuer Tests. */
	public static final String PREF_API = "rosenweg_api";
	public static final String PREF_ANGEMELDET = "rosenweg_angemeldet";
	public static final String PREF_NAME = "rosenweg_name";
	/** Name des Geraets laut Anlage (Name der Nebenstelle, z.B. "Rosenweg Smartphone 2"). */
	public static final String PREF_GERAET = "rosenweg_geraet";

	public static String geraet(Context c) {
		String g = prefs(c).getString(PREF_GERAET, "");
		return g.isEmpty() ? "Nebenstelle " + nebenstelle(c) : g;
	}

	private Anlage() {}

	public static SharedPreferences prefs(Context c) {
		return PreferenceManager.getDefaultSharedPreferences(c);
	}

	public static boolean eingerichtet(Context c) {
		SharedPreferences p = prefs(c);
		return !p.getString(Settings.PREF_USERNAME, "").isEmpty()
				&& !p.getString(Settings.PREF_PASSWORD, "").isEmpty();
	}

	public static String nebenstelle(Context c) {
		return prefs(c).getString(Settings.PREF_USERNAME, "");
	}

	/** Zuletzt bekannter Anmeldestand (fuer UI und Kontoname, ohne Netz). */
	public static boolean angemeldet(Context c) {
		// Nach einem Neustart ist die Sitzung sofort zu Ende, noch bevor lokal aufgeraeumt ist
		if (Neustart.offen(c)) return false;
		return prefs(c).getBoolean(PREF_ANGEMELDET, false);
	}

	/**
	 * Nach einem Neustart zuerst an der Anlage abmelden (vorgemerkt in Bildschirmsperre).
	 * Solange das nicht geklappt hat, gibt es weder Status noch neue Anmeldung: die alte
	 * Sitzung darf nie zurueckkommen (Stefan 27.11.2026).
	 */
	private static void nachNeustartAbmelden(Context c) throws Exception {
		if (Bildschirmsperre.abmeldungAusstehend(c) && !Bildschirmsperre.abmeldungAusfuehren(c)) {
			throw new Exception("Abmeldung nach dem Neustart noch offen – Telefonanlage nicht erreichbar");
		}
	}

	public static String name(Context c) {
		return prefs(c).getString(PREF_NAME, "");
	}

	static final String PREF_NUMMER = "rosenweg_nummer";

	/** Persoenliche interne Telefonnummer der angemeldeten Person (leer, wenn unbekannt). */
	public static String nummer(Context c) {
		return angemeldet(c) ? prefs(c).getString(PREF_NUMMER, "") : "";
	}

	static void merkeNummer(Context c, JSONObject r) {
		prefs(c).edit().putString(PREF_NUMMER,
				r != null && r.optBoolean("angemeldet", false) ? r.optString("nummer", "") : "").apply();
	}

	static void merke(Context c, boolean angemeldet, String name) {
		// Persoenliche Voicemails (AnlageProvider) gehoeren nicht auf ein geteiltes Geraet,
		// sobald niemand mehr angemeldet ist.
		if (!angemeldet) {
			loescheVoicemails(c);
			nextcloud = null;
			messenger = null;
		}
		// Jede An- oder Abmeldung: der persoenliche SIP-Zugang ist ein neuer (bzw. weg)
		sipPerson = null;
		prefs(c).edit()
				.putBoolean(PREF_ANGEMELDET, angemeldet)
				.putString(PREF_NAME, angemeldet && name != null ? name : "")
				.apply();
	}

	/** POST /api/telefon/einloesen {token} — gescannten Anmelde-QR einloesen. */
	public static JSONObject einloesen(Context c, String qrInhalt) throws Exception {
		nachNeustartAbmelden(c);
		JSONObject k = new JSONObject();
		k.put("token", qrInhalt);
		JSONObject r = anfrage(c, "POST", "/api/telefon/einloesen", k.toString());
		merke(c, r.optBoolean("angemeldet", false), r.optString("name", ""));
		merkeNummer(c, r);
		return r;
	}

	/**
	 * POST /api/telefon/karte {uid} — NFC-Karte (UniFi Access) einloesen. Gleiche Antwort wie
	 * einloesen; Fehlertexte der Anlage: "Karte nicht bekannt", "Karte gesperrt", ...
	 */
	public static JSONObject karte(Context c, String uid) throws Exception {
		nachNeustartAbmelden(c);
		JSONObject r = anfrage(c, "POST", "/api/telefon/karte", new JSONObject().put("uid", uid).toString(), 20000);
		merke(c, r.optBoolean("angemeldet", false), r.optString("name", ""));
		merkeNummer(c, r);
		return r;
	}

	/** POST /api/telefon/karten/info {uid} -> {found, assigned, status, display_id, person:{name,email}} (Technik). */
	public static JSONObject kartenInfo(Context c, String uid) throws Exception {
		return anfrage(c, "POST", "/api/telefon/karten/info", new JSONObject().put("uid", uid).toString(), 20000);
	}

	/** POST /api/telefon/karten/zuordnen {uid, email} (Technik). */
	public static JSONObject kartenZuordnen(Context c, String uid, String email) throws Exception {
		return anfrage(c, "POST", "/api/telefon/karten/zuordnen",
				new JSONObject().put("uid", uid).put("email", email).toString(), 20000);
	}

	/** POST /api/telefon/karten/entziehen {uid} (Technik). */
	public static JSONObject kartenEntziehen(Context c, String uid) throws Exception {
		return anfrage(c, "POST", "/api/telefon/karten/entziehen", new JSONObject().put("uid", uid).toString(), 20000);
	}

	/** POST /api/telefon/karten/loeschen {uid} (Technik): nur nicht zugeordnete Karten, aus dem UniFi-Access-Bestand. */
	public static JSONObject kartenLoeschen(Context c, String uid) throws Exception {
		return anfrage(c, "POST", "/api/telefon/karten/loeschen", new JSONObject().put("uid", uid).toString(), 20000);
	}

	/** GET /api/telefon/karten/personen -> {personen:[{name,email}]} (Technik). */
	public static JSONObject kartenPersonen(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/karten/personen", "{}", 20000);
	}

	/** GET /api/telefon/status -> {angemeldet, name, email, seit, apps}; merkt sich das Ergebnis. */
	public static JSONObject status(Context c) throws Exception {
		nachNeustartAbmelden(c);
		JSONObject s = anfrage(c, "GET", "/api/telefon/status");
		if (!s.optString("geraet", "").isEmpty()) {
			prefs(c).edit().putString(PREF_GERAET, s.optString("geraet")).apply();
		}
		merke(c, s.optBoolean("angemeldet", false), s.optString("name", ""));
		merkeNummer(c, s);
		// Zuerst ueber die Einstellungs-Sperre entscheiden, vor WLAN/Wartung (die koennen beim
		// Netzwechsel scheitern - dann blieb Technik gesperrt, Stefan 25.11.2026). Bei jedem
		// Status, damit es sich selbst repariert.
		if (s.optBoolean("angemeldet", false)) {
			boolean technik = s.optBoolean("technik");
			if (technik != prefs(c).getBoolean(Sperre.PREF_TECHNIK, false) || technik) {
				prefs(c).edit().putBoolean(Sperre.PREF_TECHNIK, technik).apply();
				Sperre.einstellungenSperren(c, !technik);
				if (technik) Sperre.entwickleroptionen(c, true);
			}
		}
		// Seitentaste & Co. (nur ueber adb setzbar): hoechstens stuendlich pruefen
		if (System.currentTimeMillis() - prefs(c).getLong("einst_geprueft", 0) > 3600_000L) {
			prefs(c).edit().putLong("einst_geprueft", System.currentTimeMillis()).apply();
			final Context app = c.getApplicationContext();
			new Thread(() -> AdbSelbst.einstellungenPruefen(app), "EinstPruefen").start();
		}
		Sperre.sperrbildschirmText(c);
		Sperrbild.fuer(c, s.optBoolean("angemeldet", false) ? s.optString("sperrbild", "") : "");
		// Startbildschirm-Hintergrund der Person (folgt ihr auf jedes geteilte Telefon)
		Hintergrund.ausStatus(c, s);
		// Fernwartung (dauerhafter adb-Tunnel, pbx/adb-zentrale) vor der Wartung: Not-Aus und
		// "adb dauerhaft" muessen gelten, bevor WlanDebug ein- oder ausschaltet
		JSONObject fw = s.optJSONObject("fernwartung");
		if (fw != null) Fernwartung.anlageStand(c, fw);
		if (s.has("wlan_debug_bis")) WlanDebug.zentral(c, s.optLong("wlan_debug_bis", 0));
		// VPN ins Haus, wenn das Telefon im Mobilfunk oder in einem fremden WLAN ist
		JSONObject vpn = s.optJSONObject("vpn");
		if (vpn != null) Vpn.anlageStand(c, vpn);
		// adb-Updater der Anlage einmal zulassen (/smartphones "Updater zulassen", v237)
		JSONObject dienst = s.optJSONObject("adb_dienst");
		if (dienst != null) AdbSelbst.dienstErwarten(c, dienst.optString("fingerabdruck", ""), dienst.optLong("bis", 0));
		// Neustart aus der Ferne (/smartphones "Neu starten", 13.12.2026)
		if (s.has("neustart")) Neustart.ausFerne(c, s.optLong("neustart", 0));
		Wlan.vielleicht(c, s.optBoolean("angemeldet", false));
		return s;
	}

	/** POST /api/telefon/tunnel {pubkey} -> wie das Feld "fernwartung" im Status. */
	public static JSONObject tunnelMelden(Context c, String pubkey) throws Exception {
		return anfrage(c, "POST", "/api/telefon/tunnel", new JSONObject().put("pubkey", pubkey).toString());
	}

	/** POST /api/telefon/vpn {pubkey} -> Zugang zum VPN ins Haus (adresse, dns, peer_public, psk, ziele, endpoint). */
	public static JSONObject vpnMelden(Context c, String pubkey) throws Exception {
		return anfrage(c, "POST", "/api/telefon/vpn", new JSONObject().put("pubkey", pubkey).toString());
	}

	/** POST /api/telefon/fernwartung/meldung: fremde adb-Rueckfrage (abgelehnt oder vor Ort offen gelassen). */
	public static void fremdenSchluesselMelden(Context c, String fingerabdruck, boolean abgelehnt) throws Exception {
		anfrage(c, "POST", "/api/telefon/fernwartung/meldung", new JSONObject().put("art", "fremder_schluessel")
				.put("fingerabdruck", fingerabdruck).put("abgelehnt", abgelehnt).toString());
	}

	/** POST /api/telefon/adb {adresse, port}: Debug-Port fuer "adb connect" auf /smartphones (0 = aus). */
	public static void adbMelden(Context c, String adresse, int port) throws Exception {
		anfrage(c, "POST", "/api/telefon/adb", new JSONObject().put("adresse", adresse).put("port", port).toString());
	}

	/** GET /api/telefon/wlan -> {ssid, netz, vlan, passwort} (PPSK, nie loggen). */
	public static JSONObject wlan(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/wlan");
	}

	/**
	 * GET /api/telefon/wlan/person -> {wlans: [{ssid, passwort, sicherheit: wpa|offen}]}: die WLANs
	 * ausser Haus der hier angemeldeten Person (WlanPerson). 409 = niemand angemeldet.
	 */
	public static JSONObject wlanPerson(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/wlan/person");
	}

	/** POST /api/telefon/wlan/person: Dieses WLAN gehoert der hier angemeldeten Person. */
	public static JSONObject wlanPersonMerken(Context c, String ssid, String passwort, String sicherheit)
			throws Exception {
		return anfrage(c, "POST", "/api/telefon/wlan/person", new JSONObject().put("ssid", ssid)
				.put("passwort", passwort == null ? "" : passwort).put("sicherheit", sicherheit).toString());
	}

	/** GET /api/telefon/katalog -> {apps: alle Apps des Geraets, ausblenden: System-Apps}. */
	public static JSONObject katalog(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/katalog");
	}

	private static final String PREF_KATALOG_ETAG = "rosenweg_katalog_etag";

	/**
	 * Katalog nur holen, wenn er sich seit dem letzten vollstaendigen Abgleich geaendert hat
	 * (If-None-Match). null = unveraendert. Die Kennung wird erst mit {@link #katalogEtagMerken}
	 * gemerkt, wenn der Abgleich sauber durchlief.
	 */
	public static JSONObject katalogWennGeaendert(Context c) throws Exception {
		String etag = prefs(c).getString(PREF_KATALOG_ETAG, "");
		JSONObject r = anfrage(c, "GET", "/api/telefon/katalog", "{}", 8000, etag.isEmpty() ? null : etag);
		return r.optBoolean("_unveraendert") ? null : r;
	}

	static void katalogEtagMerken(Context c, boolean ok) {
		prefs(c).edit().putString(PREF_KATALOG_ETAG, ok ? letzterEtag : "").apply();
	}

	private static volatile String letzterEtag = "";

	/** POST /api/telefon/apps-ist {apps: {paket: versionCode}}: was auf dem Telefon installiert ist. */
	public static void appsIstMelden(Context c, JSONObject apps) throws Exception {
		anfrage(c, "POST", "/api/telefon/apps-ist", new JSONObject().put("apps", apps).toString());
	}

	/** POST /api/telefon/&lt;ext&gt;/log {zeilen: [{t, stufe, tag, text}]}: bereits unkenntlich gemachte Zeilen. */
	public static void protokollSenden(Context c, org.json.JSONArray zeilen) throws Exception {
		String ext = prefs(c).getString(Settings.PREF_USERNAME, "");
		anfrage(c, "POST", "/api/telefon/" + java.net.URLEncoder.encode(ext, "UTF-8") + "/log",
				new JSONObject().put("zeilen", zeilen).toString(), 15000, null);
	}

	/** GET /api/telefon/kontakte[?version=] -> {version, kontakte} oder {unveraendert:true}. */
	public static JSONObject kontakte(Context c, String version) throws Exception {
		return anfrage(c, "GET", "/api/telefon/kontakte"
				+ (version == null || version.isEmpty() ? "" : "?version=" + java.net.URLEncoder.encode(version, "UTF-8")));
	}

	/** GET /api/telefon/einstellungen?paket= -> {geaendert, werte} der angemeldeten Person. */
	public static JSONObject einstellungen(Context c, String paket) throws Exception {
		return anfrage(c, "GET", "/api/telefon/einstellungen?paket=" + java.net.URLEncoder.encode(paket, "UTF-8"));
	}

	/** PUT /api/telefon/einstellungen?paket= {geaendert, werte} -> {uebernommen} */
	public static JSONObject einstellungenSenden(Context c, String paket, JSONObject daten) throws Exception {
		return anfrage(c, "PUT", "/api/telefon/einstellungen?paket=" + java.net.URLEncoder.encode(paket, "UTF-8"),
				daten.toString());
	}

	/** GET /api/telefon/pin -> {gesetzt, pin} der angemeldeten Person (Bildschirmsperre). */
	public static JSONObject pin(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/pin");
	}

	/** PUT /api/telefon/pin {pin} — 4 bis 12 Ziffern; Fehlertext kommt von der Anlage. */
	public static void pinSetzen(Context c, String pin) throws Exception {
		anfrage(c, "PUT", "/api/telefon/pin", new JSONObject().put("pin", pin).toString());
	}

	/** DELETE /api/telefon/pin */
	public static void pinEntfernen(Context c) throws Exception {
		anfrage(c, "DELETE", "/api/telefon/pin");
	}

	private static volatile JSONObject nextcloud;   // nur im Speicher, nie auf die Platte
	private static volatile JSONObject messenger;   // dito
	private static volatile JSONObject sipPerson;   // dito

	/**
	 * Persoenlicher SIP-Zugang der angemeldeten Person fuer Rosenweg Telefon
	 * (GET /api/telefon/sip-person): {server, port, transport, user, auth_user, password,
	 * nummer, name}. Gilt nur fuer diese Sitzung; die Anlage loescht ihn beim Abmelden.
	 * Null, wenn niemand angemeldet ist. AnlageFehler 404: keine persoenliche Nummer.
	 */
	public static JSONObject sipPerson(Context c) throws Exception {
		if (!angemeldet(c)) return null;
		JSONObject k = sipPerson;
		if (k != null) return k;
		k = anfrage(c, "GET", "/api/telefon/sip-person");
		sipPerson = k;
		return k;
	}

	/**
	 * Rosenweg-Messenger-Zugang der angemeldeten Person (Anlage-Token, 12 h, vom message-store
	 * angenommen). Wird kurz vor Ablauf neu geholt. Null, wenn niemand angemeldet ist.
	 */
	/**
	 * Token der Anlage fuer Rosenweg Passwort (POST /api/telefon/passwort-token): {token, bis,
	 * sitzung} der angemeldeten Person. Nicht zwischengespeichert: jede Anfrage gilt der Person,
	 * die gerade angemeldet ist.
	 */
	public static JSONObject passwortToken(Context c) throws Exception {
		return anfrage(c, "POST", "/api/telefon/passwort-token",
				new JSONObject().put("paket", AnlageProvider.PASSWORT_PAKET).toString());
	}

	public static JSONObject messengerKonto(Context c) throws Exception {
		if (!angemeldet(c)) return null;
		JSONObject k = messenger;
		if (k != null && k.optLong("gueltig_bis") * 1000 - System.currentTimeMillis() > 3600_000) return k;
		k = anfrage(c, "GET", "/api/telefon/messenger");
		messenger = k;
		return k;
	}

	/**
	 * Nextcloud-Zugang der angemeldeten Person (App-Passwort, ausgestellt von der Anlage,
	 * beim Abmelden dort widerrufen). Null, wenn niemand angemeldet ist.
	 */
	public static JSONObject nextcloudKonto(Context c) throws Exception {
		if (!angemeldet(c) && !Nachlauf.aktiv(c)) return null;   // Nachlauf: Zugang bis alles oben ist
		JSONObject k = nextcloud;
		if (k != null) return k;
		k = anfrage(c, "GET", "/api/telefon/nextcloud");
		nextcloud = k;
		return k;
	}

	/** POST /api/telefon/nextcloud/fertig — nach dem Abmelden ist alles oben, Zugang widerrufen. */
	static void nextcloudFertig(Context c) throws Exception {
		nextcloud = null;
		anfrage(c, "POST", "/api/telefon/nextcloud/fertig");
	}

	static void loescheVoicemails(Context c) {
		java.io.File[] fs = new java.io.File(c.getCacheDir(), "voicemail").listFiles();
		if (fs != null) for (java.io.File f : fs) f.delete();
	}

	/** GET /api/telefon/anrufliste -> {angemeldet, name, anrufe:[...]}: Anrufe der angemeldeten Person. */
	public static JSONObject anrufliste(Context c) throws Exception {
		return anfrage(c, "GET", "/api/telefon/anrufliste?limit=200");
	}

	/** Datei (APK) mit den Geraete-Zugangsdaten herunterladen. */
	public static void herunterladen(Context c, String pfad, java.io.File ziel) throws Exception {
		SharedPreferences p = prefs(c);
		String zugang = p.getString(Settings.PREF_USERNAME, "") + ":" + p.getString(Settings.PREF_PASSWORD, "");
		HttpURLConnection v = (HttpURLConnection) new URL(p.getString(PREF_API, API_STANDARD) + pfad).openConnection();
		try {
			v.setConnectTimeout(15000);
			v.setReadTimeout(60000);
			v.setRequestProperty("Authorization", "Basic "
					+ Base64.encodeToString(zugang.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
			if (v.getResponseCode() != 200) throw new AnlageFehler(v.getResponseCode(), "Download " + pfad);
			try (InputStream in = v.getInputStream(); OutputStream o = new java.io.FileOutputStream(ziel)) {
				byte[] puffer = new byte[65536];
				int n;
				while ((n = in.read(puffer)) > 0) o.write(puffer, 0, n);
			}
		} finally {
			v.disconnect();
		}
	}

	/**
	 * GET /api/telefon/hintergrund: Hintergrund der angemeldeten Person als JPEG, null = keiner
	 * (Standard). AnlageFehler 409: niemand angemeldet.
	 */
	public static byte[] hintergrundHolen(Context c) throws Exception {
		return roh(c, "GET", "/api/telefon/hintergrund", null, 2_000_000);
	}

	/** PUT /api/telefon/hintergrund (image/jpeg) -> {ok, version} */
	public static JSONObject hintergrundSenden(Context c, byte[] jpeg) throws Exception {
		return new JSONObject(new String(roh(c, "PUT", "/api/telefon/hintergrund", jpeg, 64 * 1024), StandardCharsets.UTF_8));
	}

	/** DELETE /api/telefon/hintergrund: zurueck auf den Standard (Launcher "Hintergrund zuruecksetzen"). */
	public static void hintergrundLoeschen(Context c) throws Exception {
		anfrage(c, "DELETE", "/api/telefon/hintergrund");
	}

	/** Rohdaten hin/her mit dem Geraetezugang; GET mit 404 -> null. */
	private static byte[] roh(Context c, String methode, String pfad, byte[] koerper, int maxAntwort) throws Exception {
		SharedPreferences p = prefs(c);
		String zugang = p.getString(Settings.PREF_USERNAME, "") + ":" + p.getString(Settings.PREF_PASSWORD, "");
		HttpURLConnection v = (HttpURLConnection) new URL(p.getString(PREF_API, API_STANDARD) + pfad).openConnection();
		try {
			v.setRequestMethod(methode);
			v.setConnectTimeout(8000);
			v.setReadTimeout(30000);
			v.setUseCaches(false);
			v.setRequestProperty("Authorization", "Basic "
					+ Base64.encodeToString(zugang.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
			int boot = Neustart.bootZahl(c);
			if (boot >= 0) v.setRequestProperty("X-Rosenweg-Boot", String.valueOf(boot));
			// Android-Version: /smartphones zeigt bei Android 9/10 "Port 5555 nur per USB"
			v.setRequestProperty("X-Rosenweg-Android", String.valueOf(Build.VERSION.SDK_INT));
			// Prozessor-Typ: der Katalog liefert Apps mit Teil-APKs (Rosenweg Browser) passend
			v.setRequestProperty("X-Rosenweg-Abi", abi());
			if (koerper != null) {
				v.setDoOutput(true);
				v.setFixedLengthStreamingMode(koerper.length);
				v.setRequestProperty("Content-Type", "image/jpeg");
				try (OutputStream o = v.getOutputStream()) {
					o.write(koerper);
				}
			}
			int code = v.getResponseCode();
			if (code == 404 && "GET".equals(methode)) return null;
			if (code >= 400) {
				String fehler = "HTTP " + code;
				try {
					fehler = new JSONObject(lies(v.getErrorStream())).optString("error", fehler);
				} catch (Exception ignored) {}
				throw new AnlageFehler(code, fehler);
			}
			try (InputStream in = v.getInputStream(); ByteArrayOutputStream b = new ByteArrayOutputStream()) {
				byte[] puffer = new byte[16384];
				int n;
				while ((n = in.read(puffer)) > 0) {
					if (b.size() + n > maxAntwort) throw new Exception("Antwort zu gross");
					b.write(puffer, 0, n);
				}
				return b.toByteArray();
			}
		} finally {
			v.disconnect();
		}
	}

	/** POST /api/telefon/abmelden */
	public static void abmelden(Context c) throws Exception {
		anfrage(c, "POST", "/api/telefon/abmelden");
		merke(c, false, null);
	}

	/**
	 * POST /api/telefon/portal {methode, pfad, koerper, paket} -> {status, json, sitzung}:
	 * Anfrage einer Rosenweg-App an die Haupt-API im Namen der angemeldeten Person
	 * (AnlageProvider "portal_anfrage"). Die Anlage stellt dafuer ein Token fuer genau diese
	 * Anfrage aus und behaelt es — hier kommt nur die Antwort an.
	 * AnlageFehler 409: niemand angemeldet, 403: Pfad fuer diese App nicht freigegeben.
	 */
	public static JSONObject portal(Context c, String methode, String pfad, String koerper, String paket) throws Exception {
		return portal(c, methode, pfad, koerper, paket, null);
	}

	/**
	 * Wie {@link #portal(Context, String, String, String, String)}; mit {@code teil} (Hochladen in
	 * Stuecken: {id, nr, anzahl, gesamt, kopf}) ist {@code koerper} das Stueck als base64. Beim
	 * letzten Stueck stellt die Anlage die Anfrage an die Haupt-API: dafuer lange Wartezeit.
	 */
	public static JSONObject portal(Context c, String methode, String pfad, String koerper, String paket, JSONObject teil)
			throws Exception {
		JSONObject k = new JSONObject()
				.put("methode", methode)
				.put("pfad", pfad)
				.put("paket", paket)
				.put("koerper", koerper == null ? JSONObject.NULL : koerper);
		boolean letztes = false;
		if (teil != null) {
			k.put("teil", teil);
			letztes = teil.optInt("nr", 0) >= teil.optInt("anzahl", 1) - 1;
		}
		return anfrage(c, "POST", "/api/telefon/portal", k.toString(), letztes ? 330000 : 22000);
	}

	/** POST /api/telefon/gefunden — Suchanruf mit "Gefunden" beantwortet (Geraetezugang). */
	public static JSONObject gefunden(Context c) throws Exception {
		return anfrage(c, "POST", "/api/telefon/gefunden", "{}");
	}

	private static JSONObject anfrage(Context c, String methode, String pfad) throws Exception {
		return anfrage(c, methode, pfad, "{}");
	}

	private static JSONObject anfrage(Context c, String methode, String pfad, String koerper) throws Exception {
		return anfrage(c, methode, pfad, koerper, 8000);
	}

	/** lesenMs: Karten-Anfragen gehen bis UniFi Access (Import, Abgleich) und brauchen laenger. */
	private static JSONObject anfrage(Context c, String methode, String pfad, String koerper, int lesenMs) throws Exception {
		return anfrage(c, methode, pfad, koerper, lesenMs, null);
	}

	private static JSONObject anfrage(Context c, String methode, String pfad, String koerper, int lesenMs,
			String ifNoneMatch) throws Exception {
		SharedPreferences p = prefs(c);
		String basis = p.getString(PREF_API, API_STANDARD);
		String zugang = p.getString(Settings.PREF_USERNAME, "") + ":" + p.getString(Settings.PREF_PASSWORD, "");
		HttpURLConnection v = (HttpURLConnection) new URL(basis + pfad).openConnection();
		try {
			v.setRequestMethod(methode);
			v.setConnectTimeout(8000);
			v.setReadTimeout(lesenMs);
			v.setUseCaches(false);
			v.setRequestProperty("Accept", "application/json");
			v.setRequestProperty("Authorization", "Basic "
					+ Base64.encodeToString(zugang.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
			// Boot-Zaehler: meldet das Geraet einen neuen Boot, beendet die Anlage die Sitzung selbst
			int boot = Neustart.bootZahl(c);
			if (boot >= 0) v.setRequestProperty("X-Rosenweg-Boot", String.valueOf(boot));
			// Android-Version: /smartphones zeigt bei Android 9/10 "Port 5555 nur per USB"
			v.setRequestProperty("X-Rosenweg-Android", String.valueOf(Build.VERSION.SDK_INT));
			// Prozessor-Typ: der Katalog liefert Apps mit Teil-APKs (Rosenweg Browser) passend
			v.setRequestProperty("X-Rosenweg-Abi", abi());
			if ("POST".equals(methode) || "PUT".equals(methode)) {
				v.setDoOutput(true);
				v.setRequestProperty("Content-Type", "application/json");
				try (OutputStream o = v.getOutputStream()) {
					o.write(koerper.getBytes(StandardCharsets.UTF_8));
				}
			}
			if (ifNoneMatch != null) v.setRequestProperty("If-None-Match", ifNoneMatch);
			int code = v.getResponseCode();
			if (code == 304) return new JSONObject().put("_unveraendert", true);
			String et = v.getHeaderField("ETag");
			if (et != null) letzterEtag = et;
			String body = lies(code >= 400 ? v.getErrorStream() : v.getInputStream());
			if (code >= 400) {
				String fehler = "HTTP " + code;
				try {
					fehler = new JSONObject(body).optString("error", fehler);
				} catch (Exception ignored) {}
				throw new AnlageFehler(code, fehler);
			}
			return new JSONObject(body);
		} finally {
			v.disconnect();
		}
	}

	/** Bevorzugter Prozessor-Typ (arm64-v8a, armeabi-v7a, x86_64 …) fuer die Teil-APKs des Katalogs. */
	static String abi() {
		String[] l = Build.SUPPORTED_ABIS;
		return l != null && l.length > 0 && l[0] != null ? l[0] : "";
	}

	private static String lies(InputStream in) throws Exception {
		if (in == null) return "";
		try (InputStream i = in; ByteArrayOutputStream b = new ByteArrayOutputStream()) {
			byte[] puffer = new byte[4096];
			int n;
			while ((n = i.read(puffer)) > 0) b.write(puffer, 0, n);
			return b.toString("UTF-8");
		}
	}

	/** Fehlerantwort der API (401 = Geraet nicht als geteilt freigegeben). */
	public static class AnlageFehler extends Exception {
		public final int status;

		AnlageFehler(int status, String meldung) {
			super(meldung);
			this.status = status;
		}
	}
}
