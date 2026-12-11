package org.sipdroid.sipua.rosenweg;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import ch.rosenweg4303.anmeldeschirm.AnmeldeOberflaeche;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Anmeldeseite eines fremden WLANs (Hotel, Zug) am gesperrten Telefon (Entscheide Stefan
 * 11.12.2026): ein Fenster ohne Adresszeile, ohne Herunterladen, ohne zweite Fenster. Es schliesst
 * sich von selbst, sobald das Internet frei ist - bis dahin laesst das WLAN ohnehin nur seine
 * eigene Anmeldeseite durch. Spaetestens nach 10 Minuten ist Schluss; Cookies und Verlauf gehen weg.
 */
public class WlanPortalActivity extends Activity {
	private static final String TAG = "RosenwegWlanPortal";
	/** Dieselbe Pruefadresse wie Android: antwortet mit 204, wenn das Internet frei ist. */
	private static final String PRUEF = "http://connectivitycheck.gstatic.com/generate_204";
	private static final long TAKT_MS = 3000, HOECHSTENS_MS = 10 * 60_000;

	private final Handler handler = new Handler(Looper.getMainLooper());
	private ConnectivityManager cm;
	private Network netz;
	private WebView web;
	private boolean gebunden;
	private volatile boolean prueft, beendet;

	private final Runnable takt = new Runnable() {
		@Override
		public void run() {
			if (beendet) return;
			if (Anlage.angemeldet(WlanPortalActivity.this)) {
				finish();
				return;
			}
			if (!prueft) {
				prueft = true;
				new Thread(WlanPortalActivity.this::pruefen, "WlanPortal").start();
			}
			handler.postDelayed(this, TAKT_MS);
		}
	};

	@SuppressLint("SetJavaScriptEnabled")
	@Override
	protected void onCreate(Bundle b) {
		super.onCreate(b);
		if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true);
		cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
		netz = WlanPerson.wlanNetz(this);
		if (cm == null || netz == null || Anlage.angemeldet(this)) {
			finish();
			return;
		}
		// Am Tunnel vorbei direkt ins WLAN: die Anmeldeseite gibt es nur dort
		try {
			gebunden = cm.bindProcessToNetwork(netz);
		} catch (Exception e) {
			Log.w(TAG, "binden: " + e.getClass().getSimpleName());
		}

		LinearLayout aussen = new LinearLayout(this);
		aussen.setOrientation(LinearLayout.VERTICAL);
		aussen.setBackgroundColor(Color.parseColor(AnmeldeOberflaeche.BLAU));
		LinearLayout kopf = new LinearLayout(this);
		kopf.setGravity(Gravity.CENTER_VERTICAL);
		int r = AnmeldeOberflaeche.dp(this, 12);
		kopf.setPadding(r, r, r, r);
		TextView titel = AnmeldeOberflaeche.text(this, 17, Color.WHITE, true);
		titel.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
		titel.setText("Anmeldung im WLAN");
		kopf.addView(titel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
		Button zu = AnmeldeOberflaeche.knopf(this, "Schliessen", AnmeldeOberflaeche.KNOPF);
		zu.setOnClickListener(v -> finish());
		kopf.addView(zu, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, AnmeldeOberflaeche.dp(this, 44)));
		aussen.addView(kopf);

		web = new WebView(this);
		WebSettings s = web.getSettings();
		s.setJavaScriptEnabled(true);
		s.setDomStorageEnabled(true);
		s.setAllowFileAccess(false);
		s.setAllowContentAccess(false);
		s.setSupportMultipleWindows(false);
		s.setJavaScriptCanOpenWindowsAutomatically(false);
		s.setGeolocationEnabled(false);
		s.setSaveFormData(false);
		web.setWebViewClient(new WebViewClient() {
			@Override
			public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest q) {
				String schema = q.getUrl().getScheme();
				// nur Webseiten: keine Dateien, keine anderen Apps (tel:, intent:, market:)
				return !"http".equals(schema) && !"https".equals(schema);
			}
		});
		// Kein DownloadListener: Herunterladen gibt es hier nicht.
		aussen.addView(web, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
		setContentView(Raender.freihalten(aussen));
		web.loadUrl(PRUEF);
		handler.postDelayed(takt, TAKT_MS);
		handler.postDelayed(() -> schliessen("Zeit für die WLAN-Anmeldung abgelaufen."), HOECHSTENS_MS);
	}

	/** Ist das Internet frei? Android neu pruefen lassen und selbst die Pruefadresse fragen. */
	private void pruefen() {
		boolean frei = false;
		try {
			NetworkCapabilities nc = cm.getNetworkCapabilities(netz);
			if (nc == null) {
				runOnUiThread(() -> schliessen("Das WLAN ist nicht mehr verbunden."));
				return;
			}
			HttpURLConnection v = (HttpURLConnection) netz.openConnection(new URL(PRUEF));
			try {
				v.setInstanceFollowRedirects(false);
				v.setUseCaches(false);
				v.setConnectTimeout(4000);
				v.setReadTimeout(4000);
				frei = v.getResponseCode() == 204;
			} finally {
				v.disconnect();
			}
			if (frei) cm.reportNetworkConnectivity(netz, true);   // Android merkt es so sofort
		} catch (Exception e) {
			// keine Antwort: noch nicht frei
		} finally {
			prueft = false;
		}
		if (frei) runOnUiThread(() -> schliessen("Das Internet ist frei. Jetzt anmelden."));
	}

	private void schliessen(String hinweis) {
		if (beendet || isFinishing()) return;
		Toast.makeText(getApplicationContext(), hinweis, Toast.LENGTH_LONG).show();
		finish();
	}

	@SuppressWarnings("deprecation")
	@Override
	public void onBackPressed() {
		if (web != null && web.canGoBack()) web.goBack();
		else finish();
	}

	@Override
	protected void onDestroy() {
		beendet = true;
		handler.removeCallbacksAndMessages(null);
		if (gebunden) {
			try {
				cm.bindProcessToNetwork(null);
			} catch (Exception e) {
				Log.w(TAG, "loesen: " + e.getClass().getSimpleName());
			}
		}
		if (web != null) {
			web.stopLoading();
			web.clearHistory();
			web.clearCache(true);
			web.destroy();
			// abgemeldet gehoeren die Web-Daten niemandem: alles weg, auch die Sitzung der Anmeldeseite
			Katalog.webDatenLoeschen();
		}
		super.onDestroy();
	}
}
