package org.sipdroid.sipua.rosenweg;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;
import org.sipdroid.sipua.R;

/**
 * Laeuft, solange jemand am geteilten Telefon angemeldet ist.
 *
 * - Dauerhafte Benachrichtigung "Angemeldet: Name" mit Knopf "Abmelden": eigener Kanal "Abmelden",
 *   eigenes Symbol, rot, zuoberst und auch auf dem Android-Sperrbildschirm (Stefan 12.12.2026:
 *   "eigene Dauerbenachrichtigung zum Abmelden", gut erkennbar und auf dem Sperrbildschirm).
 *   Abmelden geht dort ohne PIN: wer es vergessen hat, kann so abgemeldet werden.
 * - Fragt alle 30 s bei der Anlage nach. Ist die Sitzung dort weg (Abmelden im
 *   Browser oder im Admin), sperrt das Geraet wieder.
 *
 * Abgemeldet wird nur von Hand. Bildschirm sperren/entsperren aendert nichts;
 * dafuer gilt der normale Android-Sperrbildschirm.
 */
public class AnmeldeDienst extends Service {
	private static final String TAG = "RosenwegAnmeldung";
	/** Eigener Kanal (die Wichtigkeit eines Kanals laesst sich nachtraeglich nicht aendern). */
	private static final String KANAL = "rosenweg_abmelden";
	/** Frueherer Kanal (Wichtigkeit niedrig: auf Samsung eingeklappt unter "Stumm"), wird entfernt. */
	private static final String KANAL_ALT = "rosenweg_anmeldung";
	private static final int ROT = 0xFFD93025;
	private static final int NR = 4303;
	private static final long ABFRAGE_MS = 30000;
	static final String AKTION_ABMELDEN = "ch.rosenweg4303.telefon.ABMELDEN";

	private final Handler handler = new Handler(Looper.getMainLooper());
	private boolean aktiv;
	private int fehlerInFolge;

	@Override
	public IBinder onBind(Intent i) {
		return null;
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		zeigeBenachrichtigung();
		Wache.starten(this);
		AbmeldenSymbol.setzen(this, true);   // App-Symbol "Abmelden", solange jemand angemeldet ist
		if (intent != null && AKTION_ABMELDEN.equals(intent.getAction())) {
			// Erst die Anlage, dann loeschen: das zeigt und erledigt AbmeldenActivity
			try {
				AbmeldenActivity.starten(this);
			} catch (Exception e) {
				Log.w(TAG, "Abmelden-Bildschirm: " + e);
			}
			return START_STICKY;
		}
		if (!aktiv) {
			aktiv = true;
			handler.postDelayed(takt, ABFRAGE_MS);
		}
		return START_STICKY;
	}

	@Override
	public void onDestroy() {
		aktiv = false;
		handler.removeCallbacks(takt);
		super.onDestroy();
	}

	private final Runnable takt = new Runnable() {
		@Override
		public void run() {
			if (!aktiv) return;
			new Thread(AnmeldeDienst.this::pruefen).start();
			handler.postDelayed(this, ABFRAGE_MS);
		}
	};

	private void pruefen() {
		// Abmelde-Schirm verlassen, ohne abzubrechen (auch Prozess beendet): WLAN vom Abmelden weg
		if (Anlage.angemeldet(this) && AbmeldenActivity.verlassen()) WlanPerson.voruebergehendEntfernen(this);
		try {
			JSONObject s = Anlage.status(this);
			fehlerInFolge = 0;
			if (!s.optBoolean("angemeldet", false)) {
				// Im Browser oder Admin abgemeldet: echtes Abmelden -> aufraeumen.
				Aufraeumen.gemeinsamenSpeicherLeeren(this);
				handler.post(() -> Sperre.sperren(this));
			} else {
				// Freigaben koennen sich im Admin geaendert haben: neu anwenden.
				org.json.JSONArray apps = s.optJSONArray("apps");
				if (apps != null && !apps.toString().equals(Katalog.freigegeben(this).toString())) {
					handler.post(() -> Katalog.freigeben(this, apps));
				}
				handler.post(this::zeigeBenachrichtigung);  // Name koennte gewechselt haben
				// Launcher von aussen ersetzt (adb install -r, Updater der Anlage): HOME wieder setzen
				handler.post(() -> Sperre.launcherSichern(this));
				Katalog.vielleichtAbgleichen(this, false);
			}
		} catch (Anlage.AnlageFehler e) {
			// 401: Geraet nicht mehr als geteilt gefuehrt -> sperren und aufraeumen.
			if (e.status == 401) {
				Aufraeumen.gemeinsamenSpeicherLeeren(this);
				handler.post(() -> Sperre.sperren(this));
			}
		} catch (Exception e) {
			// Netz weg: angemeldet bleiben (nur manuelle Abmeldung). Nur loggen.
			fehlerInFolge++;
			Log.w(TAG, "Status nicht erreichbar (" + fehlerInFolge + "x): " + e);
		}
	}

	/**
	 * Nach dem Abmelden von Hand, erst wenn die Anlage es bestaetigt hat (AbmeldenActivity):
	 * gemeinsamen Speicher leeren und sperren. Der Sperrbildschirm prueft danach jeden Schritt.
	 */
	static void nachAbmeldung(Context c) {
		Context app = c.getApplicationContext();
		Aufraeumen.gemeinsamenSpeicherLeeren(app);
		Sperre.abmeldungVormerken(app, true);
		new Handler(Looper.getMainLooper()).post(() -> Sperre.sperren(app));
	}

	private void zeigeBenachrichtigung() {
		NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
		if (Build.VERSION.SDK_INT >= 26 && nm != null) {
			// Normale Wichtigkeit, damit sie nicht unter "Stumm" landet - aber ohne Ton und Vibration
			NotificationChannel k = new NotificationChannel(KANAL, "Abmelden", NotificationManager.IMPORTANCE_DEFAULT);
			k.setDescription("Solange jemand angemeldet ist: Name und Knopf zum Abmelden");
			k.setShowBadge(false);
			k.setSound(null, null);
			k.enableVibration(false);
			k.enableLights(false);
			k.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
			nm.createNotificationChannel(k);
			nm.deleteNotificationChannel(KANAL_ALT);
		}
		// Direkt den Abmelde-Bildschirm (zeigt sich ueber dem Android-Sperrbildschirm, showWhenLocked):
		// ein Dienst duerfte ab Android 12 aus einer Benachrichtigung kein Fenster mehr oeffnen
		Intent ab = new Intent(this, AbmeldenActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
				| Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
		int pf = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
		PendingIntent abPi = PendingIntent.getActivity(this, 1, ab, pf);

		String name = Anlage.name(this);
		Notification.Builder b = Build.VERSION.SDK_INT >= 26
				? new Notification.Builder(this, KANAL) : new Notification.Builder(this);
		Notification.Action.Builder knopf = new Notification.Action.Builder(null, "Abmelden", abPi);
		// Vom Sperrbildschirm ohne PIN: Abmelden gibt nichts preis, es schliesst nur die Sitzung
		if (Build.VERSION.SDK_INT >= 31) knopf.setAuthenticationRequired(false);
		b.setSmallIcon(R.drawable.ic_abmelden_24)
				.setContentTitle("Angemeldet: " + (name.isEmpty() ? "…" : name))
				.setContentText("Fertig? Bitte abmelden · "
						+ (Anlage.nummer(this).isEmpty() ? "" : "Tel. " + Anlage.nummer(this) + " · ")
						+ "Gerät " + Anlage.nebenstelle(this))
				.setOngoing(true)
				.setShowWhen(false)
				.setVisibility(Notification.VISIBILITY_PUBLIC)
				.setCategory(Notification.CATEGORY_STATUS)
				.setPriority(Notification.PRIORITY_HIGH)   // vor Android 8: zuoberst
				.addAction(knopf.build());
		if (Build.VERSION.SDK_INT >= 21) b.setColor(ROT);
		// Eingefaerbt (nur Vordergrund-Dienste, ab Android 8): faellt auf und steht oben
		if (Build.VERSION.SDK_INT >= 26) b.setColorized(true);
		Notification n = b.build();
		if (Build.VERSION.SDK_INT >= 34) {
			startForeground(NR, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
		} else {
			startForeground(NR, n);
		}
	}
}
