/*
 * Copyright (C) 2009 The Sipdroid Open Source Project
 * 
 * This file is part of Sipdroid (http://www.sipdroid.org)
 * 
 * Sipdroid is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This source code is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this source code; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 */

package org.sipdroid.sipua.ui;

import static android.app.PendingIntent.FLAG_IMMUTABLE;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences.Editor;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.net.NetworkInfo.DetailedState;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Message;
import android.os.PowerManager;
import android.os.StrictMode;
import android.os.SystemClock;
import android.os.Vibrator;
import android.preference.PreferenceManager;
import android.provider.Settings;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.Log;
import android.widget.RemoteViews;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;

import org.sipdroid.media.Bluetooth;
import org.sipdroid.media.RtpStreamReceiver;
import org.sipdroid.media.RtpStreamSender;
import org.sipdroid.sipua.*;
import org.zoolu.sip.provider.SipProvider;

	public class Receiver extends BroadcastReceiver {

		final static String ACTION_PHONE_STATE_CHANGED = "android.intent.action.PHONE_STATE";
		final static String ACTION_SIGNAL_STRENGTH_CHANGED = "android.intent.action.SIG_STR";
		final static String ACTION_DATA_STATE_CHANGED = "android.intent.action.ANY_DATA_STATE";
		final static String ACTION_DOCK_EVENT = "android.intent.action.DOCK_EVENT";
		final static String EXTRA_DOCK_STATE = "android.intent.extra.DOCK_STATE";
		final static String ACTION_SCO_AUDIO_STATE_CHANGED = "android.media.SCO_AUDIO_STATE_CHANGED";
		final static String EXTRA_SCO_AUDIO_STATE = "android.media.extra.SCO_AUDIO_STATE";
		final static String PAUSE_ACTION = "com.android.music.musicservicecommand.pause";
		final static String TOGGLEPAUSE_ACTION = "com.android.music.musicservicecommand.togglepause";
		final static String ACTION_DEVICE_IDLE = "com.android.server.WifiManager.action.DEVICE_IDLE";
		final static String ACTION_VPN_CONNECTIVITY = "vpn.connectivity";
		final static String ACTION_EXTERNAL_APPLICATIONS_AVAILABLE = "android.intent.action.EXTERNAL_APPLICATIONS_AVAILABLE";
		final static String ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE = "android.intent.action.EXTERNAL_APPLICATIONS_UNAVAILABLE";
		final static String METADATA_DOCK_HOME = "android.dock_home";
		final static String CATEGORY_DESK_DOCK = "android.intent.category.DESK_DOCK";
		final static String CATEGORY_CAR_DOCK = "android.intent.category.CAR_DOCK";
		final static int EXTRA_DOCK_STATE_DESK = 1;
		final static int EXTRA_DOCK_STATE_CAR = 2;
		
		public final static int MWI_NOTIFICATION = 1;
		public final static int CALL_NOTIFICATION = 2;
		public final static int MISSED_CALL_NOTIFICATION = 3;
		public final static int AUTO_ANSWER_NOTIFICATION = 4;
		public final static int REGISTER_NOTIFICATION = 5;
		public final static int REGISTER_NOTIFICATION_0 = 7;
		
		final static int MSG_HOLD = 1;
		final static int MSG_HANGUP = 2;
		
		final static long[] vibratePattern = {0,1000,1000};
		
		public static int docked = -1,headset = -1,bluetooth = -1;
		public static SipdroidEngine mSipdroidEngine;
		
		public static Context mContext;
		public static Service sContext;
		public static SipConnection activeConnection;
		/** Rosenweg: Anzeigename aus dem From-Header des laufenden eingehenden Anrufs. */
		public static String incomingDisplayName = null;
		/** Rosenweg: Name des Anrufkontos in der Telefon-App. */
		public static final String ACCOUNT_LABEL = "Rosenweg";
		public static android.telecom.PhoneAccountHandle phoneAccountHandle = null;
		public static String telecomSetupError = null;

		public static void initTelecom(Context context) {
			if (android.os.Build.VERSION.SDK_INT >= 26) {
				try {
					android.telecom.TelecomManager telecomManager = (android.telecom.TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
					android.content.ComponentName componentName = new android.content.ComponentName(context, SipConnectionService.class);
					
					try {
						telecomManager.unregisterPhoneAccount(new android.telecom.PhoneAccountHandle(componentName, "SipdroidAccount"));
					} catch (Exception ignored) {}

					phoneAccountHandle = new android.telecom.PhoneAccountHandle(componentName, "SipdroidCallProvider");
					updatePhoneAccount(context);
				} catch (Throwable e) {
					telecomSetupError = android.util.Log.getStackTraceString(e);
					android.util.Log.e("SipUA", "initTelecom ERROR: " + telecomSetupError, e);
					phoneAccountHandle = null;
				}
			}
		}

		public static synchronized void updatePhoneAccount(Context context) {
			if (android.os.Build.VERSION.SDK_INT < 26 || context == null) {
				return;
			}
			if (phoneAccountHandle == null) {
				initTelecom(context);
				if (phoneAccountHandle == null) {
					return;
				}
			}
			try {
				android.telecom.TelecomManager tm = (android.telecom.TelecomManager) context.getSystemService(Context.TELECOM_SERVICE);
				if (tm == null) {
					return;
				}
				
				boolean isAnyRegistered = false;
				if (mSipdroidEngine != null) {
					for (int i = 0; i < org.sipdroid.sipua.SipdroidEngine.LINES; i++) {
						if (mSipdroidEngine.isRegistered(i)) {
							isAnyRegistered = true;
							break;
						}
					}
				}
				
				String callerId = getActiveCallerId(context);
				String shortDesc;
				if (callerId != null && !callerId.isEmpty() && !callerId.equals("Android SIP Calls")) {
					shortDesc = ACCOUNT_LABEL + " · " + callerId + (isAnyRegistered ? "" : " (Offline)");
				} else {
					shortDesc = isAnyRegistered ? ACCOUNT_LABEL : ACCOUNT_LABEL + " (Offline)";
				}
				
				android.telecom.PhoneAccount.Builder builder = android.telecom.PhoneAccount.builder(phoneAccountHandle, ACCOUNT_LABEL)
						.setShortDescription(shortDesc)
						.addSupportedUriScheme("sip")
						.addSupportedUriScheme("sipdroid")
						.addSupportedUriScheme("tel")
						.setIcon(android.graphics.drawable.Icon.createWithResource(context, org.sipdroid.sipua.R.mipmap.ic_launcher));
				
				if (isAnyRegistered) {
					builder.setCapabilities(android.telecom.PhoneAccount.CAPABILITY_CALL_PROVIDER);
				} else {
					builder.setCapabilities(0);
				}
				
				tm.registerPhoneAccount(builder.build());
				Log.i("SipUA", "Updated PhoneAccount: Android SIP (" + shortDesc + ") [capabilities=" + (isAnyRegistered ? "CALL_PROVIDER" : "0") + "]");
			} catch (Throwable e) {
				Log.e("SipUA", "Failed to update PhoneAccount: " + e.getMessage(), e);
			}
		}

		public static int call_state;
		public static int call_end_reason = -1;
		
		public static String pstn_state;
		public static long pstn_time;
		public static String MWI_account;
		private static String laststate,lastnumber;	
		
		@TargetApi(26)
		public static synchronized SipdroidEngine engine(Context context) {
			if (context != null) {
				mContext = context.getApplicationContext();
			}
			initTelecom(mContext != null ? mContext : context);
			if (mSipdroidEngine == null) {
				if (android.os.Build.VERSION.SDK_INT > 9) {
					android.os.StrictMode.setThreadPolicy(new android.os.StrictMode.ThreadPolicy.Builder().permitAll().build());
				}
				mSipdroidEngine = new SipdroidEngine();
				mSipdroidEngine.StartEngine();
				if (Integer.parseInt(Build.VERSION.SDK) >= 8)
					Bluetooth.init();
			} else
				mSipdroidEngine.CheckEngine();
			try {
				context.startService(new Intent(context, RegisterService.class));
			} catch (Exception e) {
				if (!Sipdroid.release) e.printStackTrace();
			}
        	
			return mSipdroidEngine;
		}
		
		public static Ringtone oRingtone;
		static PowerManager.WakeLock wl;
				
		public static void stopRingtone() {
			if (v != null)
				v.cancel();
			if (Receiver.oRingtone != null) {
				Ringtone ringtone = Receiver.oRingtone;
				oRingtone = null;
				ringtone.stop();
			}
		}
		
		static android.os.Vibrator v;
		
		public static void onState(int state,String caller) {
			if (call_state != state) {
				if (state != UserAgent.UA_STATE_IDLE)
					call_end_reason = -1;
				call_state = state;
				switch(call_state)
				{
				case UserAgent.UA_STATE_INCOMING_CALL:
					startCallForeground();
					RtpStreamReceiver.good = RtpStreamReceiver.lost = RtpStreamReceiver.loss = RtpStreamReceiver.late = 0;
					RtpStreamReceiver.speakermode = speakermode();
					bluetooth = -1;
					String text = caller.toString();
					if (text.indexOf("<sip:") >= 0 && text.indexOf("@") >= 0)
						text = text.substring(text.indexOf("<sip:")+5,text.indexOf("@"));
					String text2 = caller.toString();
					if (text2.indexOf("\"") >= 0)
						text2 = text2.substring(text2.indexOf("\"")+1,text2.lastIndexOf("\""));
					broadcastCallStateChanged("RINGING", caller);
					// Rosenweg: Wartungsanruf (2098) - lautlos ablehnen und den Status holen
					// (zentral eingeschaltetes "Debugging ueber WLAN")
					if (org.sipdroid.sipua.rosenweg.Suchen.istWartung(text)) {
						final Context wc = mContext.getApplicationContext();
						new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> engine(wc).rejectcall());
						new Thread(() -> {
							try { org.sipdroid.sipua.rosenweg.Anlage.status(wc); }
							catch (Exception e) { android.util.Log.w("RosenwegWlanDebug", "Status nach Wartungsanruf: " + e); }
						}, "Wartung").start();
						break;
					}
					// Rosenweg: Suchanruf der Anlage (2099) klingelt mit voller Lautstaerke
					if (org.sipdroid.sipua.rosenweg.Suchen.istSuchanruf(text)) {
						// Suchanruf: eigenes Vollbild "Telefon gesucht" mit "Gefunden" statt der
						// normalen Anrufanzeige (kein Annehmen/Ablehnen), laut auch bei stumm.
						org.sipdroid.sipua.rosenweg.Suchen.laut(mContext);
						break;
					}
					// Rosenweg: abgemeldet gibt es keine Telefon-App (nicht im Sperrmodus erlaubt,
					// Anrufliste gehoert der Person) - normale Anrufe an die Nebenstelle ablehnen.
					if (!org.sipdroid.sipua.rosenweg.Anlage.angemeldet(mContext)
							&& org.sipdroid.sipua.rosenweg.Anlage.eingerichtet(mContext)) {
						android.util.Log.i("RosenwegSperre", "Anruf abgelehnt: niemand angemeldet");
						new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> engine(mContext).rejectcall());
						break;
					}
					// Rosenweg: den Anzeigenamen nicht wegwerfen. Die Anlage setzt dort
					// den Namen aus dem Rosenweg-Verzeichnis (CNAM); ohne ihn zeigte die
					// Telefon-App nur die Nummer.
					incomingDisplayName = (text2 != null && caller.indexOf("\"") >= 0
							&& text2.trim().length() > 0) ? text2.trim() : null;
//			        mContext.sendBroadcast(new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS));
					String cleanAddress = caller;
					if (cleanAddress != null) {
						if (cleanAddress.contains("<sip:")) {
							cleanAddress = cleanAddress.substring(cleanAddress.indexOf("<sip:") + 5);
							if (cleanAddress.contains(">")) {
								cleanAddress = cleanAddress.substring(0, cleanAddress.indexOf(">"));
							}
						} else if (cleanAddress.startsWith("sip:")) {
							cleanAddress = cleanAddress.substring(4);
						}
						
						if (cleanAddress.contains(";")) {
							cleanAddress = cleanAddress.substring(0, cleanAddress.indexOf(";"));
						}
						if (cleanAddress.contains("@")) {
							cleanAddress = cleanAddress.substring(0, cleanAddress.indexOf("@"));
						}
					}
					
					if (android.os.Build.VERSION.SDK_INT >= 26 && phoneAccountHandle != null) {
						android.telecom.TelecomManager tm = (android.telecom.TelecomManager) mContext.getSystemService(Context.TELECOM_SERVICE);
						android.os.Bundle extras = new android.os.Bundle();
						android.net.Uri uri;
						if (cleanAddress != null && cleanAddress.matches("^[+0-9]+$")) {
							uri = android.net.Uri.fromParts("tel", cleanAddress, null);
						} else {
							uri = android.net.Uri.fromParts("sip", cleanAddress != null ? cleanAddress : caller, null);
						}
						extras.putParcelable(android.telecom.TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, uri);
						try {
							tm.addNewIncomingCall(phoneAccountHandle, extras);
						} catch (SecurityException e) {
							e.printStackTrace();
						}
					}
					break;
				case UserAgent.UA_STATE_OUTGOING_CALL:
					startCallForeground();
					RtpStreamReceiver.good = RtpStreamReceiver.lost = RtpStreamReceiver.loss = RtpStreamReceiver.late = 0;
					RtpStreamReceiver.speakermode = speakermode();
					bluetooth = -1;
					onText(MISSED_CALL_NOTIFICATION, null, 0,0);
					broadcastCallStateChanged("OFFHOOK", caller);
					if (android.os.Build.VERSION.SDK_INT >= 26 && phoneAccountHandle != null && activeConnection == null) {
						android.telecom.TelecomManager tm = (android.telecom.TelecomManager) mContext.getSystemService(Context.TELECOM_SERVICE);
						android.os.Bundle extras = new android.os.Bundle();
						extras.putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, phoneAccountHandle);
						try {
							tm.placeCall(android.net.Uri.fromParts("sip", caller, null), extras);
						} catch (SecurityException e) {
							e.printStackTrace();
						}
					}
		        	
					break;
				case UserAgent.UA_STATE_IDLE:
					stopCallForeground();
					org.sipdroid.sipua.rosenweg.Suchen.zurueck(mContext);
					broadcastCallStateChanged("IDLE", null);
					onText(CALL_NOTIFICATION, null, 0,0);
					if (activeConnection != null) {
						activeConnection.setDisconnected(new android.telecom.DisconnectCause(android.telecom.DisconnectCause.LOCAL));
						activeConnection.destroy();
						activeConnection = null;
					}
					RtpStreamReceiver.speakermode = -1;
					RtpStreamReceiver.restoreMode();
					engine(mContext).listen();
					break;
				case UserAgent.UA_STATE_INCALL:
					startCallForeground();
					if (RtpStreamReceiver.speakermode == -1) {
						RtpStreamReceiver.speakermode = speakermode();
					}
					broadcastCallStateChanged("OFFHOOK", null);
					
					progress();
					if (activeConnection != null) {
						activeConnection.setActive();
					}
					break;
				case UserAgent.UA_STATE_HOLD:
					onText(CALL_NOTIFICATION, mContext.getString(R.string.card_title_on_hold), R.drawable.ic_call_hold_24,0);
					if (activeConnection != null) {
						activeConnection.setOnHold();
					}
					break;
				}
				if (activeConnection != null) {
					activeConnection.setRingbackRequested(false);
				} else {
					RtpStreamReceiver.ringback(false);
				}
			}
		}
		
		static int notifications[] = new int[REGISTER_NOTIFICATION+2];

		public static int alloc(int i)
		{
			int x;
			
			if (notifications[i] != 0)
				return notifications[i];
			if (notifications[5] == REGISTER_NOTIFICATION || notifications[6] == REGISTER_NOTIFICATION)
				x = REGISTER_NOTIFICATION+1;
			else
				x = REGISTER_NOTIFICATION;
			return notifications[i] = x;
		}
		
		public static int free(int i)
		{
			int ret = notifications[i];
			
			notifications[i] = 0;
			return ret;
		}
		
		static String cache_text;
		static int cache_res;
		
		@SuppressLint("NewApi")
		@TargetApi(26)
		public static void onText(int type, String text, int mInCallResId, long base) {
			// All UI notifications disabled in v1.3 as requested by user
			if (type >= REGISTER_NOTIFICATION_0 && type <= REGISTER_NOTIFICATION + org.sipdroid.sipua.SipdroidEngine.LINES) {
				if (mContext != null) {
					updatePhoneAccount(mContext);
				}
				org.sipdroid.sipua.ui.Settings.notifyRegistrationChanged();
			}
		}
		
		static void updateAutoAnswer() {
			if (PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_AUTO_ONDEMAND, org.sipdroid.sipua.ui.Settings.DEFAULT_AUTO_ONDEMAND) &&
				Sipdroid.on(mContext)) {
				if (PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_AUTO_DEMAND, org.sipdroid.sipua.ui.Settings.DEFAULT_AUTO_DEMAND))
					updateAutoAnswer(1);
				else
					updateAutoAnswer(0);
			} else
				updateAutoAnswer(-1);
		}
		
		private static int autoAnswerState = -1;
		
		static void updateAutoAnswer(int status) {
			if (status != autoAnswerState) {
				switch (autoAnswerState = status) {
				case 0:
					Receiver.onText(Receiver.AUTO_ANSWER_NOTIFICATION,mContext.getString(R.string.auto_disabled),R.drawable.auto_answer_disabled,0);
					break;
				case 1:
					Receiver.onText(Receiver.AUTO_ANSWER_NOTIFICATION,mContext.getString(R.string.auto_enabled),R.drawable.auto_answer,0);
					break;
				case -1:
					Receiver.onText(Receiver.AUTO_ANSWER_NOTIFICATION, null, 0, 0);
					break;
				}
			}
		}
		
		public static void startCallForeground() {
			if (mContext == null) return;
			try {
				if (sContext == null) {
					mContext.startService(new Intent(mContext, RegisterService.class));
				}
				if (sContext != null) {
					NotificationManager nm = (NotificationManager) mContext.getSystemService(Context.NOTIFICATION_SERVICE);
					if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						NotificationChannel chan = new NotificationChannel("call_service", "Active Call", NotificationManager.IMPORTANCE_LOW);
						nm.createNotificationChannel(chan);
					}
					Notification notification = new NotificationCompat.Builder(mContext, "call_service")
							.setSmallIcon(R.mipmap.ic_launcher)
							.setContentTitle("Android SIP")
							.setContentText("Call in progress")
							.setPriority(NotificationCompat.PRIORITY_LOW)
							.build();
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
						sContext.startForeground(CALL_NOTIFICATION, notification, 
								ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE | ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL);
					} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
						sContext.startForeground(CALL_NOTIFICATION, notification, 
								ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
					} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
						sContext.startForeground(CALL_NOTIFICATION, notification);
					}
					Log.i("SipUA", "startCallForeground succeeded");
				}
			} catch (Throwable t) {
				Log.e("SipUA", "startCallForeground failed: " + t.getMessage(), t);
			}
		}

		public static void stopCallForeground() {
			try {
				if (sContext != null) {
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
						sContext.stopForeground(Service.STOP_FOREGROUND_REMOVE);
					} else {
						sContext.stopForeground(true);
					}
					Log.i("SipUA", "stopCallForeground succeeded");
				}
			} catch (Throwable t) {
				Log.e("SipUA", "stopCallForeground failed: " + t.getMessage(), t);
			}
		}

		public static void registered() {
			org.sipdroid.sipua.ui.Settings.notifyRegistrationChanged();
			if (mContext != null) {
				updatePhoneAccount(mContext);
			}
		}
		
		public static void url(final String opt) {
	        (new Thread() {
				public void run() {
					try {
				        URL url = new URL(PreferenceManager.getDefaultSharedPreferences(mContext).getString(org.sipdroid.sipua.ui.Settings.PREF_POSURL, org.sipdroid.sipua.ui.Settings.DEFAULT_POSURL)+
				        		"?"+opt);
				        BufferedReader in;
				        URLConnection connection = url.openConnection();
				        connection.setRequestProperty("Accept", "text/html");
				        in = new BufferedReader(new InputStreamReader(connection.getInputStream()));
				        in.close();
					} catch (IOException e) {
						if (!Sipdroid.release) e.printStackTrace();
					}

				}
			}).start();   
		}
		
		static boolean was_playing;
		
		static void broadcastCallStateChanged(String state,String number) {
			laststate = state;
			lastnumber = number;
		}
		
		@TargetApi(23)
		public static void alarm(int renew_time,Class <?>cls) {
       		if (!Sipdroid.release) Log.i("SipUA:","alarm "+renew_time);
	        Intent intent = new Intent(mContext, cls);
			int flags = 0;
			if (Build.VERSION.SDK_INT >= 31)
				flags |= FLAG_IMMUTABLE;
	        PendingIntent sender = PendingIntent.getBroadcast(mContext,
	                0, intent, flags);
			AlarmManager am = (AlarmManager)mContext.getSystemService(Context.ALARM_SERVICE);
			am.cancel(sender);
			if (renew_time > 0) {
				if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
					if (am.canScheduleExactAlarms())
						am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + renew_time * 1000, sender);
					else
						am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + renew_time * 1000, sender);
				} else
					if (Build.VERSION.SDK_INT >= 23)
						am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime()+renew_time*1000, sender);
					else
						am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime()+renew_time*1000, sender);
			}
		}
		
		public static long expire_time;
		
		public static synchronized void reRegister(int renew_time) {
			if (renew_time <= 0)
				expire_time = 0;
			else {
				expire_time = renew_time*1000 + SystemClock.elapsedRealtime();
			}
	       	alarm(renew_time > 15 ? renew_time-15 : renew_time, OneShotAlarm.class);
		}

		static Intent createIntent(Class<?>cls) {
        	Intent startActivity = new Intent();
        	startActivity.setClass(mContext,cls);
    	    startActivity.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    	    return startActivity;
		}
		
		public static Intent createCallLogIntent() {
	        Intent intent = new Intent(Intent.ACTION_VIEW, null);
	        intent.setType("vnd.android.cursor.dir/calls");
	        return intent;
		}
		
		static Intent createHomeDockIntent() {
	        Intent intent = new Intent(Intent.ACTION_MAIN, null);
	        if (docked == EXTRA_DOCK_STATE_CAR) {
		        intent.addCategory(CATEGORY_CAR_DOCK);
	        } else if (docked == EXTRA_DOCK_STATE_DESK) {
		        intent.addCategory(CATEGORY_DESK_DOCK);
	        } else {
	            return null;
	        }
	        
	        ActivityInfo ai = intent.resolveActivityInfo(
	                mContext.getPackageManager(), PackageManager.GET_META_DATA);
	        if (ai == null) {
	            return null;
	        }
	        
	        if (ai.metaData != null && ai.metaData.getBoolean(METADATA_DOCK_HOME)) {
	            intent.setClassName(ai.packageName, ai.name);
	            return intent;
	        }
	        
	        return null;
	    }
	    
	    public static Intent createHomeIntent() {
	        Intent intent = createHomeDockIntent();
	        if (intent != null) {
	            try {
	                return intent;
	            } catch (ActivityNotFoundException e) {
	            }
	        }
	        intent = new Intent(Intent.ACTION_MAIN, null);
	        intent.addCategory(Intent.CATEGORY_HOME);
	        return intent;
	    }

	    static Intent createMWIIntent() {
			Intent intent;

			if (MWI_account != null)
				intent = new Intent(Intent.ACTION_CALL, Uri.parse(MWI_account.replaceFirst("sip:","sipdroid:")));
			else
				intent = new Intent(Intent.ACTION_DIAL);
			return intent;
		}
		


		public static void progress() {
			// Removed legacy progress notifications. Telecom handles active call notifications natively.
			RtpStreamSender.changed = true;
		}

		public static boolean on_wlan;
		
		static boolean on_vpn() {
			return PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_ON_VPN, org.sipdroid.sipua.ui.Settings.DEFAULT_ON_VPN);
		}
		
		static void on_vpn(boolean enable) {
    		Editor edit = PreferenceManager.getDefaultSharedPreferences(Receiver.mContext).edit();
    		
    		edit.putBoolean(org.sipdroid.sipua.ui.Settings.PREF_ON_VPN,enable);
    		edit.commit();
		}
		
		/**
		 * Rosenweg: der eigene Tunnel ins Haus (rosenweg/Vpn) ist auf- oder zugegangen. Wie der
		 * Empfang von ACTION_VPN_CONNECTIVITY unten: Verbindungen neu aufbauen und neu anmelden
		 * (im Mobilfunk meldet sich das Telefon nur mit VPN an, isFastGSM).
		 */
		public static void vpnGeaendert(Context context, boolean an) {
			try {
				if (mContext == null) mContext = context.getApplicationContext();
				if (on_vpn() == an) return;
				on_vpn(an);
				for (SipProvider sip_provider : engine(context).sip_providers)
					if (sip_provider != null)
						sip_provider.haltConnections();
				engine(context).register();
			} catch (Exception e) {
				Log.w("SipUA", "vpnGeaendert: " + e);
			}
		}

		public static boolean isProfileEnabled(Context context, int i) {
			if (context == null) return false;
			String suffix = (i != 0 ? "" + i : "");
			return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
					org.sipdroid.sipua.ui.Settings.PREF_ENABLED + suffix, org.sipdroid.sipua.ui.Settings.DEFAULT_ENABLED);
		}

		@SuppressLint("MissingPermission")
		public static boolean isFast(int i) {
			if (mContext == null) return false;

			if (!isProfileEnabled(mContext, i)) {
				if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = false (profile disabled)");
				return false;
			}

			if (tm == null)
				tm = (TelephonyManager) mContext.getSystemService(Context.TELEPHONY_SERVICE);
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && tm != null) {
				try {
					handleNetworkTypeChange(tm.getDataNetworkType());
				} catch (Exception e) {}
			}
			if (PreferenceManager.getDefaultSharedPreferences(mContext).getString(org.sipdroid.sipua.ui.Settings.PREF_USERNAME+(i!=0?i:""),"").equals("") ||
        			PreferenceManager.getDefaultSharedPreferences(mContext).getString(org.sipdroid.sipua.ui.Settings.PREF_SERVER+(i!=0?i:""),"").equals("")) {
				if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = false (empty user/server)");
        		return false;
			}
			if (getRecentNetworkTypeChangesCount() > 3 &&
					PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_NOTRAIN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_NOTRAIN)) {
				if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = false (notrain)");
				return false;
			}

			ConnectivityManager cm = (ConnectivityManager) mContext.getSystemService(Context.CONNECTIVITY_SERVICE);
			if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
				Network activeNetwork = cm.getActiveNetwork();
				if (activeNetwork != null) {
					NetworkCapabilities caps = cm.getNetworkCapabilities(activeNetwork);
					if (caps != null) {
						// Rosenweg: Steht ein VPN (Tunnel ins Haus von Rosenweg Geraet), ist das aktive Netz
						// das VPN und traegt zusaetzlich WLAN oder Mobilfunk. Dann genuegt "VPN" - sonst
						// gaelte im Mobilfunk nur die Mobilfunk-Einstellung, die auf geteilten Telefonen aus ist.
						if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
								&& PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_VPN)) {
							on_wlan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
							if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = true (via ConnectivityManager VPN)");
							return true;
						}
						if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
							on_wlan = true;
							boolean res = !on_vpn() ?
								PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_WLAN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_WLAN) :
								PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_VPN);
							if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = " + res + " (via ConnectivityManager WLAN)");
							return res;
						} else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
							on_wlan = false;
							boolean res = isFastGSM(i);
							if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = " + res + " (via ConnectivityManager CELLULAR)");
							return res;
						} else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
							boolean res = PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_VPN);
							if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = " + res + " (via ConnectivityManager VPN)");
							return res;
						}
					}
				}
			}

        	WifiManager wm = (WifiManager) mContext.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        	WifiInfo wi = wm != null ? wm.getConnectionInfo() : null;
			if (wi != null) {
        		if (!Sipdroid.release) Log.i("SipUA", "isFastWifi() state=" + WifiInfo.getDetailedStateOf(wi.getSupplicantState())
        				+ " ip=" + wi.getIpAddress() + " netId=" + wi.getNetworkId());
	        	if ((wi.getIpAddress() != 0 || wi.getNetworkId() != -1) && (WifiInfo.getDetailedStateOf(wi.getSupplicantState()) == DetailedState.OBTAINING_IPADDR
	        			|| WifiInfo.getDetailedStateOf(wi.getSupplicantState()) == DetailedState.CONNECTED
	        			|| WifiInfo.getDetailedStateOf(wi.getSupplicantState()) == DetailedState.CONNECTING)) {
	        		on_wlan = true;
	        		boolean res = !on_vpn() ?
	        			PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_WLAN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_WLAN) :
	        			PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_VPN);
					if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = " + res + " (via WifiManager WLAN)");
					return res;
	        	}
        	}
        	on_wlan = false;
			boolean res = isFastGSM(i);
			if (!Sipdroid.release) Log.i("SipUA", "isFast(" + i + ") = " + res + " (via fallback GSM)");
			return res;
		}

		public static List<Long> changeTimestamps = new ArrayList<>();
		static int lastNetworkType;

		private static void handleNetworkTypeChange(int networkType) {
			if (networkType != lastNetworkType) {
				lastNetworkType = networkType;
				long now = System.currentTimeMillis();
				synchronized (changeTimestamps) {
					changeTimestamps.add(now);
					cleanupOldTimestamps();
				}
			}
		}

		public static int getRecentNetworkTypeChangesCount() {
			synchronized (changeTimestamps) {
				cleanupOldTimestamps();
				return changeTimestamps.size();
			}
		}

		@TargetApi(31)
		static void cleanupOldTimestamps() {
			if (android.os.Build.VERSION.SDK_INT >= 31) {
				long cutoff = System.currentTimeMillis() - 20 * 60 * 1000; /* 20 minutes */
				changeTimestamps.removeIf(ts -> ts < cutoff);
			}
		}

		static TelephonyManager tm;

		@TargetApi(24)
		static boolean isFastGSM(int i) {
        	int nt = 0;

        	if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M)
        		if (Receiver.mContext.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
        		        != PackageManager.PERMISSION_GRANTED) {
        		        nt = TelephonyManager.NETWORK_TYPE_LTE;
        		}
        	if (nt == 0) {
				try {
					if (android.os.Build.VERSION.SDK_INT >= 24 && tm != null)
						nt = tm.getDataNetworkType();
					else if (tm != null)
						nt = tm.getNetworkType();
				} catch (SecurityException e) {
					nt = TelephonyManager.NETWORK_TYPE_LTE;
				}
        	}
        	if (Sipdroid.market)
        		return false;
        	if (on_vpn() && (nt >= TelephonyManager.NETWORK_TYPE_UMTS))
        		return PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_VPN+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_VPN);
        	if (nt >= TelephonyManager.NETWORK_TYPE_LTE)
        		return PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_4G+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_4G);
        	if (nt == TelephonyManager.NETWORK_TYPE_UMTS)
       			return PreferenceManager.getDefaultSharedPreferences(mContext).getBoolean(org.sipdroid.sipua.ui.Settings.PREF_3G+(i!=0?i:""), org.sipdroid.sipua.ui.Settings.DEFAULT_3G);
        	return false;
		}
		
		public static int speakermode() {
        		if (docked > 0 && headset <= 0)
    				return AudioManager.MODE_NORMAL;
        		else
        			return AudioManager.MODE_IN_COMMUNICATION;
		}
		
	    static Handler mHandler = new Handler() {
	    	public void handleMessage(Message msg) {
	    		switch (msg.what) {
	    		case MSG_HOLD:
	    			engine(mContext).togglehold();
	    			break;
	    		case MSG_HANGUP:
	    			engine(mContext).rejectcall();
	    			break;
	    		}
	    	}
	    };

		public static int last_bluetooth_state,last2_bluetooth_state;
		public static long last_bluetooth_time;

	    @Override
		public void onReceive(Context context, Intent intent) {
	        String intentAction = intent.getAction();
	        
	        if (!Sipdroid.on(context)) return;
        	if (!Sipdroid.release) Log.i("SipUA:",intentAction);
        	if (mContext == null) mContext = context;
	        if (intentAction.equals(Intent.ACTION_BOOT_COMPLETED)){
	        	on_vpn(false);
				engine(context).register();
	        } else
		    if (intentAction.equals(ConnectivityManager.CONNECTIVITY_ACTION) ||
		    		intentAction.equals(ACTION_EXTERNAL_APPLICATIONS_AVAILABLE) ||
		    		intentAction.equals(ACTION_EXTERNAL_APPLICATIONS_UNAVAILABLE) ||
		    		intentAction.equals(Intent.ACTION_PACKAGE_REPLACED)) {
		    	engine(context).register();
			} else
			if (intentAction.equals(ACTION_VPN_CONNECTIVITY) && intent.hasExtra("connection_state")) {
				String state = intent.getSerializableExtra("connection_state").toString();
				if (state != null && on_vpn() != state.equals("CONNECTED")) {
					on_vpn(state.equals("CONNECTED"));
					for (SipProvider sip_provider : engine(context).sip_providers)
						if (sip_provider != null)
							sip_provider.haltConnections();
					engine(context).register();
				}
			} else
	        if (intentAction.equals(ACTION_DATA_STATE_CHANGED)) {
	        	engine(context).registerMore();
			} else
	        if (intentAction.equals(ACTION_DOCK_EVENT)) {
	        	docked = intent.getIntExtra(EXTRA_DOCK_STATE, -1) & 7;
	        	if (call_state == UserAgent.UA_STATE_INCALL)
	        		engine(mContext).speaker(speakermode());
	        } else
	        if (intentAction.equals(ACTION_SCO_AUDIO_STATE_CHANGED)) {
	        	bluetooth = intent.getIntExtra(EXTRA_SCO_AUDIO_STATE, -1);
				if (bluetooth > 0 && last_bluetooth_state == 0 && last2_bluetooth_state > 0 &&
					System.currentTimeMillis()-last_bluetooth_time > 4000) {
					// headset button pressed
					switch (Receiver.call_state) {
						case UserAgent.UA_STATE_INCOMING_CALL:
							engine(Receiver.mContext).answercall();
							break;
						case UserAgent.UA_STATE_HOLD:
						case UserAgent.UA_STATE_OUTGOING_CALL:
						case UserAgent.UA_STATE_INCALL:
							engine(Receiver.mContext).rejectcall();
							break;
					}
				}
				if (bluetooth == 0 && last_bluetooth_state > 0 && System.currentTimeMillis()-last_bluetooth_time < 4000) { // quick transition from 1 to 0
					// headset not in use
					RtpStreamReceiver.enableBluetooth(false);
				}
				last2_bluetooth_state = last_bluetooth_state;
				last_bluetooth_state = bluetooth;
	        	progress();
	        	RtpStreamSender.changed = true;
	        } else
		    if (intentAction.equals(Intent.ACTION_HEADSET_PLUG)) {
		        headset = intent.getIntExtra("state", -1);
	        	if (call_state == UserAgent.UA_STATE_INCALL)
	        		engine(mContext).speaker(speakermode());
	        } else
	        if (intentAction.equals(Intent.ACTION_SCREEN_OFF)) {
	        	if (SipdroidEngine.pwl != null)
	        		for (PowerManager.WakeLock pwl : SipdroidEngine.pwl)
	        			if (pwl != null && pwl.isHeld()) {
			        		pwl.release();
			        		pwl.acquire();
	        			}
	        }
		}   

		public static String getActiveCallerId(Context context) {
			// Rosenweg: am geteilten Telefon steht der Name der angemeldeten Person
			// im Anrufkonto ("Rosenweg · Name").
			if (org.sipdroid.sipua.rosenweg.Anlage.angemeldet(context)) {
				String rwName = org.sipdroid.sipua.rosenweg.Anlage.name(context);
				if (rwName != null && !rwName.isEmpty()) return rwName;
			}
			org.sipdroid.sipua.SipdroidEngine engine = Receiver.mSipdroidEngine;
			if (engine != null && engine.ras != null) {
				for (int i=0; i<engine.ras.length; i++) {
					if (engine.ras[i] != null && engine.ras[i].isRegistered()) {
						String suffix = (i == 0) ? "" : String.valueOf(i);
						String callerId = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_FROMUSER + suffix, "");
						if (callerId == null || callerId.trim().isEmpty()) {
							callerId = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_USERNAME + suffix, "");
						}
						if (callerId != null && !callerId.trim().isEmpty()) {
							callerId = callerId.trim();
							if (callerId.contains("@")) callerId = callerId.substring(0, callerId.indexOf("@"));
							return callerId;
						}
					}
				}
			}
			for (int i=0; i<org.sipdroid.sipua.SipdroidEngine.LINES; i++) {
				if (!isProfileEnabled(context, i)) continue;
				String suffix = (i == 0) ? "" : String.valueOf(i);
				String callerId = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_FROMUSER + suffix, "");
				if (callerId == null || callerId.trim().isEmpty()) {
					callerId = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_USERNAME + suffix, "");
				}
				String server = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_SERVER + suffix, "");
				String domain = android.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(org.sipdroid.sipua.ui.Settings.PREF_DOMAIN + suffix, "");
				boolean hasRealm = (server != null && !server.trim().isEmpty()) || (domain != null && !domain.trim().isEmpty());
				if (callerId != null && !callerId.trim().isEmpty() && hasRealm) {
					callerId = callerId.trim();
					if (callerId.contains("@")) callerId = callerId.substring(0, callerId.indexOf("@"));
					return callerId;
				}
			}
			return "Android SIP Calls";
		}
}

