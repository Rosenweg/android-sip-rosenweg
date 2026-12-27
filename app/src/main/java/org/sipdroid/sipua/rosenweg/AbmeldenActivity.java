package org.sipdroid.sipua.rosenweg;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import ch.rosenweg4303.anmeldeschirm.AnmeldeOberflaeche;

/**
 * Abmelden von Hand (Knopf in der App, Knopf in der Dauerbenachrichtigung, auch auf dem
 * Android-Sperrbildschirm ohne PIN).
 *
 * Zuerst die Telefonanlage, dann erst loeschen (Stefan 13.12.2026: "es werden Dinge geloescht,
 * bevor die Verbindung zur Anlage geprueft wird, und wenn es nicht klappt, kann man nur
 * wiederholen - kein temporaeres WLAN verbinden oder das Abmelden abbrechen"). Solange die Anlage
 * die Abmeldung nicht bestaetigt hat, bleibt alles, wie es ist: die Person ist noch angemeldet.
 * Geht es nicht: "Nochmals versuchen", "WLAN wählen" (voruebergehend, WlanAuswahlActivity) oder
 * "Abmelden abbrechen". Erst nach der Bestaetigung: Aufraeumen und Sperre.sperren, danach prueft
 * der Sperrbildschirm wie bisher jeden Schritt.
 */
public class AbmeldenActivity extends Activity {
	private static final String TAG = "RosenwegAbmelden";
	/** So lange beim ersten Versuch auf die Anlage warten (Netz nach dem Aufwachen). */
	private static final long WARTEN_MS = 20_000;

	private TextView zeile, hinweis;
	private LinearLayout knoepfe;
	private volatile boolean laeuft, fertig;
	/** Zurueck aus der WLAN-Auswahl: gleich nochmals versuchen. */
	private boolean wlanOffen;
	/** Zwischen onStart und onStop. */
	private boolean vorne;

	/**
	 * Bis wann der Abmelde-Schirm oder seine WLAN-Auswahl sichtbar war (MAX_VALUE = jetzt sichtbar,
	 * 0 = nie, auch nach einem Neustart des Prozesses). AnmeldeDienst entfernt damit ein
	 * voruebergehendes WLAN, wenn beides verlassen wurde, ohne abzubrechen.
	 */
	private static volatile long sichtbarBis;
	private static final long VERLASSEN_MS = 2 * 60_000;

	static void sichtbar(boolean an) {
		sichtbarBis = an ? Long.MAX_VALUE : System.currentTimeMillis();
	}

	/** Abmelde-Schirm und WLAN-Auswahl seit 2 Minuten nicht mehr zu sehen. */
	static boolean verlassen() {
		long bis = sichtbarBis;
		return bis != Long.MAX_VALUE && System.currentTimeMillis() - bis > VERLASSEN_MS;
	}

	static void starten(Context c) {
		c.startActivity(new Intent(c, AbmeldenActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
				| Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
	}

	@Override
	protected void onCreate(Bundle b) {
		super.onCreate(b);
		if (Build.VERSION.SDK_INT >= 27) {
			setShowWhenLocked(true);
			setTurnScreenOn(true);
		}
		setContentView(Raender.freihalten(baueOberflaeche()));
	}

	@Override
	protected void onStart() {
		super.onStart();
		vorne = true;
	}

	/**
	 * Verlassen ohne Abbrechen (Home, Bildschirm aus): gilt als abgebrochen, damit ein dafuer
	 * gewaehltes WLAN nicht bleibt. Laeuft die Pruefung noch, entscheidet ihr Ergebnis.
	 */
	@Override
	protected void onStop() {
		vorne = false;
		if (!fertig && !laeuft && !wlanOffen && !isFinishing()) abbrechen();
		super.onStop();
	}

	@Override
	protected void onPause() {
		sichtbar(false);
		super.onPause();
	}

	@Override
	protected void onResume() {
		super.onResume();
		sichtbar(true);
		if (fertig) return;
		if (!Anlage.angemeldet(this)) {
			// schon abgemeldet (z. B. im Browser): der Sperrbildschirm uebernimmt
			finish();
			return;
		}
		if (laeuft) return;
		if (wlanOffen || knoepfe.getVisibility() != View.VISIBLE) {
			wlanOffen = false;
			pruefen();
		}
	}

	@SuppressWarnings("deprecation")
	@Override
	public void onBackPressed() {
		if (!laeuft && !fertig) abbrechen();
	}

	// ─── Ablauf ─────────────────────────────────────────────────────────────

	private void pruefen() {
		laeuft = true;
		knoepfe.setVisibility(View.GONE);
		hinweis.setText("Es wird erst etwas gelöscht, wenn die Telefonanlage die Abmeldung bestätigt hat.");
		AnmeldeOberflaeche.schrittStand(zeile, AnmeldeOberflaeche.LAEUFT, null);
		final Context app = getApplicationContext();
		new Thread(() -> {
			String fehler = abmeldenAnDerAnlage(app);
			runOnUiThread(() -> {
				laeuft = false;
				if (fehler == null) {
					// Anlage hat abgemeldet: aufraeumen, auch wenn der Schirm schon weg ist
					fertig = true;
					WlanPerson.voruebergehendBehalten(app);
					AnmeldeDienst.nachAbmeldung(app);
					if (isFinishing()) return;
					AnmeldeOberflaeche.schrittStand(zeile, AnmeldeOberflaeche.OK, null);
					hinweis.setText("Abgemeldet. Das Telefon räumt jetzt auf.");
					finish();
				} else if (isFinishing() || !vorne) {
					// inzwischen verlassen: abgebrochen
					Log.w(TAG, "Abmelden nicht moeglich (" + fehler + "), Schirm verlassen");
					abbrechen();
				} else {
					Log.w(TAG, "Abmelden nicht moeglich: " + fehler);
					AnmeldeOberflaeche.schrittStand(zeile, AnmeldeOberflaeche.FEHLER, fehler);
					hinweis.setText("Es wurde nichts gelöscht, Sie sind noch angemeldet.\n"
							+ "Verbinden Sie das Telefon mit einem WLAN oder versuchen Sie es später nochmals.");
					knoepfe.setVisibility(View.VISIBLE);
				}
			});
		}, "Abmelden").start();
	}

	/**
	 * Abmelden an der Anlage und pruefen, dass die Sitzung dort weg ist. Blockierend.
	 * @return null = abgemeldet; sonst kurze Ursache fuer die Anzeige
	 */
	static String abmeldenAnDerAnlage(Context c) {
		long bis = System.currentTimeMillis() + WARTEN_MS;
		String letzter;
		while (true) {
			try {
				try {
					Anlage.abmelden(c);
				} catch (Anlage.AnlageFehler e) {
					// Anlage antwortet: der Status unten entscheidet (Sitzung schon weg = gut)
					if (e.status == 401) return null;   // Telefon nicht mehr geteilt: keine Sitzung
					Log.w(TAG, "abmelden: " + e.status + " " + e.getMessage());
				}
				JSONObject st = Anlage.status(c);
				if (!st.optBoolean("angemeldet", false)) return null;
				return "die Telefonanlage meldet noch „angemeldet“";
			} catch (Anlage.AnlageFehler e) {
				if (e.status == 401) return null;
				return e.getMessage();
			} catch (Exception e) {
				letzter = SperrActivity.ursache(e);
			}
			if (System.currentTimeMillis() > bis) return "Telefonanlage nicht erreichbar (" + letzter + ")";
			try {
				Thread.sleep(3000);
			} catch (InterruptedException e) {
				return "unterbrochen";
			}
		}
	}

	private void abbrechen() {
		Log.i(TAG, "Abmelden abgebrochen, bleibt angemeldet");
		// Fuer das Abmelden gewaehltes WLAN wieder weg (Schirm ist ohne PIN erreichbar)
		final Context app = getApplicationContext();
		new Thread(() -> WlanPerson.voruebergehendEntfernen(app), "WlanZurueck").start();
		finish();
	}

	// ─── Oberflaeche ────────────────────────────────────────────────────────

	private int dp(float v) {
		return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
	}

	private View baueOberflaeche() {
		int weiss = Color.WHITE, hell = Color.parseColor(AnmeldeOberflaeche.HELLBLAU);
		int passt = LinearLayout.LayoutParams.WRAP_CONTENT;
		LinearLayout l = new LinearLayout(this);
		l.setOrientation(LinearLayout.VERTICAL);
		l.setGravity(Gravity.CENTER_HORIZONTAL);
		l.setBackgroundColor(Color.parseColor(AnmeldeOberflaeche.BLAU));
		l.setPadding(dp(24), dp(28), dp(24), dp(20));

		View logo = AnmeldeOberflaeche.logo(this);
		l.addView(logo, new LinearLayout.LayoutParams(dp(110), dp(110)));

		TextView titel = AnmeldeOberflaeche.text(this, 26, weiss, true);
		titel.setText("Abmelden");
		titel.setGravity(Gravity.CENTER_HORIZONTAL);
		titel.setPadding(0, dp(12), 0, dp(12));
		l.addView(titel, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, passt));

		zeile = AnmeldeOberflaeche.schrittZeile(this, "Abmelden an der Telefonanlage");
		l.addView(zeile, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, passt));

		hinweis = AnmeldeOberflaeche.text(this, 15, hell, false);
		hinweis.setPadding(dp(8), dp(14), dp(8), 0);
		l.addView(hinweis, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, passt));

		l.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

		knoepfe = new LinearLayout(this);
		knoepfe.setOrientation(LinearLayout.VERTICAL);
		Button nochmals = AnmeldeOberflaeche.knopf(this, "Nochmals versuchen", AnmeldeOberflaeche.KNOPF);
		nochmals.setOnClickListener(v -> { if (!laeuft) pruefen(); });
		knoepfe.addView(nochmals, knopfPlatz(52));
		Button wlan = AnmeldeOberflaeche.knopf(this, "WLAN wählen", AnmeldeOberflaeche.KNOPF_DUNKEL);
		wlan.setOnClickListener(v -> {
			if (laeuft) return;
			wlanOffen = true;
			startActivity(new Intent(this, WlanAuswahlActivity.class).putExtra(WlanAuswahlActivity.EXTRA_ABMELDEN, true));
		});
		knoepfe.addView(wlan, knopfPlatz(48));
		Button abbrechen = AnmeldeOberflaeche.knopf(this, "Abmelden abbrechen", AnmeldeOberflaeche.KNOPF_DUNKEL);
		abbrechen.setOnClickListener(v -> { if (!laeuft) abbrechen(); });
		knoepfe.addView(abbrechen, knopfPlatz(48));
		knoepfe.setVisibility(View.GONE);
		l.addView(knoepfe, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, passt));
		return l;
	}

	private LinearLayout.LayoutParams knopfPlatz(int hoehe) {
		LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(hoehe));
		p.bottomMargin = dp(10);
		return p;
	}
}
