package com.shreyas.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.database.Cursor;
import android.provider.ContactsContract;
import org.json.JSONArray;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** JARVIS for Android: shows the JARVIS page and gives it real phone powers
 *  (listen, speak, open apps, call, send WhatsApp) through the "AndroidJarvis" bridge. */
public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    // DASHBOARD_INSIDE: the page's files are in the app (assets/jarvis). The old address is kept only as a name, so what
    // the owner saved in the page is still there; nothing is loaded from that website.
    static final String HOST = "shreyas66664mech.github.io", HOME = "https://" + HOST + "/jarvis/?app=1";

    static boolean ours(Uri u) { return "https".equals(u.getScheme()) && HOST.equals(u.getHost()) && String.valueOf(u.getPath()).startsWith("/jarvis/"); }

    /** a file of the page from inside the app; null = some other website, load it normally */
    static android.webkit.WebResourceResponse file(Context c, Uri u) {
        if (!HOST.equals(u.getHost())) return null;
        String p = String.valueOf(u.getPath());
        java.util.Map<String, String> head = new java.util.HashMap<>();
        head.put("Cache-Control", "no-store");
        try {
            if (!ours(u) || p.contains("..")) throw new java.io.IOException("not ours");
            p = p.substring("/jarvis/".length());
            if (p.isEmpty()) p = "index.html";
            java.io.InputStream in = c.getAssets().open("jarvis/" + p);
            String x = p.substring(p.lastIndexOf('.') + 1);
            boolean text = x.matches("html|js|json");
            String type = x.equals("html") ? "text/html" : x.equals("js") ? "text/javascript" : x.equals("json") ? "application/json"
                    : x.equals("png") ? "image/png" : x.equals("webp") ? "image/webp" : x.equals("glb") ? "model/gltf-binary" : "application/octet-stream";
            return new android.webkit.WebResourceResponse(type, text ? "utf-8" : null, 200, "OK", head, in);
        } catch (java.io.IOException e) {
            return new android.webkit.WebResourceResponse("text/plain", "utf-8", 404, "Not Found", head, new java.io.ByteArrayInputStream(new byte[0]));
        }
    }
    static MainActivity current;

    WebView web;
    TextToSpeech tts;
    volatile boolean ttsReady = false;
    SpeechRecognizer sr;
    boolean wantListen = false, srRunning = false, resumed = false;
    String srLang = "en-IN";
    final Handler h = new Handler(Looper.getMainLooper());
    AudioManager audio;
    volatile long lastSpoke = 0;
    // V4_VOICE_CONTACTS: female English voices, best first (Google speech services names)
    static final String[] FEMALE = {"en-in-x-ena", "en-in-x-ahp", "en-in-x-cxx", "en-us-x-tpf", "en-us-x-sfg",
            "en-us-x-iob", "en-gb-x-gba", "en-gb-x-fis", "en-au-x-afh", "en-au-x-aua"};
    Voice enVoice = null;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setBackgroundColor(0xFF050A12);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (ours(u)) return false;
                if (!r.isForMainFrame()) return true;
                openUri(u);                         // any other link opens in its own app
                return true;
            }
            @Override
            public void onPageFinished(WebView v, String url) { if (ours(Uri.parse(url))) giveKey(); }
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return file(getApplicationContext(), r.getUrl()); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest r) {
                h.post(() -> { if (HOST.equals(r.getOrigin().getHost())) r.grant(r.getResources()); else r.deny(); });
            }
        });
        final Context app = getApplicationContext();
        android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(new android.webkit.ServiceWorkerClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebResourceRequest r) { return file(app, r.getUrl()); }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidJarvis");
        setContentView(web);
        web.loadUrl(HOME);

        tts = new TextToSpeech(this, this);
        List<String> need = new ArrayList<>();
        need.add(Manifest.permission.RECORD_AUDIO);
        need.add(Manifest.permission.CALL_PHONE);
        need.add(Manifest.permission.CAMERA);          // gesture mode
        need.add(Manifest.permission.READ_CONTACTS);   // find anyone in the phone book
        List<String> ask = new ArrayList<>();
        for (String p : need) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) ask.add(p);
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 1);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            h.postDelayed(() -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2), 4000);
        h.postDelayed(this::assistantTip, 6000);                          // ASSISTANT_V3
        h.postDelayed(this::firstVoice, 2500);                            // V32: learn the owner's voice once
        if (WakeService.isOn(this)) try { startForegroundService(new Intent(this, WakeService.class)); } catch (Exception e) { }
    }

    /** the page uses the name and key saved in the app's setup screen (they stay on this phone) */
    void giveKey() {
        android.content.SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        String k = p.getString("gkey", ""), n = p.getString("name", "");
        web.evaluateJavascript("try{(function(k,n){if(k){gkey=k;store.set('jarvis.gkey',k)}if(n){uname=n;store.set('jarvis.name',n);"
            + "document.getElementById('uname').textContent=n.toUpperCase()}"
            + "document.getElementById('brainT').textContent=gkey?'ONLINE':'NEEDS KEY';if(gkey)document.getElementById('startnote').textContent=''"
            + "})(" + JSONObject.quote(k) + "," + JSONObject.quote(n) + ")}catch(e){}", v -> copyKey());
        Names.tell(this);
    }

    /** ASSISTANT_V3: the panel needs the key and name the owner typed into the JARVIS page (kept in this app only) */
    void copyKey() {
        if (web == null) return;
        web.evaluateJavascript("JSON.stringify([localStorage.getItem('jarvis.gkey')||'',localStorage.getItem('jarvis.name')||'',localStorage.getItem('jarvis.lang')||''])", v -> {
            try {
                org.json.JSONArray a = new org.json.JSONArray(new org.json.JSONTokener(v).nextValue().toString());
                android.content.SharedPreferences.Editor e = getSharedPreferences("jarvis", MODE_PRIVATE).edit();
                String k = unq(a.optString(0)), n = unq(a.optString(1));
                if (!k.isEmpty()) e.putString("gkey", k);
                if (!n.isEmpty()) e.putString("name", n);
                e.apply();
            } catch (Exception x) { }
        });
    }

    static String unq(String s) {
        s = s == null ? "" : s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s.trim();
    }


    /** OWNER_V1: the first time, learn the owner's voice and face */
    void firstVoice() {
        if (!resumed || !VoiceGate.setupNow(this)) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { h.postDelayed(this::firstVoice, 3000); return; }
        stopSr();
        startActivity(new Intent(this, EnrollActivity.class).putExtra("thenPanel", false));
    }

    /* OWNER_V1: when the owner is known, the page hears only what the owner says (or everybody in guest mode) */
    Ear ownEar;

    void startOwn() {
        srRunning = true;
        final android.content.Intent want = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        want.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        want.putExtra(RecognizerIntent.EXTRA_LANGUAGE, srLang);
        want.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        want.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        if (Build.VERSION.SDK_INT >= 33) want.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, Names.hints(SessionService.HINTS));
        ownEar = new Ear(this, new Ear.Listener() {
            LiveWords w;
            volatile VoicePrint.Result who;
            volatile Thread check;
            volatile short[] lastPcm;
            @Override public void level(float v) { }
            @Override public void speechStarted() {
                if (w != null) w.cancel();
                if (ownEar != null) ownEar.endSilenceMs = 800;
                w = new LiveWords(MainActivity.this, want, new LiveWords.Out() {
                    @Override public void partial(String s) { Ear e = ownEar; if (e != null) e.endSilenceMs = Brain.unfinished(s) ? 1900 : 800; }
                    @Override public void words(ArrayList<String> r, float[] conf, int e) {
                        final Thread t = check;
                        if (r == null && e != 0 && e != SpeechRecognizer.ERROR_NO_MATCH && e != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && lastPcm != null) {
                            final short[] again = lastPcm;            // busy: give it the same sentence once more
                            lastPcm = null;
                            final LiveWords.Out me = this;
                            h.postDelayed(() -> { LiveWords x = new LiveWords(MainActivity.this, want, me); x.add(again, 0, again.length); x.end(); }, 500);
                            return;
                        }
                        new Thread(() -> {                         // wait for the voice check, then decide
                            try { if (t != null) t.join(4000); } catch (InterruptedException x) { }
                            final VoicePrint.Result v = who;
                            h.post(() -> ownHeard(r, v));
                        }).start();
                    }
                });
            }
            @Override public void piece(short[] pcm, int len) { if (w != null) w.add(pcm, 0, len); }
            @Override public void dropped() { if (w != null) w.cancel(); w = null; }
            @Override public void sentence(short[] pcm, int len) {
                who = null;
                lastPcm = pcm;
                Ear e = ownEar;
                if (e != null) e.hold = true;                      // one sentence at a time
                check = new Thread(() -> who = VoiceGate.check(MainActivity.this, pcm, len));
                check.start();
                w.end();
                w = null;
            }
        });
        ownEar.endSilenceMs = 800;
        ownEar.start();
    }

    void ownHeard(ArrayList<String> r, VoicePrint.Result who) {
        if (ownEar == null) return;
        ownEar.hold = false;
        if (VoiceGate.testModel != null) VoiceGate.log(this, "test words " + r);
        if (r == null || r.isEmpty()) return;
        String t = Brain.pick(Names.canon(r), null);
        boolean owner = who == null ? !VoiceGate.enrolled(this) : who.ok;
        int k = Brain.control(t);
        if (!owner && (k != 0 || !VoiceGate.guest(this))) return;
        if (k != 0) {
            Brain b = new Brain(this);
            b.byOwner = owner;
            Brain.Reply a = b.voice(t.toLowerCase(Locale.ROOT));
            if (a == null) return;
            if (ttsReady) {
                final Ear mine = ownEar;
                mine.hold = true;                                  // do not listen to our own answer
                tts.speak(a.say, TextToSpeech.QUEUE_FLUSH, null, "owner");
                h.postDelayed(() -> mine.hold = false, 1200 + a.say.length() * 70L);
            }
            if (a.act != null) { stopSr(); h.postDelayed(a.act, 1500); }
            return;
        }
        if (owner && toLaptop(t)) return;
        js("window.__ajHeard&&__ajHeard(" + JSONObject.quote(t) + ",true)");
    }

    /** PHONE_ORDERS: "tell my laptop to ..." said to the full-screen dashboard: the talking panel takes it to the laptop */
    boolean toLaptop(String t) {
        if (Names.maybe(t)) { toPanel(t); return true; }               // NAMES_V1, SCAN_V1
        if (Brain.placing() || Brain.pick != null && System.currentTimeMillis() < Brain.pickUntil || Brain.callAndSay(t.toLowerCase(java.util.Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim()) || Brain.talkOrder(t.toLowerCase(java.util.Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim()) != null) { toPanel(t); return true; }      // PHONETALK: also without a laptop
        if (LinkService.key(this) == null || Brain.talkOrder(t.toLowerCase(java.util.Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim()) == null && LinkService.order(t) == null && !LinkService.maybe(t)) return false;
        toPanel(t);
        return true;
    }

    void toPanel(String t) { startActivity(new Intent(this, AssistActivity.class).putExtra("key", AssistActivity.KEY).putExtra("command", t).putExtra("checked", true)); }

    void speakShort(String s) { if (ttsReady) tts.speak(Names.out(s), TextToSpeech.QUEUE_FLUSH, null, "owner"); }

    /** ASSISTANT_V3: once, show how to make JARVIS the phone's assistant (hold home / power to talk) */
    void assistantTip() {
        android.content.SharedPreferences p = getSharedPreferences("jarvis", MODE_PRIVATE);
        if (p.getBoolean("tipShown", false) || isFinishing()) return;
        p.edit().putBoolean("tipShown", true).apply();
        new android.app.AlertDialog.Builder(this)
            .setTitle("Use JARVIS like Alexa")
            .setMessage("Make JARVIS your phone's assistant, then hold the home button (or the power button) and talk - from any app, even the lock screen.\n\n"
                + "On the next screen choose: Digital assistant app → JARVIS.\n\n"
                + "Other ways: the \"Ask JARVIS\" icon, the JARVIS tile in quick settings, or say \"always listen on\" for Hey Jarvis.")
            .setPositiveButton("Open settings", (d, w) -> {
                try { startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)); }
                catch (Exception e) { try { startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)); } catch (Exception x) { } }
            })
            .setNegativeButton("Later", null)
            .show();
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) return;
        ttsReady = true;
        enVoice = pickVoice(getSharedPreferences("jarvis", MODE_PRIVATE).getString("voice", ""));
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { js("window.__ajSpoken&&__ajSpoken(" + JSONObject.quote(id) + ")"); }
            @Override public void onError(String id) { js("window.__ajSpoken&&__ajSpoken(" + JSONObject.quote(id) + ")"); }
        });
    }

    /** installed female English voices, local (offline, clearer) ones first */
    List<Voice> femaleVoices() {
        List<Voice> out = new ArrayList<>();
        try {
            java.util.Set<Voice> all = tts.getVoices();
            if (all == null) return out;
            for (String f : FEMALE) {
                Voice local = null, net = null;
                for (Voice v : all) {
                    String n = v.getName().toLowerCase(Locale.ROOT);
                    if (!n.startsWith(f) || v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                    if (n.endsWith("-local")) local = v; else if (net == null) net = v;
                }
                if (local != null) out.add(local); else if (net != null) out.add(net);
            }
        } catch (Exception e) { }
        return out;
    }
    Voice pickVoice(String want) {
        List<Voice> l = femaleVoices();
        for (Voice v : l) if (v.getName().equals(want)) return v;
        return l.isEmpty() ? null : l.get(0);
    }
    static String niceName(Voice v) {
        if (v == null) return "default voice";
        String n = v.getName().toLowerCase(Locale.ROOT);
        String c = n.startsWith("en-in") ? "Indian" : n.startsWith("en-us") ? "American" : n.startsWith("en-gb") ? "British" : n.startsWith("en-au") ? "Australian" : "English";
        return c + " female voice " + n.replaceAll("^..-..-x-(...).*$", "$1").toUpperCase(Locale.ROOT);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        for (int i = 0; i < perms.length; i++)
            if (Manifest.permission.READ_CONTACTS.equals(perms[i]))
                js("window.__ajContacts&&__ajContacts(" + (res[i] == PackageManager.PERMISSION_GRANTED) + ")");
    }

    void js(String code) { h.post(() -> { if (web != null) web.evaluateJavascript(code, null); }); }

    boolean openUri(Uri u) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) { return false; }
    }

    /* ---------------- listening (Android's own speech recognizer) ---------------- */
    void startSr() {
        if (!wantListen || !resumed || srRunning) return;
        // V32: a JARVIS conversation is running and has the microphone: the page waits until "go back Jarvis"
        if (audio.isMusicActive()) { h.postDelayed(this::startSr, 1500); return; }   // listening would pause what is playing
        if (SessionService.active()) { h.postDelayed(this::startSr, 2000); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("window.__ajHeardError&&__ajHeardError('none')"); return; }
        if (VoiceGate.enrolled(this) && LiveWords.can()) { startOwn(); return; }      // OWNER_V1
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { }
                @Override public void onBeginningOfSpeech() { }
                @Override public void onRmsChanged(float v) { }
                @Override public void onBufferReceived(byte[] b) { }
                @Override public void onEndOfSpeech() { }
                @Override public void onEvent(int t, Bundle p) { }
                @Override public void onPartialResults(Bundle p) {
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && r.get(0).trim().length() > 0)
                        js("window.__ajHeard&&__ajHeard(" + JSONObject.quote(Names.canon(r.get(0))) + ",false)");
                }
                @Override public void onResults(Bundle p) {
                    srRunning = false;
                    ArrayList<String> r = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && !(!VoiceGate.enrolled(MainActivity.this) && toLaptop(Names.canon(r.get(0)))))
                        js("window.__ajHeard&&__ajHeard(" + JSONObject.quote(Names.canon(r.get(0))) + ",true)");
                    h.postDelayed(MainActivity.this::startSr, 150);
                }
                @Override public void onError(int e) {
                    srRunning = false;
                    if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { js("window.__ajHeardError&&__ajHeardError('permission')"); return; }
                    long wait = e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 900 : e == SpeechRecognizer.ERROR_NETWORK ? 2000 : 250;
                    if (e == SpeechRecognizer.ERROR_CLIENT || e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                        try { sr.destroy(); } catch (Exception x) { }
                        sr = null;
                    }
                    h.postDelayed(MainActivity.this::startSr, wait);
                }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, srLang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        muteBeep();
        try { sr.startListening(i); srRunning = true; } catch (Exception e) { srRunning = false; h.postDelayed(this::startSr, 800); }
    }

    void stopSr() {
        srRunning = false;
        if (ownEar != null) { ownEar.stop(); ownEar = null; }
        if (sr != null) { try { sr.cancel(); } catch (Exception e) { } }
    }

    /** Android beeps every time listening restarts: mute that short beep. */
    void muteBeep() {
        try {
            if (tts != null && tts.isSpeaking()) return;
            if (System.currentTimeMillis() - lastSpoke < 1500) return;
            if (audio.isMusicActive()) return;                // ASSISTANT_V3: never cut music or YouTube
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            h.postDelayed(() -> {
                try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception e) { }
            }, 450);
        } catch (Exception e) { }
    }

    @Override protected void onResume() { super.onResume(); resumed = true; current = this; h.postDelayed(this::startSr, 400); js("window.__ajResume&&__ajResume()"); }
    @Override protected void onPause() { super.onPause(); resumed = false; stopSr(); copyKey(); }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack(); else moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        if (ownEar != null) { ownEar.stop(); ownEar = null; }
        try { if (sr != null) sr.destroy(); } catch (Exception e) { }
        try { if (tts != null) tts.shutdown(); } catch (Exception e) { }
        super.onDestroy();
    }

    /** the dashboard is open and listening, so the background listener rests */
    static boolean listening() { MainActivity m = current; return m != null && m.resumed && m.wantListen; }

    static void backToJarvis(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        c.startActivity(i);
    }

    boolean autoSendOn() {
        String on = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(new ComponentName(this, SendService.class).flattenToString());
    }

    /* ---------------- the bridge the JARVIS page talks to ---------------- */
    class Bridge {
        /* NAMES_V1 + SCAN_V1: the settings of the dashboard */
        static final String NO = "Guest mode is on. Only my owner can change that.";
        @JavascriptInterface public String names() {
            try { return new JSONObject().put("owner", Names.owner(MainActivity.this)).put("bot", Names.bot).put("linked", LinkService.key(MainActivity.this) != null).toString(); } catch (Exception e) { return "null"; }
        }
        @JavascriptInterface public String canon(String t) { return Names.canon(t); }
        /** "" = saved, otherwise what is wrong */
        @JavascriptInterface public String saveNames(String owner, String bot) {
            Context c = MainActivity.this;
            String o = owner == null ? "" : owner.trim(), b = bot == null || bot.trim().isEmpty() ? "JARVIS" : bot.trim();
            boolean newO = !o.equals(Names.owner(c)), newB = !b.equalsIgnoreCase(Names.bot);
            if (!newO && !newB) return "";
            if (Names.locked(c)) return NO;
            if (newO && !o.isEmpty() && Names.valid(o) == null) return "Your name: 2 to 20 letters, and not an everyday word.";
            if (newB && Names.valid(b) == null) return "My name: 2 to 20 letters, and not an everyday word like open or stop.";
            if (newO) Names.setOwner(c, o.isEmpty() ? "" : Names.valid(o));
            if (newB) Names.setBot(c, Names.valid(b));
            return "";
        }
        @JavascriptInterface public String connectLaptop() {
            if (Names.locked(MainActivity.this)) return NO;
            h.post(() -> Names.scan(MainActivity.this));
            return "";
        }
        /** typed or said to the page: names and the scanner belong to the talking panel */
        @JavascriptInterface public String takes(String t) {
            if (!Names.maybe(t)) return "";
            if (Names.locked(MainActivity.this)) return Names.order(t) != null || LinkService.SCAN.equals(LinkService.order(t)) ? NO : "";
            h.post(() -> toPanel(t));
            return "yes";
        }
        @JavascriptInterface public String version() { return "1.13"; }
        @JavascriptInterface public String voiceName() { return niceName(enVoice); }
        @JavascriptInterface public String nextVoice() {
            if (!ttsReady) return "";
            List<Voice> l = femaleVoices();
            if (l.isEmpty()) return "";
            int i = enVoice == null ? -1 : l.indexOf(enVoice);
            enVoice = l.get((i + 1) % l.size());
            getSharedPreferences("jarvis", MODE_PRIVATE).edit().putString("voice", enVoice.getName()).apply();
            return niceName(enVoice);
        }
        @JavascriptInterface public boolean hasContacts() {
            return checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        }
        @JavascriptInterface public void requestContacts() {
            h.post(() -> {
                if (hasContacts()) js("window.__ajContacts&&__ajContacts(true)");
                else requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 2);
            });
        }
        /** the phone's address book as JSON [{name, phone}] — stays on the phone */
        @JavascriptInterface public String contacts() {
            JSONArray out = new JSONArray();
            if (!hasContacts()) return out.toString();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            String[] cols = {ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER};
            try (Cursor c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols, null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
                while (c != null && c.moveToNext() && out.length() < 5000) {
                    String name = c.getString(0), num = c.getString(1);
                    if (name == null || num == null) continue;
                    String key = name.trim().toLowerCase(Locale.ROOT) + "|" + num.replaceAll("\\D", "");
                    if (!seen.add(key)) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", name.trim()); o.put("phone", num.trim());
                    out.put(o);
                }
            } catch (Exception e) { }
            return out.toString();
        }

        @JavascriptInterface public boolean speak(String text, String lang, String id) {
            lastSpoke = System.currentTimeMillis();
            if (!ttsReady) return false;
            Locale loc = Locale.forLanguageTag(lang == null || lang.isEmpty() ? "en-IN" : lang);
            int ok = tts.isLanguageAvailable(loc);
            if (ok < TextToSpeech.LANG_AVAILABLE) return false;     // e.g. no Kannada voice: the page uses the online voice
            if (enVoice != null && "en".equals(loc.getLanguage())) tts.setVoice(enVoice); else tts.setLanguage(loc);
            tts.setSpeechRate(1.0f);
            tts.setPitch(1.0f);
            Bundle p = new Bundle();
            p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
            return tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, id) == TextToSpeech.SUCCESS;
        }

        @JavascriptInterface public void stopSpeaking() { if (tts != null) tts.stop(); }

        @JavascriptInterface public void listen(boolean on, String lang) {
            h.post(() -> {
                boolean langChanged = lang != null && !lang.equals(srLang);
                if (lang != null) srLang = lang;
                wantListen = on;
                if (!on || langChanged) stopSr();
                if (on) h.postDelayed(MainActivity.this::startSr, 120);
            });
        }

        @JavascriptInterface public boolean open(String url) { return openUri(Uri.parse(url)); }

        @JavascriptInterface public boolean youtube(String q) {
            try {
                Intent i = new Intent(Intent.ACTION_SEARCH);
                i.setPackage("com.google.android.youtube");
                i.putExtra("query", q);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return true;
            } catch (Exception e) {
                try { return openUri(Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(q, "UTF-8"))); }
                catch (Exception x) { return false; }
            }
        }

        /** Opens an installed app by its name ("camera", "Spotify", "settings"). Returns the app's name or "". */
        @JavascriptInterface public String openApp(String name) {
            String n = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
            if (n.isEmpty()) return "";
            PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = pm.queryIntentActivities(q, 0);
            ResolveInfo best = null;
            int bestScore = 0;
            for (ResolveInfo r : apps) {
                String label = String.valueOf(r.loadLabel(pm)).toLowerCase(Locale.ROOT);
                int score = label.equals(n) ? 3 : label.startsWith(n) ? 2 : (label.contains(n) || n.contains(label)) ? 1 : 0;
                if (score > bestScore) { bestScore = score; best = r; }
            }
            if (best == null) return "";
            Intent i = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
            if (i == null) return "";
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return String.valueOf(best.loadLabel(pm));
        }

        /** ADD_CONTACT_PATCH: open the phone's own "new contact" screen with the name and number filled in */
        @JavascriptInterface public boolean addContact(String name, String number) {
            try {
                Intent i = new Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI);
                i.setType(ContactsContract.RawContacts.CONTENT_TYPE);
                i.putExtra(ContactsContract.Intents.Insert.NAME, name);
                i.putExtra(ContactsContract.Intents.Insert.PHONE, number);
                i.putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE);
                i.putExtra("finishActivityOnSaveCompleted", true);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface public boolean call(String number) {
            try {
                boolean can = checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
                Intent i = new Intent(can ? Intent.ACTION_CALL : Intent.ACTION_DIAL, Uri.parse("tel:" + number));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return can;
            } catch (Exception e) { return false; }
        }

        /** Opens the WhatsApp chat with the message typed in; with auto send on, Send is pressed for you. */
        @JavascriptInterface public boolean whatsapp(String phone, String text) {
            boolean auto = autoSendOn();
            if (auto) SendService.arm("whatsapp", text); else SendService.pending = 0;
            try {
                Uri u = Uri.parse("https://api.whatsapp.com/send?phone=" + phone + "&text=" + URLEncoder.encode(text, "UTF-8"));
                Intent i = new Intent(Intent.ACTION_VIEW, u);
                i.setPackage("com.whatsapp");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(i); } catch (Exception e) { i.setPackage(null); startActivity(i); }
            } catch (Exception e) { SendService.pending = 0; return false; }
            return auto;
        }

        @JavascriptInterface public boolean autoSendOn() { return MainActivity.this.autoSendOn(); }

        /** open the Instagram chat with @user; with auto send on, JARVIS types the message and presses Send */
        @JavascriptInterface public boolean instagram(String user, String text) {
            boolean auto = autoSendOn();
            if (auto) SendService.arm("instagram", text); else SendService.pending = 0;
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://ig.me/m/" + Uri.encode(user)));
                i.setPackage("com.instagram.android");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { startActivity(i); } catch (Exception e) { i.setPackage(null); startActivity(i); }
            } catch (Exception e) { SendService.pending = 0; return false; }
            return auto;
        }

        @JavascriptInterface public void openAppInfo() {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }

        @JavascriptInterface public void openAutoSendSettings() {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }
    }
}
