package com.shreyas.jarvis;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.Locale;

/** ASSISTANT_V3: "always listening" - while switched on (by voice: "always listen on"), JARVIS listens in the
 *  background for "Hey Jarvis" and opens the Ask JARVIS panel. A notification shows while it is on. */
public class WakeService extends Service {
    static final String CH = "jarvis_listen";
    final Handler h = new Handler(Looper.getMainLooper());
    SpeechRecognizer sr;
    AudioManager audio;
    boolean running = false;
    long pausedUntil = 0;

    static boolean isOn(Context c) { return c.getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("wake", false); }

    static void setOn(Context c, boolean on) {
        c.getSharedPreferences("jarvis", MODE_PRIVATE).edit().putBoolean("wake", on).apply();
        Intent i = new Intent(c, WakeService.class);
        if (on) {
            try { c.startForegroundService(i); } catch (Exception e) { }
            if (!Settings.canDrawOverlays(c)) {
                // needed so "Hey Jarvis" can open the panel over other apps
                Intent s = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + c.getPackageName()));
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { c.startActivity(s); } catch (Exception e) { }
            }
        } else c.stopService(i);
    }

    /** the panel is talking: don't listen for a while (it uses the microphone itself) */
    static volatile long quietUntil = 0;
    static volatile WakeService me;

    /** V32: a JARVIS conversation started: let go of the microphone at once */
    static void holdNow() {
        WakeService w = me;
        if (w != null) w.h.post(() -> { if (w.sr != null) { try { w.sr.cancel(); w.sr.destroy(); } catch (Exception e) { } w.sr = null; } });
    }

    @Override public IBinder onBind(Intent i) { return null; }

    Notification card() {
        PendingIntent tap = PendingIntent.getActivity(this, 1, new Intent(this, AssistActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("JARVIS is listening for “Hey Jarvis”"))
                .setContentText("Say “always listen off” to stop. Tap to talk.")
                .setContentIntent(tap)
                .setOngoing(true)
                .build();
    }

    /** NAMES_V1: the name was changed */
    void note() { if (running && me == this) getSystemService(NotificationManager.class).notify(11, card()); }

    @Override
    public void onCreate() {
        super.onCreate();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "JARVIS listening", NotificationManager.IMPORTANCE_LOW));
        Notification n = card();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(11, n);
        } catch (Exception e) {
            stopSelf();
            return;
        }
        running = true;
        me = this;
        h.postDelayed(this::listen, 500);
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return isOn(this) ? START_STICKY : START_NOT_STICKY; }

    void listen() {
        if (!running) return;
        long now = System.currentTimeMillis();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean callActive = audio.getMode() == AudioManager.MODE_IN_CALL || audio.getMode() == AudioManager.MODE_IN_COMMUNICATION;
        if (now < quietUntil || SessionService.active() || MainActivity.listening() || audio.isMusicActive() || callActive || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            h.postDelayed(this::listen, 1500);
            return;
        }
        if (!pm.isInteractive()) { h.postDelayed(this::listen, 3000); return; }   // screen off: rest (saves battery)
        try {
            if (sr == null) {
                sr = SpeechRecognizer.createSpeechRecognizer(this);
                sr.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle p) { }
                    @Override public void onBeginningOfSpeech() { }
                    @Override public void onRmsChanged(float v) { }
                    @Override public void onBufferReceived(byte[] b) { }
                    @Override public void onEndOfSpeech() { }
                    @Override public void onEvent(int t, Bundle p) { }
                    @Override public void onPartialResults(Bundle p) { }
                    @Override public void onResults(Bundle p) {
                        ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (r != null) for (String s : r) if (heard(s)) return;
                        h.postDelayed(WakeService.this::listen, 200);
                    }
                    @Override public void onError(int e) {
                        if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                            try { sr.destroy(); } catch (Exception x) { }
                            sr = null;
                        }
                        h.postDelayed(WakeService.this::listen, e == SpeechRecognizer.ERROR_NETWORK ? 4000 : 400);
                    }
                });
            }
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            hush();
            sr.startListening(i);
        } catch (Exception e) {
            h.postDelayed(this::listen, 1500);
        }
    }

    /** "hey jarvis", "ok jarvis", "jarvis open youtube" ... */
    boolean heard(String s) {
        String l = Names.canon(s).toLowerCase(Locale.ROOT);      // NAMES_V1: "hey ultron" counts as "hey jarvis"
        int at = -1;
        for (String w : new String[]{"jarvis", "jarvis's", "jervis", "travis", "javis", "service"}) {
            int k = l.indexOf(w);
            if (k >= 0 && (!w.equals("service") && !w.equals("travis") || l.matches("^(hey|hi|ok|okay) (service|travis).*"))) { at = k + w.length(); break; }
        }
        if (at < 0) return false;
        String rest = l.substring(Math.min(at, l.length())).replaceAll("^[ ,.!?]+", "").trim();
        quietUntil = System.currentTimeMillis() + 15000;
        Intent i = new Intent(this, AssistActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        i.putExtra("wake", true);              // BAR_V112
        if (rest.length() > 2) i.putExtra("command", rest).putExtra("key", AssistActivity.KEY);
        try {
            if (Settings.canDrawOverlays(this) || Build.VERSION.SDK_INT < 29) startActivity(i);
            else notifyTap(i);
        } catch (Exception e) { notifyTap(i); }
        h.postDelayed(this::listen, 15000);
        return true;
    }

    /** without "display over other apps", Android won't let a background app open a window: show a tap-to-talk alert */
    void notifyTap(Intent i) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("jarvis_wake", "Hey Jarvis", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent pi = PendingIntent.getActivity(this, 2, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(12, new Notification.Builder(this, "jarvis_wake").setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("Yes? Tap to talk to JARVIS")).setContentIntent(pi).setAutoCancel(true)
                .setFullScreenIntent(pi, true).build());
    }

    /** Android beeps each time listening starts: hide the beep, but never mute music that is playing */
    void hush() {
        try {
            if (audio.isMusicActive()) return;
            audio.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0);
            audio.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0);
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            hushed = true;
            h.postDelayed(this::unhush, 500);
        } catch (Exception e) { }
    }

    boolean hushed = false;
    void unhush() {
        if (!hushed) return;
        hushed = false;
        for (int x : new int[]{AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_MUSIC}) try { audio.adjustStreamVolume(x, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception e) { }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (me == this) me = null;
        h.removeCallbacksAndMessages(null);
        unhush();
        try { if (sr != null) sr.destroy(); } catch (Exception e) { }
        super.onDestroy();
    }
}
