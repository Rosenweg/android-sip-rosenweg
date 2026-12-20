package org.sipdroid.sipua.rosenweg;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;

import org.sipdroid.sipua.ui.Receiver;

/**
 * Sperrt und entsperrt das geteilte Telefon.
 *
 * Gesperrt (niemand angemeldet): SperrActivity ist Startbildschirm (HOME) und
 * laeuft im Lock-Task-Modus. Erlaubt sind nur diese App, die Anruf-Oberflaeche
 * (damit eingehende Anrufe angenommen werden koennen) und Samsungs
 * Notruf-Waehler, der nur Notrufnummern zulaesst. Telefonieren sperrt
 * zusaetzlich die Anlage selbst (Dialplan [geteilt]).
 *
 * Entsperrt (angemeldet): normaler Startbildschirm, AnmeldeDienst zeigt die
 * Anmeldung als Benachrichtigung mit "Abmelden" und sperrt wieder, sobald die
 * Anlage die Sitzung nicht mehr kennt.
 *
 * Alles hier wirkt nur, wenn die App Device Owner ist
 * (adb shell dpm set-device-owner ch.rosenweg4303.telefon/org.sipdroid.sipua.rosenweg.AdminReceiver).
 * Ohne Device Owner zeigt die App die Anmeldung trotzdem, kann aber nichts sperren.
 */
public final class Sperre {
	private static final String TAG = "RosenwegSperre";

	/** Was im gesperrten Zustand laufen darf (Lock-Task-Allowlist). */
	private static final String[] ERLAUBT_GESPERRT = {
			// Rosenweg Telefon bewusst NICHT: abgemeldet funktioniert nur Rosenweg Geraet
			// (Telefon suchen); normale Anrufe lehnt der Receiver dann ab.
			// Samsung (Galaxy A15)
			"com.samsung.android.incallui",      // Anruf-Bildschirm (eingehend annehmen)
			"com.samsung.android.emergency",     // Notruf-Waehler, nur Notrufnummern
			// AOSP / Google (Emulator, Pixel): Anruf-Oberflaeche steckt im Dialer,
			// der Notruf-Waehler in com.android.phone.
			"com.google.android.dialer",
			"com.android.dialer",
			"com.android.server.telecom",
			"com.android.phone",
	};

	private Sperre() {}

	public static ComponentName admin(Context c) {
		return new ComponentName(c, AdminReceiver.class);
	}

	public static DevicePolicyManager dpm(Context c) {
		return (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
	}

	public static boolean istDeviceOwner(Context c) {
		DevicePolicyManager d = dpm(c);
		return d != null && d.isDeviceOwnerApp(c.getPackageName());
	}

	private static ComponentName homeKomponente(Context c) {
		return new ComponentName(c.getPackageName(), SperrActivity.class.getPackage().getName() + ".SperrHome");
	}

	/**
	 * Gesperrt muss die Home-Taste zum Sperrbildschirm fuehren. Nach einem Update der
	 * Geraete-App raeumt Android deren Home-Voreinstellung auf — manchmal erst, nachdem
	 * StartReceiver schon gesperrt hat (24.11.2026: Rosenweg Launcher lag danach offen).
	 * Darum prueft die SperrActivity das laufend und setzt es bei Bedarf neu.
	 * @return true, wenn neu gesetzt werden musste
	 */
	static boolean homeSichern(Context c) {
		if (!istDeviceOwner(c) || Anlage.angemeldet(c)) return false;
		Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
		android.content.pm.ResolveInfo r = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
		if (r != null && r.activityInfo != null && homeKomponente(c).getClassName().equals(r.activityInfo.name)
				&& c.getPackageName().equals(r.activityInfo.packageName)) return false;
		try {
			homeAlias(c, true);
			dpm(c).clearPackagePersistentPreferredActivities(admin(c), LAUNCHER_PAKET);
			IntentFilter home = new IntentFilter(Intent.ACTION_MAIN);
			home.addCategory(Intent.CATEGORY_HOME);
			home.addCategory(Intent.CATEGORY_DEFAULT);
			dpm(c).addPersistentPreferredActivity(admin(c), home, homeKomponente(c));
			dpm(c).setStatusBarDisabled(admin(c), true);
			Log.w(TAG, "Home zeigte nicht auf den Sperrbildschirm — neu gesetzt");
		} catch (Exception e) {
			Log.e(TAG, "homeSichern", e);
		}
		return true;
	}

	/** Der HOME-Alias ist nur gesperrt aktiv — sonst fragte Android nach dem Startbildschirm. */
	private static void homeAlias(Context c, boolean an) {
		c.getPackageManager().setComponentEnabledSetting(homeKomponente(c),
				an ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
				PackageManager.DONT_KILL_APP);
	}

	/**
	 * Text auf dem Android-Sperrbildschirm, unter "Dieses Geraet gehoert Rosenweg":
	 * "Rosenweg Smartphone 2 · Stefan Mueller" bzw. "· nicht angemeldet".
	 */
	static void sperrbildschirmText(Context c) {
		if (!istDeviceOwner(c) || Build.VERSION.SDK_INT < 24) return;
		String wer = Anlage.angemeldet(c) && !Anlage.name(c).isEmpty() ? Anlage.name(c) : "nicht angemeldet";
		try {
			dpm(c).setDeviceOwnerLockScreenInfo(admin(c), Anlage.geraet(c) + " · " + wer);
		} catch (Exception e) {
			Log.w(TAG, "Sperrbildschirm-Text: " + e);
		}
	}

	/** Rosenweg Launcher (Fossify-Fork) — sonst fragt Android bei zwei Launchern nach. */
	static final String LAUNCHER_PAKET = "ch.rosenweg4303.home";

	private static void rosenwegLauncherAlsHome(Context c, DevicePolicyManager d, ComponentName a) {
		if (!Katalog.installiert(c, LAUNCHER_PAKET)) return;
		try {
			IntentFilter home = new IntentFilter(Intent.ACTION_MAIN);
			home.addCategory(Intent.CATEGORY_HOME);
			home.addCategory(Intent.CATEGORY_DEFAULT);
			d.addPersistentPreferredActivity(a, home,
					new ComponentName(LAUNCHER_PAKET, "org.fossify.home.activities.MainActivity"));
		} catch (Exception e) {
			Log.w(TAG, "Launcher als HOME: " + e);
		}
	}

	/**
	 * Angemeldet muss HOME der Rosenweg Launcher sein. Wird der Launcher ersetzt (Katalog-Update,
	 * adb install -r), nimmt Android die Festlegung des Device Owners fuer das Paket weg, und die
	 * Hersteller-Startseite uebernimmt (28.11.2026, XCover: One UI Home nach dem Launcher-Update).
	 * Darum nach jeder Installation des Launchers und bei jedem Status (alle 30 s) pruefen.
	 * @return true, wenn neu gesetzt werden musste
	 */
	static boolean launcherSichern(Context c) {
		return launcherSichern(c, false);
	}

	/**
	 * @param immer true nach dem Ersetzen des Launchers: die Festlegung des Device Owners ist dann
	 *              weg, auch wenn HOME (z.B. ueber eine von Hand gesetzte Voreinstellung) noch
	 *              richtig aufloest - darum ohne Pruefung neu setzen.
	 */
	static boolean launcherSichern(Context c, boolean immer) {
		if (!istDeviceOwner(c) || !Anlage.angemeldet(c) || !Katalog.installiert(c, LAUNCHER_PAKET)) return false;
		if (immer) {
			rosenwegLauncherAlsHome(c, dpm(c), admin(c));
			Log.i(TAG, "Launcher ersetzt: HOME neu festgelegt");
			return true;
		}
		Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
		android.content.pm.ResolveInfo r = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
		if (r != null && r.activityInfo != null && LAUNCHER_PAKET.equals(r.activityInfo.packageName)) return false;
		rosenwegLauncherAlsHome(c, dpm(c), admin(c));
		Log.w(TAG, "HOME zeigte nicht auf den Rosenweg Launcher (" + (r == null || r.activityInfo == null
				? "keiner" : r.activityInfo.packageName) + ") - neu gesetzt");
		return true;
	}

	/**
	 * HOME stimmt? Angemeldet: Rosenweg Launcher, abgemeldet: Sperrbildschirm (SperrHome).
	 * Unabhaengig von einer Activity oder dem AnmeldeDienst aufrufbar (Wache, Paket-Empfaenger,
	 * Installationsablauf). Ist der Launcher installiert, HOME zeigt aber auf ein anderes Paket,
	 * wird neu gesetzt und geloggt.
	 * @param nachLauncherInstallation true: Festlegung unbesehen neu setzen (Launcher gerade ersetzt)
	 * @return true, wenn neu gesetzt wurde
	 */
	static boolean homePruefen(Context c, boolean nachLauncherInstallation) {
		if (!istDeviceOwner(c)) return false;
		if (Anlage.angemeldet(c)) return launcherSichern(c, nachLauncherInstallation);
		boolean neu = homeSichern(c);
		if (neu) Log.w(TAG, "abgemeldet: HOME war nicht der Sperrbildschirm - neu gesetzt");
		return neu;
	}

	static final String TELEFON_APP = "ch.rosenweg4303.phone";

	/**
	 * "Anrufen", "Waehlen" und tel:-Links gehen fest an Rosenweg Phone — ohne
	 * Rueckfrage "Telefon oder Telefonanrufe". Notrufe nimmt Android trotzdem
	 * zwingend ueber die System-Telefon-App (Telecom, EmergencyInCallServiceConnection);
	 * die bleibt darum installiert, ist im Rosenweg Launcher aber unsichtbar.
	 */
	/** Nach dem Ersetzen von Rosenweg Phone: Android hat die Festlegungen fuer das Paket entfernt. */
	static void telefonAppNeuFestlegen(Context c) {
		if (istDeviceOwner(c)) telefonAppFestlegen(c, dpm(c), admin(c));
	}

	private static void telefonAppFestlegen(Context c, DevicePolicyManager d, ComponentName a) {
		if (!Katalog.installiert(c, TELEFON_APP)) return;
		// Standard-Telefon-App (Rolle DIALER): ab Android 14 darf der Device Owner das selbst
		if (Build.VERSION.SDK_INT >= 34) {
			try {
				d.setDefaultDialerApplication(TELEFON_APP);
			} catch (Exception e) {
				Log.w(TAG, "Standard-Telefon-App: " + e);
			}
		}
		ComponentName waehlen = new ComponentName(TELEFON_APP, "org.fossify.phone.activities.DialpadActivity");
		ComponentName anrufen = new ComponentName(TELEFON_APP, "org.fossify.phone.activities.DialerActivity");
		try {
			IntentFilter dialOhne = new IntentFilter(Intent.ACTION_DIAL);
			dialOhne.addCategory(Intent.CATEGORY_DEFAULT);
			d.addPersistentPreferredActivity(a, dialOhne, waehlen);
			IntentFilter dialTel = new IntentFilter(Intent.ACTION_DIAL);
			dialTel.addCategory(Intent.CATEGORY_DEFAULT);
			dialTel.addDataScheme("tel");
			d.addPersistentPreferredActivity(a, dialTel, waehlen);
			IntentFilter viewTel = new IntentFilter(Intent.ACTION_VIEW);
			viewTel.addCategory(Intent.CATEGORY_DEFAULT);
			viewTel.addCategory(Intent.CATEGORY_BROWSABLE);
			viewTel.addDataScheme("tel");
			d.addPersistentPreferredActivity(a, viewTel, waehlen);
			IntentFilter callTel = new IntentFilter(Intent.ACTION_CALL);
			callTel.addCategory(Intent.CATEGORY_DEFAULT);
			callTel.addDataScheme("tel");
			d.addPersistentPreferredActivity(a, callTel, anrufen);
		} catch (Exception e) {
			Log.w(TAG, "Telefon-App festlegen: " + e);
		}
	}

	/** Einmalig nach dem Setzen als Device Owner (und bei jedem Start, idempotent). */
	public static void grundregeln(Context c) {
		if (!istDeviceOwner(c)) return;
		DevicePolicyManager d = dpm(c);
		ComponentName a = admin(c);
		try {
			// Laufzeitrechte der eigenen App ohne Rueckfrage — sonst bleibt ein
			// geteiltes Telefon an einem Dialog haengen, den niemand bestaetigt.
			String[] rechte = {
					android.Manifest.permission.RECORD_AUDIO,
					android.Manifest.permission.CAMERA,          // Anmelde-QR scannen
					android.Manifest.permission.READ_CONTACTS,   // Telefonbuch "Rosenweg"
					android.Manifest.permission.WRITE_CONTACTS,
					android.Manifest.permission.READ_PHONE_STATE,
					android.Manifest.permission.CALL_PHONE,
					"android.permission.BLUETOOTH_CONNECT",
					"android.permission.POST_NOTIFICATIONS",
					"android.permission.READ_MEDIA_IMAGES",       // Android 13: Hintergrund lesen (Hintergrund)
			};
			for (String r : rechte) {
				try {
					Rechte.erteilen(d, a, c.getPackageName(), r);
				} catch (Exception e) {
					Log.w(TAG, "Recht " + r + ": " + e.getMessage());
				}
			}
			// "Rosenweg" ueberall, wo Android es zulaesst. Der Netzbetreiber-Name in
			// der Statusleiste gehoert nicht dazu: den liefert das Modem aus der
			// SIM, auch ein Device Owner kann ihn nicht setzen.
			if (Build.VERSION.SDK_INT >= 24) {
				d.setOrganizationName(a, "Rosenweg");
			}
			sperrbildschirmText(c);
			d.addUserRestriction(a, UserManager.DISALLOW_FACTORY_RESET);
			d.addUserRestriction(a, UserManager.DISALLOW_SAFE_BOOT);
			d.addUserRestriction(a, UserManager.DISALLOW_ADD_USER);
			// Niemand installiert nach (Play Store, Galaxy Store, OMC-Agent haben
			// auf dem A15 nach der Einrichtung still LinkedIn, Office, Spiele
			// nachgeschoben). Gilt auch fuer uns: Katalog.installieren hebt es nur
			// fuer die eigene Installation kurz auf.
			// Ausnahme: Sitzung von Technik/Praesident, dort ist der Play Store offen (playStore).
			if (!playErlaubt(c)) d.addUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS);
			d.addUserRestriction(a, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY);
			// Bewusst NICHT DISALLOW_DEBUGGING_FEATURES: adb bleibt zum Einrichten.
			String[] erlaubt = new String[ERLAUBT_GESPERRT.length + 1];
			erlaubt[0] = c.getPackageName();
			System.arraycopy(ERLAUBT_GESPERRT, 0, erlaubt, 1, ERLAUBT_GESPERRT.length);
			d.setLockTaskPackages(a, erlaubt);
			keyguardRegeln(d, a);
			telefonAppFestlegen(c, d, a);
			fremdeRechte(c, d, a);    // Einrichtung ohne adb (Stefan 25.11.2026, "A")
			browserFestlegen(c, d, a);
			Tastatur.anwenden(c);     // vor dem Ausblenden: die aktive Tastatur bleibt geschuetzt
			Ausblenden.anwenden(c);   // gemerkte Liste, auch ohne Netz
			Sperrliste.anwenden(c);   // feste Sperrliste (Rosenweg Anmeldung), auch ohne Netz
			if (Build.VERSION.SDK_INT >= 28) {
				// Im gesperrten Zustand: keine Benachrichtigungen, kein Home/Overview,
				// keine Schnelleinstellungen. Uhr/Akku (SYSTEM_INFO) und der
				// Ein/Aus-Dialog (GLOBAL_ACTIONS, fuer Neustart) bleiben.
				d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
						| DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS);
			}
		} catch (Exception e) {
			Log.e(TAG, "grundregeln", e);
		}
	}

	/**
	 * Laufzeitrechte der anderen Rosenweg-Apps, die sonst das Einrichtungsskript per adb
	 * gab (pm grant). Wird nach jedem Start, Abmelden und Katalog-Abgleich wiederholt:
	 * Ausblenden/Daten loeschen setzt Rechte zurueck.
	 */
	static void fremdeRechte(Context c, DevicePolicyManager d, ComponentName a) {
		String[][] liste = {
				{TELEFON_APP, android.Manifest.permission.RECORD_AUDIO, "android.permission.POST_NOTIFICATIONS",
						android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.CALL_PHONE,
						android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG,
						android.Manifest.permission.WRITE_CALL_LOG},
				{"ch.rosenweg4303.messages", "android.permission.POST_NOTIFICATIONS"},
		};
		for (String[] app : liste) {
			if (!Katalog.installiert(c, app[0])) continue;
			for (int i = 1; i < app.length; i++) {
				try {
					Rechte.erteilen(d, a, app[0], app[i]);
				} catch (Exception e) {
					Log.w(TAG, "Recht " + app[0] + " " + app[i] + ": " + e.getMessage());
				}
			}
		}
	}

	/**
	 * Standardbrowser nach Rangfolge: Rosenweg Browser (GeckoView, Lesezeichen je Person in
	 * Nextcloud, loescht beim Abmelden selbst; Plan Website docs/plans/rosenweg-browser.md), sonst
	 * Chrome wie bisher. Der erste installierte und sichtbare gewinnt.
	 */
	static final String[] BROWSER_RANG = {"ch.rosenweg4303.browser", "com.android.chrome"};

	static boolean istBrowserKandidat(String paket) {
		return java.util.Arrays.asList(BROWSER_RANG).contains(paket);
	}

	/** Standard-Browser fest (Weblinks ohne Rueckfrage), wie "cmd role add-role-holder BROWSER". */
	static void browserFestlegen(Context c, DevicePolicyManager d, ComponentName a) {
		try {
			ComponentName ziel = null;
			for (String paket : BROWSER_RANG) {
				Intent web = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.rosenweg4303.ch"))
						.addCategory(Intent.CATEGORY_BROWSABLE).setPackage(paket);
				android.content.pm.ResolveInfo ri = c.getPackageManager().resolveActivity(web, 0);
				if (ri != null && ri.activityInfo != null) {
					ziel = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
					break;
				}
			}
			if (ziel == null) return;
			// Festlegungen der anderen Kandidaten entfernen: sonst bleibt Chrome fuer http/https
			// bevorzugt, auch wenn Rosenweg Browser dazukommt (oder umgekehrt nach Deinstallation)
			for (String paket : BROWSER_RANG) {
				if (!paket.equals(ziel.getPackageName())) d.clearPackagePersistentPreferredActivities(a, paket);
			}
			for (String schema : new String[]{"http", "https"}) {
				IntentFilter f = new IntentFilter(Intent.ACTION_VIEW);
				f.addCategory(Intent.CATEGORY_DEFAULT);
				f.addCategory(Intent.CATEGORY_BROWSABLE);
				f.addDataScheme(schema);
				d.addPersistentPreferredActivity(a, f, ziel);
			}
		} catch (Exception e) {
			Log.w(TAG, "Standard-Browser: " + e);
		}
	}

	static final String SIP_PERSON_GEAENDERT = "ch.rosenweg4303.SIP_PERSON_GEAENDERT";

	/**
	 * Rosenweg Telefon Bescheid geben: der persoenliche SIP-Zugang hat gewechselt (An-,
	 * Ab- oder Ummelden). Es holt ihn dann ueber AnlageProvider.call("sip_person") neu.
	 * Die Nebenstelle des Geraets (Sipdroid hier in der Geraete-App) bleibt davon unberuehrt.
	 */
	static void sipPersonGeaendert(Context c) {
		try {
			c.sendBroadcast(new Intent(SIP_PERSON_GEAENDERT).setPackage(TELEFON_APP)
					.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), "ch.rosenweg4303.permission.ANLAGE");
		} catch (Exception e) {
			Log.w(TAG, "SIP_PERSON_GEAENDERT: " + e);
		}
	}

	/**
	 * Sofort sperren, nur mit dem Device Owner (ohne die normalen, vor dem ersten Entsperren noch
	 * verschluesselten Einstellungen): Sperrbildschirm als HOME, Statusleiste aus, Lock-Task-Liste,
	 * Kamera/Benachrichtigungen auf dem Android-Sperrbildschirm aus. Beim Herunterfahren und bei
	 * LOCKED_BOOT_COMPLETED (Neustart): Android startet danach den Sperrbildschirm statt den
	 * Launcher der Person, und bis dahin ist nichts bedienbar. Den Rest macht sperren().
	 */
	static void sperrenFrueh(Context c) {
		if (!istDeviceOwner(c)) return;
		DevicePolicyManager d = dpm(c);
		ComponentName a = admin(c);
		try {
			d.setStatusBarDisabled(a, true);
			keyguardRegeln(d, a);
			homeAlias(c, true);
			d.clearPackagePersistentPreferredActivities(a, LAUNCHER_PAKET);
			IntentFilter home = new IntentFilter(Intent.ACTION_MAIN);
			home.addCategory(Intent.CATEGORY_HOME);
			home.addCategory(Intent.CATEGORY_DEFAULT);
			d.addPersistentPreferredActivity(a, home, homeKomponente(c));
			String[] erlaubt = new String[ERLAUBT_GESPERRT.length + 1];
			erlaubt[0] = c.getPackageName();
			System.arraycopy(ERLAUBT_GESPERRT, 0, erlaubt, 1, ERLAUBT_GESPERRT.length);
			d.setLockTaskPackages(a, erlaubt);
			if (Build.VERSION.SDK_INT >= 28) {
				d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
						| DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS);
			}
			Log.i(TAG, "frueh gesperrt (Sperrbildschirm als HOME, Statusleiste aus)");
		} catch (Exception e) {
			Log.e(TAG, "sperrenFrueh", e);
		}
	}

	/**
	 * Android-Sperrbildschirm (Keyguard, mit persoenlicher PIN): keine Kamera, keine
	 * Verknuepfungen - sonst waere dort nach einem Neustart, bevor die PIN weg ist, etwas
	 * bedienbar (Stefan 27.11.2026). Benachrichtigungen nur ohne Inhalt ("Inhalt ausgeblendet"),
	 * ausser der eigenen Abmelden-Meldung (AnmeldeDienst, VISIBILITY_PUBLIC): sie steht dort voll,
	 * mit Knopf "Abmelden" ohne PIN (Stefan 12.12.2026; vorher gar keine Benachrichtigungen).
	 */
	static void keyguardRegeln(DevicePolicyManager d, ComponentName a) {
		int aus = DevicePolicyManager.KEYGUARD_DISABLE_SECURE_CAMERA
				| DevicePolicyManager.KEYGUARD_DISABLE_UNREDACTED_NOTIFICATIONS;
		if (Build.VERSION.SDK_INT >= 34) aus |= DevicePolicyManager.KEYGUARD_DISABLE_SHORTCUTS_ALL;
		try {
			if (d.getKeyguardDisabledFeatures(a) != aus) d.setKeyguardDisabledFeatures(a, aus);
		} catch (Exception e) {
			Log.w(TAG, "Keyguard: " + e);
		}
	}

	/** Niemand angemeldet: Sperrbildschirm als HOME, Lock-Task, Statusleiste aus. */
	public static void sperren(Context c) {
		abmeldungVormerken(c, false);    // SperrActivity prueft danach jeden Schritt (Einrichtungsbildschirm)
		// Gleich zu Beginn Statusleiste aus und Sperrbildschirm als HOME (13.12.2026, 2104): das Aufraeumen
		// unten (Katalog.sperren wartet auf Loesch-Bestaetigungen) dauert, bis dahin war das Telefon offen.
		sperrenFrueh(c);
		AbmeldenSymbol.setzen(c, false);   // App-Symbol "Abmelden" weg
		Bildschirmsperre.entfernen(c);   // persoenliche PIN weg, bevor jemand anderes kommt
		Bildschirmsperre.vorbereiten(c); // ohne Sperre ist ein neuer Schluessel sofort aktiv
		Anlage.merke(c, false, null);
		Anlage.prefs(c).edit().remove(PREF_TECHNIK).apply();
		WlanDebug.sitzungEnde(c);   // Kachel-Debugging nie ueber die Sitzung hinaus (zentral bleibt)
		sperrbildschirmText(c);
		Sperrbild.fuer(c, "");    // zurueck auf das Rosenweg-Logo
		Hintergrund.abgemeldet(c); // Startbildschirm: zurueck auf den Standard
		Katalog.sperren(c);       // Apps verstecken, persoenliche Daten + Web-Sitzungen loeschen
		startseite(c, "abmelden"); // Rosenweg Launcher: zurueck auf den Standard
		einstellungenSperren(c, false); // gesperrt schuetzt der Lock-Task; adb fuer Wartung offen
		// Entwickleroptionen bleiben hier sichtbar: Android schaltet sie mit adb (Wartung) zwingend ein.
		// Abgemeldet sind die Einstellungen im Kiosk ohnehin nicht erreichbar (Stefan: "so gut").
		grundregeln(c);   // setzt u.a. die Lock-Task-Erlaubnisliste wieder
		Receiver.updatePhoneAccount(c);
		sipPersonGeaendert(c);    // Rosenweg Telefon: persoenliches SIP-Konto abmelden
		c.stopService(new Intent(c, AnmeldeDienst.class));
		if (istDeviceOwner(c)) {
			DevicePolicyManager d = dpm(c);
			ComponentName a = admin(c);
			try {
				homeAlias(c, true);
				// Festlegung "Launcher = Home" vom Anmelden weg, sonst gewinnt sie
				d.clearPackagePersistentPreferredActivities(a, LAUNCHER_PAKET);
				IntentFilter home = new IntentFilter(Intent.ACTION_MAIN);
				home.addCategory(Intent.CATEGORY_HOME);
				home.addCategory(Intent.CATEGORY_DEFAULT);
				d.addPersistentPreferredActivity(a, home, homeKomponente(c));
				d.setStatusBarDisabled(a, true);
			} catch (Exception e) {
				Log.e(TAG, "sperren", e);
			}
		}
		Intent i = new Intent(c, SperrActivity.class);
		i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
		c.startActivity(i);
	}

	/** Angemeldet: normaler Startbildschirm zurueck, Apps der Person, Dienst mit Benachrichtigung. */
	public static void freigeben(Context c, String name, org.json.JSONArray apps) {
		Anlage.merke(c, true, name);
		sperrbildschirmText(c);
		// Sperrbild der Person (Gruppe vor Haus) kommt mit dem Status der Anlage
		new Thread(() -> { try { Anlage.status(c.getApplicationContext()); } catch (Exception ignored) { } }, "Status").start();
		Katalog.freigeben(c, apps != null ? apps : Katalog.freigegeben(c));
		startseite(c, "anmelden"); // Rosenweg Launcher: Startseite der Person laden
		Receiver.updatePhoneAccount(c);
		sipPersonGeaendert(c);    // nach Katalog.freigeben: Rosenweg Telefon ist dann sichtbar
		freigebenAbschluss(c);
		persoenlichePinSetzen(c.getApplicationContext());
		// Nextcloud-Zugang schon holen, damit die Apps ihn sofort haben; Einstellungen je nach Gruppe
		Context app = c.getApplicationContext();
		new Thread(() -> {
			try { Anlage.nextcloudKonto(app); } catch (Exception e) { Log.w(TAG, "Nextcloud-Zugang: " + e); }
			try {
				org.json.JSONObject s = Anlage.status(app);
				if (s.optBoolean("angemeldet")) {
					boolean technik = s.optBoolean("technik");
					Anlage.prefs(app).edit().putBoolean(PREF_TECHNIK, technik).apply();
					einstellungenSperren(app, !technik);
					if (technik) entwickleroptionen(app, true);
				}
			} catch (Exception e) {
				// Anlage nicht erreichbar (z.B. Nebenstelle umgestellt): den letzten bekannten Stand
				// behalten statt sperren — sonst ist auch adb weg und das Telefon nur noch von Hand
				// wieder erreichbar (24.11.2026).
				Log.w(TAG, "Status fuer Einstellungen: " + e);
				einstellungenSperren(app, !Anlage.prefs(app).getBoolean(PREF_TECHNIK, false));
			}
		}).start();
	}

	/**
	 * Zweiter Teil von freigeben: Kiosk aus, Rosenweg Launcher als HOME, Statusleiste, AnmeldeDienst.
	 * Der Einrichtungsbildschirm (SperrActivity) erledigt alles davor selbst, Schritt fuer Schritt
	 * mit Pruefung, und ruft danach nur noch das hier auf.
	 */
	static void freigebenAbschluss(Context c) {
		abmeldungErledigt(c);   // angemeldet: keine Abmelde-Pruefung mehr offen
		if (istDeviceOwner(c)) {
			DevicePolicyManager d = dpm(c);
			ComponentName a = admin(c);
			try {
				// Erlaubnisliste leeren beendet den Lock-Task-Modus zuverlaessig —
				// stopLockTask() aus der Activity griff nicht, wenn der Task per
				// lockTaskMode="if_whitelisted" gestartet worden war (Emulator-Test
				// 23.11.2026: Launcher lief danach in "Lock Task Mode violation").
				d.setLockTaskPackages(a, new String[0]);
				d.clearPackagePersistentPreferredActivities(a, c.getPackageName());
				homeAlias(c, false);
				rosenwegLauncherAlsHome(c, d, a);
				d.setStatusBarDisabled(a, false);
			} catch (Exception e) {
				Log.e(TAG, "freigeben", e);
			}
		}
		Intent dienst = new Intent(c, AnmeldeDienst.class);
		if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(dienst);
		else c.startService(dienst);
	}

	/**
	 * Gefaehrliche Einstellungen fuer alle ausser Technik/Praesident (Entscheid Stefan 24.11.2026):
	 * Zuruecksetzen, Entwickleroptionen/USB-Debugging, Konten, Benutzer, App-Verwaltung,
	 * abgesicherter Modus, Netzwerk-Reset. Bildschirm, Ton bleiben offen. Die WLAN-Einrichtung sperrt
	 * Wlan.sperreAnpassen (offen nur fuer Technik/Praesident).
	 */
	static final String[] GEFAEHRLICH = {
			android.os.UserManager.DISALLOW_FACTORY_RESET,
			android.os.UserManager.DISALLOW_DEBUGGING_FEATURES,
			android.os.UserManager.DISALLOW_MODIFY_ACCOUNTS,
			android.os.UserManager.DISALLOW_ADD_USER,
			android.os.UserManager.DISALLOW_APPS_CONTROL,
			android.os.UserManager.DISALLOW_SAFE_BOOT,
			android.os.UserManager.DISALLOW_NETWORK_RESET,
			android.os.UserManager.DISALLOW_CONFIG_CREDENTIALS,
	};

	static final String PREF_TECHNIK = "rosenweg_technik";

	static void einstellungenSperren(Context c, boolean sperren) {
		if (!istDeviceOwner(c)) return;
		DevicePolicyManager d = dpm(c);
		ComponentName a = admin(c);
		// Fernwartung bereit (Tunnel bestaetigt): adb bleibt auch in der Sitzung eines Bewohners an
		// (GETEILTE-TELEFONE.md "Fernwartung", Band "Fernwartung aktiv"). DISALLOW_DEBUGGING_FEATURES
		// schaltet adbd ab und laesst sich waehrend der Sitzung nicht uebersteuern (5.12.2026, Telefon
		// 2103: "adb war aus, wieder an" ohne Wirkung) - darum hier weglassen. Das Menue
		// "Entwickleroptionen" bleibt trotzdem zu (unten und WlanDebug.beobachten).
		boolean adbBleibt = sperren && Fernwartung.adbDauerhaft(c);
		for (String r : GEFAEHRLICH) {
			boolean s = sperren && !(adbBleibt && android.os.UserManager.DISALLOW_DEBUGGING_FEATURES.equals(r));
			try {
				if (s) d.addUserRestriction(a, r);
				else d.clearUserRestriction(a, r);
			} catch (Exception e) {
				Log.w(TAG, "Einschraenkung " + r + ": " + e);
			}
		}
		// DISALLOW_DEBUGGING_FEATURES schaltet USB-Debugging aus, das Aufheben aber nicht wieder
		// ein: adb nach dem Entsperren selbst wieder einschalten (Einrichtung, Wartung).
		if (!sperren) {
			try { d.setGlobalSetting(a, android.provider.Settings.Global.ADB_ENABLED, "1"); }
			catch (Exception e) { Log.w(TAG, "adb einschalten: " + e); }
		}
		if (adbBleibt) {
			try {
				android.content.ContentResolver cr = c.getContentResolver();
				// nur wenn noetig: das Ausblenden der Entwickleroptionen startet adbd neu
				if (android.provider.Settings.Global.getInt(cr, android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1) {
					d.setGlobalSetting(a, android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, "0");
				}
				if (android.provider.Settings.Global.getInt(cr, android.provider.Settings.Global.ADB_ENABLED, 0) != 1) {
					d.setGlobalSetting(a, android.provider.Settings.Global.ADB_ENABLED, "1");
				}
			} catch (Exception e) {
				Log.w(TAG, "adb fuer die Fernwartung: " + e);
			}
		}
		Log.i(TAG, "Gefaehrliche Einstellungen " + (sperren ? (adbBleibt ? "gesperrt, adb bleibt (Fernwartung)" : "gesperrt") : "offen"));
		playStore(c);
		Wlan.sperreAnpassen(c);   // WLAN-Einrichtung offen nur fuer Technik/Praesident
	}

	static final String PLAY_STORE = "com.android.vending";

	/**
	 * Play Store nur fuer Technik/Praesident (Entscheid Stefan 11.12.2026): Auf alten Telefonen
	 * (Galaxy XCover 4) sind die Google Play-Dienste zu alt fuer WhatsApp und lassen sich nur ueber
	 * den Play Store aktualisieren. Offen ist er nur in der Sitzung von Technik/Praesident; fuer alle
	 * anderen und abgemeldet bleibt er ausgeblendet und das Installieren gesperrt.
	 */
	static boolean playErlaubt(Context c) {
		return istDeviceOwner(c) && Anlage.angemeldet(c) && Anlage.prefs(c).getBoolean(PREF_TECHNIK, false);
	}

	/** Play Store und Installations-Sperre dem Stand anpassen (bei jedem Wechsel und jedem Status). */
	static void playStore(Context c) {
		if (!istDeviceOwner(c)) return;
		DevicePolicyManager d = dpm(c);
		ComponentName a = admin(c);
		boolean offen = playErlaubt(c);
		try {
			if (offen) d.clearUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS);
			else d.addUserRestriction(a, UserManager.DISALLOW_INSTALL_APPS);
			if (Katalog.installiert(c, PLAY_STORE) && d.isApplicationHidden(a, PLAY_STORE) == offen) {
				d.setApplicationHidden(a, PLAY_STORE, !offen);
				Log.i(TAG, "Play Store " + (offen ? "offen (Technik/Praesident)" : "ausgeblendet"));
			}
		} catch (Exception e) {
			Log.w(TAG, "Play Store: " + e);
		}
	}

	/**
	 * Der Stand der Fernwartung hat gewechselt (bereit / Not-Aus / wartet): in der laufenden Sitzung
	 * eines Bewohners die Debugging-Sperre nachziehen. Technik und "niemand angemeldet" sind ohnehin offen.
	 */
	static void fernwartungGeaendert(Context c) {
		if (!Anlage.angemeldet(c) || Anlage.prefs(c).getBoolean(PREF_TECHNIK, false)) return;
		einstellungenSperren(c, true);
	}

	/**
	 * Entwickleroptionen (Stefan 25.11.2026): beim Anmelden mit Technik/Praesident ein, beim Abmelden
	 * wieder aus. Nur das Menue - adb (Wartung, Port 5555) bleibt, wie es war; Android stellt es beim
	 * Ausblenden sonst mit ab, darum danach den adb-Stand wiederherstellen.
	 */
	static void entwickleroptionen(Context c, boolean an) {
		if (!istDeviceOwner(c)) return;
		DevicePolicyManager d = dpm(c);
		ComponentName a = admin(c);
		boolean adb = android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.ADB_ENABLED, 0) == 1;
		try {
			d.setGlobalSetting(a, android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, an ? "1" : "0");
			if (adb) d.setGlobalSetting(a, android.provider.Settings.Global.ADB_ENABLED, "1");
			Log.i(TAG, "Entwickleroptionen " + (an ? "ein" : "aus"));
		} catch (Exception e) {
			Log.w(TAG, "Entwickleroptionen " + (an ? "ein" : "aus") + ": " + e);
		}
	}

	/** Nach sperren: Abmelde-Pruefung im Sperrbildschirm offen ("lokal" oder "ausdruecklich"). */
	static final String PREF_ABMELDUNG = "rosenweg_abmeldung_pruefen";

	/**
	 * Abmelde-Pruefung vormerken. ausdruecklich = die Person (oder Abbrechen beim Anmelden) hat
	 * abgemeldet: kennt die Anlage die Sitzung noch, wird nochmals abgemeldet. Sonst (Neustart,
	 * Update) wird eine Sitzung, die an der Anlage weiterlaeuft, wie bisher wiederhergestellt.
	 */
	static void abmeldungVormerken(Context c, boolean ausdruecklich) {
		if (!ausdruecklich && abmeldungAusdruecklich(c)) return;
		Anlage.prefs(c).edit().putString(PREF_ABMELDUNG, ausdruecklich ? "ausdruecklich" : "lokal").commit();
	}

	static boolean abmeldungOffen(Context c) {
		return !Anlage.prefs(c).getString(PREF_ABMELDUNG, "").isEmpty();
	}

	static boolean abmeldungAusdruecklich(Context c) {
		return "ausdruecklich".equals(Anlage.prefs(c).getString(PREF_ABMELDUNG, ""));
	}

	static void abmeldungErledigt(Context c) {
		Anlage.prefs(c).edit().remove(PREF_ABMELDUNG).commit();
	}

	/** Rosenweg Launcher Bescheid geben (Startseite pro Person, RosenwegStartseite). */
	static void startseite(Context c, String was) {
		try {
			c.sendBroadcast(new Intent("ch.rosenweg4303.home.STARTSEITE").setPackage(LAUNCHER_PAKET).putExtra("was", was)
					.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES));
		} catch (Exception e) {
			Log.w(TAG, "Startseite " + was + ": " + e);
		}
	}

	/** Persoenliche PIN der angemeldeten Person von der Anlage holen und als Bildschirmsperre setzen. */
	static void persoenlichePinSetzen(Context c) {
		Bildschirmsperre.vorbereiten(c);
		if (!Bildschirmsperre.bereit(c) || Bildschirmsperre.abmeldungAusstehend(c)) return;
		new Thread(() -> {
			try {
				org.json.JSONObject p = Anlage.pin(c);
				if (p.optBoolean("gesetzt") && Anlage.angemeldet(c)) Bildschirmsperre.setzen(c, p.optString("pin"));
			} catch (Exception e) {
				Log.w(TAG, "PIN holen: " + e);
			}
		}).start();
	}
}
