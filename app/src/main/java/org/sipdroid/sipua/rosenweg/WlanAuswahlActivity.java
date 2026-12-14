package org.sipdroid.sipua.rosenweg;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ch.rosenweg4303.anmeldeschirm.AnmeldeOberflaeche;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * WLAN-Auswahl am Sperrbildschirm (Entscheide Stefan 11.12.2026, GETEILTE-TELEFONE.md "WLAN ausser
 * Haus"): eigene Liste statt Androids Fenster - von dort kaeme man in die Einstellungen. Nur
 * abgemeldet und ausser Haus erreichbar (Knopf "WLAN waehlen" der SperrActivity).
 *
 * Verbindet als Geraeteverwalter (WlanPerson.eintragen). Das Netz gehoert noch niemandem; erst die
 * Anmeldung darueber macht es zum WLAN der Person (WlanPerson.nachAnmeldung). Verlangt das Netz
 * eine Anmeldeseite, oeffnet sich WlanPortalActivity.
 *
 * Auch beim Abmelden (AbmeldenActivity, [EXTRA_ABMELDEN]), wenn die Telefonanlage nicht erreichbar
 * ist: dann noch angemeldet, und das Netz gilt nur voruebergehend (WlanPerson.voruebergehend: es
 * geht weg, sobald die Abmeldung durch ist).
 */
public class WlanAuswahlActivity extends Activity {
	private static final String TAG = "RosenwegWlanAuswahl";
	/** Aus dem Abmelden: auch angemeldet zeigen, Netz nur voruebergehend. */
	static final String EXTRA_ABMELDEN = "beim_abmelden";
	private static final long VERBINDEN_MS = 30_000, INTERNET_MS = 8_000, SUCHEN_MS = 15_000;

	private final Handler handler = new Handler(Looper.getMainLooper());
	private WifiManager wm;
	private LinearLayout listenSeite, eingabeSeite, liste;
	private TextView meldung, eingabeTitel;
	private EditText nameFeld, passwortFeld;
	private Button verbindenKnopf;
	/** Gewaehltes Netz der Eingabe-Seite; null = "Anderes WLAN" (Name von Hand). */
	private String gewaehlt;
	private String gewaehltSicherheit;
	private volatile boolean verbindet, falschesPasswort, beendet;
	private boolean beimAbmelden;
	private boolean empfaengerAn, standortEingeschaltet;

	private final BroadcastReceiver empfaenger = new BroadcastReceiver() {
		@Override
		public void onReceive(Context c, Intent i) {
			if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(i.getAction())) {
				if (!verbindet) listeZeigen();
			} else if (WifiManager.SUPPLICANT_STATE_CHANGED_ACTION.equals(i.getAction())) {
				if (verbindet && i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, 0) == WifiManager.ERROR_AUTHENTICATING) {
					falschesPasswort = true;
				}
			}
		}
	};

	@Override
	protected void onCreate(Bundle b) {
		super.onCreate(b);
		if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true);
		beimAbmelden = getIntent().getBooleanExtra(EXTRA_ABMELDEN, false);
		wm = getApplicationContext().getSystemService(WifiManager.class);
		setContentView(Raender.freihalten(baueOberflaeche()));
	}

	@Override
	protected void onResume() {
		super.onResume();
		if (beimAbmelden) AbmeldenActivity.sichtbar(true);
		if ((Anlage.angemeldet(this) && !beimAbmelden) || wm == null) {
			finish();
			return;
		}
		if (!empfaengerAn) {
			IntentFilter f = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
			f.addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION);
			if (Build.VERSION.SDK_INT >= 33) registerReceiver(empfaenger, f, Context.RECEIVER_NOT_EXPORTED);
			else registerReceiver(empfaenger, f);
			empfaengerAn = true;
		}
		if (!verbindet) suchen();
	}

	@Override
	protected void onPause() {
		if (beimAbmelden) AbmeldenActivity.sichtbar(false);
		if (empfaengerAn) {
			unregisterReceiver(empfaenger);
			empfaengerAn = false;
		}
		handler.removeCallbacksAndMessages(null);
		super.onPause();
	}

	@Override
	protected void onDestroy() {
		beendet = true;
		standortZurueck();
		super.onDestroy();
	}

	@SuppressWarnings("deprecation")
	@Override
	public void onBackPressed() {
		if (verbindet) return;
		if (eingabeSeite.getVisibility() == View.VISIBLE) seite(false);
		else finish();
	}

	// ─── Suchen ─────────────────────────────────────────────────────────────

	/**
	 * Android nennt gefundene Netze nur mit Standort-Recht und eingeschaltetem Standort. Der
	 * Geraeteverwalter schaltet ihn fuer die Dauer der Auswahl ein und danach wieder aus.
	 */
	private void standortSichern() {
		try {
			if (!Sperre.istDeviceOwner(this)) return;
			Rechte.erteilen(Sperre.dpm(this), Sperre.admin(this), getPackageName(),
					android.Manifest.permission.ACCESS_FINE_LOCATION);
			if (WlanDebug.standortAn(this)) return;
			standortSetzen(true);
			standortEingeschaltet = true;
		} catch (Throwable e) {
			Log.w(TAG, "Standort: " + e.getClass().getSimpleName());
		}
	}

	private void standortZurueck() {
		if (!standortEingeschaltet) return;
		standortEingeschaltet = false;
		try {
			standortSetzen(false);
		} catch (Throwable e) {
			Log.w(TAG, "Standort zurueck: " + e.getClass().getSimpleName());
		}
	}

	@SuppressWarnings("deprecation")
	private void standortSetzen(boolean an) {
		if (Build.VERSION.SDK_INT >= 30) {
			Sperre.dpm(this).setLocationEnabled(Sperre.admin(this), an);
		} else {
			Sperre.dpm(this).setSecureSetting(Sperre.admin(this), android.provider.Settings.Secure.LOCATION_MODE,
					String.valueOf(an ? android.provider.Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
							: android.provider.Settings.Secure.LOCATION_MODE_OFF));
		}
	}

	@SuppressWarnings("deprecation")
	private void suchen() {
		standortSichern();
		try {
			if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
			wm.startScan();   // Android bremst haeufiges Suchen; dann zeigt die Liste den letzten Stand
		} catch (Exception e) {
			Log.w(TAG, "suchen: " + e.getClass().getSimpleName());
		}
		zeige("Suche WLANs …", false);
		listeZeigen();
		handler.removeCallbacks(sucheZuEnde);
		handler.postDelayed(sucheZuEnde, SUCHEN_MS);
	}

	private final Runnable sucheZuEnde = () -> {
		if (!verbindet && liste.getChildCount() == 0) zeige("Kein WLAN gefunden. Näher zum WLAN gehen und neu suchen.", true);
	};

	private void listeZeigen() {
		Map<String, ScanResult> netze = new LinkedHashMap<>();
		try {
			List<ScanResult> roh = wm.getScanResults();
			if (roh != null) for (ScanResult r : roh) {
				if (r.SSID == null || r.SSID.isEmpty() || WlanDebug.SSID.equals(r.SSID)) continue;
				ScanResult alt = netze.get(r.SSID);
				if (alt == null || r.level > alt.level) netze.put(r.SSID, r);
			}
		} catch (Exception e) {
			Log.w(TAG, "Liste: " + e.getClass().getSimpleName());
		}
		List<ScanResult> sortiert = new ArrayList<>(netze.values());
		Collections.sort(sortiert, (a, b) -> b.level - a.level);
		String verbunden = verbundenMit();
		liste.removeAllViews();
		for (ScanResult r : sortiert) {
			String sich = WlanPerson.sicherheit(r.capabilities);
			boolean da = WlanPerson.gespeichert(this, r.SSID) != null;
			String zusatz = r.SSID.equals(verbunden) ? "verbunden" : sich == null ? "Firmen-WLAN, geht nicht"
					: da ? "gespeichert" : WlanPerson.OFFEN.equals(sich) ? "offen" : "mit Passwort";
			Button k = AnmeldeOberflaeche.knopf(this, r.SSID + "\n" + zusatz, AnmeldeOberflaeche.KNOPF_DUNKEL);
			k.setAllCaps(false);
			k.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
			k.setPadding(dp(16), dp(6), dp(16), dp(6));
			k.setEnabled(sich != null);
			if (sich == null) k.setAlpha(0.5f);
			k.setOnClickListener(v -> gewaehlt(r.SSID, sich, da));
			LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
					LinearLayout.LayoutParams.WRAP_CONTENT);
			p.bottomMargin = dp(8);
			liste.addView(k, p);
		}
		if (!sortiert.isEmpty()) zeige(verbunden.isEmpty() ? "" : "Verbunden mit " + verbunden, false);
	}

	private String verbundenMit() {
		try {
			WifiInfo i = wm.getConnectionInfo();
			if (i == null || i.getSupplicantState() != SupplicantState.COMPLETED) return "";
			return WlanDebug.wlanName(i.getSSID());
		} catch (Exception e) {
			return "";
		}
	}

	// ─── Waehlen und verbinden ──────────────────────────────────────────────

	private void gewaehlt(String ssid, String sicherheit, boolean gespeichert) {
		if (verbindet) return;
		if (gespeichert || WlanPerson.OFFEN.equals(sicherheit)) {
			verbinden(ssid, "", sicherheit, gespeichert);
			return;
		}
		gewaehlt = ssid;
		gewaehltSicherheit = sicherheit;
		eingabeTitel.setText(ssid);
		nameFeld.setVisibility(View.GONE);
		passwortFeld.setText("");
		seite(true);
		passwortFeld.requestFocus();
	}

	private void anderes() {
		if (verbindet) return;
		gewaehlt = null;
		eingabeTitel.setText("Anderes WLAN\n(ohne Passwort: Feld leer lassen)");
		nameFeld.setVisibility(View.VISIBLE);
		nameFeld.setText("");
		passwortFeld.setText("");
		seite(true);
		nameFeld.requestFocus();
	}

	private void eingabeFertig() {
		String ssid = gewaehlt != null ? gewaehlt : nameFeld.getText().toString().trim();
		String pw = passwortFeld.getText().toString();
		String sich = gewaehlt != null ? gewaehltSicherheit : pw.isEmpty() ? WlanPerson.OFFEN : WlanPerson.WPA;
		String fehler = WlanPerson.pruefen(ssid, pw, sich);
		if (fehler != null) {
			zeige(fehler, true);
			return;
		}
		InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
		if (imm != null) imm.hideSoftInputFromWindow(passwortFeld.getWindowToken(), 0);
		verbinden(ssid, pw, sich, false);
	}

	/** gespeichert: Netz steht schon auf dem Telefon, ohne neue Eingabe dorthin wechseln. */
	private void verbinden(String ssid, String passwort, String sicherheit, boolean gespeichert) {
		verbindet = true;
		falschesPasswort = false;
		passwortFeld.setText("");
		seite(false);
		liste.setVisibility(View.GONE);
		zeige("Verbinde mit " + ssid + " …", false);
		Context app = getApplicationContext();
		new Thread(() -> {
			String fehler = null;
			Network netz = null;
			try {
				int id;
				if (gespeichert) {
					WifiConfiguration k = WlanPerson.gespeichert(app, ssid);
					id = k == null ? -1 : k.networkId;
					if (id >= 0) {
						wm.enableNetwork(id, true);
						wm.reconnect();
					}
				} else {
					id = WlanPerson.eintragen(app, ssid, passwort, sicherheit, true);
				}
				if (id < 0) {
					fehler = "Das Telefon konnte dieses WLAN nicht einrichten.";
				} else {
					long bis = System.currentTimeMillis() + VERBINDEN_MS;
					while (netz == null && !falschesPasswort && !beendet && System.currentTimeMillis() < bis) {
						Thread.sleep(700);
						WifiInfo i = wm.getConnectionInfo();
						if (i != null && i.getNetworkId() == id && i.getSupplicantState() == SupplicantState.COMPLETED) {
							netz = WlanPerson.wlanNetz(app);
						}
					}
					if (netz == null) {
						fehler = falschesPasswort ? "Das Passwort stimmt nicht." : gespeichert
								? "Verbinden ging nicht. Ist das WLAN in Reichweite?"
								: "Verbinden ging nicht. Stimmt das Passwort?";
						if (!gespeichert) WlanPerson.vergessen(app, ssid);
						wm.reconnect();
					} else if (!gespeichert && beimAbmelden) {
						WlanPerson.voruebergehend(app, ssid);
					} else if (!gespeichert) {
						WlanPerson.ausstehendMerken(app, ssid, passwort, sicherheit, id);
					}
				}
			} catch (Exception e) {
				Log.w(TAG, "verbinden: " + e.getClass().getSimpleName());
				fehler = "Verbinden ging nicht.";
			}
			final String f = fehler;
			final int stand = f != null ? 0 : internet(app, netz);
			runOnUiThread(() -> {
				verbindet = false;
				if (beendet) return;
				liste.setVisibility(View.VISIBLE);
				if (f != null) {
					listeZeigen();
					zeige(f, true);
				} else if (stand == PORTAL) {
					startActivity(new Intent(this, WlanPortalActivity.class));
					finish();
				} else if (stand == FREI) {
					zeige("Verbunden mit " + ssid + ".", false);
					handler.postDelayed(this::finish, 1500);
				} else {
					listeZeigen();
					zeige("Verbunden mit " + ssid + ", aber das Internet antwortet noch nicht.", true);
				}
			});
		}, "WlanAuswahl").start();
	}

	private static final int FREI = 1, PORTAL = 2, OHNE = 3;

	/** Nach dem Verbinden: Ist das Internet frei, oder verlangt das Netz eine Anmeldeseite? */
	private int internet(Context app, Network netz) {
		ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
		long bis = System.currentTimeMillis() + INTERNET_MS;
		try {
			while (cm != null && !beendet && System.currentTimeMillis() < bis) {
				NetworkCapabilities nc = cm.getNetworkCapabilities(netz);
				if (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return PORTAL;
				if (nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return FREI;
				Thread.sleep(500);
			}
		} catch (Exception e) {
			Log.w(TAG, "Internet: " + e.getClass().getSimpleName());
		}
		return OHNE;
	}

	// ─── Oberflaeche ────────────────────────────────────────────────────────

	private int dp(float v) {
		return AnmeldeOberflaeche.dp(this, v);
	}

	private void zeige(String t, boolean fehler) {
		meldung.setText(t);
		meldung.setTextColor(Color.parseColor(fehler ? AnmeldeOberflaeche.GELB : AnmeldeOberflaeche.HELLBLAU));
		meldung.setVisibility(t == null || t.isEmpty() ? View.GONE : View.VISIBLE);
	}

	private void seite(boolean eingabe) {
		eingabeSeite.setVisibility(eingabe ? View.VISIBLE : View.GONE);
		listenSeite.setVisibility(eingabe ? View.GONE : View.VISIBLE);
		if (eingabe) zeige("", false);
	}

	private EditText feld(String hinweis, int art) {
		EditText e = new EditText(this);
		e.setHint(hinweis);
		e.setHintTextColor(Color.parseColor("#93C5FD"));
		e.setTextColor(Color.WHITE);
		e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
		e.setSingleLine(true);
		e.setInputType(art);
		e.setPadding(dp(14), dp(12), dp(14), dp(12));
		GradientDrawable g = new GradientDrawable();
		g.setColor(Color.parseColor("#1E40AF"));
		g.setCornerRadius(dp(12));
		g.setStroke(Math.max(1, dp(1.2f)), Color.parseColor("#93C5FD"));
		e.setBackground(g);
		return e;
	}

	private static LinearLayout.LayoutParams zeile(int hoehe, int unten) {
		LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, hoehe);
		p.bottomMargin = unten;
		return p;
	}

	private View baueOberflaeche() {
		int weiss = Color.WHITE, hell = Color.parseColor(AnmeldeOberflaeche.HELLBLAU);
		int passt = LinearLayout.LayoutParams.WRAP_CONTENT;
		LinearLayout aussen = new LinearLayout(this);
		aussen.setOrientation(LinearLayout.VERTICAL);
		aussen.setBackgroundColor(Color.parseColor(AnmeldeOberflaeche.BLAU));
		aussen.setPadding(dp(24), dp(28), dp(24), dp(20));

		TextView titel = AnmeldeOberflaeche.text(this, 24, weiss, true);
		titel.setText("WLAN wählen");
		aussen.addView(titel, zeile(passt, dp(6)));
		TextView hinweis = AnmeldeOberflaeche.text(this, 14, hell, false);
		hinweis.setText(beimAbmelden
				? "Zum Abmelden braucht das Telefon eine Verbindung zur Telefonanlage. Das WLAN bleibt nur, bis die Abmeldung fertig ist."
				: "Ausser Haus braucht das Telefon ein WLAN. Danach wie gewohnt anmelden.");
		aussen.addView(hinweis, zeile(passt, dp(10)));
		meldung = AnmeldeOberflaeche.text(this, 15, hell, false);
		meldung.setVisibility(View.GONE);
		aussen.addView(meldung, zeile(passt, dp(10)));

		// Seite 1: gefundene Netze
		listenSeite = new LinearLayout(this);
		listenSeite.setOrientation(LinearLayout.VERTICAL);
		liste = new LinearLayout(this);
		liste.setOrientation(LinearLayout.VERTICAL);
		ScrollView rollen = new ScrollView(this);
		rollen.addView(liste);
		listenSeite.addView(rollen, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
		LinearLayout reihe = new LinearLayout(this);
		Button neu = AnmeldeOberflaeche.knopf(this, "Neu suchen", AnmeldeOberflaeche.KNOPF_DUNKEL);
		neu.setOnClickListener(v -> { if (!verbindet) suchen(); });
		Button anderes = AnmeldeOberflaeche.knopf(this, "Anderes WLAN", AnmeldeOberflaeche.KNOPF_DUNKEL);
		anderes.setOnClickListener(v -> anderes());
		LinearLayout.LayoutParams links = new LinearLayout.LayoutParams(0, dp(48), 1f);
		links.rightMargin = dp(8);
		reihe.addView(neu, links);
		reihe.addView(anderes, new LinearLayout.LayoutParams(0, dp(48), 1f));
		LinearLayout.LayoutParams rp = zeile(passt, dp(8));
		rp.topMargin = dp(8);
		listenSeite.addView(reihe, rp);
		Button zurueck = AnmeldeOberflaeche.knopf(this, "Zurück", AnmeldeOberflaeche.KNOPF);
		zurueck.setOnClickListener(v -> { if (!verbindet) finish(); });
		listenSeite.addView(zurueck, zeile(dp(52), 0));
		aussen.addView(listenSeite, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

		// Seite 2: Passwort (und Name bei "Anderes WLAN"); rollt, damit die Tastatur nichts verdeckt
		LinearLayout e = new LinearLayout(this);
		e.setOrientation(LinearLayout.VERTICAL);
		eingabeTitel = AnmeldeOberflaeche.text(this, 18, weiss, true);
		e.addView(eingabeTitel, zeile(passt, dp(12)));
		nameFeld = feld("Name des WLANs", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		e.addView(nameFeld, zeile(passt, dp(10)));
		int verdeckt = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
		int offen = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
		passwortFeld = feld("WLAN-Passwort", verdeckt);
		e.addView(passwortFeld, zeile(passt, dp(6)));
		CheckBox zeigen = new CheckBox(this);
		zeigen.setText("Passwort anzeigen");
		zeigen.setTextColor(hell);
		zeigen.setOnCheckedChangeListener((k, an) -> {
			passwortFeld.setInputType(an ? offen : verdeckt);
			passwortFeld.setSelection(passwortFeld.getText().length());
		});
		e.addView(zeigen, zeile(passt, dp(12)));
		verbindenKnopf = AnmeldeOberflaeche.knopf(this, "Verbinden", AnmeldeOberflaeche.KNOPF);
		verbindenKnopf.setOnClickListener(v -> eingabeFertig());
		e.addView(verbindenKnopf, zeile(dp(52), dp(8)));
		Button abbrechen = AnmeldeOberflaeche.knopf(this, "Abbrechen", AnmeldeOberflaeche.KNOPF_DUNKEL);
		abbrechen.setOnClickListener(v -> seite(false));
		e.addView(abbrechen, zeile(dp(48), 0));
		ScrollView eRollen = new ScrollView(this);
		eRollen.addView(e);
		eingabeSeite = new LinearLayout(this);
		eingabeSeite.setOrientation(LinearLayout.VERTICAL);
		eingabeSeite.addView(eRollen, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.MATCH_PARENT));
		eingabeSeite.setVisibility(View.GONE);
		aussen.addView(eingabeSeite, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
		return aussen;
	}
}
