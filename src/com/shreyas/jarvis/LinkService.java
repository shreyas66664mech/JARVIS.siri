package com.shreyas.jarvis;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** CALL_V1: the line to the owner's laptop. When the laptop has finished a task, this phone rings like a call.
 *  Both sides share one secret key (given over the USB cable). Every message is locked with it (AES-GCM);
 *  the free relay ntfy.sh in the middle only sees locked text. */
public class LinkService extends Service {
    static final String SPARE = "https://ntfy.adminforge.de/";      // TWO_LINES: a second relay, allowed by the owner on 29 Dec 2026; "" = none
    static volatile long full = 0;
    static final String RELAY = "https://ntfy.sh/", CH = "jarvis_link", CH_CALL = "jarvis_call", CH_MISS = "jarvis_missed";
    static volatile LinkService me;

    // the call that is going on: 0 none, 1 ringing, 2 talking
    static volatile int state = 0;
    static volatile String call = "", text = "";
    static volatile boolean asking = false;          // the laptop waits for a yes or no
    static volatile boolean once = false;            // one order ("tell my laptop to ..."), then the phone's JARVIS goes on as usual
    static volatile boolean keep = false;            // PHONETALK: also without a laptop, to ring the owner with an answer
    int rings = 0;
    static boolean own() { return call.startsWith("own-"); }
    static boolean bye(String t) { String l = t.toLowerCase(Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim(); return l.matches(BYE) || l.matches("no|thank you|thanks|ok|okay|ok thank you|okay thank you|okay thanks"); }
    static String from() { return own() ? "I have an answer for you" : "Your laptop is calling"; }

    /** PHONETALK: this phone's own JARVIS rings its owner */
    static void ringOwn(Context c, String t) {
        keep = true;
        if (me == null) try { c.startForegroundService(new Intent(c, LinkService.class)); } catch (Exception e) { android.util.Log.i("JLINK", "own: " + e); }
        for (int i = 0; i < 40 && (me == null || state == 2); i++) Ear.sleep(250);
        final LinkService s = me;
        if (s == null) return;
        s.h.post(() -> { call = "own-" + System.currentTimeMillis(); text = t; asking = false; once = false; s.rings = 0; s.ring(call, 0); });
    }

    /** the owner did not pick up: the answer goes to their own WhatsApp chat too, when I know the number and the phone is open */
    void writeOwn() {
        if (!own()) return;
        final String n = getSharedPreferences("jarvis", MODE_PRIVATE).getString("myNumber", ""), t = text;
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        if (n.isEmpty() || km != null && km.isKeyguardLocked()) return;
        new Thread(() -> PhoneTalk.note("message to the owner " + new PhoneTalk(new Brain(this), new String[]{"you", n, ""}).write(n, "This is " + Names.bot + ". You missed my call. " + t))).start();
    }
    static volatile String knock = "", order = "";   // PHONE_ORDERS: waiting for the laptop to open

    final Handler h = new Handler(Looper.getMainLooper());
    final Object nap = new Object();
    final ArrayDeque<String> seen = new ArrayDeque<>();
    volatile boolean run = false;
    volatile long lastLine = 0;
    volatile HttpURLConnection con, con2;
    MediaPlayer ringer;
    ConnectivityManager.NetworkCallback net;

    /* ---------------- the secret key ---------------- */
    static File file(Context c) { return new File(c.getNoBackupFilesDir(), "link.key"); }

    static byte[] key(Context c) {
        try { byte[] k = Files.readAllBytes(file(c).toPath()); return k.length == 32 ? k : null; } catch (Exception e) { return null; }
    }

    static String pair(Context c, String b64) {
        try {
            byte[] k = Base64.getDecoder().decode(b64);
            if (k.length != 32) return "bad key";
            Files.write(file(c).toPath(), k);
            c.stopService(new Intent(c, LinkService.class));
            VoiceGate.prefs(c).edit().remove("linkSince").remove("linkSince2").apply();        // SCAN_V1: a new laptop, a new line
            new Handler(Looper.getMainLooper()).postDelayed(() -> { VoiceGate.prefs(c).edit().remove("linkSince").remove("linkSince2").apply(); start(c); }, 700);
            return "linked";
        } catch (Exception e) { return "bad key"; }
    }

    /** OWNERLINK_V1: the new connection did not work out, so the old one stays */
    static void back(Context c, byte[] old) {
        if (old != null) { pair(c, Base64.getEncoder().encodeToString(old)); return; }
        file(c).delete();
        c.stopService(new Intent(c, LinkService.class));
    }

    /** the key before this one: kept until the laptop has said that it uses the new one */
    static File before(Context c) { return new File(c.getNoBackupFilesDir(), "link.old"); }
    static byte[] older(Context c) { try { byte[] k = Files.readAllBytes(before(c).toPath()); return k.length == 32 ? k : null; } catch (Exception e) { return null; } }
    static volatile boolean settled = false;

    /** says "paired" with the new key until the laptop answers. Only when it surely never arrived, the old key comes back. */
    static void settle(Context c, byte[] old) {
        settled = false;
        final byte[] now = key(c);
        try { if (old != null) Files.write(before(c).toPath(), old); } catch (Exception e) { }
        new Thread(() -> {
            boolean tried = false;
            long end = System.currentTimeMillis() + 40000;
            Ear.sleep(1500);
            while (!settled && System.currentTimeMillis() < end) {
                LinkService s = me;
                if (s != null && s.lastLine > 0) {
                    tried = true;
                    try { LinkJoin.post(now, new JSONObject().put("k", "paired").put("c", "").put("text", Build.MODEL)); } catch (Exception e) { }
                    for (int i = 0; i < 12 && !settled; i++) Ear.sleep(500);
                } else Ear.sleep(500);
            }
            if (!settled && !tried && Arrays.equals(now, key(c))) back(c, old);
        }, "JSettle").start();
    }

    static void start(Context c) {
        if (me != null || key(c) == null) return;
        try { c.startForegroundService(new Intent(c, LinkService.class)); } catch (Exception e) { android.util.Log.i("JLINK", "start: " + e); }
    }

    /** called when the owner opens JARVIS: keep the line open, and ask once to be left awake while the phone rests */
    static void begin(android.app.Activity a) {
        if (key(a) == null) return;
        start(a);
        PowerManager pm = (PowerManager) a.getSystemService(POWER_SERVICE);
        SharedPreferences p = VoiceGate.prefs(a);
        if (pm.isIgnoringBatteryOptimizations(a.getPackageName()) || p.getBoolean("batteryAsked", false)) return;
        p.edit().putBoolean("batteryAsked", true).apply();
        try { a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:" + a.getPackageName()))); } catch (Exception e) { }
    }

    static String status(Context c) {
        LinkService s = me;
        PowerManager pm = (PowerManager) c.getSystemService(POWER_SERVICE);
        return (key(c) == null ? "no key" : "has key") + ", " + (s == null ? "not running" : s.lastLine == 0 ? "connecting" : "connected, last sign " + (System.currentTimeMillis() - s.lastLine) / 1000 + " s ago")
                + ", state " + state + ", battery free " + pm.isIgnoringBatteryOptimizations(c.getPackageName());
    }

    static String topic(byte[] key, String way) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        StringBuilder b = new StringBuilder("jv");
        for (byte x : m.doFinal(("topic " + way).getBytes(StandardCharsets.UTF_8))) b.append(String.format(Locale.ROOT, "%02x", x));
        return b.substring(0, 42);
    }

    static String lock(byte[] key, String way, JSONObject o) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        o.put("m", UUID.randomUUID().toString()).put("t", System.currentTimeMillis());
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(way.getBytes(StandardCharsets.UTF_8));
        byte[] x = c.doFinal(o.toString().getBytes(StandardCharsets.UTF_8));
        byte[] all = Arrays.copyOf(iv, 12 + x.length);
        System.arraycopy(x, 0, all, 12, x.length);
        return Base64.getEncoder().encodeToString(all);
    }

    static JSONObject unlock(byte[] key, String way, String s) throws Exception {
        byte[] a = Base64.getDecoder().decode(s);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, a, 0, 12));
        c.updateAAD(way.getBytes(StandardCharsets.UTF_8));
        return new JSONObject(new String(c.doFinal(a, 12, a.length - 12), StandardCharsets.UTF_8));
    }

    /* ---------------- the line ---------------- */
    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Line to the laptop", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel cc = new NotificationChannel(CH_CALL, "Calls from the laptop", NotificationManager.IMPORTANCE_HIGH);
        cc.setSound(null, null);                     // the ringing is done here, so it can stop at once
        cc.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(cc);
        nm.createNotificationChannel(new NotificationChannel(CH_MISS, "Missed calls from the laptop", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(this, CH).setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("JARVIS can call you")).setContentText(key(this) == null ? "With the answer from your call" : "Linked with your laptop").setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 31, new Intent(this, AssistActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
        try { startForeground(31, n); } catch (Exception e) { android.util.Log.i("JLINK", "foreground: " + e); stopSelf(); return; }
        me = this;
        run = true;
        new Thread(() -> loop(false), "JLink").start();
        if (!SPARE.isEmpty()) new Thread(() -> loop(true), "JLink2").start();
        try {
            net = new ConnectivityManager.NetworkCallback() { @Override public void onAvailable(Network x) { retry(); } };
            getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(net);
        } catch (Exception e) { net = null; }
        wakeUp(this);
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_STICKY; }

    @Override
    public void onDestroy() {
        run = false;
        if (me == this) me = null;
        stopRing();
        retry();
        try { if (net != null) getSystemService(ConnectivityManager.class).unregisterNetworkCallback(net); } catch (Exception e) { }
        super.onDestroy();
    }

    /** every 10 minutes: is the line still alive? */
    static void wakeUp(Context c) {
        PendingIntent p = PendingIntent.getBroadcast(c, 32, new Intent(c, LinkReceiver.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        ((AlarmManager) c.getSystemService(ALARM_SERVICE)).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 600000L, p);
    }

    static void check(Context c) {
        LinkService s = me;
        if (s == null) start(c); else if (System.currentTimeMillis() - s.lastLine > 100000) s.retry();
        if (key(c) != null) wakeUp(c);
    }

    void retry() {
        final HttpURLConnection x = con, x2 = con2;
        if (x2 != null) new Thread(x2::disconnect).start();
        if (x != null) new Thread(x::disconnect).start();
        synchronized (nap) { nap.notifyAll(); }
    }

    void loop(boolean two) {
        final String mark = two ? "linkSince2" : "linkSince";
        SharedPreferences p = VoiceGate.prefs(this);
        long wait = 2000;
        while (run) {
            byte[] k = key(this);
            if (k == null && keep) { synchronized (nap) { try { nap.wait(20000); } catch (InterruptedException e) { } } if (state == 0) keep = false; continue; }
            if (k == null) { h.post(this::stopSelf); return; }
            try {
                String since = p.getString(mark, "");
                if (since.isEmpty()) since = "" + System.currentTimeMillis() / 1000;
                HttpURLConnection x = (HttpURLConnection) new URL((two ? SPARE : RELAY) + topic(k, "pc") + "/json?since=" + since).openConnection();
                if (two) con2 = x; else con = x;
                x.setConnectTimeout(15000);
                x.setReadTimeout(100000);               // the relay gives a sign of life every 45 seconds
                x.setRequestProperty("Accept-Encoding", "identity");
                x.setRequestProperty("User-Agent", "JarvisAssistant/1.0");
                if (x.getResponseCode() != 200) throw new Exception("relay " + x.getResponseCode());
                try (BufferedReader r = new BufferedReader(new InputStreamReader(x.getInputStream(), StandardCharsets.UTF_8))) {
                    String l;
                    while (run && (l = r.readLine()) != null) {
                        lastLine = System.currentTimeMillis();
                        wait = 2000;
                        if (l.isEmpty()) continue;
                        JSONObject e = new JSONObject(l);
                        if (!"message".equals(e.optString("event"))) {
                            if (p.getString(mark, "").isEmpty()) p.edit().putString(mark, "" + e.optLong("time")).apply();
                            continue;
                        }
                        p.edit().putString(mark, e.getString("id")).apply();
                        JSONObject m;
                        try { m = unlock(k, "pc", e.optString("message")); } catch (Exception bad) { continue; }     // not from our laptop
                        String id = m.optString("m");
                        synchronized (seen) {
                            if (seen.contains(id)) continue;
                            seen.add(id);
                            if (seen.size() > 300) seen.poll();
                        }
                        PowerManager.WakeLock w = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:link");
                        w.acquire(20000);
                        h.post(() -> got(m));
                    }
                }
            } catch (Exception e) { android.util.Log.i("JLINK", "line: " + e.getClass().getSimpleName()); }
            finally { HttpURLConnection x = two ? con2 : con; if (two) con2 = null; else con = null; if (x != null) x.disconnect(); }
            if (!run) return;
            synchronized (nap) { try { nap.wait(wait); } catch (InterruptedException e) { } }
            wait = Math.min(120000, wait * 2);
        }
    }

    static void send(Context c, String kind, String words) { send(c, kind, words, null); }
    static void send(Context c, String kind, String words, String[] who) {
        if (own() && kind.matches("answer|missed|declined|ended")) return;
        final String id = call, door = knock;
        final byte[] k = key(c);
        if (k == null) return;
        new Thread(() -> {
            String body = null;              // FAST_V1: locked once (a message that arrives twice is known), and the line stays open
            for (int i = 0; i < 4; i++) {
                try {
                    JSONObject o = new JSONObject().put("k", kind).put("c", id);
                    if (words != null) o.put("text", words);
                    if (who != null) o.put("to", who[0]).put("num", who[1]);
                    if (kind.equals("dial")) { o.put("d", door); if ("?".equals(order)) o.put("q", 1); }
                    boolean two = !SPARE.isEmpty() && (System.currentTimeMillis() < full || i % 2 == 1);
                    HttpURLConnection x = (HttpURLConnection) new URL((two ? SPARE : RELAY) + topic(k, "ph")).openConnection();
                    x.setRequestMethod("POST");
                    x.setConnectTimeout(8000);
                    x.setReadTimeout(8000);
                    x.setDoOutput(true);
                    x.setRequestProperty("User-Agent", "JarvisAssistant/1.0");
                    try (OutputStream out = x.getOutputStream()) { if (body == null) body = lock(k, "ph", o); out.write(body.getBytes(StandardCharsets.UTF_8)); }
                    int code = x.getResponseCode();
                    Brain.read(code < 400 ? x.getInputStream() : x.getErrorStream());
                    if (code == 200) return;
                    if (code == 429 && !two) { full = System.currentTimeMillis() + 3600000L; if (SPARE.isEmpty()) { LinkService s = me; if (s != null && !knock.isEmpty()) s.h.post(s.noDoor); return; } }
                } catch (Exception e) { }
                Ear.sleep(i == 0 ? 200 : 1500 * i);
            }
        }).start();
    }

    /* ---------------- PHONE_ORDERS: the owner speaks to the laptop at any time ---------------- */
    static final String PC = "(?:laptop|lap top|computer|pc)", MY = "(?:my|the|our)";

    static final String SCAN = "!scan";              // SCAN_V1: "connect my laptop": the scanner, not a call

    /** null = not for the laptop, SCAN = open the scanner, "" = "call my laptop", "?" = "is my laptop on", otherwise the order itself */
    static String order(String heard) {
        String t = heard == null ? "" : heard.trim().replaceAll("[.?!,]+(?=\\s|$)", "").replaceAll("\\s+", " ").replaceAll("(?i)^((hey|ok|okay|please|jarvis|can you|could you) )+", "").replaceAll("(?i)( please| jarvis)+$", "");
        String l = t.toLowerCase(Locale.ROOT);
        String here = "(?:this |my |the )?(?:phone|mobile)", pc = "(?:" + MY + " |a |another |this )?(?:new |other )?" + PC;
        if (l.matches("(connect|link|pair|join|scan|add)( " + here + "( to| with| and)?)? " + pc + "( to| with| and)?( " + here + ")?( together| again| now)?")
                || l.matches("(scan|read)( the| my| a)? ((laptop|computer|pc|qr|square|connection) )?(qr )?code( (on|from|of|in) " + pc + ")?( screen)?|(open|start|show)( the| my)? ((qr|code|laptop) )?scanner|scan to connect")) return SCAN;
        if (l.matches("(call|ring|dial|connect|connect me|talk|speak|link)( to| with)? " + MY + " " + PC)) return "";
        if (l.matches("(is|check if) " + MY + " " + PC + "( is)? (still )?(on|online|awake|running|working|connected)( now)?")) return "?";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^(?:tell|ask|order|command|make|let|get) " + MY + " " + PC + " (?:to |and |that )?(.{2,300})$").matcher(t);
        if (m.matches()) return m.group(1);
        m = java.util.regex.Pattern.compile("(?i)^(?:on|in|with) " + MY + " " + PC + " (.{2,300})$").matcher(t);
        if (m.matches()) return m.group(1);
        if (l.matches("(tell|send|message|text|whatsapp|remind|say|write|ask|call|reply) .*")) return null;      // "tell mom I am on my laptop"
        m = java.util.regex.Pattern.compile("(?i)^(.{2,300}?) (?:on|in) " + MY + " (?:laptop|lap top|computer|pc)$").matcher(t);
        return m.matches() ? m.group(1) : null;
    }

    /** MEANING: the sentence speaks about the laptop, but not in one of the fixed ways: then Gemini tells what is meant */
    static boolean maybe(String heard) {
        return heard != null && (" " + heard.toLowerCase(Locale.ROOT) + " ").matches("(?s).*(\\b(laptop|lap top|laptops|lappy|computer|pc|p c|desktop|system)\\b|ಲ್ಯಾಪ್|ಕಂಪ್ಯೂಟರ್|ಕಂಪ್ಯೂಟರ).*");
    }

    /** the same answers as order(); it asks the internet, so never on the main thread */
    static String meaning(Brain b, String heard) {
        String sys = "The owner speaks to JARVIS on the phone. JARVIS also runs on the owner's laptop and can do work there. Decide what the sentence MEANS; never judge by exact words. "
                + "It comes from speech recognition, so words may be slightly wrong; it may be English, Kannada or a mix. Return ONLY {\"for\":\"laptop|phone\",\"kind\":\"order|talk|status|pair\",\"order\":\"\"}. "
                + "for=laptop only when something must be done, looked up or answered ON the owner's own laptop (also called computer, PC, system, desktop), or the owner wants to be connected with it. "
                + "kind=order: a piece of work; put it in \"order\" as a clear English command WITHOUT mentioning the laptop, but keep every detail, names, numbers and wishes such as call me when it is done. If the laptop itself is the object (shut down my laptop) write: shut down the computer. "
                + "Two special orders: when you and the laptop shall talk, debate or decide something together, order = \"discuss with my phone about TOPIC\"; when the laptop shall be guarded or watched while the owner is away, order = \"Number Three, guard my laptop\", and to end that \"Number Three, stop\". "
                + "kind=talk: the owner wants to be connected or to speak with the laptop. kind=status: the owner asks if the laptop is on, awake or reachable. "
                + "kind=pair: the owner wants to set up the link between this phone and a laptop (pair them, join them, use a new laptop, scan the code on its screen); for=laptop then too. "
                + "for=phone for everything else: questions about laptops or computers in general, buying one, the phone's own system settings, or calling or messaging a person (tell mom I am on my laptop).";
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{[\\s\\S]*\\}").matcher(b.ask("The owner said: " + JSONObject.quote(heard), sys, false, Brain.MODELS, 5000, 200, 0));
            if (!m.find()) return null;
            JSONObject j = new JSONObject(m.group());
            if (!j.optString("for").equals("laptop")) return null;
            String k = j.optString("kind"), o = j.optString("order").trim();
            return k.equals("pair") ? SCAN : k.equals("talk") ? "" : k.equals("status") ? "?" : o.length() > 1 ? o.substring(0, Math.min(300, o.length())) : null;
        } catch (Exception e) { return null; }
    }

    /** true = this sentence is for the laptop and is taken care of */
    static boolean dial(SessionService s, String heard, boolean owner) { String d = Duo.order(heard); return dial(s, heard, owner, d != null ? d : order(heard)); }      // THREE_V113

    /** TALK_V1: {name, number, message}: the laptop phones that person on WhatsApp and calls this phone back */
    static volatile String[] to = null;
    static boolean talk(SessionService s, String heard, boolean owner, String[] who) {
        boolean ok = dial(s, heard, owner, "talk to " + who[0]);
        if (ok && !knock.isEmpty()) { to = who; s.hint("Calling " + who[0] + " for you…"); }
        return ok;
    }

    static boolean dial(SessionService s, String heard, boolean owner, String o) {
        if (o == null || state != 0) return false;
        to = null;
        s.heardUi("“" + heard + "”");
        s.lastCard = "";
        s.lastVoice = System.currentTimeMillis();
        android.app.KeyguardManager km = (android.app.KeyguardManager) s.getSystemService(KEYGUARD_SERVICE);
        LinkService k = me;
        if (!owner) { s.say("Sorry, only my owner can use the laptop."); return true; }
        if (o.equals(SCAN) || key(s) == null) {        // SCAN_V1
            s.busy = true;
            s.brain.byOwner = true;
            s.brain.ui = SessionService.uiAct != null ? SessionService.uiAct : s;
            Brain.Reply r = s.brain.scan();
            if (!o.equals(SCAN)) r.say = "This phone is not connected with a laptop yet. On the laptop, open my settings and choose connect phone. Then hold the phone in front of the code.";
            s.answer(r);
            return true;
        }
        // until JARVIS knows the owner's voice, the phone's own lock proves who it is
        if (!VoiceGate.enrolled(s) && km != null && km.isDeviceLocked()) { s.say("Please unlock your phone first. Then say it again."); return true; }
        if (k == null || k.lastLine == 0) { start(s); s.say("I have no line to the laptop. Please check the internet and try again."); return true; }
        order = o;
        knock = UUID.randomUUID().toString();
        s.busy = true;
        s.ear.hold = true;
        s.setMode(2);
        s.hint("Calling your laptop…");
        send(s, "dial", null);
        k.h.removeCallbacks(k.noDoor);
        k.h.removeCallbacks(k.again);
        k.wakeUntil = 0;
        k.h.removeCallbacks(k.knockMore);
        k.h.postDelayed(k.knockMore, 5000);
        k.h.postDelayed(k.knockMore, 12000);
        k.h.postDelayed(k.knockMore, 21000);                 // THREE_FIX: JARVIS on the laptop may just be starting
        k.h.postDelayed(k.noDoor, 34000);
        return true;
    }

    final Runnable noDoor = () -> { if (knock.isEmpty()) return; knock = ""; SessionService s = SessionService.me; if (s != null && System.currentTimeMillis() < full && SPARE.isEmpty()) { s.say("The free message line to the laptop is used up for today. It works again tomorrow morning."); return; } if (s != null) s.say("I knocked four times, but your laptop does not answer. Please check that it is awake and has internet, then say it again."); };

    /** FAST_V1: a knock can get lost, or JARVIS is just starting there: knock again before giving up */
    final Runnable knockMore = new Runnable() {
        @Override public void run() {
            SessionService s = SessionService.me;
            if (knock.isEmpty() || s == null || state != 0 || wakeUntil != 0) return;
            s.lastVoice = System.currentTimeMillis();
            send(LinkService.this, "dial", null);
        }
    };

    /** WAKE: JARVIS was closed on the laptop. Its desktop pet starts it now; knock again until it opens. */
    long wakeUntil = 0;
    final Runnable again = new Runnable() {
        @Override public void run() {
            SessionService s = SessionService.me;
            if (knock.isEmpty() || s == null || state != 0) return;
            if (System.currentTimeMillis() > wakeUntil) { noDoor.run(); return; }
            s.lastVoice = System.currentTimeMillis();
            send(LinkService.this, "dial", null);
            h.postDelayed(this, 5000);
        }
    };

    void waking(JSONObject m) {
        SessionService s = SessionService.me;
        if (knock.isEmpty() || !knock.equals(m.optString("d")) || s == null) return;
        h.removeCallbacks(noDoor);
        if (m.optString("k").equals("shut")) {
            knock = "";
            s.say("Your laptop is on, but JARVIS is closed there. Say call my laptop, and I will start it.");
            return;
        }
        if (wakeUntil != 0) return;
        wakeUntil = System.currentTimeMillis() + 60000;
        s.hint("JARVIS was closed. Starting it on your laptop…");
        h.postDelayed(again, 5000);
    }

    /** the laptop opened the door */
    void open(JSONObject m) {
        SessionService s = SessionService.me;
        if (knock.isEmpty() || !knock.equals(m.optString("d"))) return;
        knock = "";
        h.removeCallbacks(noDoor);
        h.removeCallbacks(again);
        if (s == null || state != 0) return;
        if (m.optInt("busy") == 1) { s.say("Your laptop is still busy with your last order. Please try again in a moment."); return; }
        call = m.optString("c");
        asking = false;
        if (order.equals("?")) { state = 2; over(this); s.say("Yes, your laptop is on, and JARVIS is running."); return; }
        if (order.isEmpty()) {                       // a whole conversation: the call screen
            once = false;
            text = "I'm here on the laptop. What should I do?";
            Intent i = new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("answer", true);
            android.app.Activity a = SessionService.uiAct;
            try { if (a != null) a.startActivity(i); else startActivity(i); } catch (Exception e) { s.say("I couldn't open the call screen."); }
            return;
        }
        state = 2;
        once = true;
        s.hint("Your laptop is working on it…");
        String[] who = to;
        to = null;
        if (who != null) send(this, "cmd", who[2], who); else send(this, "cmd", order);
        patience();
    }

    /* ---------------- messages from the laptop ---------------- */
    void got(JSONObject m) {
        String k = m.optString("k"), id = m.optString("c"), t = m.optString("text");
        if (k.equals("up")) { open(m); return; }
        if (k.equals("wake") || k.equals("shut")) { waking(m); return; }
        if (k.equals("linked")) { settled = true; before(this).delete(); ScanActivity.linked(m.optString("name")); return; }        // SCAN_V1
        if (k.equals("duo")) { Duo.got(this, m); return; }                                     // THREE_V113
        if (k.equals("ask")) { LinkJoin.ask(this, m); return; }                                // OWNERLINK_V1: may this phone or computer in?
        long age = System.currentTimeMillis() - m.optLong("t");
        android.util.Log.i("JLINK", "got " + k + ", " + age + " ms old");
        if (k.equals("call")) {
            if (state == 2) {                            // still on an older call: the laptop began a new one, so go on with that
                if (id.equals(call) || age > 60000) return;
                call = id; text = t; asking = false; once = false;
                h.removeCallbacks(noAnswer);
                send(this, "answer", null);
                speak(t, false, 0);
                return;
            }
            call = id; text = t;
            if (age > 100000L) missedNote(); else ring(id, 0);        // MISSED_PATCH: too late, the laptop has already written on WhatsApp
            return;
        }
        if (state != 2 || !id.equals(call)) return;
        if (k.equals("live")) { live(t); return; }
        if (k.equals("busy")) { patience(); return; }
        if (k.equals("say") || k.equals("bye")) {
            h.removeCallbacks(noAnswer);
            asking = m.optInt("ask") == 1;
            speak(t, k.equals("bye"), 0);
        }
    }

    /** LIVE_V1: the laptop shows its screen */
    void live(String t) {
        try {
            JSONObject o = new JSONObject(t);
            if (o.optInt("off") == 1) { LiveLink.stop(); return; }
            LiveLink.begin(this, o);
            if (CallActivity.shown && CallActivity.me != null) { CallActivity.me.runOnUiThread(CallActivity.me::watchLive); return; }
            once = false;                            // "show me my laptop's screen": from here on it is a whole call
            text = "";
            Intent i = new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("answer", true);
            android.app.Activity a = SessionService.uiAct;
            if (a != null) a.startActivity(i); else startActivity(i);
        } catch (Exception e) { android.util.Log.i("JLINK", "live: " + e); }
    }

    /** say it on the call; if JARVIS is just speaking, wait for the end of the sentence */
    void speak(String t, boolean last, int tries) {
        SessionService s = SessionService.me;
        if (s == null || state != 2) return;
        if (s.mode == 3 && tries < 60) { h.postDelayed(() -> speak(t, last, tries + 1), 700); return; }
        if (last) { over(this); s.endAfterSpeech = true; }
        else if (once && !asking) over(this);            // one order, one answer
        s.lastVoice = System.currentTimeMillis();
        s.lastCard = "";
        s.say(t);
    }

    final Runnable noAnswer = () -> { SessionService s = SessionService.me; if (state == 2 && s != null) s.say("The laptop is not answering. Is it still on, and is the internet working? You can say it again, or say goodbye."); };
    void patience() { h.removeCallbacks(noAnswer); h.postDelayed(noAnswer, 60000); }

    /* ---------------- ringing ---------------- */
    boolean phoneBusy() { int m = ((AudioManager) getSystemService(AUDIO_SERVICE)).getMode(); return m != AudioManager.MODE_NORMAL; }

    void ring(String id, int tries) {
        if (state == 2 || !id.equals(call)) return;
        if (phoneBusy()) {                           // a real phone call goes first; MISSED_PATCH: still busy after 45 seconds = missed
            if (tries < 9) h.postDelayed(() -> ring(id, tries + 1), 5000); else { send(this, "missed", null); missedNote(); }
            return;
        }
        state = 1;
        WakeService.holdNow();
        WakeService.quietUntil = System.currentTimeMillis() + 60000;
        if (CallActivity.shown) CallActivity.me.runOnUiThread(CallActivity.me::fresh); else note();
        if (!CallActivity.shown && Settings.canDrawOverlays(this)) try { startActivity(new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); } catch (Exception e) { }
        sound();
        h.removeCallbacks(giveUp);
        h.postDelayed(giveUp, 45000);
    }

    /** the pop-up with Answer and Decline (only while the call screen itself is not visible) */
    void note() {
        Intent open = new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pi = PendingIntent.getActivity(this, 33, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent yes = PendingIntent.getActivity(this, 34, new Intent(open).putExtra("answer", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent no = PendingIntent.getBroadcast(this, 35, new Intent(this, LinkReceiver.class).putExtra("decline", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_CALL).setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("JARVIS is calling")).setContentText(own() ? "About your call" : "From your laptop").setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true).setContentIntent(pi).setFullScreenIntent(pi, true);
        if (Build.VERSION.SDK_INT >= 31) b.setStyle(Notification.CallStyle.forIncomingCall(new Person.Builder().setName(Names.out("JARVIS")).setImportant(true).build(), no, yes));
        else b.addAction(new Notification.Action.Builder(null, "Decline", no).build()).addAction(new Notification.Action.Builder(null, "Answer", yes).build());
        try { getSystemService(NotificationManager.class).notify(33, b.build()); } catch (Exception e) { android.util.Log.i("JLINK", "note: " + e); }
    }

    /** the call screen came to the front, or went away while it still rings */
    static void screen(boolean visible) {
        LinkService s = me;
        if (s == null || state != 1) return;
        if (visible) s.getSystemService(NotificationManager.class).cancel(33); else s.note();
    }

    final Runnable giveUp = () -> { if (state == 1) { stopRing(); state = 0; CallActivity.shut(); if (own() && ++rings < 2) { final String id = call; h.postDelayed(() -> ring(id, 0), 6000); return; } send(this, "missed", null); missedNote(); writeOwn(); } };

    void sound() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int m = am.getRingerMode();
        AudioAttributes at = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
        if (m != AudioManager.RINGER_MODE_SILENT) try {
            ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(VibrationEffect.createWaveform(new long[]{0, 900, 900}, 0), at);
        } catch (Exception e) { }
        if (m != AudioManager.RINGER_MODE_NORMAL) return;
        try {
            if (ringer != null) ringer.release();
            ringer = new MediaPlayer();
            ringer.setAudioAttributes(at);
            ringer.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
            ringer.setLooping(true);
            ringer.prepare();
            ringer.start();
        } catch (Exception e) { android.util.Log.i("JLINK", "ringtone: " + e); }
    }

    void stopRing() {
        h.removeCallbacks(giveUp);
        try { if (ringer != null) { ringer.stop(); ringer.release(); } } catch (Exception e) { }
        ringer = null;
        try { ((Vibrator) getSystemService(VIBRATOR_SERVICE)).cancel(); } catch (Exception e) { }
        getSystemService(NotificationManager.class).cancel(33);
    }

    void missedNote() {
        PendingIntent pi = PendingIntent.getActivity(this, 36, new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("answer", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        getSystemService(NotificationManager.class).notify(36, new Notification.Builder(this, CH_MISS).setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(Names.out("JARVIS called you")).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(pi).build());
    }

    /* ---------------- the call (used by the call screen and the conversation) ---------------- */
    static boolean live() { return state == 2; }

    static void answer(Context c) {
        LinkService s = me;
        if (s != null) { s.stopRing(); s.getSystemService(NotificationManager.class).cancel(36); }
        state = 2;
        asking = false;
        once = false;
        send(c, "answer", null);
    }

    static void decline(Context c) {
        LinkService s = me;
        if (s != null) s.stopRing();
        if (state == 1) { send(c, "declined", null); if (s != null) { s.missedNote(); s.writeOwn(); } }
        state = 0;
        CallActivity.shut();
    }

    /** the call is over (also when the conversation ends in another way) */
    static void over(Context c) {
        if (state != 2) return;
        send(c, "ended", null);
        LiveLink.stop();
        state = 0;
        asking = false;
        once = false;
        LinkService s = me;
        if (s != null) s.h.removeCallbacks(s.noAnswer);
    }

    static final String BYE = "(ok |okay |no |jarvis |thank you |thanks )*((good ?)?bye|bye bye|hang up|end( the)? call|cut the call|go back( jarvis)?|that'?s all|that is all|nothing( else)?|no thanks?|no thank you)( jarvis| now| for now| thank you| thanks| bye)*";

    /** what the owner said during the call */
    static void heard(SessionService s, String t, boolean owner) {
        s.heardUi("“" + t + "”");
        s.lastVoice = System.currentTimeMillis();
        LiveLink.until = System.currentTimeMillis() + 900000;
        if (!owner && !own()) { s.say("Sorry, only my owner can tell the laptop what to do."); return; }
        String l = t.toLowerCase(Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim();
        if (l.matches(BYE) || own() || (!asking && l.matches("no|thank you|thanks"))) {
            over(s);
            s.endAfterSpeech = true;
            s.say("Okay. Goodbye.");
            return;
        }
        asking = false;
        s.busy = true;
        s.ear.hold = true;
        s.setMode(2);
        s.hint("Your laptop is working on it…");
        send(s, "cmd", t);
        LinkService k = me;
        if (k != null) k.patience();
    }
}
