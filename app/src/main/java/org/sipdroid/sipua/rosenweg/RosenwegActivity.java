package org.sipdroid.sipua.rosenweg;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Toast;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.sipdroid.sipua.R;
import org.sipdroid.sipua.ui.Settings;

import ch.rosenweg4303.anmeldeschirm.AnmeldeFarben;
import ch.rosenweg4303.anmeldeschirm.AnmeldeOberflaeche;

/**
 * Startansicht "Rosenweg" (beim Oeffnen der App): Person, Raster mit den Apps, die ihr
 * freigegeben sind (Web-Apps im eigenen Fenster, installierte Apps direkt), Einstellungen,
 * Info und unten fest der Knopf "Abmelden". Gestaltung wie der Rosenweg-Anmeldeschirm.
 *
 * Die alte Einstellungsseite (Sipdroid) zeigt SIP-Zugangsdaten; als Device
 * Owner ist sie hier nicht erreichbar. Ohne Device Owner (Entwicklung) gibt es
 * einen Knopf dafuer.
 */
public class RosenwegActivity extends Activity {

	@Override
	protected void onResume() {
		super.onResume();
		setContentView(Raender.freihalten(baue()));
	}

	private int dp(float v) {
		return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
	}

	// ─── Aussehen (Stefan 12.12.2026: "Das wenn man die App aufmacht ist noch zu spartanisch") ───
	// Wie der Rosenweg-Anmeldeschirm (commons anmeldeschirm, AnmeldeFarben): Rosenweg-Blau, fuer die
	// Technik Dunkelgruen; Logo oben, Person als Karte, Apps als Raster mit ihren Symbolen,
	// Einstellungen als Zeilen, Abmelden als grosser roter Knopf.

	private static final int ROT = 0xFFD62828;
	private AnmeldeFarben f = AnmeldeFarben.BLAU;

	private GradientDrawable flaeche(int farbe, float radius) {
		GradientDrawable g = new GradientDrawable();
		g.setColor(farbe);
		g.setCornerRadius(dp(radius));
		return g;
	}

	/** Halbdurchsichtiges Weiss auf dem Grund (Karten, Zeilen, Kacheln). */
	private static int weiss(int prozent) {
		return Color.argb(255 * prozent / 100, 255, 255, 255);
	}

	private TextView text(String t, float sp, int farbe, boolean fett) {
		TextView v = new TextView(this);
		v.setText(t);
		v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
		v.setTextColor(farbe);
		if (fett) v.setTypeface(Typeface.DEFAULT_BOLD);
		return v;
	}

	private TextView abschnitt(String t) {
		TextView v = text(t.toUpperCase(java.util.Locale.ROOT), 13, f.hell, true);
		v.setLetterSpacing(0.08f);
		v.setPadding(dp(4), dp(22), 0, dp(8));
		return v;
	}

	/** Zeile in einer Liste (Einstellungen): Zeichen, Titel, Untertitel, ganze Zeile tippbar. */
	private LinearLayout zeile(String zeichen, String titel, String unter, Runnable aktion) {
		LinearLayout z = new LinearLayout(this);
		z.setOrientation(LinearLayout.HORIZONTAL);
		z.setGravity(Gravity.CENTER_VERTICAL);
		z.setPadding(dp(16), dp(14), dp(16), dp(14));
		z.setBackground(flaeche(weiss(12), 14));
		z.setMinimumHeight(dp(56));
		TextView zv = text(zeichen, 20, Color.WHITE, false);
		zv.setGravity(Gravity.CENTER);
		z.addView(zv, new LinearLayout.LayoutParams(dp(32), LinearLayout.LayoutParams.WRAP_CONTENT));
		LinearLayout t = new LinearLayout(this);
		t.setOrientation(LinearLayout.VERTICAL);
		t.setPadding(dp(12), 0, 0, 0);
		t.addView(text(titel, 17, Color.WHITE, true));
		if (unter != null && !unter.isEmpty()) t.addView(text(unter, 14, f.hell, false));
		z.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
		z.addView(text("›", 24, f.hell, false));
		z.setClickable(true);
		z.setFocusable(true);
		z.setOnClickListener(v -> aktion.run());
		return z;
	}

	private LinearLayout.LayoutParams mitAbstand(int unten) {
		LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
				LinearLayout.LayoutParams.WRAP_CONTENT);
		p.bottomMargin = dp(unten);
		return p;
	}

	/** App-Kachel im Raster: Symbol der App (ohne Symbol: Anfangsbuchstabe) und Name darunter. */
	private LinearLayout appKachel(String name, android.graphics.drawable.Drawable symbol, Runnable aktion) {
		LinearLayout k = new LinearLayout(this);
		k.setOrientation(LinearLayout.VERTICAL);
		k.setGravity(Gravity.CENTER_HORIZONTAL);
		k.setPadding(dp(6), dp(14), dp(6), dp(12));
		k.setBackground(flaeche(weiss(12), 16));
		if (symbol != null) {
			android.widget.ImageView i = new android.widget.ImageView(this);
			i.setImageDrawable(symbol);
			k.addView(i, new LinearLayout.LayoutParams(dp(48), dp(48)));
		} else {
			TextView b = text(name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(java.util.Locale.ROOT),
					22, f.grund, true);
			b.setGravity(Gravity.CENTER);
			GradientDrawable kreis = new GradientDrawable();
			kreis.setShape(GradientDrawable.OVAL);
			kreis.setColor(Color.WHITE);
			b.setBackground(kreis);
			k.addView(b, new LinearLayout.LayoutParams(dp(48), dp(48)));
		}
		TextView t = text(name.replaceFirst("^Rosenweg ", ""), 13, Color.WHITE, false);
		t.setGravity(Gravity.CENTER);
		t.setMaxLines(2);
		t.setEllipsize(android.text.TextUtils.TruncateAt.END);
		t.setPadding(0, dp(8), 0, 0);
		k.addView(t);
		k.setContentDescription(name);
		k.setClickable(true);
		k.setFocusable(true);
		k.setOnClickListener(v -> aktion.run());
		return k;
	}

	/**
	 * Symbol einer Web-App im Rosenweg-Stil (rotes Wappen, weisses Zeichen; erzeugt mit
	 * rosenweg-basis werkzeug/logo/baukasten.py). Gewaehlt im Katalog (Feld «symbol», /smartphones);
	 * leer: nach Paket, sonst der Globus.
	 */
	static int webSymbol(String symbol, String paket) {
		String s = symbol == null ? "" : symbol.trim();
		if (s.isEmpty()) {
			switch (paket == null ? "" : paket) {
				case "web.portal": s = "portal"; break;
				case "web.mail": s = "mail"; break;
				case "web.nextcloud": s = "dateien"; break;
				case "web.chat": s = "messenger"; break;
				default: s = "webseite";
			}
		}
		switch (s) {
			case "portal": return R.drawable.web_symbol_portal;
			case "mail": return R.drawable.web_symbol_mail;
			case "dateien": return R.drawable.web_symbol_dateien;
			case "messenger": return R.drawable.web_symbol_messenger;
			case "rosenweg": return R.drawable.web_symbol_rosenweg;
			default: return R.drawable.web_symbol_webseite;
		}
	}

	/** Apps der Person als Raster mit drei Spalten. */
	private android.view.View appRaster(JSONArray apps) {
		android.widget.GridLayout g = new android.widget.GridLayout(this);
		g.setColumnCount(3);
		int n = 0;
		for (int i = 0; i < apps.length(); i++) {
			JSONObject a = apps.optJSONObject(i);
			if (a == null) continue;
			String name = a.optString("name");
			Runnable aktion;
			android.graphics.drawable.Drawable symbol = null;
			if ("web".equals(a.optString("art"))) {
				String url = a.optString("url");
				symbol = getResources().getDrawable(webSymbol(a.optString("symbol"), a.optString("paket")), getTheme());
				aktion = () -> startActivity(WebAppActivity.oeffnen(this, name, url));
			} else {
				String paket = a.optString("paket");
				Intent start = getPackageManager().getLaunchIntentForPackage(paket);
				if (start == null) continue;   // noch nicht installiert
				try {
					symbol = getPackageManager().getApplicationIcon(paket);
				} catch (Exception ignored) { }
				aktion = () -> startActivity(start);
			}
			android.widget.GridLayout.LayoutParams p = new android.widget.GridLayout.LayoutParams(
					android.widget.GridLayout.spec(n / 3), android.widget.GridLayout.spec(n % 3, 1f));
			p.width = 0;
			p.setMargins(dp(4), dp(4), dp(4), dp(4));
			g.addView(appKachel(name, symbol, aktion), p);
			n++;
		}
		// Am Rosenweg-Access-Point ausser Haus: seine Oberflaeche als Web-App (Stefan 13.12.2026)
		if (Spezialrouter.verbunden(this)) {
			android.widget.GridLayout.LayoutParams p = new android.widget.GridLayout.LayoutParams(
					android.widget.GridLayout.spec(n / 3), android.widget.GridLayout.spec(n % 3, 1f));
			p.width = 0;
			p.setMargins(dp(4), dp(4), dp(4), dp(4));
			g.addView(appKachel(Spezialrouter.TITEL, getResources().getDrawable(R.drawable.web_symbol_webseite, getTheme()),
					() -> startActivity(WebAppActivity.routerOeffnen(this))), p);
			n++;
		}
		if (n > 0) return g;
		TextView leer = text("Für dein Konto sind auf diesem Telefon keine Apps freigegeben.", 15, f.hell, false);
		leer.setPadding(dp(4), 0, 0, 0);
		return leer;
	}

	private LinearLayout baue() {
		boolean angemeldet = Anlage.angemeldet(this);
		boolean technik = angemeldet && Anlage.prefs(this).getBoolean(Sperre.PREF_TECHNIK, false);
		f = technik ? AnmeldeFarben.GRUEN : AnmeldeFarben.BLAU;

		LinearLayout l = new LinearLayout(this);
		l.setOrientation(LinearLayout.VERTICAL);
		l.setBackgroundColor(f.grund);

		ScrollView sv = new ScrollView(this);
		LinearLayout inhalt = new LinearLayout(this);
		inhalt.setOrientation(LinearLayout.VERTICAL);
		inhalt.setPadding(dp(20), dp(24), dp(20), dp(16));
		sv.addView(inhalt);
		l.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

		// Kopf: Logo, Name der App, Geraet
		LinearLayout kopf = new LinearLayout(this);
		kopf.setOrientation(LinearLayout.HORIZONTAL);
		kopf.setGravity(Gravity.CENTER_VERTICAL);
		android.widget.ImageView logo = AnmeldeOberflaeche.logo(this);
		kopf.addView(logo, new LinearLayout.LayoutParams(dp(64), dp(64)));
		LinearLayout kt = new LinearLayout(this);
		kt.setOrientation(LinearLayout.VERTICAL);
		kt.setPadding(dp(14), 0, 0, 0);
		kt.addView(text(getString(R.string.app_name), 24, Color.WHITE, true));
		kt.addView(text("Geteiltes Telefon · Nebenstelle " + Anlage.nebenstelle(this), 14, f.hell, false));
		kopf.addView(kt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
		inhalt.addView(kopf, mitAbstand(18));

		// Person
		LinearLayout karte = new LinearLayout(this);
		karte.setOrientation(LinearLayout.VERTICAL);
		karte.setPadding(dp(18), dp(16), dp(18), dp(16));
		karte.setBackground(flaeche(weiss(16), 18));
		if (angemeldet) {
			karte.addView(text("Angemeldet als", 14, f.hell, false));
			String name = Anlage.name(this);
			karte.addView(text(name.isEmpty() ? "…" : name, 22, Color.WHITE, true));
			String nr = Anlage.nummer(this);
			if (!nr.isEmpty()) karte.addView(text("Deine interne Nummer: " + nr, 15, Color.WHITE, false));
			if (technik) karte.addView(text("Technik", 14, f.hell, false));
		} else {
			karte.addView(text("Niemand angemeldet", 22, Color.WHITE, true));
			TextView h = text("Zum Anmelden die Rosenweg-Karte hinten ans Telefon halten, "
					+ "oder auf dem Sperrbildschirm den QR-Code bzw. das Rosenweg-Konto wählen.", 15, f.hell, false);
			h.setPadding(0, dp(6), 0, 0);
			karte.addView(h);
		}
		inhalt.addView(karte, mitAbstand(4));

		// Apps
		if (angemeldet) {
			inhalt.addView(abschnitt("Deine Apps"));
			inhalt.addView(appRaster(Katalog.freigegeben(this)));
		}

		// Einstellungen
		inhalt.addView(abschnitt(angemeldet ? "Einstellungen" : "Telefon"));
		if (angemeldet && Sperre.istDeviceOwner(this)) {
			inhalt.addView(zeile("🔒", "Persönliche PIN",
					"Sperrt das Telefon, solange du angemeldet bist", this::pinDialog), mitAbstand(8));
		}
		if (technik && Sperre.istDeviceOwner(this)) {
			inhalt.addView(zeile("🛠", "Debugging über WLAN",
					WlanDebug.an(this) ? "an · " + WlanDebug.adresse(this) : "für 1 Stunde einschalten",
					this::wlanDebug), mitAbstand(8));
		}
		if (!angemeldet) {
			inhalt.addView(zeile("🔑", "Zum Sperrbildschirm", "Anmelden mit Karte, QR-Code oder Konto",
					() -> startActivity(new Intent(this, SperrActivity.class)
							.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP))), mitAbstand(8));
		}
		if (!Sperre.istDeviceOwner(this)) {
			inhalt.addView(zeile("⚙", "SIP-Einstellungen", "nur ohne Device Owner (Entwicklung)",
					() -> startActivity(new Intent(this, Settings.class))), mitAbstand(8));
		}
		inhalt.addView(zeile("ℹ", "Über Rosenweg Gerät", "Version " + version() + " · Hilfe, Herkunft und Lizenz",
				this::ueber), mitAbstand(8));

		// Abmelden: unten fest, gross und rot
		if (angemeldet) {
			Button ab = new Button(this);
			ab.setText("Abmelden");
			ab.setAllCaps(false);
			ab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
			ab.setTypeface(Typeface.DEFAULT_BOLD);
			ab.setTextColor(Color.WHITE);
			ab.setBackground(flaeche(ROT, 16));
			android.graphics.drawable.Drawable sym = getResources().getDrawable(R.drawable.ic_abmelden_24);
			sym.setBounds(0, 0, dp(24), dp(24));
			ab.setCompoundDrawables(sym, null, null, null);
			ab.setCompoundDrawablePadding(dp(10));
			ab.setPadding(dp(24), 0, dp(24), 0);
			ab.setOnClickListener(v -> abmelden());
			LinearLayout fuss = new LinearLayout(this);
			fuss.setGravity(Gravity.CENTER);
			fuss.setPadding(dp(20), dp(8), dp(20), dp(20));
			fuss.addView(ab, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)));
			l.addView(fuss);
		}
		return l;
	}

	/** Versionsname aus dem Paket (build.gradle), z. B. 1.4-rosenweg.96. */
	private String version() {
		try {
			return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
		} catch (Exception e) {
			return "?";
		}
	}

	/**
	 * Über Rosenweg Gerät: was die App heute tut, dieses Telefon, Hilfe. Der Info-Text von
	 * Sipdroid mit den Urheberangaben bleibt unveraendert und erreichbar ("Herkunft und Lizenz",
	 * ADDITIONAL_TERMS.txt: Ergaenzungen nur am Ende, ebenso im Menue der SIP-Einstellungen).
	 */
	private void ueber() {
		String nst = Anlage.nebenstelle(this);
		String text = "Das Programm der geteilten Telefone im Rosenweg.\n\n"
				+ "• Anmelden mit Rosenweg-Karte, QR-Code oder Rosenweg-Konto; eigene PIN als Sperre\n"
				+ "• Deine Apps aus dem Rosenweg-Katalog, mit deinen Zugängen\n"
				+ "• Telefonieren über die Rosenweg-Anlage, Telefonbuch der Siedlung\n"
				+ "• Beim Abmelden werden deine Daten gelöscht, erst wenn alles hochgeladen ist\n"
				+ "• WLAN, „Telefon suchen“ und Wartung durch die Technik\n\n"
				+ "Dieses Telefon\n"
				+ (nst.isEmpty() ? "" : "Nebenstelle " + nst + " · ")
				+ android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
				+ " · Android " + android.os.Build.VERSION.RELEASE + "\n\n"
				+ "Hilfe: Technik des Rosenwegs, rosenweg4303.ch/apps.html\n"
				+ "Freie Software (GPL 3): github.com/Rosenweg/android-sip-rosenweg";
		new AlertDialog.Builder(this)
				.setTitle("Rosenweg Gerät " + version())
				.setIcon(R.mipmap.ic_launcher)
				.setMessage(text)
				.setPositiveButton("Schliessen", null)
				.setNeutralButton("Herkunft und Lizenz", (d, w) -> herkunft())
				.show();
	}

	/** Info-Text von Sipdroid/Android SIP, unveraendert; die Rosenweg-Angaben stehen am Ende. */
	private void herkunft() {
		new AlertDialog.Builder(this)
				.setTitle("Herkunft und Lizenz")
				.setMessage(getString(R.string.about).replace("\\n", "\n").replace("${VERSION}", version())
						+ ROSENWEG_INFO)
				.setIcon(R.drawable.icon)
				.setPositiveButton("Schliessen", null)
				.show();
	}

	private static final String ROSENWEG_INFO = "\n\n────────────\n"
			+ "Rosenweg Gerät beruht auf Android SIP (github.com/hell3lazer/Android-SIP), "
			+ "einer modernisierten Fassung von Sipdroid. Herzlichen Dank an die Entwickler.\n"
			+ "Quellcode der Rosenweg-Fassung: github.com/Rosenweg/android-sip-rosenweg";

	/**
	 * Persoenliche PIN: liegt verschluesselt auf der Anlage und sperrt jedes
	 * geteilte Telefon, solange die Person dort angemeldet ist.
	 */
	private void pinDialog() {
		LinearLayout f = new LinearLayout(this);
		f.setOrientation(LinearLayout.VERTICAL);
		f.setPadding(dp(24), dp(8), dp(24), 0);
		EditText eins = pinFeld("Neue PIN (4–12 Ziffern)");
		EditText zwei = pinFeld("PIN wiederholen");
		f.addView(eins);
		f.addView(zwei);
		AlertDialog d = new AlertDialog.Builder(this)
				.setTitle("Persönliche PIN")
				.setMessage("Sperrt das Telefon, solange du angemeldet bist — auf jedem Rosenweg-Telefon. "
						+ "Beim Abmelden wird sie wieder entfernt.")
				.setView(f)
				.setPositiveButton("Speichern", null)
				.setNeutralButton("PIN entfernen", (x, w) -> pinAnlage(null))
				.setNegativeButton("Abbrechen", null)
				.show();
		d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
			String pin = eins.getText().toString();
			if (!pin.equals(zwei.getText().toString())) {
				zwei.setError("Die beiden PINs sind verschieden.");
				return;
			}
			d.dismiss();
			pinAnlage(pin);
		});
	}

	private EditText pinFeld(String hinweis) {
		EditText e = new EditText(this);
		e.setHint(hinweis);
		e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
		e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
		return e;
	}

	/** pin == null: entfernen */
	private void pinAnlage(String pin) {
		new Thread(() -> {
			String meldung;
			try {
				if (pin == null) {
					Anlage.pinEntfernen(this);
					Bildschirmsperre.entfernen(this);
					meldung = "PIN entfernt.";
				} else {
					Anlage.pinSetzen(this, pin);
					Bildschirmsperre.vorbereiten(this);
					meldung = Bildschirmsperre.setzen(this, pin) ? "PIN gespeichert und aktiv."
							: "PIN gespeichert, aber auf diesem Telefon nicht gesetzt.";
				}
			} catch (Exception e) {
				meldung = e.getMessage();
			}
			String m = meldung;
			runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
		}).start();
	}

	/** Technik: Debugging ueber WLAN befristet einschalten / ausschalten. */
	private void wlanDebug() {
		if (WlanDebug.an(this)) {
			new AlertDialog.Builder(this).setTitle("Debugging über WLAN")
					.setMessage("Ist an (Adresse " + WlanDebug.adresse(this) + "). Jetzt ausschalten?")
					.setPositiveButton("Ausschalten", (d, w) -> { WlanDebug.ausschalten(this); recreate(); })
					.setNegativeButton("Anlassen", null).show();
			return;
		}
		String fehler = WlanDebug.einschalten(this);
		new AlertDialog.Builder(this).setTitle("Debugging über WLAN")
				.setMessage(fehler != null ? fehler
						: "An für 1 Stunde (beim Abmelden sofort aus).\n\nTelefon: " + WlanDebug.adresse(this)
						+ "\n\nErstes Mal: Einstellungen › Entwickleroptionen › Debugging über WLAN › "
						+ "„Gerät mit Kopplungscode koppeln“, dann am Mac\n  adb pair <IP>:<Kopplungsport>\n"
						+ "Danach findet der Mac das Telefon selbst (adb mdns services) oder\n  adb connect <IP>:<Port>")
				.setPositiveButton("OK", (d, w) -> recreate()).show();
	}

	private void abmelden() {
		abmeldenFragen(this, null);
	}

	/**
	 * Abmelden erst, wenn alles hochgeladen ist (Stefan 24.11.2026), dann nachfragen und
	 * AbmeldenActivity (zuerst die Anlage, dann loeschen). Auch fuer das App-Symbol "Abmelden"
	 * (AbmeldenSymbol). ende laeuft, wenn kein Dialog mehr offen ist (null = nichts).
	 */
	static void abmeldenFragen(Activity a, Runnable ende) {
		new Thread(() -> {
			java.util.Map<String, Integer> offen = Nachlauf.alleOffen(a);
			a.runOnUiThread(() -> {
				if (a.isFinishing()) return;
				if (offen.isEmpty()) {
					abmeldenBestaetigen(a, ende);
					return;
				}
				for (String p : offen.keySet()) new Thread(() -> Nachlauf.anstossen(a, p)).start();
				boolean[] weiter = {false};
				new AlertDialog.Builder(a)
						.setTitle("Noch nicht alles hochgeladen")
						.setMessage(Nachlauf.beschreibung(a, offen) + ".\n\nDas Hochladen läuft. "
								+ "Abmelden geht, sobald alles in der Nextcloud ist — nichts soll verloren gehen.")
						.setPositiveButton("Nochmal prüfen", (d, w) -> {
							weiter[0] = true;
							abmeldenFragen(a, ende);
						})
						.setNegativeButton("Schliessen", null)
						.setOnDismissListener(d -> { if (!weiter[0] && ende != null) ende.run(); })
						.show();
			});
		}).start();
	}

	private static void abmeldenBestaetigen(Activity a, Runnable ende) {
		new AlertDialog.Builder(a)
				.setMessage("Abmelden? Persönliche Daten in den Apps werden gelöscht.")
				.setPositiveButton("Abmelden", (d, w) -> AbmeldenActivity.starten(a))
				.setNegativeButton("Abbrechen", null)
				.setOnDismissListener(d -> { if (ende != null) ende.run(); })
				.show();
	}
}
