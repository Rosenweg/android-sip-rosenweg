package org.sipdroid.sipua.rosenweg;

import android.content.ContentProviderClient;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

/**
 * Provider einer anderen App aufrufen, ohne an ihr zu haengen.
 *
 * ContentResolver.call() haelt waehrend des Aufrufs eine STABILE Verbindung zum Provider. Beendet
 * Android die andere App in dieser Zeit (clearApplicationUserData beim Abmelden, Ausblenden,
 * Update), beendet es jeden Prozess mit einer stabilen Verbindung mit - also Geraet selbst.
 * 12.12.2026, Haupttelefon 2104 (Android 9): Die Fragen nach offenen Uploads (Nachlauf, 4 s
 * Zeitlimit) hingen noch, waehrend die Apps langsam starteten; gleich danach loeschte Geraet ihre
 * Daten, Android beendete Geraet, das nach dem Neustart wieder von vorn abmeldete - alle 33 s,
 * minutenlang. Eine unstabile Verbindung liefert stattdessen eine DeadObjectException.
 */
final class ProviderRuf {
	private ProviderRuf() {}

	/** Bundle der Antwort, null ohne Provider. Wirft, wenn die App unterwegs stirbt. */
	static Bundle rufen(Context c, Uri uri, String methode) throws Exception {
		ContentProviderClient k = c.getContentResolver().acquireUnstableContentProviderClient(uri);
		if (k == null) return null;
		try {
			return k.call(methode, null, null);
		} finally {
			if (Build.VERSION.SDK_INT >= 24) k.close();
			else k.release();
		}
	}
}
