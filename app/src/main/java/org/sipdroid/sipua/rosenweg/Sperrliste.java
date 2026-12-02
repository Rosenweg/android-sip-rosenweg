package org.sipdroid.sipua.rosenweg;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Feste Sperrliste: Pakete, die auf einem geteilten Telefon nie laufen duerfen.
 *
 * Heute nur die Begleit-App "Rosenweg Anmeldung" (ch.rosenweg4303.anmeldung): sie
 * ist fuer private Handys gedacht. Auf einem Telefon mit Rosenweg Geraet haelt
 * Geraet alle Zugaenge, eine zweite Quelle wuerde ein Doppel erzeugen (Plan
 * "Rosenweg Anmeldung", 2.5, Schicht 1).
 *
 * - Installation gesperrt: DISALLOW_INSTALL_APPS gilt ohnehin, der Katalog
 *   installiert nichts von der Liste ({@link #erlaubt}), und die Anlage fuehrt
 *   die App mit nur_privat nicht im Katalog.
 * - Ist das Paket doch da (von Hand, adb, aelterer Stand): still entfernen
 *   (PackageInstaller.uninstall, wie Ausblenden/Katalog). Klappt das nicht,
 *   wird es ausgeblendet (setApplicationHidden), so findet keine App den Provider.
 * - Aufruf beim Start, bei jedem Abgleich, in der Wache und bei PACKAGE_ADDED.
 */
public final class Sperrliste {
	private static final String TAG = "RosenwegSperrliste";

	static final String ANMELDUNG = "ch.rosenweg4303.anmeldung";

	private static final Set<String> PAKETE = Collections.unmodifiableSet(
			new LinkedHashSet<>(Arrays.asList(ANMELDUNG)));

	private Sperrliste() {}

	/** Steht das Paket auf der Sperrliste? */
	public static boolean gesperrt(String paket) {
		return paket != null && PAKETE.contains(paket);
	}

	/** Darf der Katalog dieses Paket installieren? (Gegenstueck zu {@link #gesperrt}) */
	public static boolean erlaubt(String paket) {
		return !gesperrt(paket);
	}

	/** Was zu tun ist, rein aus dem Zustand abgeleitet (testbar ohne Geraet). */
	enum Aktion { NICHTS, ENTFERNEN, AUSBLENDEN }

	static Aktion aktion(boolean deviceOwner, boolean vorhanden, boolean sichtbar, boolean entfernenGescheitert) {
		if (!deviceOwner || !vorhanden) return Aktion.NICHTS;
		if (entfernenGescheitert) return sichtbar ? Aktion.AUSBLENDEN : Aktion.NICHTS;
		return Aktion.ENTFERNEN;
	}

	private static final String PREF_GESCHEITERT = "rosenweg_sperrliste_gescheitert";

	/** Alle Pakete der Liste pruefen und handeln. Mehrfach aufrufbar. */
	public static void anwenden(Context c) {
		if (!Sperre.istDeviceOwner(c)) return;
		for (String p : PAKETE) anwenden(c, p);
	}

	static void anwenden(Context c, String paket) {
		if (!Sperre.istDeviceOwner(c) || !gesperrt(paket)) return;
		DevicePolicyManager d = Sperre.dpm(c);
		ComponentName a = Sperre.admin(c);
		boolean vorhanden = Katalog.installiert(c, paket);
		boolean versteckt = false;
		try {
			versteckt = d.isApplicationHidden(a, paket);
		} catch (Exception ignored) {}
		Set<String> gescheitert = Anlage.prefs(c).getStringSet(PREF_GESCHEITERT, Collections.<String>emptySet());
		Aktion todo = aktion(true, vorhanden && !versteckt, !versteckt, gescheitert.contains(paket));
		switch (todo) {
			case ENTFERNEN:
				entfernen(c, paket);
				break;
			case AUSBLENDEN:
				ausblenden(c, paket);
				break;
			default:
				break;
		}
	}

	private static void entfernen(Context c, String paket) {
		try {
			Intent fertig = new Intent(c, InstallEmpfaenger.class).putExtra(InstallEmpfaenger.EXTRA_PAKET, paket)
					.putExtra(InstallEmpfaenger.EXTRA_ENTFERNT, true);
			int f = android.app.PendingIntent.FLAG_UPDATE_CURRENT
					| (Build.VERSION.SDK_INT >= 31 ? android.app.PendingIntent.FLAG_MUTABLE : 0);
			c.getPackageManager().getPackageInstaller().uninstall(paket,
					android.app.PendingIntent.getBroadcast(c, paket.hashCode(), fertig, f).getIntentSender());
			Log.i(TAG, "Sperrliste: entferne " + paket);
		} catch (Exception e) {
			Log.w(TAG, "entfernen " + paket + ": " + e);
			merkeGescheitert(c, paket, true);
			ausblenden(c, paket);
		}
	}

	private static void ausblenden(Context c, String paket) {
		try {
			boolean ok = Sperre.dpm(c).setApplicationHidden(Sperre.admin(c), paket, true);
			Log.i(TAG, "Sperrliste: ausgeblendet " + paket + " (" + ok + ")");
		} catch (Exception e) {
			Log.w(TAG, "ausblenden " + paket + ": " + e);
		}
	}

	private static void merkeGescheitert(Context c, String paket, boolean ja) {
		Set<String> s = new LinkedHashSet<>(Anlage.prefs(c).getStringSet(PREF_GESCHEITERT, Collections.<String>emptySet()));
		if (ja) s.add(paket); else s.remove(paket);
		Anlage.prefs(c).edit().putStringSet(PREF_GESCHEITERT, s).apply();
	}

	/** Ergebnis der stillen Deinstallation (InstallEmpfaenger): bei Misserfolg ausblenden, bei Erfolg Merker loeschen. */
	static void entfernenErgebnis(Context c, String paket, int status) {
		if (!gesperrt(paket)) return;
		if (status == PackageInstaller.STATUS_SUCCESS) {
			merkeGescheitert(c, paket, false);
			return;
		}
		Log.w(TAG, "Sperrliste: Entfernen von " + paket + " nicht gelungen (Status " + status + "), blende aus");
		merkeGescheitert(c, paket, true);
		ausblenden(c, paket);
	}
}
