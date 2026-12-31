package com.shreyas.jarvis;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Locale;

/** V32: one JARVIS conversation. It keeps listening - also after JARVIS opens YouTube, WhatsApp or Settings -
 *  until the owner says "go back Jarvis" (or 10 minutes of silence). While the panel is hidden a small
 *  floating circle shows that JARVIS is listening. Every sentence is checked against the owner's voice print.
 *
 *  How JARVIS gets the sound AND the words (Android's recognizer normally keeps the microphone to itself):
 *   mode 0/1 (Android 13+): JARVIS records the sentence itself, checks the voice, and only then gives the SAME
 *            recording to Android's recognizer through a pipe (mode 1 = the phone's offline recognizer).
 *   mode 2 (older phones, or if the pipe does not work): the recognizer listens as usual while JARVIS records
 *            at the same time; the check uses JARVIS's copy. If the phone gives JARVIS only silence, the
 *            command is allowed (the owner is never locked out) and this is written in the voice log. */
public class SessionService extends Service implements TextToSpeech.OnInitListener, Ear.Listener {
    /** the panel (AssistActivity) shows what the session is doing */
    interface Ui {
        void state(int mode);                   // 0 waiting, 1 hearing, 2 thinking, 3 speaking
        void level(float v);
        void heard(String s);
        void reply(String say, String card);
        void hint(String s);
        void closePanel();
        void runAction(Brain.Reply r);          // the panel opens the app (it can unlock the phone first)
        default void offerSetup() { }           // OWNER_V1: the voice failed again and again: the owner can prove it with the phone's PIN
    }

    static volatile SessionService me;
    static volatile boolean recognizerOn = false;
    static volatile Ui ui;
    static volatile Activity uiAct;
    static final String CH = "jarvis_session";
    static final long IDLE_END = 10 * 60000L;

    final Handler h = new Handler(Looper.getMainLooper());
    Brain brain;
    TextToSpeech tts;
    boolean ttsReady = false;
    Ear ear;
    AudioManager audio;
    SharedPreferences prefs;
    SpeechRecognizer sr;
    int mode = 0;
    float lvl = 0;
    boolean busy = false, ending = false, endAfterSpeech = false;
    long lastVoice = System.currentTimeMillis(), lastReject = 0;
    int capMode = 0, pipeFails = 0, turn = 0;
    String lastHint = "", lastHeard = "", lastSay = "", lastCard = "";
    Runnable afterSay = null;
    Brain.Reply pendingLeave = null;       // an app to open after JARVIS starts speaking
    Orb orb;
    WindowManager wm;

    /* ======================= start / stop ======================= */
    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, SessionService.class)); } catch (Exception e) { }
    }

    static void end(Context c) { SessionService s = me; if (s != null) s.h.post(() -> s.finishSession(false)); }

    static boolean active() { return me != null; }

    /** the panel is on screen: hide the floating circle */
    static void attach(Activity a, Ui u) {
        uiAct = a; ui = u;
        SessionService s = me;
        if (s != null) s.h.post(() -> { s.look(); s.push(); });
    }

    static void detach(Ui u) {
        if (ui != u) return;
        ui = null; uiAct = null;
        SessionService s = me;
        if (s != null) s.h.post(() -> { if (!s.ending) s.look(); });
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "JARVIS conversation", NotificationManager.IMPORTANCE_LOW));
        PendingIntent tap = PendingIntent.getActivity(this, 5, new Intent(this, AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("JARVIS is listening to you"))
                .setContentText(Names.out("Say “go back Jarvis” when you are done. Tap to open."))
                .setContentIntent(tap)
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(21, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(21, n);
        } catch (Exception e) {
            stopSelf();                   // Android said no (started from the background): nothing to do
            return;
        }
        me = this;
        WakeService.holdNow();             // "Hey Jarvis" listening steps aside while we talk
        brain = new Brain(this);
        new Thread(() -> { try { Brain.readApps(this); } catch (Exception e) { } }, "jarvis-apps").start();      // OPEN_FAST
        new Thread(() -> {                 // VOICE_V2
            Fast.warm(this);
            GemVoice.warm(this, inKn());
            try {
                if (VoiceGate.model(this) != null) { short[] z = new short[VoicePrint.RATE * 3 / 2]; java.util.Random r = new java.util.Random(1); for (int i = 0; i < z.length; i++) z[i] = (short) (r.nextGaussian() * 300); VoicePrint.embed(this, z, z.length); }
            } catch (Throwable e) { }
            tm("everything loaded");
        }, "jarvis-ready").start();
        // V8voice: use Google's speech engine when it is installed, because only it lists its voices to the app
        String ttsEngine = null;
        try { getPackageManager().getPackageInfo("com.google.android.tts", 0); ttsEngine = "com.google.android.tts"; } catch (Exception e) { }
        tts = ttsEngine != null ? new TextToSpeech(this, this, ttsEngine) : new TextToSpeech(this, this);
        // V311d: once, forget an old fallback mode saved by earlier failed tries, so the owner's voice check always runs
        // V8b: once, put the listening back on the single-microphone path (the owner check needs the sound)
        if (!prefs.getBoolean("capFixV8c", false)) {   // V8c: live recognizer result is the default (no re-reading of the recording)
            prefs.edit().putInt("capMode", 2).putBoolean("capFixV8c", true).apply();
        }
        capMode = prefs.getInt("capMode", 2);
        if (Build.VERSION.SDK_INT < 33) capMode = 2;
        ear = new Ear(this, this);
        ear.hold = true;
        ear.start();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        h.postDelayed(this::tick, 5000);
        h.postDelayed(this::mediaWatch, 2000);
        h.postDelayed(this::listen, 300);
        new Thread(() -> Brain.loadNames(this)).start();     // contact and app names, for better hearing
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    void finishSession(boolean quiet) {
        if (ending) return;
        ending = true;
        Duo.stopped(this);                       // THREE_V113
        if (LinkService.live()) { LinkService.over(this); CallActivity.shut(); }        // CALL_V1
        Agent.stop();
        if (quiet) { turn++; stopPlayer(); }     // turn: an answer that is still being loaded is not spoken any more
        me = null;
        h.postDelayed(() -> { if (me == null) GemVoice.shutAll(); }, 15000);       // VOICE_V2: after the goodbye
        recognizerOn = false;
        try { ear.stop(); } catch (Exception e) { }
        stopRecognizer();
        showOrb(false);
        showBin(false, false);
        TopBar.close(this, ui == null);          // BAR_V112: the bar closes, the ball says goodbye through its circle
        Ui u = ui;
        if (u != null) u.closePanel();
        WakeService.quietUntil = System.currentTimeMillis() + 1500;
        h.removeCallbacksAndMessages(null);
        unhush();
        try { if (tts != null) { if (!quiet && tts.isSpeaking()) h.postDelayed(tts::shutdown, 6000); else tts.shutdown(); } } catch (Exception e) { }
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (!ending) { ending = true; me = null; try { ear.stop(); } catch (Exception e) { } stopRecognizer(); showOrb(false); TopBar.close(null, false); try { tts.shutdown(); } catch (Exception e) { } }
        super.onDestroy();
    }

    /** every 5 s: save battery while nobody talks, end after 10 minutes of silence */
    void tick() {
        if (ending) return;
        long idle = System.currentTimeMillis() - lastVoice;
        if (!busy) {
            if (LinkService.live() && idle > 90000 && !LiveLink.on()) {          // CALL_V1: nobody talks any more
                LinkService.over(this);
                endAfterSpeech = true;
                say("I don't hear you any more, so I'll hang up. Goodbye.");
                return;
            }
            if (idle > IDLE_END && !(LinkService.live() && LiveLink.on())) {
                endAfterSpeech = true;
                say("I'll go quiet now. Say Hey Jarvis or tap me when you need me.");
                return;
            }
            if (idle > 5 * 60000L) ear.restUntil = System.currentTimeMillis() + 2000;      // listen 3 s of every 5
            else if (idle > 2 * 60000L) ear.restUntil = System.currentTimeMillis() + 1000; // listen 4 s of every 5
        }
        h.postDelayed(this::tick, 5000);
    }

    /* ======================= the voice ======================= */
    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS || ending) return;
        ttsReady = true;
        try {
            String want = prefs.getString("voice", "");
            Voice pick = null;
            if (tts.getVoices() != null) for (Voice v : tts.getVoices()) {
                String nm = v.getName().toLowerCase(Locale.ROOT);
                if (v.getName().equals(want)) { pick = v; break; }
                if (pick == null && nm.startsWith("en-in-x-ena") && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) pick = v;
            }
            if (pick != null && pick.isNetworkConnectionRequired()) {      // VOICE_FIX: the same voice, stored on the phone: no gaps when the internet is slow
                String base = pick.getName().replaceAll("-(network|server)$", "");
                for (Voice v : tts.getVoices()) if (v.getName().startsWith(base) && !v.isNetworkConnectionRequired() && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) { pick = v; break; }
            }
            if (pick != null) tm("phone voice " + pick.getName());
            if (pick != null) tts.setVoice(pick); else tts.setLanguage(new Locale("en", "IN"));
        } catch (Exception e) { }
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { h.post(() -> { if (id == null || id.equals("s" + turn)) afterSpeaking(); }); }
            @Override public void onError(String id) { onDone(id); }
        });
    }

    /** timing log: read with logcat tag JTIME (milliseconds, modulo 100000) */
    static void tm(String s) { android.util.Log.i("JTIME", s + " " + (System.currentTimeMillis() % 100000)); }

    /** V8eleven: the two ElevenLabs voices (female, male) */
    static final String FEMALE_VOICE = "hpp4J3VqNfWAUOO0d1Us", MALE_VOICE = "bIHbv24MWmeRgasZH58o";

    /** V8eleven, FAST_V1: the ElevenLabs voice is heard while it is still loading */
    void speakEleven(String text, int my, String key, String vid) {
        final Fast.Voice v = new Fast.Voice();
        player = v;
        new Thread(() -> {
            final boolean ok = v.speak(this, text, key, vid);
            h.post(() -> {
                if (player == v) player = null;
                v.release();
                if (turn != my) return;          // something newer is being said
                String ek = prefs.getString("elKey", "");
                if (ok) afterSpeaking();
                else if (vid.startsWith("gem:") && !ek.isEmpty() && System.currentTimeMillis() > Fast.voiceRest) speakEleven(text, my, ek, prefs.getString("elVoice", FEMALE_VOICE));      // VOICE_V2
                else speakPhone(text);
            });
        }, "jarvis-voice").start();
    }

    volatile Fast.Voice player;
    void stopPlayer() { Fast.Voice m = player; player = null; if (m != null) { m.stop = true; new Thread(m::release).start(); } }

    /** V8voice: installed English voices, sorted by name */
    java.util.List<Voice> enVoices() {
        ArrayList<Voice> l = new ArrayList<>();
        try { if (tts != null && tts.getVoices() != null) for (Voice v : tts.getVoices()) {
            if ("en".equals(v.getLocale().getLanguage()) && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) l.add(v);
        } } catch (Exception e) { }
        java.util.Collections.sort(l, (a, b) -> a.getName().compareTo(b.getName()));
        return l;
    }

    /** V8voice: "next voice": switch to the next English voice and return its name */
    String voiceNext() {
        java.util.List<Voice> l = enVoices();
        if (l.isEmpty()) return null;
        int i = (prefs.getInt("voiceIdx", -1) + 1) % l.size();
        prefs.edit().putInt("voiceIdx", i).putString("voiceTry", l.get(i).getName()).apply();
        tts.setVoice(l.get(i));
        return l.get(i).getName();
    }

    /** V8voice: "keep this one": save the voice that is playing now */
    void voiceKeep() { prefs.edit().putString("voice", prefs.getString("voiceTry", "")).apply(); }

    void say(String raw) {
        final String text = Names.out(raw);      // NAMES_V1
        tm("say start");
        look();
        TopBar.say(this, brain, lastHeard, text, lastCard);      // BAR_V112
        busy = true;
        ear.hold = true;                  // don't listen to ourselves
        stopRecognizer();
        stopPlayer();
        lastSay = text;
        Ui u = ui;
        if (u != null) u.reply(text, lastCard);
        setMode(3);
        if (text != null && !text.trim().isEmpty() && GemVoice.can(this)) { speakEleven(text, ++turn, "", "gem:" + GemVoice.name(this)); return; }      // VOICE_V2
        {   // V8eleven: ElevenLabs voice when a key is saved
            String ek = prefs.getString("elKey", "");
            if (!ek.isEmpty() && text != null && !text.isEmpty() && System.currentTimeMillis() > Fast.voiceRest && Net.online(this)) {      // ROUTER_V1: offline = the phone's own voice at once
                speakEleven(text, ++turn, ek, prefs.getString("elVoice", FEMALE_VOICE));
                return;
            }
        }
        speakPhone(text);
    }

    /** VOICE_V2: the phone's own voice: the right language every time, and the voice the owner chose, female or male */
    static final String[] EN_F = {"en-in-x-enc", "en-in-x-ena"}, EN_M = {"en-in-x-ene", "en-in-x-end"}, KN_F = {"kn-in-x-knc", "kn-in-x-knf"}, KN_M = {"kn-in-x-knd", "kn-in-x-knm"};
    String phoneIs = "";
    void phoneVoice(boolean kn) {
        final boolean male = GemVoice.male(this);
        final String want = (kn ? "kn" : "en") + male;
        if (want.equals(phoneIs)) return;
        try {
            Voice pick = null;
            java.util.Set<Voice> all = tts.getVoices();
            for (String w : kn ? male ? KN_M : KN_F : male ? EN_M : EN_F) {
                for (Voice v : all) if (v.getName().toLowerCase(Locale.ROOT).startsWith(w) && !v.isNetworkConnectionRequired() && !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) { pick = v; break; }
                if (pick != null) break;
            }
            if (pick != null) tts.setVoice(pick); else tts.setLanguage(new Locale(kn ? "kn" : "en", "IN"));
            phoneIs = want;
            tm("phone voice " + (pick == null ? "(any)" : pick.getName()));
        } catch (Exception e) { tts.setLanguage(new Locale(kn ? "kn" : "en", "IN")); }
    }

    /** the phone's own voice (also used when the others do not answer) */
    void speakPhone(String text) {
        if (!ttsReady || text == null || text.isEmpty()) { h.postDelayed(this::afterSpeaking, text == null || text.isEmpty() ? 100 : 1500); return; }
        Bundle p = new Bundle();
        p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
        phoneVoice(GemVoice.kn(text));
        final int my = ++turn;
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, "s" + my);
        // safety: if the phone never says "done speaking", carry on anyway
        h.postDelayed(() -> { if (turn == my && mode == 3) afterSpeaking(); }, 1200 + text.length() * 60L);
    }

    void afterSpeaking() {
        if (ending || mode != 3) return;
        TopBar.said();
        Runnable r = afterSay;
        afterSay = null;
        if (r != null) try { r.run(); } catch (Exception e) { }
        if (Duo.on() && !endAfterSpeech) { setMode(2); return; }        // THREE_V113: now the laptop speaks
        if (pendingLeave != null) doLeave(pendingLeave);
        if (endAfterSpeech) { finishSession(false); return; }
        busy = false;
        setMode(0);
        h.postDelayed(this::listen, 250);   // a short gap so the last word's echo is not heard
    }

    /** the panel's circle was tapped: stop talking and listen now */
    void listenNow() {
        if (ending) return;
        try { tts.stop(); } catch (Exception e) { }
        stopPlayer();
        turn++;
        stopRecognizer();
        afterSay = null;
        busy = false;
        lastVoice = System.currentTimeMillis();
        ear.restUntil = 0;
        listen();
    }

    /** JARVIS asks once for "display over other apps" so the floating circle can show (and apps can open) */
    void explainOverlay(Activity a) {
        if (Settings.canDrawOverlays(this) || prefs.getBoolean("overlayAsked", false)) return;
        prefs.edit().putBoolean("overlayAsked", true).apply();
        afterSay = () -> {
            try {
                Intent s = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName()));
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(s);
            } catch (Exception e) { }
        };
        say("One thing first. To keep listening while other apps are open, and to show my small circle, "
                + "please turn on display over other apps for JARVIS on the next screen. I'm still listening.");
    }

    /* ======================= listening ======================= */
    void listen() {
        tm("listen start");
        if (ending || busy) return;
        if (mediaResting()) { setMode(0); againLater(1500); return; }
        setMode(0);
        hint("Listening… say “go back Jarvis” when you're done");
        if (own()) { dropSaid(); ear.collect = false; ear.endSilenceMs = 800; ear.hold = false; }      // OWNER_V1
        else if (capMode < 2) { ear.collect = false; ear.endSilenceMs = 1000; ear.hold = false; }
        else listenTogether();
    }

    // ---- Ear callbacks (from the ear's own thread) ----
    @Override public void level(float v) {
        lvl = v;
        TopBar.level = v;
        Ui u = ui;
        if (u != null) u.level(v);
        Orb o = orb;
        if (o != null) o.level = v;
    }

    @Override public void speechStarted() {
        Fast.warm(this);        // FAST_V1
        GemVoice.warm(this, inKn());       // VOICE_V2
        if (own()) {
            dropSaid();
            Said s = new Said();
            said = s;
            hearWords(s);
            h.post(() -> { ear.restUntil = 0; hush(); if (!busy) setMode(1); });
            return;
        }
        h.post(() -> { lastVoice = System.currentTimeMillis(); ear.restUntil = 0; if (!busy) setMode(1); });
    }

    @Override public void sentence(short[] pcm, int len) {
        Said s = said;
        if (s != null && !s.over) { ownSentence(s, pcm, len); return; }
        if (capMode >= 2) return;
        h.post(() -> {
            if (busy || ending) return;
            busy = true;
            ear.hold = true;
            lastVoice = System.currentTimeMillis();
            setMode(2);
            hint("Checking your voice…");
            new Thread(() -> {
                VoicePrint.Result r = VoiceGate.check(this, pcm, len);
                h.post(() -> afterCheck(r, pcm, len, null, null));
            }).start();
        });
    }

    /** after the voice check: go on, or refuse */
    void afterCheck(VoicePrint.Result r, short[] pcm, int len, ArrayList<String> texts, float[] conf) {
        tm("afterCheck");
        if (ending) return;
        // V311f: once the owner's voice is learned, a command counts only when the voice check matches (no score = not owner)
        boolean owner = !VoiceGate.enrolled(this) || (r != null && r.ok);
        if (!owner && !VoiceGate.guest(this)) { refuse(r); return; }
        if (texts != null) { runText(Brain.pick(Names.canon(texts), conf), owner); return; }
        recognizePipe(pcm, len, owner);
    }

    /* ======================= OWNER_V1: listen only to the owner ======================= */
    /** JARVIS knows its owner: it keeps the one microphone itself, checks the voice, and gives the same sound to the recognizer */
    boolean own() { return VoiceGate.enrolled(this) && LiveWords.can(); }

    /** OWNER_V1: words the recognizer should expect */
    static final ArrayList<String> HINTS = new ArrayList<>(java.util.Arrays.asList("guest mode on", "guest mode off", "guest mode", "Jarvis", "go back Jarvis", "learn my voice", "learn my face", "tell my laptop to", "call my laptop", "on my laptop"));

    /** one spoken sentence: the voice check and the words arrive separately */
    class Said {
        LiveWords words;
        VoicePrint.Result who;
        ArrayList<String> text;
        boolean gotWho, gotText, over, other;
        final java.io.ByteArrayOutputStream sofar = new java.io.ByteArrayOutputStream();      // for the early check
        String early = "";
        volatile boolean earlyOk;
        volatile int asked;
        volatile int earlyAt;
        volatile double loudest;
        volatile int still;            // samples of quiet at the end so far
        short[] pcm;
        int len, err, tries;
        long t0;
    }
    volatile Said said;
    int refusals = 0;

    /** never leave a recognizer open: the phone would answer "busy" to every sentence after it */
    synchronized void dropSaid() {
        Said s = said;
        said = null;
        if (s != null) { s.over = true; if (s.words != null) s.words.cancel(); }
    }

    /** VOICE_V2: the words did not change for a moment: probably the end. Is it the owner? Then ask for the answer already. */
    void early(Said s, String p) {
        if (p.equals(s.early) || LinkService.live() || Agent.running() || s.tries > 0 || s.other || Lang.other(p) != null) return;
        s.early = p;
        h.postDelayed(new Runnable() { @Override public void run() {
            if (ending || said != s || !p.equals(s.early) || s.gotText) return;
            if (s.still < VoicePrint.RATE * 3 / 10) { if (!s.over) h.postDelayed(this, 80); return; }      // still talking
            new Thread(() -> {
                byte[] b;
                synchronized (s.sofar) { b = s.sofar.toByteArray(); }
                short[] x = new short[b.length / 2];
                java.nio.ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(x);
                int talked = x.length - s.still;
                if (!s.earlyOk || Math.abs(talked - s.earlyAt) > VoicePrint.RATE / 5) {
                    VoicePrint.Result r = VoiceGate.check(SessionService.this, x, x.length);
                    s.earlyOk = r == null || r.ok;
                    s.earlyAt = talked;
                }
                if (!s.earlyOk || said != s || !p.equals(s.early) || s.gotText || s.asked >= 2) return;
                brain.byOwner = true;
                tm("asked ahead");
                ArrayList<String> l = s.words == null ? null : s.words.last;
                if (brain.askAhead(l == null ? p : Brain.pick(Names.canon(new ArrayList<>(l)), null))) s.asked++;
            }, "jarvis-early").start();
        } }, 220);
    }

    void hearWords(Said s) {
        s.words = new LiveWords(this, recognizerIntent(), new LiveWords.Out() {
            @Override public void partial(String p) { if (said == s) { ear.endSilenceMs = Brain.pause(p); heardUi(p); early(s, p); } }
            @Override public void words(ArrayList<String> r, float[] conf, int e) { s.text = r; s.err = e; s.gotText = true; decide(s); }
        });
    }

    @Override public void piece(short[] pcm, int len) { Said s = said; if (s != null && !s.over) { s.words.add(pcm, 0, len); double e = 0; for (int i = 0; i < len; i++) e += (double) pcm[i] * pcm[i]; e = Math.sqrt(e / Math.max(1, len)); if (e > s.loudest) s.loudest = e; s.still = e > s.loudest * 0.12 ? 0 : s.still + len; synchronized (s.sofar) { for (int i = 0; i < len; i++) { s.sofar.write(pcm[i]); s.sofar.write(pcm[i] >> 8); } } } }

    @Override public void dropped() { Said s = said; said = null; if (s != null) { s.over = true; s.words.cancel(); } h.post(() -> { if (!busy && mode == 1) setMode(0); }); }

    /** the sentence is complete (from the ear, or from a test) */
    void ownSentence(Said s, short[] pcm, int len) {
        ear.hold = true;                       // at once, on the ear's own thread: one sentence at a time
        s.over = true; s.pcm = pcm; s.len = len; s.t0 = System.currentTimeMillis();
        s.words.end();
        h.post(() -> { if (!ending && said == s) { busy = true; setMode(2); hint("Checking your voice…"); } });
        new Thread(() -> {
            VoicePrint.Result r = VoiceGate.check(this, pcm, len);
            h.post(() -> { s.who = r; s.gotWho = true; decide(s); });
        }).start();
    }

    void decide(Said s) {
        if (ending || said != s || !s.gotWho || !s.gotText) return;
        boolean isOwner = s.who == null || s.who.ok;           // no print any more = nobody is checked
        if (VoiceGate.testModel != null) VoiceGate.log(this, "test words " + s.text);
        if (s.text == null) {
            VoiceGate.log(this, "no words, recognizer code " + s.err + ", try " + (s.tries + 1));
            // the recognizer was busy or stumbled: give it the same recording once more
            if (s.tries++ == 0 && isOwner && s.err != 0 && s.err != SpeechRecognizer.ERROR_NO_MATCH && s.err != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                s.gotText = false;
                h.postDelayed(() -> { if (said != s || ending) return; hearWords(s); s.words.add(s.pcm, 0, s.len); s.words.end(); }, 500);
                return;
            }
            if (!s.other && (isOwner || VoiceGate.guest(this)) && s.err == SpeechRecognizer.ERROR_NO_MATCH && loudMs(java.util.Arrays.copyOf(s.pcm, s.len)) > 500) {      // VOICE_V2: perhaps it was the other language
                s.other = true;
                final boolean kn = !inKn();
                rehear(s, kn, t -> {
                    if (ending || said != s) return;
                    if (t == null) { quiet(isOwner && s.who != null ? "Sorry, I didn't catch that. Say it again." : ""); return; }
                    if (!brain.kannada()) autoKn = kn;
                    s.text = new ArrayList<>(java.util.Collections.singletonList(t));
                    decide(s);
                });
                return;
            }
            if (isOwner && (s.err == SpeechRecognizer.ERROR_NETWORK || s.err == SpeechRecognizer.ERROR_NETWORK_TIMEOUT)) { say("I need the internet to understand you. Please check your connection."); return; }
            quiet(isOwner && s.who != null ? "Sorry, I didn't catch that. Say it again." : "");
            return;
        }
        String t = Brain.pick(Names.canon(s.text), null);
        final Boolean real = s.other || brain.kannada() ? null : Lang.other(s.text.get(0));
        if (real != null && (isOwner || VoiceGate.guest(this))) {        // VOICE_V2: the other recognizer understands this one better
            s.other = true;
            rehear(s, real, x -> {
                if (ending || said != s) return;
                if (x != null) { autoKn = real; s.text = new ArrayList<>(java.util.Collections.singletonList(x)); }
                decide(s);
            });
            return;
        }
        android.util.Log.i("JOWNER", "decided after " + (System.currentTimeMillis() - s.t0) + " ms, owner " + isOwner + ", guest " + VoiceGate.guest(this));
        boolean anyone = VoiceGate.guest(this) && Brain.control(t) == 0;       // guests can ask anything, but not change the modes
        if (isOwner || anyone || Brain.halt(t)) { accept(s, t, isOwner); return; }
        if (ui != null && FaceGate.ready(this) && (s.who.unsure || refusals >= 1)) {
            hint("I'm not sure about the voice. Look at the phone…");
            FaceGate.look(this, ok -> {
                if (ending || said != s) return;
                if (ok) accept(s, t, true); else refuse(s.who);
            });
            return;
        }
        refuse(s.who);
    }

    void accept(Said s, String t, boolean isOwner) {
        lastVoice = System.currentTimeMillis();
        if (isOwner) {
            refusals = 0;
            VoicePrint.Result r = s.who;
            // sure, or proved by the face: remember how the voice sounds today, so it gets better with use
            if (r != null && (r.ok ? r.score > r.thr + 0.08 && r.score < 0.85 : r.unsure && !Brain.halt(t))) new Thread(() -> VoiceGate.learn(this, r)).start();
        }
        lastSaid = s;
        runText(t, isOwner);
    }

    /** go on listening without a word */
    void quiet(String why) {
        Ui u = ui;
        if (u != null) u.heard("");
        lastHeard = "";
        hint(why);
        busy = false;
        setMode(0);
        againLater(200);
    }

    void refuse(VoicePrint.Result r) {
        refusals++;
        long now = System.currentTimeMillis();
        boolean unsure = r != null && (r.unsure || r.why.startsWith("too short"));
        String why = unsure ? "I couldn't be sure that was you. Please say it again, a little closer to the phone." : "Sorry, I listen only to my owner.";
        Ui u = ui;
        if (u != null && refusals >= 3) u.offerSetup();
        // behind other apps, or again and again (people talking in the room): show it, but don't talk
        if (u == null || audio.isMusicActive() || now - lastReject < 20000) { quiet(why); TopBar.note(why); return; }
        lastReject = now;
        lastHeard = "";
        u.heard("");
        lastCard = "";
        say(why);
    }

    /** modes 0 and 1: give our own recording to Android's recognizer (Android 13 and newer) */
    void recognizePipe(short[] pcm, int len, boolean owner) {
        hint("Understanding…");
        stopRecognizer();
        try {
            sr = capMode == 1 && Build.VERSION.SDK_INT >= 31 ? SpeechRecognizer.createOnDeviceSpeechRecognizer(this) : SpeechRecognizer.createSpeechRecognizer(this);
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            final int my = ++turn;
            final boolean[] done = {false};
            sr.setRecognitionListener(new Rl() {
                @Override public void onPartialResults(Bundle p) {
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && !r.get(0).trim().isEmpty()) heardUi(r.get(0));
                }
                @Override public void onResults(Bundle p) {
                    if (done[0]) return; done[0] = true; tm("recognizer results");
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    stopRecognizer();
                    if (r == null || r.isEmpty() || r.get(0).trim().isEmpty()) { pipeFailed(SpeechRecognizer.ERROR_NO_MATCH, len); return; }
                    if (!prefs.getBoolean("pipeOk" + capMode, false)) prefs.edit().putBoolean("pipeOk" + capMode, true).apply();
                    pipeFails = 0;
                    runText(Brain.pick(Names.canon(r), p.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)), owner);
                }
                @Override public void onError(int e) {
                    if (done[0]) return; done[0] = true;
                    stopRecognizer();
                    pipeFailed(e, len);
                }
            });
            Intent i = recognizerIntent();
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoicePrint.RATE);
            recognizerOn = true;
            pipeRead = pipe[0];
            hush();
            sr.startListening(i);
            // write the sentence into the pipe, then half a second of quiet so the recognizer knows it ended
            new Thread(() -> {
                try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    ByteBuffer b = ByteBuffer.allocate((len + VoicePrint.RATE / 2) * 2).order(ByteOrder.LITTLE_ENDIAN);
                    for (int k = 0; k < len; k++) b.putShort(pcm[k]);
                    o.write(b.array());
                } catch (Exception e) { }
            }).start();
            h.postDelayed(() -> { if (turn == my && !done[0] && mode == 2) { done[0] = true; stopRecognizer(); pipeFailed(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, len); } }, 12000);
        } catch (Throwable e) {
            stopRecognizer();
            pipeFailed(-1, len);
        }
    }

    /** the pipe did not give words: retry, or switch to the other way of listening */
    void pipeFailed(int err, int len) {
        if (ending) return;
        busy = false;
        if (err == SpeechRecognizer.ERROR_NETWORK || err == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || err == SpeechRecognizer.ERROR_SERVER) {
            say("I need the internet to understand you. Please check your connection.");
            return;
        }
        if (err == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { say("Please allow the microphone for JARVIS."); return; }
        boolean worked = prefs.getBoolean("pipeOk" + capMode, false);
        boolean clear = len > VoicePrint.RATE;            // more than 1 s of sound: it should have given words
        if (!worked && (clear || err == -1 || err == SpeechRecognizer.ERROR_CLIENT || err == 12 || err == 13)) pipeFails++;
        if (false && !worked && pipeFails >= 2) {   // no automatic mode switch: just listen again
            pipeFails = 0;
            capMode = capMode == 0 && Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this) ? 1 : 0;   // V8b: never the mode without sound for the check
            prefs.edit().putInt("capMode", capMode).apply();
            VoiceGate.log(this, "pipe listening did not work (error " + err + "): switching to mode " + capMode);
            say("Sorry, let me change how I listen. Please say that again.");
            return;
        }
        hint("Sorry, I didn't catch that. Say it again.");
        h.postDelayed(this::listen, 200);
    }

    /** mode 2: Android's recognizer listens, and JARVIS records the same moment for the voice check */
    void listenTogether() {
        if (ending || busy) return;
        if (callActive()) { againLater(2000); return; }      // pause during phone calls
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { endAfterSpeech = true; say("This phone has no speech recognizer. Please install or update the Google app."); return; }
        stopRecognizer();
        final int my = ++turn;
        try {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new Rl() {
                @Override public void onReadyForSpeech(Bundle p) { if (turn == my) setMode(0); }
                @Override public void onBeginningOfSpeech() { lastVoice = System.currentTimeMillis(); setMode(1); }
                @Override public void onRmsChanged(float v) { if (!ear.gotSound) level(Math.max(0, Math.min(1, (v + 2) / 12f))); }
                @Override public void onPartialResults(Bundle p) {
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && !r.get(0).trim().isEmpty()) heardUi(r.get(0));
                }
                @Override public void onResults(Bundle p) {
                    if (turn != my) return;
                    recognizerOn = false;
                    short[] pcm = ear.takeCollect();
                    togetherBad = 0;
                    ear.hold = true;
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    float[] conf = p.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES);
                    stopRecognizer();
                    if (r == null || r.isEmpty() || r.get(0).trim().isEmpty()) { againLater(300); return; }
                    busy = true;
                    lastVoice = System.currentTimeMillis();
                    setMode(2);
                    hint("Checking your voice…");
                    new Thread(() -> {
                        VoicePrint.Result vr = VoiceGate.check(SessionService.this, pcm, pcm.length);
                        h.post(() -> afterCheck(vr, pcm, pcm.length, r, conf));
                    }).start();
                }
                @Override public void onError(int e) {
                    if (turn != my) return;
                    recognizerOn = false;
                    hint("JARVIS heard nothing (mic code " + e + "). Tap the circle and speak.");   // V310: shows what the phone reports
                    short[] heardPcm = ear.takeCollect();
                    if ((e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && loudMs(heardPcm) > 800) {
                        // we heard clear talking but the recognizer heard nothing: our recording may be in its way
                        if (++togetherBad >= 3) { prefs.edit().putBoolean("noTogether", true).apply(); VoiceGate.log(SessionService.this, "recording together with the recognizer blocks it: voice check off on this phone"); }
                    }
                    ear.hold = true;
                    stopRecognizer();
                    if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { endAfterSpeech = true; say("Please allow the microphone for JARVIS."); return; }
                    long idle = System.currentTimeMillis() - lastVoice;
                    long wait = e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ? 4000
                            : e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 900 : idle > 5 * 60000L ? 2500 : idle > 2 * 60000L ? 1200 : 250;
                    againLater(wait);
                }
            });
            // our own copy of the sound, for the voice check (switched off if it stops the recognizer from hearing)
            boolean together = !prefs.getBoolean("noTogether", true);   // V311: the recognizer gets the mic alone (two recorders starved it on this phone)
            ear.hold = !together;
            if (together) ear.startCollect();
            recognizerOn = true;
            hush();
            sr.startListening(recognizerIntent());
        } catch (Exception e) {
            recognizerOn = false;
            againLater(1000);
        }
    }

    void againLater(long ms) {
        // behind a video: leave a gap long enough for it to start playing again, so mediaResting() can see it
        if (ui == null && (ScreenAgent.YT.equals(ScreenAgent.fgPkg) || System.currentTimeMillis() - lastMedia < 60000)) ms = Math.max(ms, 1500);
        h.removeCallbacks(listenRun);
        if (!ending) h.postDelayed(listenRun, ms);
    }
    final Runnable listenRun = this::listen;
    long lastMedia = 0;
    long graceUntil = 0;                         // BAR_V112: just called: listen, also while music plays

    /** Android's recognizer takes the sound away from other apps, which paused the video every few seconds.
     *  So while something plays and the panel is closed, JARVIS rests; a tap on the circle opens the panel and it listens. */
    boolean mediaResting() {
        if (ui != null || busy || System.currentTimeMillis() < graceUntil || !audio.isMusicActive()) return false;
        lastMedia = lastVoice = System.currentTimeMillis();
        return true;
    }

    /** a video began while the recognizer was already listening: let go of the sound */
    void mediaWatch() {
        if (ending) return;
        if (recognizerOn && mode != 1 && mediaResting()) { turn++; stopRecognizer(); againLater(1500); }
        else if (own() && !ear.hold && mode != 1 && mediaResting()) { ear.hold = true; againLater(1500); }
        h.postDelayed(this::mediaWatch, 700);
    }

    /** VOICE_V2: Kannada without any mode: the last sentence was Kannada, so the next one is heard as Kannada too */
    static boolean autoKn = false;
    boolean inKn() { return brain.kannada() || autoKn; }

    /** the same recording once more, in the other language */
    void rehear(Said s, boolean kn, java.util.function.Consumer<String> then) {
        tm("hear again in " + (kn ? "Kannada" : "English"));
        final LiveWords w = new LiveWords(this, recognizerIntent().putExtra(RecognizerIntent.EXTRA_LANGUAGE, kn ? "kn-IN" : "en-IN"), new LiveWords.Out() {
            @Override public void partial(String p) { }
            @Override public void words(ArrayList<String> r, float[] conf, int e) { then.accept(r == null || r.isEmpty() ? null : r.get(0)); }
        });
        w.add(s.pcm, 0, s.len);
        w.end();
    }
    Said lastSaid;

    Intent recognizerIntent() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, inKn() ? "kn-IN" : "en-IN");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        if (Build.VERSION.SDK_INT >= 33) i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, Names.hints(HINTS));
        return i;
    }

    ParcelFileDescriptor pipeRead;
    int togetherBad = 0;

    /** about how many milliseconds of clearly loud sound are in a recording */
    static int loudMs(short[] pcm) {
        int ms = 0;
        for (int o = 0; o + 320 <= pcm.length; o += 320) {
            double s = 0;
            for (int i = 0; i < 320; i++) s += (double) pcm[o + i] * pcm[o + i];
            if (10 * Math.log10(s / 320 + 1e-3) > 55) ms += 20;
        }
        return ms;
    }

    boolean callActive() { int m = audio.getMode(); return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION || m == AudioManager.MODE_RINGTONE; }

    void stopRecognizer() {
        if (pipeRead != null) { try { pipeRead.close(); } catch (Exception e) { } pipeRead = null; }
        recognizerOn = false;
        if (sr != null) { try { sr.cancel(); sr.destroy(); } catch (Exception e) { } sr = null; }
        if (capMode >= 2 && ear != null && ear.collect) ear.takeCollect();
        dropSaid();                             // OWNER_V1: whatever was being heard is over
    }

    /** Android beeps each time its recognizer starts: hide the beep, but never mute music that is playing */
    void hush() {
        try {
            if (audio.isMusicActive()) return;
            audio.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0);
            audio.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0);
            hushed = true;
            h.postDelayed(this::unhush, 500);
        } catch (Exception e) { }
    }

    boolean hushed = false;
    void unhush() {
        if (!hushed) return;
        hushed = false;
        try { audio.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0); audio.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception e) { }
    }

    /* ======================= thinking and doing ======================= */
    /** a command typed in by the app or the panel (not heard by our ear) */
    void runCommand(String text, boolean owner) {
        if (ending) return;
        lastSaid = null;
        try { tts.stop(); } catch (Exception e) { }
        stopRecognizer();
        ear.hold = true;
        runText(text, owner);
    }

    /* ---------- AGENT_V1: the step-by-step worker talks to the owner through these ---------- */
    void agentHint(String t) { h.post(() -> { if (!ending) hint(t); }); }
    void agentAsk(String q) { h.post(() -> { if (!ending) { lastCard = ""; say(q); } }); }
    void agentDone(String t) { if (!ending) { lastCard = ""; Brain.history.add(new String[]{"(the task on the screen ended)", t}); say(t); } }

    /** is this point under our own floating circle? */
    boolean orbCovers(int x, int y) {
        if (TopBar.covers(x, y)) return true;
        Orb o = orb;
        if (o == null) return false;
        int[] at = new int[2];
        o.getLocationOnScreen(at);
        return x >= at[0] && x <= at[0] + o.getWidth() && y >= at[1] && y <= at[1] + o.getHeight();
    }

    void runText(String raw, boolean owner) {
        final String heard = Names.canon(raw);      // NAMES_V1
        if (LinkService.live() && !(LinkService.own() && !LinkService.bye(heard))) { LinkService.heard(this, heard, owner); return; }      // CALL_V1: on a call, the laptop does it
        if (LinkService.state == 1) { busy = false; againLater(1500); return; }          // it rings: that was the ringtone
        if (Agent.running()) {                 // while it works: only "stop", or the answer to its question
            heardUi("“" + heard + "”");
            Agent.heard(heard);
            busy = false;
            againLater(400);
            return;
        }
        final boolean placing = Brain.placing();      // PHONETALK: "laptop" is now an answer, not an order
        final boolean fix = owner && Learn.maybe(Learn.norm(heard));      // LEARN_V1: "no, I meant from my laptop" is a correction, the brain puts it together
        if (!placing && !fix && LinkService.dial(this, heard, owner)) return;                                // PHONE_ORDERS: "tell my laptop to ..."
        busy = true;
        ear.hold = true;
        lastVoice = System.currentTimeMillis();
        heardUi("“" + heard + "”");
        lastCard = "";
        setMode(2);
        hint("Thinking…");
        brain.byOwner = owner;
        brain.ui = uiAct != null ? uiAct : this;
        brain.again = lastSaid == null || lastSaid.other;       // VOICE_V2: without a recording there is nothing to hear again
        new Thread(() -> {
            if (owner && !placing && !fix && LinkService.maybe(heard) && LinkService.key(this) != null) {      // MEANING: is this for the laptop?
                final String o = LinkService.meaning(brain, heard);
                android.util.Log.i("JLINK", "meaning: " + (o == null ? "phone" : o.isEmpty() ? "talk" : o.equals("?") ? "status" : "order"));
                if (o != null) {
                    h.post(() -> { if (!ending && !LinkService.dial(this, heard, true, o)) { busy = false; againLater(400); } });
                    return;
                }
            }
            Brain.Reply r;
            try { r = brain.handle(heard); } catch (Exception e) { r = new Brain.Reply("Sorry, something went wrong. Please try again."); }
            final Brain.Reply fr = r;
            h.post(() -> answer(fr));
        }).start();
    }

    void answer(Brain.Reply r) {
        if (ending) return;
        if (r.kn != null) {                 // VOICE_V2: the brain noticed which language it was
            final Said s = lastSaid;
            if (r.unheard && !brain.kannada() && s != null && s.pcm != null && !s.other) {      // written down by the recognizer of the other language: hear it properly first
                s.other = true;
                final boolean kn = r.kn;
                rehear(s, kn, t -> { if (ending) return; if (t == null) { r.kn = null; answer(r); } else { autoKn = kn; runText(t, brain.byOwner); } });
                return;
            }
            if (!brain.kannada()) autoKn = r.kn;
        }
        lastCard = r.card == null ? "" : r.card;
        if (r.pc != null) {                 // THREE_V113: in free words, for the laptop
            if (!LinkService.dial(this, lastHeard.replaceAll("[“”]", ""), brain.byOwner, r.pc)) { busy = false; againLater(400); }
            return;
        }
        if (r.talk != null && r.phone) {    // PHONETALK: this phone calls by itself
            String no = PhoneTalk.start(this, r.talk);
            if (no == null) { final String m = r.talk[2]; PhoneTalk.now.again = n -> brain.talkReply(new String[]{n, "", m}, true); }
            endAfterSpeech = no == null;
            say(no == null ? "Okay. I am calling " + r.talk[0] + " from this phone. I will call you with the answer." : no);
            return;
        }
        if (r.talk != null) {               // TALK_V1
            if (!LinkService.talk(this, lastHeard.replaceAll("[“”]", ""), brain.byOwner, r.talk)) { busy = false; againLater(400); }
            return;
        }
        if (orb != null) orb.color = Brain.color(this);
        Ui u = ui;
        // things on the phone (torch, volume, alarm) happen at once
        if (r.act != null && !r.leaves) { try { r.act.run(); } catch (Exception e) { } }
        if (r.agent != null) {              // a task with several steps: work on the app underneath
            if (u != null) u.closePanel();
            brain.ui = this;
            Agent.start(this, brain, r.agent);
            say(r.say);
            return;
        }
        if (r.stop && r.act != null) {      // OWNER_V1: "learn my voice": open the setup (it speaks itself), then let go of the microphone
            try { r.act.run(); } catch (Exception e) { }
            h.postDelayed(() -> finishSession(true), 300);
            return;
        }
        if (r.stop) {                       // V33: "go back Jarvis": switch off at once, finish the sentence in the background
            say(r.say);
            finishSession(false);
            return;
        }
        if (r.leaves && r.act == null && u != null) u.closePanel();   // "go back", "scroll": act on the app underneath
        say(r.say);
        if (r.leaves && r.act != null) {
            hint("Opening…");
            pendingLeave = r;
            boolean now = r.say != null && r.say.matches("(?s)(Opening|Playing|Searching) .*");      // OPEN_FAST: calls and messages still wait for the words
            if (now) { tm("opens"); doLeave(r); }
            else h.postDelayed(() -> doLeave(r), Math.min(2200, 700 + (r.say == null ? 0 : r.say.length()) * 25L));
        }
    }

    /** open the other app; listening goes on in the background */
    void doLeave(Brain.Reply r) {
        if (ending || pendingLeave != r) return;
        pendingLeave = null;
        Ui u = ui;
        if (u != null) { brain.ui = uiAct; u.runAction(r); return; }
        brain.ui = this;
        try { r.act.run(); } catch (Exception e) { }
    }

    /* ======================= showing the state ======================= */
    /** BAR_V112: which face now? The big panel, the ball with the Stop sign (while it works in an app), or the bar at the top */
    void look() {
        if (ending) return;
        if (ui != null) { showOrb(false); if (TopBar.open) showBin(false, false); TopBar.close(null, false); }
        else if (Agent.running()) { if (TopBar.open) showBin(false, false); TopBar.close(null, false); showOrb(true); }
        else { showOrb(false); TopBar.open(this, false); }
    }

    void setMode(int m) {
        mode = m;
        look();
        TopBar.mode(m);
        Ui u = ui;
        if (u != null) u.state(m);
        Orb o = orb;
        if (o != null) o.mode = m;
    }

    void hint(String s) { s = Names.out(s); lastHint = s; Ui u = ui; if (u != null) u.hint(s); }
    void heardUi(String s) { s = Names.out(s); lastHeard = s; TopBar.heard(s); Ui u = ui; if (u != null) u.heard(s); }

    /** a panel that just opened catches up */
    void push() {
        Ui u = ui;
        if (u == null) return;
        u.state(mode); u.heard(lastHeard); u.reply(lastSay, lastCard); u.hint(lastHint);
    }

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    /** the small floating circle over other apps (needs "display over other apps") */
    void showOrb(boolean show) {
        if (!show || ending) {
            if (orb != null) { try { wm.removeView(orb); } catch (Exception e) { } orb = null; }
            return;
        }
        if (orb != null || !Settings.canDrawOverlays(this)) return;
        orb = new Orb(this);
        orb.color = Brain.color(this);
        orb.mode = mode;
        int size = dp(120);   // V8float: big enough for the glowing dotted sphere, so nothing is cut off
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = prefs.getInt("orbX", getResources().getDisplayMetrics().widthPixels - size - dp(8));
        lp.y = prefs.getInt("orbY", getResources().getDisplayMetrics().heightPixels / 3);
        orb.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - sx) + Math.abs(e.getRawY() - sy) > dp(8)) moved = true;
                        if (moved) { lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy); try { wm.updateViewLayout(v, lp); } catch (Exception x) { } showBin(true, overBin(e)); }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved && overBin(e)) { showBin(false, false); finishSession(true); return true; }   // V34: dropped on the X = close JARVIS
                        showBin(false, false);
                        if (moved) prefs.edit().putInt("orbX", lp.x).putInt("orbY", lp.y).apply();
                        else if (Agent.running()) Agent.stop();      // the circle is the Stop button while JARVIS works
                        else openPanel();
                        return true;
                }
                return false;
            }
        });
        try { wm.addView(orb, lp); } catch (Exception e) { orb = null; }
    }

    /** V34: a round X at the bottom while the circle is dragged; drop the circle on it to close JARVIS */
    android.widget.TextView bin;

    boolean overBin(MotionEvent e) {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return e.getRawY() > m.heightPixels - dp(170) && Math.abs(e.getRawX() - m.widthPixels / 2f) < dp(90);
    }

    /** DRAG_V1: the bar only has to be dropped low on the screen, near the X */
    boolean inBin(MotionEvent e) { return e.getRawY() > getResources().getDisplayMetrics().heightPixels - dp(210); }

    void showBin(boolean show, boolean hot) {
        if (!show) { if (bin != null) { try { wm.removeView(bin); } catch (Exception x) { } bin = null; } return; }
        if (bin == null) {
            bin = new android.widget.TextView(this);
            bin.setText("✕");
            bin.setTextSize(26);
            bin.setTextColor(Color.WHITE);
            bin.setGravity(Gravity.CENTER);
            WindowManager.LayoutParams bp = new WindowManager.LayoutParams(dp(72), dp(72), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
            bp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            bp.y = dp(70);
            try { wm.addView(bin, bp); } catch (Exception x) { bin = null; return; }
        }
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(hot ? 0xEEFF3B3B : 0x99000000);
        g.setStroke(dp(2), Color.WHITE);
        bin.setBackground(g);
    }

    void openPanel() {
        try {
            Intent i = new Intent(this, AssistActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            i.putExtra("fromOrb", true);
            startActivity(i);
        } catch (Exception e) { }
    }

    /** the floating circle: the owner's light colour; breathes while waiting, grows with the voice, spins while thinking */
    static class Orb extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        volatile float level = 0;
        float shown = 0;
        volatile int mode = 0;
        int color = 0xFF22E0FF;
        Orb(Context c) { super(c); }

        /** V8glass: solid glass ball for the floating orb (no dots): glossy, lit from the top-left, with a rim */
        /** V8arc: the new floating ball: silver ring, dark face, two pairs of neon arcs. The inner pair vibrates while JARVIS speaks. */
        private void arcStroke(Canvas cv, float x, float y, float r, float start, float sweep, int color, float w) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)));
            p.setStrokeWidth(w * 3);
            cv.drawArc(new android.graphics.RectF(x - r, y - r, x + r, y + r), start, sweep, false, p);
            p.setColor(color);
            p.setStrokeWidth(w);
            cv.drawArc(new android.graphics.RectF(x - r, y - r, x + r, y + r), start, sweep, false, p);
        }

        void drawGlass(Canvas cv, float cx, float cy, float R) {
            float t = (System.currentTimeMillis() % 100000) / 1000f;
            float level = Math.min(1f, shown);
            float vib = mode == 3 ? (float) Math.sin(t * 38) * R * 0.06f * (0.5f + level)
                    : mode == 1 ? (float) Math.sin(t * 22) * R * 0.03f * level
                    : 0f;
            // silver ring
            p.setStyle(Paint.Style.FILL);
            p.setShader(new android.graphics.RadialGradient(cx, cy, R,
                    new int[]{0xFFFFFFFF, 0xFFC9D0D9, 0xFF8A93A0}, new float[]{0.72f, 0.93f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, R, p);
            p.setShader(null);
            // dark face
            p.setColor(0xFF0B0E14);
            cv.drawCircle(cx, cy, R * 0.92f, p);
            float w = R * 0.07f;
            float off = R * 0.12f;
            // left pair (outer cyan, inner blue-violet); the inner one vibrates
            arcStroke(cv, cx - off, cy, R * 0.62f, 145, 70, 0xFF3FE6FF, w);
            arcStroke(cv, cx - off + vib, cy, R * 0.36f, 150, 60, 0xFF7A8CFF, w);
            // right pair (inner violet-pink, outer coral); the inner one vibrates the other way
            arcStroke(cv, cx + off, cy, R * 0.62f, -35, 70, 0xFFFF5C8A, w);
            arcStroke(cv, cx + off - vib, cy, R * 0.36f, -30, 60, 0xFFE05CFF, w);
            if (Agent.running()) {          // AGENT_V1: white Stop sign while JARVIS works on the screen
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                cv.drawCircle(cx, cy, R * 0.30f, p);
                p.setColor(0xFF0B0E14);
                cv.drawRoundRect(cx - R * 0.11f, cy - R * 0.11f, cx + R * 0.11f, cy + R * 0.11f, R * 0.03f, R * 0.03f, p);
            }
        }

        @Override protected void onDraw(Canvas cv) {
            // V8orb: glowing blue-to-red sphere with rotating light arcs (like the reference), pulsing when listening or speaking
            float w = getWidth(), hh = getHeight(), cx = w / 2, cy = hh / 2, r = Math.min(w, hh) * 0.25f;
            float t = (System.currentTimeMillis() % 100000) / 1000f;
            shown += (level - shown) * 0.3f;
            float pulse = mode == 3 ? (float) (Math.sin(t * 9) * 0.5 + 0.5) * r * 0.18f
                    : mode == 1 ? shown * r * 0.45f
                    : mode == 2 ? (float) (Math.sin(t * 4) * 0.5 + 0.5) * r * 0.10f
                    : (float) (Math.sin(t * 2) * 0.5 + 0.5) * r * 0.05f;
            float R = r + pulse;
            p.setStyle(Paint.Style.FILL);
            drawGlass(cv, cx, cy, R);
            postInvalidateDelayed(mode == 0 ? 90 : 25);        // FAST_V1: a calm picture leaves the phone free for the answer
        }
    }

    /** a RecognitionListener with empty methods, so only the needed ones are written */
    static class Rl implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle p) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float v) { }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int t, Bundle p) { }
        @Override public void onPartialResults(Bundle p) { }
        @Override public void onResults(Bundle p) { }
        @Override public void onError(int e) { }
    }
}
