package org.sipdroid.sipua.rosenweg;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

/**
 * Eigenes App-Symbol "Abmelden" auf geteilten Telefonen (Stefan 13.12.2026: "das mit dem
 * Abmeldeknopf ist immer noch schlecht, er muss in der Benachrichtigung aufgeklappt werden,
 * ein App-Icon waere besser").
 *
 * Nur sichtbar, solange jemand angemeldet ist: {@link Sperre#freigeben} schaltet es ein,
 * {@link Sperre#sperren} aus (im Manifest aus). Der Rosenweg Launcher legt es ins Dock unten
 * links. Fragt wie der rote Knopf in Rosenweg Geraet: zuerst alles hochgeladen, dann
 * "Abmelden?", dann AbmeldenActivity (erst die Anlage, dann loeschen). Durchsichtig, nur Dialoge.
 */
public class AbmeldenSymbol extends Activity {
	private static final String TAG = "RosenwegAbmelden";

	@Override
	protected void onCreate(Bundle b) {
		super.onCreate(b);
		if (!Anlage.angemeldet(this)) {
			// Niemand angemeldet (Symbol haengt noch im Launcher): nur ausschalten
			setzen(this, false);
			finish();
			return;
		}
		RosenwegActivity.abmeldenFragen(this, this::finish);
	}

	/** Symbol ein- oder ausschalten. Ohne Neustart der App, Launcher merken es selbst. */
	static void setzen(Context c, boolean an) {
		// Nur geteilte Telefone (Device Owner); private Telefone zeigen es nie
		if (an && !Sperre.istDeviceOwner(c)) return;
		try {
			ComponentName k = new ComponentName(c, AbmeldenSymbol.class);
			int soll = an ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
					: PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
			PackageManager pm = c.getPackageManager();
			if (pm.getComponentEnabledSetting(k) != soll) {
				pm.setComponentEnabledSetting(k, soll, PackageManager.DONT_KILL_APP);
				Log.i(TAG, "App-Symbol Abmelden " + (an ? "ein" : "aus"));
			}
		} catch (Exception e) {
			Log.w(TAG, "App-Symbol Abmelden: " + e);
		}
	}
}
