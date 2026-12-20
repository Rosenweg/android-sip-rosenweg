package org.sipdroid.sipua.rosenweg;

import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executors;

/**
 * App-Katalog des geteilten Telefons (kommt von der Anlage, /api/telefon/katalog).
 *
 * - Alle APKs des Katalogs werden still installiert (Device Owner) und sind
 *   versteckt, solange niemand angemeldet ist.
 * - Bei der Anmeldung: die fuer die Person freigegebenen Apps einblenden und
 *   ihnen ihre Einstellungen geben (Managed Configurations).
 * - Beim Abmelden: alles ausblenden, Daten persoenlicher Apps loeschen, die
 *   Web-Sitzungen (Cookies, Speicher) der Rosenweg-App loeschen.
 */
public final class Katalog {
	private static final String TAG = "RosenwegKatalog";
	static final String PREF_KATALOG = "rosenweg_katalog";       // alle Apps (JSON-Array)
	static final String PREF_FREIGEGEBEN = "rosenweg_apps";      // fuer die angemeldete Person
	private static final String PREF_SHA = "rosenweg_apk_sha_";  // + Paket: zuletzt installiert
	/** Pakete, die diese App selbst installiert hat — nur die darf sie wieder entfernen. */
	private static final String PREF_VERWALTET = "rosenweg_verwaltet";

	private Katalog() {}

	public static JSONArray katalog(Context c) {
		return liste(Anlage.prefs(c).getString(PREF_KATALOG, "[]"));
	}

	public static JSONArray freigegeben(Context c) {
		return liste(Anlage.prefs(c).getString(PREF_FREIGEGEBEN, "[]"));
	}

	static void merkeFreigegeben(Context c, JSONArray apps) {
		Anlage.prefs(c).edit().putString(PREF_FREIGEGEBEN, apps == null ? "[]" : apps.toString()).apply();
	}

	private static JSONArray liste(String s) {
		try {
			return new JSONArray(s);
		} catch (Exception e) {
			return new JSONArray();
		}
	}

	// ─── Synchronisieren (Hintergrund-Thread!) ──────────────────────────────

	private static final String PREF_ABGLEICH = "rosenweg_abgleich_zeit";
	private static final String PREF_VOLL = "rosenweg_abgleich_voll";
	/** Geaenderten Katalog holt das Geraet nach hoechstens 15 Minuten (If-None-Match), ... */
	private static final long ABGLEICH_ALLE_MS = 15 * 60 * 1000L;
	/** ... und prueft unabhaengig davon alle 6 Stunden alles von Grund auf (Installation nachholen). */
	private static final long VOLL_ALLE_MS = 6 * 3600 * 1000L;
	private static volatile boolean gleichtAb;

	/** Katalog + Telefonbuch im Hintergrund abgleichen, hoechstens alle 15 Min. (ausser erzwungen). */
	public static void vielleichtAbgleichen(Context c, boolean erzwingen) {
		Context app = c.getApplicationContext();
		long zuletzt = Anlage.prefs(app).getLong(PREF_ABGLEICH, 0);
		if (gleichtAb || (!erzwingen && System.currentTimeMillis() - zuletzt < ABGLEICH_ALLE_MS)) return;
		if (!Anlage.eingerichtet(app)) return;
		gleichtAb = true;
		new Thread(() -> {
			try {
				long jetzt = System.currentTimeMillis();
				boolean voll = erzwingen || jetzt - Anlage.prefs(app).getLong(PREF_VOLL, 0) >= VOLL_ALLE_MS;
				synchronisieren(app, !voll);
				if (voll) Anlage.prefs(app).edit().putLong(PREF_VOLL, jetzt).apply();
				istMelden(app, false);
				Kontakte.abgleichen(app);
				Anlage.prefs(app).edit().putLong(PREF_ABGLEICH, System.currentTimeMillis()).apply();
			} finally {
				gleichtAb = false;
			}
		}, "rosenweg-abgleich").start();
	}

	/** Katalog holen und fehlende/geaenderte APKs installieren. Blockiert. */
	public static void synchronisieren(Context c) {
		synchronisieren(c, false);
	}

	/** @param nurGeaendert true: nichts tun, solange der Katalog der Anlage unveraendert ist (ETag). */
	static void synchronisieren(Context c, boolean nurGeaendert) {
		if (!Sperre.istDeviceOwner(c)) return;
		// Nur ein Abgleich gleichzeitig (Anmeldung, AnmeldeDienst und adb kamen sich in die
		// Quere und stiessen dieselbe Installation mehrfach an).
		synchronized (ABGLEICH) { abgleichen(c, nurGeaendert); }
	}

	private static final Object ABGLEICH = new Object();

	private static void abgleichen(Context c, boolean nurGeaendert) {
		boolean ok = false;
		try {
			JSONObject k = nurGeaendert ? Anlage.katalogWennGeaendert(c) : Anlage.katalog(c);
			if (k == null) { ok = true; return; }   // unveraendert seit dem letzten sauberen Abgleich
			JSONArray apps = k.getJSONArray("apps");
			Anlage.prefs(c).edit().putString(PREF_KATALOG, apps.toString()).apply();
			Ausblenden.merkeListe(c, k.optJSONArray("ausblenden"));
			Ausblenden.merkeUnsichtbar(c, k.optJSONArray("unsichtbar"));
			Ausblenden.anwenden(c);
			Sperrliste.anwenden(c);
			entfernteDeinstallieren(c, apkPakete(apps));
			for (int i = 0; i < apps.length(); i++) {
				JSONObject a = apps.getJSONObject(i);
				if (!"apk".equals(a.optString("art")) || a.isNull("download")) continue;
				String paket = a.getString("paket");
				if (!Sperrliste.erlaubt(paket)) {
					Log.w(TAG, "Sperrliste: " + paket + " wird nicht installiert");
					continue;
				}
				String sha = a.optString("sha256", "");
				// Massgebend ist die tatsaechlich installierte APK, nicht nur die gemerkte
				// Pruefsumme: beim Selbst-Update beendet Android die App vor der
				// Erfolgsmeldung, die Pruefsumme wurde nie gemerkt und die App installierte
				// sich bei jedem Abgleich erneut.
				if (installiert(c, paket)) {
					if (sha.equals(Anlage.prefs(c).getString(PREF_SHA + paket, ""))
							&& sha.equalsIgnoreCase(installierteSha(c, paket))) continue;
					if (sha.equalsIgnoreCase(installierteSha(c, paket))) {
						installiertGemerkt(c, paket, sha);
						continue;
					}
				}
				installieren(c, paket, a.getString("download"), sha);
			}
			// neu installierte Rosenweg-Apps bekommen ihre Rechte ohne adb
			if (Sperre.istDeviceOwner(c)) Sperre.fremdeRechte(c, Sperre.dpm(c), Sperre.admin(c));
			ok = true;
		} catch (Exception e) {
			Log.w(TAG, "synchronisieren: " + e);
		} finally {
			// Kennung erst nach sauberem Durchlauf merken: sonst bliebe eine fehlgeschlagene
			// Installation bis zum naechsten Vollabgleich liegen
			Anlage.katalogEtagMerken(c, ok);
		}
	}

	private static final String PREF_IST_GEMELDET = "rosenweg_ist_gemeldet";

	/**
	 * Meldet der Anlage, welche Katalog-Apps (und diese App) in welcher Fassung installiert sind
	 * (telefon_apps_ist, Spalte "Apps" auf /smartphones). Nur bei Aenderung oder alle 6 Stunden.
	 * Blockiert.
	 */
	static void istMelden(Context c, boolean erzwingen) {
		try {
			if (!Anlage.eingerichtet(c)) return;
			JSONObject apps = new JSONObject();
			apps.put(c.getPackageName(), versionCode(c, c.getPackageName()));
			JSONArray katalog = katalog(c);
			for (int i = 0; i < katalog.length(); i++) {
				JSONObject a = katalog.optJSONObject(i);
				if (a == null || !"apk".equals(a.optString("art"))) continue;
				String paket = a.optString("paket");
				if (!paket.startsWith("ch.rosenweg4303.") || !installiert(c, paket)) continue;
				apps.put(paket, versionCode(c, paket));
			}
			String stand = apps.toString();
			String[] alt = Anlage.prefs(c).getString(PREF_IST_GEMELDET, "0|").split("\\|", 2);
			long zeit = 0;
			try { zeit = Long.parseLong(alt[0]); } catch (Exception ignored) { }
			if (!erzwingen && alt.length > 1 && alt[1].equals(stand) && System.currentTimeMillis() - zeit < VOLL_ALLE_MS) return;
			Anlage.appsIstMelden(c, apps);
			Anlage.prefs(c).edit().putString(PREF_IST_GEMELDET, System.currentTimeMillis() + "|" + stand).apply();
		} catch (Exception e) {
			Log.w(TAG, "IST-Meldung: " + e);
		}
	}

	private static long versionCode(Context c, String paket) throws Exception {
		int flags = Build.VERSION.SDK_INT >= 24 ? PackageManager.MATCH_UNINSTALLED_PACKAGES : 0;
		android.content.pm.PackageInfo p = c.getPackageManager().getPackageInfo(paket, flags);
		return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
	}

	static boolean installiert(Context c, String paket) {
		try {
			int flags = Build.VERSION.SDK_INT >= 24 ? PackageManager.MATCH_UNINSTALLED_PACKAGES : 0;
			c.getPackageManager().getPackageInfo(paket, flags);
			return true;
		} catch (PackageManager.NameNotFoundException e) {
			return false;
		}
	}

	private static final String PREF_IST = "rosenweg_apk_ist_";  // + Paket: Datei-Stand:Pruefsumme

	/** SHA-256 der installierten base.apk, zwischengespeichert nach Pfad, Groesse und Zeit. */
	static String installierteSha(Context c, String paket) {
		try {
			// MATCH_UNINSTALLED_PACKAGES: auch ausgeblendete Apps (nach dem Abmelden) finden,
			// sonst gelten sie als "anders" und werden bei jedem Abgleich neu installiert.
			int flags = Build.VERSION.SDK_INT >= 24 ? PackageManager.MATCH_UNINSTALLED_PACKAGES : 0;
			File f = new File(c.getPackageManager().getApplicationInfo(paket, flags).sourceDir);
			String stand = f.getPath() + "|" + f.length() + "|" + f.lastModified();
			String gemerkt = Anlage.prefs(c).getString(PREF_IST + paket, "");
			int k = gemerkt.lastIndexOf(':');
			if (k > 0 && gemerkt.substring(0, k).equals(stand)) return gemerkt.substring(k + 1);
			String sha = sha256(f);
			Anlage.prefs(c).edit().putString(PREF_IST + paket, stand + ":" + sha).apply();
			return sha;
		} catch (Exception e) {
			Log.w(TAG, "installierteSha " + paket + ": " + e);
			return "";
		}
	}

	private static void installieren(Context c, String paket, String pfad, String sha) throws Exception {
		File datei = new File(c.getCacheDir(), "apk-" + paket + ".apk");
		Anlage.herunterladen(c, pfad, datei);
		String ist = sha256(datei);
		if (!ist.equalsIgnoreCase(sha)) {
			datei.delete();
			throw new SecurityException("SHA-256 stimmt nicht: " + paket);
		}
		installationErlauben(c, true);
		PackageInstaller pi = c.getPackageManager().getPackageInstaller();
		PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
		p.setAppPackageName(paket);
		if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
		int id = pi.createSession(p);
		try (PackageInstaller.Session s = pi.openSession(id)) {
			try (OutputStream o = s.openWrite("base.apk", 0, datei.length());
				 InputStream in = new FileInputStream(datei)) {
				byte[] puffer = new byte[65536];
				int n;
				while ((n = in.read(puffer)) > 0) o.write(puffer, 0, n);
				s.fsync(o);
			}
			Intent fertig = new Intent(c, InstallEmpfaenger.class)
					.putExtra(InstallEmpfaenger.EXTRA_PAKET, paket)
					.putExtra(InstallEmpfaenger.EXTRA_SHA, sha);
			int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
			s.commit(PendingIntent.getBroadcast(c, id, fertig, f).getIntentSender());
		} finally {
			datei.delete();
		}
		Log.i(TAG, "Installation angestossen: " + paket);
		// Launcher / Rosenweg Phone: Android nimmt die Festlegungen des Device Owners fuer ein
		// ersetztes Paket weg (28.11.2026, XCover). Gleich hier im Ablauf nachziehen, nicht nur
		// ueber InstallEmpfaenger oder PACKAGE_REPLACED (das Android dem Manifest-Empfaenger
		// verweigerte: "Background execution not allowed").
		if (Sperre.LAUNCHER_PAKET.equals(paket) || Sperre.TELEFON_APP.equals(paket)) {
			for (int i = 0; i < 45 && !sha.equalsIgnoreCase(installierteSha(c, paket)); i++) {
				try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
			}
			if (sha.equalsIgnoreCase(installierteSha(c, paket))) {
				if (Sperre.LAUNCHER_PAKET.equals(paket)) Sperre.homePruefen(c, true);
				else Sperre.telefonAppNeuFestlegen(c);
			} else {
				Log.w(TAG, "Installation von " + paket + " nach 90 s nicht sichtbar");
			}
		}
	}

	/**
	 * DISALLOW_INSTALL_APPS gilt auch fuer den Device Owner. Fuer die eigene
	 * Installation kurz aufheben; InstallEmpfaenger setzt es danach wieder.
	 * Sicherheitsnetz: nach 2 Minuten wird es in jedem Fall wieder gesetzt.
	 */
	static void installationErlauben(Context c, boolean erlauben) {
		installationErlauben(c, erlauben, 0);
	}

	static void installationErlauben(Context c, boolean erlauben, long dauerMs) {
		if (!Sperre.istDeviceOwner(c)) return;
		try {
			if (erlauben) {
				Sperre.dpm(c).clearUserRestriction(Sperre.admin(c), android.os.UserManager.DISALLOW_INSTALL_APPS);
				new android.os.Handler(android.os.Looper.getMainLooper())
						.postDelayed(() -> installationErlauben(c, false), dauerMs > 0 ? dauerMs : 120_000);
			} else if (!Sperre.playErlaubt(c)) {   // Technik/Praesident: bleibt offen fuer den Play Store
				Sperre.dpm(c).addUserRestriction(Sperre.admin(c), android.os.UserManager.DISALLOW_INSTALL_APPS);
			}
		} catch (Exception e) {
			Log.w(TAG, "installationErlauben " + erlauben + ": " + e);
		}
	}

	static void installiertGemerkt(Context c, String paket, String sha) {
		java.util.Set<String> v = new java.util.HashSet<>(
				Anlage.prefs(c).getStringSet(PREF_VERWALTET, new java.util.HashSet<>()));
		v.add(paket);
		Anlage.prefs(c).edit().putString(PREF_SHA + paket, sha).putStringSet(PREF_VERWALTET, v).apply();
	}

	/**
	 * Apps, die aus dem Katalog entfernt wurden, wieder deinstallieren — aber nur
	 * solche, die diese App selbst installiert hat. Sonst bliebe z.B. eine
	 * ersetzte App nach der naechsten Anmeldung sichtbar.
	 */
	private static void entfernteDeinstallieren(Context c, List<String> imKatalog) {
		java.util.Set<String> verwaltet = new java.util.HashSet<>(
				Anlage.prefs(c).getStringSet(PREF_VERWALTET, new java.util.HashSet<>()));
		// Aeltere Installationen (vor dieser Liste) erkennt man am gemerkten SHA.
		for (String k : Anlage.prefs(c).getAll().keySet()) {
			if (k.startsWith(PREF_SHA)) verwaltet.add(k.substring(PREF_SHA.length()));
		}
		java.util.Set<String> bleibt = new java.util.HashSet<>();
		PackageInstaller pi = c.getPackageManager().getPackageInstaller();
		verwaltet.remove(c.getPackageName());   // sich selbst nie deinstallieren
		for (String paket : verwaltet) {
			if (imKatalog.contains(paket)) {
				bleibt.add(paket);
				continue;
			}
			Anlage.prefs(c).edit().remove(PREF_SHA + paket).apply();
			if (!installiert(c, paket)) continue;
			try {
				Intent fertig = new Intent(c, InstallEmpfaenger.class).putExtra(InstallEmpfaenger.EXTRA_PAKET, paket)
						.putExtra(InstallEmpfaenger.EXTRA_ENTFERNT, true);
				int f = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
				pi.uninstall(paket, PendingIntent.getBroadcast(c, paket.hashCode(), fertig, f).getIntentSender());
				Log.i(TAG, "Deinstallation angestossen: " + paket);
			} catch (Exception e) {
				Log.w(TAG, "deinstallieren " + paket + ": " + e);
				bleibt.add(paket);   // naechstes Mal wieder versuchen
			}
		}
		Anlage.prefs(c).edit().putStringSet(PREF_VERWALTET, bleibt).apply();
	}

	private static String sha256(File f) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		try (InputStream in = new FileInputStream(f)) {
			byte[] puffer = new byte[65536];
			int n;
			while ((n = in.read(puffer)) > 0) md.update(puffer, 0, n);
		}
		StringBuilder sb = new StringBuilder();
		for (byte b : md.digest()) sb.append(String.format("%02x", b));
		return sb.toString();
	}

	// ─── Sperren / Freigeben ────────────────────────────────────────────────

	private static List<String> apkPakete(JSONArray apps) {
		List<String> l = new ArrayList<>();
		for (int i = 0; i < apps.length(); i++) {
			JSONObject a = apps.optJSONObject(i);
			if (a != null && "apk".equals(a.optString("art"))) l.add(a.optString("paket"));
		}
		return l;
	}

	/**
	 * Katalog-Schalter "weiterlaufen": die App bleibt auch abgemeldet installiert und
	 * eingeblendet, damit sie im Hintergrund weiterlaeuft (WhatsApp Business auf dem
	 * Haupttelefon: meldet es sich rund 14 Tage nicht, trennt WhatsApp das Gateway).
	 * Wer sie nicht nutzen darf, kann sie trotzdem nicht oeffnen: sie wird angehalten
	 * (setPackagesSuspended: keine Fenster, keine Benachrichtigungen, nicht in der
	 * Uebersicht) und steht beim Launcher auf "nur unsichtbar". Daten bleiben immer.
	 */
	static boolean laeuftWeiter(JSONObject app) {
		return Build.VERSION.SDK_INT >= 24 && app != null && "apk".equals(app.optString("art"))
				&& app.optBoolean("weiterlaufen", false) && !app.optBoolean("immer", false);
	}

	/** Installierte Weiterlaeufer, die die angemeldete Person nicht nutzen darf (oder niemand ist angemeldet). */
	static java.util.Set<String> weiterlaeuferGesperrt(Context c) {
		java.util.Set<String> s = new java.util.HashSet<>();
		List<String> frei = apkPakete(freigegeben(c));
		JSONArray alle = katalog(c);
		for (int i = 0; i < alle.length(); i++) {
			JSONObject app = alle.optJSONObject(i);
			if (!laeuftWeiter(app)) continue;
			String paket = app.optString("paket");
			if (installiert(c, paket) && !frei.contains(paket)) s.add(paket);
		}
		return s;
	}

	/** Angehalten und eingeblendet? Dann laeuft die App, ohne dass sie jemand oeffnen kann. */
	static boolean angehalten(Context c, String paket) {
		if (Build.VERSION.SDK_INT < 24) return false;
		try {
			DevicePolicyManager d = Sperre.dpm(c);
			ComponentName a = Sperre.admin(c);
			return d.isPackageSuspended(a, paket) && !d.isApplicationHidden(a, paket);
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Weiterlaeufer sperren (anhalten, eingeblendet lassen) oder freigeben. Laesst sich die
	 * App nicht anhalten, wird sie wie jede andere ausgeblendet: lieber steht sie still,
	 * als dass sie jemand Fremdes oeffnen kann.
	 */
	static void weiterlaeuferSetzen(Context c, String paket, boolean sperren) {
		if (Build.VERSION.SDK_INT < 24 || !Sperre.istDeviceOwner(c)) return;
		DevicePolicyManager d = Sperre.dpm(c);
		ComponentName a = Sperre.admin(c);
		try {
			String[] nicht = d.setPackagesSuspended(a, new String[]{paket}, sperren);
			boolean ok = nicht == null || nicht.length == 0;
			if (sperren && !ok) {
				Log.w(TAG, "anhalten abgelehnt, blende aus: " + paket);
				d.setApplicationHidden(a, paket, true);
				return;
			}
			d.setApplicationHidden(a, paket, false);
			Log.i(TAG, (sperren ? "laeuft angehalten weiter: " : "wieder offen: ") + paket);
		} catch (Exception e) {
			Log.w(TAG, "weiterlaufen " + paket + ": " + e);
			if (sperren) try { d.setApplicationHidden(a, paket, true); } catch (Exception ignored) {}
		}
	}

	/** Abmelden: alle Katalog-Apps verstecken, persoenliche Daten loeschen. */
	/**
	 * Fremde Browser, deren Daten beim Abmelden geloescht werden (nicht synchronisierbar, Entscheid
	 * 24.11.2026). Rosenweg Browser gehoert nicht dazu: er loescht selbst (LOESCHT_SELBST) und
	 * gleicht die Lesezeichen je Person mit Nextcloud ab (Entscheid 20.12.2026).
	 */
	static final String[] BROWSER_DATEN = {"com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox",
			"com.microsoft.emmx", "com.brave.browser", "com.opera.browser"};

	/**
	 * Alle Browser, deren Daten beim Abmelden weg muessen: die bekannten plus der Standardbrowser
	 * (Links aus den Apps, z. B. Nextcloud und Projekte in Rosenweg Unterlagen, oeffnen dort).
	 * Ohne Rosenweg-Apps, ohne Systemkomponenten (Paket "android").
	 */
	static java.util.Set<String> browserPakete(Context c) {
		java.util.Set<String> l = new java.util.LinkedHashSet<>(java.util.Arrays.asList(BROWSER_DATEN));
		try {
			android.content.pm.ResolveInfo r = c.getPackageManager().resolveActivity(
					new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.rosenweg4303.ch/")),
					PackageManager.MATCH_DEFAULT_ONLY);
			String p = r == null || r.activityInfo == null ? null : r.activityInfo.packageName;
			if (p != null && !"android".equals(p) && !p.startsWith("ch.rosenweg4303.") && !p.equals(c.getPackageName())) l.add(p);
		} catch (Exception e) {
			Log.w(TAG, "Standardbrowser: " + e);
		}
		return l;
	}

	/**
	 * Apps, die ihre Daten beim Abmelden selbst loeschen (Paket -> Authority ihres Bestaetigungs-
	 * Providers). clearApplicationUserData setzt auch die per adb erteilten Sonderrechte zurueck
	 * (Vollbild ueber der Sperre, exakte Wecker, "Nicht stoeren", Akku-Ausnahme) — fuer den
	 * Notfall-Alarm des Messengers unbrauchbar. Bestaetigt die App das Loeschen nicht innert
	 * 10 s, wird wie bisher komplett geloescht (Datenschutz vor Komfort). Bietet die App den
	 * Provider (noch) nicht an, wird sofort komplett geloescht, ohne 10 s zu warten.
	 * ch.rosenweg4303.messages ist auch der neue Flutter-Messenger (gleiche applicationId,
	 * ersetzt die alte App; Provider ${applicationId}.rosenweg.loeschen).
	 * ch.rosenweg4303.browser (Rosenweg Browser): loescht Tabs, Verlauf, Cookies, Website-Daten
	 * und Downloads der Sitzung, behaelt die Rolle als Standardbrowser (Katalog immer: true).
	 */
	static final java.util.Map<String, String> LOESCHT_SELBST;
	static {
		java.util.Map<String, String> m = new java.util.HashMap<>();
		m.put("ch.rosenweg4303.messages", "ch.rosenweg4303.messages.rosenweg.loeschen");
		m.put("ch.rosenweg4303.browser", "ch.rosenweg4303.browser.rosenweg.loeschen");
		LOESCHT_SELBST = java.util.Collections.unmodifiableMap(m);
	}

	/** Hat die App den Bestaetigungs-Provider fuer das Selbst-Loeschen? */
	private static boolean kannSelbstLoeschen(Context c, String paket) {
		String authority = LOESCHT_SELBST.get(paket);
		if (authority == null) return false;
		try {
			android.content.pm.ProviderInfo p = c.getPackageManager().resolveContentProvider(authority, 0);
			return p != null && paket.equals(p.packageName);
		} catch (Exception e) {
			return false;
		}
	}

	/**
	 * Gilt die Antwort von call("gewischt") als Bestaetigung? Nur ein Loeschen, das NACH diesem
	 * Abmelden fertig wurde ([start] vor dem Broadcast genommen): ein frueheres Loeschen (vorige
	 * Abmeldung, gleicher Prozess) bestaetigt nichts. Ohne Zeit oder mit ok=false: komplett loeschen.
	 */
	static boolean bestaetigt(boolean ok, long zeit, long start) {
		return ok && zeit > 0 && zeit >= start;
	}

	private static void selbstLoeschenLassen(Context c, DevicePolicyManager d, ComponentName a, String paket, boolean ausblenden) {
		Context app = c.getApplicationContext();
		long start = System.currentTimeMillis();
		app.sendBroadcast(new Intent("ch.rosenweg4303.ABGEMELDET").setPackage(paket)
				.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), "ch.rosenweg4303.permission.ANLAGE");
		boolean provider = kannSelbstLoeschen(app, paket);
		new Thread(() -> {
			boolean ok = false;
			android.net.Uri uri = android.net.Uri.parse("content://" + LOESCHT_SELBST.get(paket));
			// ohne Provider (App-Fassung ohne Selbst-Loeschen) nicht warten
			for (int i = 0; provider && i < 20 && !ok; i++) {
				try { Thread.sleep(500); } catch (InterruptedException ignored) { }
				try {
					Bundle r = ProviderRuf.rufen(app, uri, "gewischt");   // unstabil, siehe ProviderRuf
					ok = r != null && bestaetigt(r.getBoolean("ok", false), r.getLong("zeit", 0), start);
				} catch (Exception ignored) {
					// Provider noch nicht bereit oder App alt: weiter warten, dann komplett loeschen
				}
			}
			if (ok) {
				Log.i(TAG, "Daten selbst geloescht " + paket + " (Sonderrechte bleiben)");
				if (ausblenden && !Anlage.angemeldet(app)) try { d.setApplicationHidden(a, paket, true); } catch (Exception e) { Log.w(TAG, "ausblenden " + paket + ": " + e); }
			} else {
				if (ausblenden && !Anlage.angemeldet(app)) try { d.setApplicationHidden(a, paket, true); } catch (Exception e) { Log.w(TAG, "ausblenden " + paket + ": " + e); }
				Log.w(TAG, "keine Loesch-Bestaetigung von " + paket + " - loesche komplett");
				try {
					d.clearApplicationUserData(a, paket, Executors.newSingleThreadExecutor(),
							(p, erfolg) -> Log.i(TAG, "Daten geloescht " + p + ": " + erfolg));
				} catch (Exception e) {
					Log.w(TAG, "clearApplicationUserData " + paket + ": " + e);
				}
			}
		}, "SelbstLoeschen-" + paket).start();
	}

	static void sperren(Context c) {
		JSONArray alle = katalog(c);
		merkeFreigegeben(c, null);
		webDatenLoeschen();
		if (!Sperre.istDeviceOwner(c)) return;
		DevicePolicyManager d = Sperre.dpm(c);
		ComponentName a = Sperre.admin(c);
		java.util.Set<String> zurueck = new java.util.HashSet<>();
		java.util.List<JSONObject> weg = new java.util.ArrayList<>();   // ausblenden und Daten loeschen
		for (int i = 0; i < alle.length(); i++) {
			JSONObject app = alle.optJSONObject(i);
			if (app == null || !"apk".equals(app.optString("art"))) continue;
			String paket = app.optString("paket");
			if (!installiert(c, paket)) continue;
			if (app.optBoolean("immer", false)) {
				// Werkzeug (Tastatur, Browser): bleibt sichtbar, Daten bleiben — persoenliche
				// Einstellungen/Verlauf vergisst die App selbst (z.B. Rosenweg Tastatur)
				try { d.setApplicationHidden(a, paket, false); } catch (Exception ignored) {}
				if (LOESCHT_SELBST.containsKey(paket)) {
					// z.B. Messenger: bleibt sichtbar (Ausblenden setzt die Notfall-Sonderrechte
					// zurueck), loescht die Daten der Person selbst und bestaetigt das.
					selbstLoeschenLassen(c, d, a, paket, false);
					continue;
				}
				c.sendBroadcast(new Intent("ch.rosenweg4303.ABGEMELDET").setPackage(paket),
						"ch.rosenweg4303.permission.ANLAGE");
				continue;
			}
			if (laeuftWeiter(app)) {
				weiterlaeuferSetzen(c, paket, true);
				continue;
			}
			// Abmelden erst, wenn alles hochgeladen ist: Apps mit offenen Dateien
			// bleiben, bis der Nachlauf sie aufraeumt (Nachlauf.java)
			if (app.optBoolean("persoenlich", true) && (Nachlauf.enthaelt(c, paket) || Nachlauf.offen(c, paket) > 0)) {
				zurueck.add(paket);
				Nachlauf.anstossen(c, paket);
				continue;
			}
			weg.add(app);
		}
		// Erst alle fragen, dann ausblenden: Nachlauf.offen startet den Prozess der App (Provider).
		// Wird sie gleich danach ausgeblendet, stuerzt der halb gestartete Prozess in
		// ActivityThread.handleBindApplication ab (NullPointerException, 5.12.2026 am Test-Telefon).
		if (!weg.isEmpty()) try { Thread.sleep(500); } catch (InterruptedException ignored) { }
		for (JSONObject app : weg) {
			String paket = app.optString("paket");
			try {
				d.setApplicationRestrictions(a, paket, new Bundle());
				if (app.optBoolean("persoenlich", true) && Build.VERSION.SDK_INT >= 28 && LOESCHT_SELBST.containsKey(paket)) {
					// Erst loeschen lassen, dann ausblenden: eine ausgeblendete App bekommt keine
					// Broadcasts und ihr Provider ist nicht erreichbar (selbstLoeschenLassen blendet aus).
					selbstLoeschenLassen(c, d, a, paket, true);
					continue;
				}
				d.setApplicationHidden(a, paket, true);
				if (app.optBoolean("persoenlich", true) && Build.VERSION.SDK_INT >= 28) {
					d.clearApplicationUserData(a, paket, Executors.newSingleThreadExecutor(),
							(p, ok) -> Log.i(TAG, "Daten geloescht " + p + ": " + ok));
				}
			} catch (Exception e) {
				Log.w(TAG, "sperren " + paket + ": " + e);
			}
		}
		Ausblenden.launcherListeSetzen(c);   // Weiterlaeufer: beim Launcher unsichtbar
		if (zurueck.isEmpty() && !Nachlauf.aktiv(c)) Nachlauf.fertigMelden(c);   // Nextcloud-Zugang darf weg
		else Nachlauf.vormerken(c, zurueck);
		// Browser ausserhalb des Katalogs (Chrome): Verlauf, Cookies, Anmeldungen der Person weg
		if (Build.VERSION.SDK_INT >= 28) {
			// Android 7 bis 9 (Galaxy XCover 4, 11.12.2026): Chrome ist dort zugleich die WebView des
			// Systems. Loescht Geraet dessen Daten, beendet Android alle Prozesse, die die WebView
			// geladen haben - auch Geraet selbst ("stop com.android.chrome, clear data"). Geraet
			// startete neu, fing das Abmelden von vorn an und loeschte wieder: Endlosschleife.
			// Darum diesen Browser zuletzt und je Abmeldung nur einmal leeren; gemerkt wird es vor
			// dem Loeschen, weil der Prozess danach weg ist. Die naechste Anmeldung setzt es zurueck.
			String webview = webviewPaket();
			java.util.List<String> browser = new java.util.ArrayList<>(browserPakete(c));
			if (webview != null && browser.remove(webview)) browser.add(webview);
			for (String b : browser) {
				if (!installiert(c, b)) continue;
				if (b.equals(webview)) {
					if (Anlage.prefs(c).getBoolean(PREF_WEBVIEW_GELEERT, false)) {
						Log.i(TAG, "Browserdaten " + b + " bei dieser Abmeldung schon geloescht (WebView des Systems)");
						continue;
					}
					Anlage.prefs(c).edit().putBoolean(PREF_WEBVIEW_GELEERT, true).commit();
				}
				try {
					d.clearApplicationUserData(a, b, Executors.newSingleThreadExecutor(),
							(p, ok) -> Log.i(TAG, "Browserdaten geloescht " + p + ": " + ok));
				} catch (Exception e) {
					Log.w(TAG, "Browserdaten " + b + ": " + e);
				}
			}
		}
	}

	/** Browser, dessen Daten bei dieser Abmeldung schon geloescht sind, weil er die WebView des Systems ist. */
	private static final String PREF_WEBVIEW_GELEERT = "rosenweg_webview_browser_geleert";

	/** Paket der WebView des Systems (Android 7 bis 9: meist Chrome), sonst null. */
	private static String webviewPaket() {
		try {
			if (Build.VERSION.SDK_INT < 26) return null;
			android.content.pm.PackageInfo p = android.webkit.WebView.getCurrentWebViewPackage();
			return p == null ? null : p.packageName;
		} catch (Throwable e) {
			return null;
		}
	}

	/** Anmelden: freigegebene Apps einblenden und einrichten. */
	static void freigeben(Context c, JSONArray apps) {
		Anlage.prefs(c).edit().remove(PREF_WEBVIEW_GELEERT).apply();
		merkeFreigegeben(c, apps);
		if (!Sperre.istDeviceOwner(c) || apps == null) return;
		// Werkzeuge (immer sichtbar) gehoeren nicht zur Liste der Person, bekommen die Anmeldung aber auch
		JSONArray alle = katalog(c);
		for (int i = 0; i < alle.length(); i++) {
			JSONObject app = alle.optJSONObject(i);
			if (app == null || !app.optBoolean("immer", false) || !installiert(c, app.optString("paket"))) continue;
			c.sendBroadcast(new Intent("ch.rosenweg4303.ANGEMELDET").setPackage(app.optString("paket")).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
					"ch.rosenweg4303.permission.ANLAGE");
		}
		DevicePolicyManager d = Sperre.dpm(c);
		ComponentName a = Sperre.admin(c);
		for (int i = 0; i < apps.length(); i++) {
			JSONObject app = apps.optJSONObject(i);
			if (app == null || !"apk".equals(app.optString("art"))) continue;
			String paket = app.optString("paket");
			if (!installiert(c, paket)) continue;
			try {
				// Launcher: seine Einstellung ist die Liste "nur unsichtbar" — nicht ueberschreiben.
				if (!Ausblenden.LAUNCHER.equals(paket)) {
					d.setApplicationRestrictions(a, paket, bundle(app.optJSONObject("konfig")));
				}
				if (laeuftWeiter(app)) weiterlaeuferSetzen(c, paket, false);
				d.setApplicationHidden(a, paket, false);
				// rechte_fragen (/smartphones): die App fragt selbst, wenn sie ein Recht braucht
				// (Rosenweg Browser: Kamera/Standort nur auf Wunsch einer Website)
				if (!app.optBoolean("rechte_fragen", false)) berechtigungenErteilen(c, d, a, paket);
				// App Bescheid geben (z.B. Rosenweg Uhr: Einstellungen der Person sofort holen).
				// FLAG_INCLUDE_STOPPED_PACKAGES: nach dem Daten-Loeschen beim Abmelden sind die Apps gestoppt.
				c.sendBroadcast(new Intent("ch.rosenweg4303.ANGEMELDET").setPackage(paket).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
						"ch.rosenweg4303.permission.ANLAGE");
			} catch (Exception e) {
				Log.w(TAG, "freigeben " + paket + ": " + e);
			}
		}
		// Weiterlaeufer, die diese Person nicht nutzen darf: angehalten lassen (auch frisch installierte)
		for (String paket : weiterlaeuferGesperrt(c)) weiterlaeuferSetzen(c, paket, true);
		Ausblenden.launcherListeSetzen(c);
		// Eingeblendete Apps haben ihre Akku-Ausnahme verloren: gleich nachziehen, nicht erst stuendlich
		final Context app = c.getApplicationContext();
		new Thread(() -> AdbSelbst.einstellungenPruefen(app), "EinstPruefen").start();
	}

	/**
	 * Laufzeit-Berechtigungen einer Katalog-App erteilen. Beim Abmelden loescht
	 * clearApplicationUserData sie mit den Daten — ohne das fragte z.B. Rosenweg
	 * Kamera bei jeder Anmeldung neu. Alle gefaehrlichen inkl. Standort (Entscheid Stefan 24.11.2026).
	 */
	static void berechtigungenErteilen(Context c, DevicePolicyManager d, ComponentName a, String paket) {
		if (Build.VERSION.SDK_INT < 23) return;
		try {
			android.content.pm.PackageManager pm = c.getPackageManager();
			String[] wuensche = pm.getPackageInfo(paket, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
			if (wuensche == null) return;
			for (String p : wuensche) {
				try {
					android.content.pm.PermissionInfo info = pm.getPermissionInfo(p, 0);
					int schutz = Build.VERSION.SDK_INT >= 28 ? info.getProtection() : info.protectionLevel & 0xf;
					if (schutz != android.content.pm.PermissionInfo.PROTECTION_DANGEROUS) continue;
					// Geraet selbst braucht den Standort nur fuer den WLAN-Namen (WlanDebug erteilt ihn
					// dort bei Bedarf). Nach jedem Update der Geraete-App meldet Android den Zustand
					// voruebergehend nicht als erteilt; Erteilen zeigte dann jedes Mal den Hinweis
					// "Standortzugriff" (28.11.2026, XCover, RosenwegRechte "Zustand 2").
					if (paket.equals(c.getPackageName()) && Rechte.standort(p)) continue;
					// nur wenn noch nicht erteilt: sonst meldet Android bei jedem Abgleich "Standortzugriff moeglich"
					boolean ok = Rechte.erteilen(d, a, paket, p);
					if (!ok) Log.w(TAG, "Berechtigung nicht erteilt: " + paket + " " + p);
				} catch (Exception ignored) {}
			}
		} catch (Exception e) {
			Log.w(TAG, "berechtigungen " + paket + ": " + e);
		}
	}

	/** Nach einer Installation waehrend niemand angemeldet ist: gleich verstecken. */
	static void nachInstallation(Context c, String paket) {
		if (!Sperre.istDeviceOwner(c)) return;
		boolean immer = false, weiter = false;
		JSONArray alle = katalog(c);
		for (int i = 0; i < alle.length(); i++) {
			JSONObject x = alle.optJSONObject(i);
			if (x != null && paket.equals(x.optString("paket"))) {
				immer = x.optBoolean("immer", false);
				weiter = laeuftWeiter(x);
			}
		}
		boolean erlaubt = immer || (apkPakete(freigegeben(c)).contains(paket) && Anlage.angemeldet(c));
		try {
			if (weiter) {
				weiterlaeuferSetzen(c, paket, !erlaubt);
				Ausblenden.launcherListeSetzen(c);
			} else Sperre.dpm(c).setApplicationHidden(Sperre.admin(c), paket, !erlaubt);
		} catch (Exception e) {
			Log.w(TAG, "nachInstallation " + paket + ": " + e);
		}
		// Ersetzt: Android entfernt die Festlegungen des Device Owners fuer das Paket
		// (28.11.2026, XCover: nach dem Launcher-Update One UI Home als Startseite)
		if (Sperre.LAUNCHER_PAKET.equals(paket)) Sperre.homePruefen(c, true);
		if (Sperre.TELEFON_APP.equals(paket)) Sperre.telefonAppNeuFestlegen(c);
		// Browser installiert oder ersetzt: Rangfolge neu anwenden (Rosenweg Browser loest Chrome ab)
		if (Sperre.istBrowserKandidat(paket)) Sperre.browserFestlegen(c, Sperre.dpm(c), Sperre.admin(c));
		final Context app = c.getApplicationContext();
		new Thread(() -> istMelden(app, true), "IstMelden").start();
	}

	private static Bundle bundle(JSONObject k) {
		Bundle b = new Bundle();
		if (k == null) return b;
		Iterator<String> it = k.keys();
		while (it.hasNext()) {
			String key = it.next();
			Object v = k.opt(key);
			if (v instanceof Boolean) b.putBoolean(key, (Boolean) v);
			else if (v instanceof Integer) b.putInt(key, (Integer) v);
			else if (v != null) b.putString(key, String.valueOf(v));
		}
		return b;
	}

	/** Cookies und Web-Speicher der Rosenweg-App: Authentik- und Web-App-Sitzungen weg. */
	static void webDatenLoeschen() {
		try {
			CookieManager cm = CookieManager.getInstance();
			cm.removeAllCookies(null);
			cm.flush();
			WebStorage.getInstance().deleteAllData();
		} catch (Exception e) {
			Log.w(TAG, "webDatenLoeschen: " + e);
		}
	}

	@SuppressWarnings("unused")
	private static void schreibe(File f, byte[] d) throws Exception {
		try (FileOutputStream o = new FileOutputStream(f)) {
			o.write(d);
		}
	}
}
