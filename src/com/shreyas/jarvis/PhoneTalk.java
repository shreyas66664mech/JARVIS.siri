package com.shreyas.jarvis;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.media.*;
import android.os.Build;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.net.URLEncoder;
import java.util.regex.Pattern;

/** PHONETALK: "call Ravi and tell him ..." from this phone alone, without the laptop. It makes the WhatsApp call, puts it on the loudspeaker, talks through the loudspeaker and listens
 *  with the microphone (allowed for an accessibility service). Nobody picks up: the message goes to them on WhatsApp. Then it rings the owner with the answer. */
class PhoneTalk implements Runnable {
    static volatile PhoneTalk now;
    static volatile String log = "";
    static final int RATE = 16000;

    final Context c;
    final String name, num, message, owner, key, language;
    String link = "";                       // only for tests: a call room of our own, where nobody is rung
    short[] pretend = null;                 // only for tests: what "the other person" says; no call is made
    boolean quiet = false;                  // only for tests: do not ring the owner
    boolean missed = false;
    volatile boolean cancel = false;
    LiveVoice v;
    AudioManager am;

    PhoneTalk(Brain b, String[] who) {
        c = b.c.getApplicationContext();
        name = who[0]; num = who[1]; message = who[2];
        owner = b.realName();
        key = b.key();
        language = b.kannada() ? "Kannada" : "English";
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
    }

    static void note(String s) { log = s; android.util.Log.i("JTALK", s); }

    /** null = it starts, otherwise why not */
    static String start(SessionService s, String[] who) {
        android.app.KeyguardManager km = (android.app.KeyguardManager) s.getSystemService(Context.KEYGUARD_SERVICE);
        if (now != null) return "I am already on a call for you.";
        if (s.brain.key().isEmpty()) return "I need the Gemini key before I can talk on a call.";
        if (SendService.instance == null) return "Please switch on JARVIS auto send in the accessibility settings first. Then I can call from this phone.";
        if (km != null && km.isKeyguardLocked()) return "Please unlock your phone first. Then say it again.";
        PhoneTalk t = new PhoneTalk(s.brain, who);
        now = t;
        new Thread(t, "JTalk").start();
        return null;
    }

    @Override public void run() {
        String text;
        try {
            for (int i = 0; i < 80 && SessionService.active(); i++) Ear.sleep(150);        // the sentence "I am calling ..." first
            if (job == 3) { note("RESULT " + chat()); now = null; return; }
            if (job != 0) { text = job == 1 ? dial() : write(num, message) ? null : "I couldn't write to " + name + " on WhatsApp."; now = null; note("RESULT " + (text == null ? "ok" : text)); if (text != null) speak(text); return; }
            text = call();
            if (ask) { now = null; note("RESULT ask"); if (!quiet) speak(text); return; }       // nobody was rung: say it at once
            if (missed && pretend == null && link.isEmpty()) text = after(text);
        } catch (Throwable e) { note("failed: " + e); text = "Something went wrong while I was calling " + name + ". I am not sure your message was given."; }
        finally { if (v != null) v.stop("stopped"); }
        now = null;
        note("RESULT " + text);
        if (quiet) return;
        VoiceGate.prefs(c).edit().putString("lastTalk", text).apply();
        SendService sv = SendService.instance;
        if (sv != null) sv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        LinkService.ringOwn(c, text);
    }

    int job = 0;                            // 0 the whole conversation, 1 only make the call (the owner talks), 2 only write
    boolean ask = false;

    /** a call or a message to somebody who is only in WhatsApp */
    static void only(Brain b, String who, String text) {
        if (now != null) return;
        PhoneTalk t = new PhoneTalk(b, new String[]{who, "", text == null ? "" : text});
        t.job = text == null ? 1 : 2;
        now = t;
        new Thread(t, "JTalk").start();
    }

    /** JARVIS says something in its own bar, and listens for the answer */
    void speak(String text) {
        SendService sv = SendService.instance;
        SessionService s = SessionService.me;
        if (s == null && sv != null) { sv.startActivity(new Intent(c, AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); for (int i = 0; i < 30 && (s = SessionService.me) == null; i++) Ear.sleep(200); Ear.sleep(1200); }
        final SessionService f = s;
        if (f != null) f.h.post(() -> { f.lastCard = ""; f.say(text); });
    }

    static String plain(CharSequence s) { return s == null ? "" : s.toString().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N} ]", " ").replaceAll("\\s+", " ").trim(); }

    AccessibilityNodeInfo id(String i) { return find2(i, null); }

    /** the visible part of WhatsApp with this id; with a list, all of them are put into it */
    AccessibilityNodeInfo find2(String i, java.util.List<AccessibilityNodeInfo> all) {
        SendService sv = SendService.instance;
        AccessibilityNodeInfo first = null;
        if (sv != null) try {
            for (AccessibilityWindowInfo w : sv.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || r.getPackageName() == null || !r.getPackageName().toString().startsWith("com.whatsapp")) continue;
                for (AccessibilityNodeInfo n : r.findAccessibilityNodeInfosByViewId("com.whatsapp:id/" + i)) if (n.isVisibleToUser()) { if (first == null) first = n; if (all != null) all.add(n); }
            }
        } catch (Exception e) { }
        return first;
    }

    AccessibilityNodeInfo wait(String i, int ms) { long end = System.currentTimeMillis() + ms; AccessibilityNodeInfo n; while ((n = id(i)) == null && System.currentTimeMillis() < end) Ear.sleep(250); return n; }

    /** opens the chat of the person with this name in WhatsApp; null = it is open */
    String chat() {
        SendService sv = SendService.instance;
        if (sv == null) return "Please switch on JARVIS auto send in the accessibility settings first.";
        Intent i = c.getPackageManager().getLaunchIntentForPackage("com.whatsapp");
        if (i == null) return "WhatsApp is not on this phone.";
        sv.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        AccessibilityNodeInfo b = wait("my_search_bar", 8000), box = null;
        for (int k = 0; k < 3 && box == null; k++) {
            AccessibilityNodeInfo t = b == null ? find((s, n) -> s.matches("(?i)search|ask meta ai or search")) : b;
            if (t == null) break;
            press(t);
            box = wait("search_input", 2500);
        }
        if (box == null || !ScreenAgent.setText(box, name)) return "I couldn't search in WhatsApp.";
        String want = plain(name);
        java.util.LinkedHashMap<String, AccessibilityNodeInfo> some = new java.util.LinkedHashMap<>();
        AccessibilityNodeInfo hit = null;
        long end = System.currentTimeMillis() + 6000;
        while (hit == null && System.currentTimeMillis() < end) {
            Ear.sleep(600);
            java.util.List<AccessibilityNodeInfo> l = new java.util.ArrayList<>();
            find2("conversations_row_contact_name", l);
            find2("contactpicker_row_name", l);
            some.clear();
            for (AccessibilityNodeInfo n : l) {
                String p = plain(n.getText());
                if (p.equals(want)) { hit = n; break; }
                if ((" " + p + " ").contains(" " + want + " ") || Brain.sound(p).equals(Brain.sound(want))) some.putIfAbsent(n.getText().toString().trim(), n);
            }
            if (hit == null && some.size() == 1 && System.currentTimeMillis() > end - 3500) hit = some.values().iterator().next();
            if (hit == null && some.size() > 1 && System.currentTimeMillis() > end - 3000) {      // never guess between two people
                java.util.List<String> names = new java.util.ArrayList<>(some.keySet());
                if (names.size() > 4) names = names.subList(0, 4);
                ask = true;
                Brain.picks = new java.util.ArrayList<>(names);
                Brain.pick = again;
                Brain.pickFor = name;
                Brain.pickAgain = 0;
                Brain.pickUntil = System.currentTimeMillis() + 60000;
                return "In WhatsApp I found " + String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1) + ". Which one?";
            }
        }
        if (hit == null) { ask = true; return "I couldn't find " + name + " in your contacts or in WhatsApp."; }
        note("found in WhatsApp");
        if (job == 3) return "found " + hit.getText();                        // only a test
        if (!press(hit)) return "I couldn't open the chat with " + name + ".";
        return wait("entry", 6000) != null ? null : "I couldn't open the chat with " + name + ".";
    }
    java.util.function.Function<String, Brain.Reply> again = null;

    /* ---------------- WhatsApp's screen ---------------- */
    interface Test { boolean ok(String label, AccessibilityNodeInfo n); }

    /** the first thing on WhatsApp's screens that fits */
    AccessibilityNodeInfo find(Test t) {
        SendService sv = SendService.instance;
        if (sv == null) return null;
        try {
            for (AccessibilityWindowInfo w : sv.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || r.getPackageName() == null || !r.getPackageName().toString().startsWith("com.whatsapp")) continue;
                AccessibilityNodeInfo x = in(r, t);
                if (x != null) return x;
            }
        } catch (Exception e) { }
        return null;
    }

    AccessibilityNodeInfo in(AccessibilityNodeInfo n, Test t) {
        if (n == null) return null;
        if (n.isVisibleToUser()) for (CharSequence s : new CharSequence[]{n.getContentDescription(), n.getText()}) if (s != null && t.ok(s.toString().trim(), n)) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = in(n.getChild(i), t); if (r != null) return r; }
        return null;
    }

    AccessibilityNodeInfo see(String re) { final Pattern p = Pattern.compile(re, Pattern.CASE_INSENSITIVE); return find((s, n) -> p.matcher(s).matches()); }

    boolean press(AccessibilityNodeInfo n) {
        SendService sv = SendService.instance;
        return n != null && sv != null && ScreenAgent.clickNode(sv, n);
    }

    static final String CLOCK = "(?:.*[^\\d:])?\\d{1,2}:\\d\\d(?::\\d\\d)?", HANG = "(?:end|leave)(?: call)?|hang up|decline|cancel call", ROOM = "(?:start|join)(?: voice| audio)?(?: call)?|call|start voice call";

    boolean inCall() { return am.getMode() == AudioManager.MODE_IN_COMMUNICATION; }

    void go(String url) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Context x = SendService.instance != null ? SendService.instance : c;
        x.startActivity(i);
    }

    /** null = it is ringing there */
    String dial() {
        if (link.isEmpty() && num.isEmpty()) { String no = chat(); if (no != null) return no; }
        else go(link.isEmpty() ? "https://api.whatsapp.com/send?phone=" + num : link);
        long end = System.currentTimeMillis() + 20000, pressed = 0;
        boolean asked = false;
        while (System.currentTimeMillis() < end && !cancel) {
            Ear.sleep(350);
            if (inCall() || see("calling.*|ringing.*") != null) return null;
            if (find((s, n) -> s.matches("(?i)(?s).*(isn.t|is not|not) on whatsapp.*")) != null) return name + " is not on WhatsApp.";
            if (System.currentTimeMillis() - pressed < 1800) continue;
            AccessibilityNodeInfo yes = pressed == 0 && link.isEmpty() ? null : find((s, n) -> n.isClickable() && s.matches("(?i)" + ROOM));       // "Start voice call?" -> Call
            if (yes != null) { asked = press(yes); pressed = System.currentTimeMillis(); note("pressed " + yes.getText() + yes.getContentDescription()); continue; }
            if (asked || !link.isEmpty()) continue;
            AccessibilityNodeInfo b = see("(?:start )?(?:voice|audio) call");
            if (b == null) b = find((s, n) -> n.isClickable() && s.matches("(?i)call(?:s| options)?"));
            if (b != null) { press(b); pressed = System.currentTimeMillis(); note("pressed " + b.getContentDescription()); }
        }
        return cancel ? "I stopped the call to " + name + "." : "I could not start the WhatsApp call to " + name + ".";
    }

    /** the owner does not want to hear the talk: only the small ear speaker is used */
    void soft() {
        for (int i = 0; i < 4 && am.isSpeakerphoneOn(); i++) {
            AccessibilityNodeInfo b = see("turn off speaker.*");
            if (b != null) press(b); else am.setSpeakerphoneOn(false);
            Ear.sleep(500);
        }
        note("loudspeaker " + am.isSpeakerphoneOn());
    }

    void loud() {
        for (int i = 0; i < 4 && !am.isSpeakerphoneOn(); i++) {
            AccessibilityNodeInfo b = see("(?:turn on |switch to )?speaker(?: ?phone)?(?:,? .*)?");
            if (b != null) press(b); else am.setSpeakerphoneOn(true);
            Ear.sleep(700);
        }
        note("loudspeaker " + am.isSpeakerphoneOn());
    }

    void hang() {
        if (inCall() && see(HANG) == null) page();                      // the call page is behind the home page
        for (int i = 0; i < 6 && (inCall() || see(HANG) != null); i++) {
            AccessibilityNodeInfo b = see(HANG);
            if (b == null) { AccessibilityNodeInfo bar = see(".*(?:tap to return to call|ongoing (?:voice )?call).*"); if (bar != null) press(bar); } else press(b);
            Ear.sleep(900);
        }
        note("hung up " + !inCall());
    }

    /** the green call sign in the status bar: null = not there, "" = there without a time, "0:12" = somebody picked up */
    AccessibilityNodeInfo sign = null;
    String chip() {
        SendService sv = SendService.instance;
        sign = null;
        if (sv != null) try {
            for (AccessibilityWindowInfo w : sv.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || !"com.android.systemui".contentEquals("" + r.getPackageName())) continue;
                AccessibilityNodeInfo x = in(r, (l, n) -> { String i = "" + n.getViewIdResourceName(); return i.contains("call_chip") || i.contains("ongoing_call") || i.contains("chip") && !i.contains("clock") && l.matches("\\d{1,2}:\\d\\d(:\\d\\d)?"); });
                if (x == null) continue;
                sign = x;
                String t = x.getText() == null ? "" : x.getText().toString().trim();
                AccessibilityNodeInfo time = t.matches("[\\d:]{4,8}") ? x : in(x, (l, n) -> l.matches("\\d{1,2}:\\d\\d(:\\d\\d)?"));
                return time == null ? "" : ("" + time.getText()).trim();
            }
        } catch (Exception e) { }
        return null;
    }

    /** nothing is on the page that belongs to the call any more, but the call is on */
    void page() {
        if (chip() != null && sign != null && press(sign)) Ear.sleep(900);
        if (see(HANG) != null) return;
        Intent w = c.getPackageManager().getLaunchIntentForPackage("com.whatsapp");
        if (w != null) try { (SendService.instance != null ? SendService.instance : c).startActivity(w.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)); } catch (Exception e) { }
        for (int i = 0; i < 8 && see(HANG) == null && see(".*(?:tap to return to call|ongoing (?:voice )?call).*") == null; i++) Ear.sleep(250);
        AccessibilityNodeInfo bar = see(HANG) == null ? see(".*(?:tap to return to call|ongoing (?:voice )?call).*") : null;
        if (bar != null) { press(bar); Ear.sleep(700); }
    }

    /* ---------------- the whole call ---------------- */
    String call() throws Exception {
        boolean away = false, went = false, seen = false;
        long awayAt = 0;
        boolean up = false;
        RingTimer ring = new RingTimer(VoiceGate.prefs(c).getInt("ringTimer", RingTimer.UNKNOWN));
        v = new LiveVoice(key, name, message, owner, language);
        final boolean[] voice = {false};
        Thread t = new Thread(() -> voice[0] = v.start());
        t.start();
        String none = " Your message was not given.";
        if (pretend == null) {
            String no = dial();
            if (no != null) { missed = no.startsWith("I could not"); return ask ? no : no + none; }
            soft();
        } else { am.setMode(AudioManager.MODE_IN_COMMUNICATION); am.setSpeakerphoneOn(false); }
        final int call = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL);
        int was = am.getStreamVolume(AudioManager.STREAM_MUSIC), want = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * 6 / 10;
        try {
            t.join(25000);
            if (!voice[0]) { if (pretend == null) hang(); missed = true; return "I called " + name + ", but my voice line did not open, so I ended the call." + none; }
            // ---- until somebody picks up
            long end = System.currentTimeMillis() + 45000, gone = 0;
            while (pretend == null && link.isEmpty() && (away ? !up : see(CLOCK) == null)) {
                if (away) {
                    int go = ring.step(RingTimer.secs(chip()), System.currentTimeMillis() - awayAt);
                    if (go == RingTimer.LOOK) {
                        page();
                        go = ring.seen(see(CLOCK) != null);
                        note("looked at the call page: " + (go == RingTimer.UP ? "picked up" : "still ringing") + ", kind " + ring.kind);
                        home();
                    }
                    if (go == RingTimer.UP) { up = true; VoiceGate.prefs(c).edit().putInt("ringTimer", ring.kind).apply(); continue; }
                }
                if (!went && inCall() && see(HANG) != null) { went = away = true; Ear.sleep(500); home(); awayAt = System.currentTimeMillis(); note("home page while it rings"); }
                if (away && sign != null) seen = true;
                if (away && !seen && inCall() && System.currentTimeMillis() - awayAt > 6000) { away = false; note("no call sign, back to the call page"); page(); }      // otherwise JARVIS would not notice that somebody picks up
                if (cancel) { hang(); return "I stopped the call to " + name + "." + none; }
                gone = inCall() || see(HANG) != null ? 0 : gone == 0 ? System.currentTimeMillis() : gone;
                boolean left = gone != 0 && System.currentTimeMillis() - gone > 2500 || !away && see("(?:call again|call declined|declined|no answer|unavailable|busy).*") != null;
                if (!left && away && System.currentTimeMillis() > end) { page(); if (see(CLOCK) != null) { home(); break; } }      // never hang up on somebody who is there
                if (left || System.currentTimeMillis() > end) {
                    hang(); missed = true;
                    return "I called " + name + ", but " + (left ? "the call was ended before we could talk. Maybe they declined it, or are busy." : "nobody picked up.") + none;
                }
                Ear.sleep(300);
            }
            note("picked up, call sign " + chip() + (sign == null ? "" : " " + sign.getViewIdResourceName()));
            soft();
            if (pretend == null) am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0);      // so that JARVIS hears the other person well
            if (pretend == null && was < want) am.setStreamVolume(AudioManager.STREAM_MUSIC, want, 0);      // loud enough for the microphone; put back afterwards
            talk();
        } finally {
            if (pretend == null) am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, call, 0);
            if (pretend == null) hang(); else { am.setSpeakerphoneOn(false); am.setMode(AudioManager.MODE_NORMAL); }
            if (pretend == null && was < want) am.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0);
        }
        return result(none);
    }

    volatile long playing = 0;             // until when JARVIS's own voice is in the room
    volatile int peak = 0;
    short[] far = null;                    // only for tests: a voice that comes out of the phone like the other person's
    int farPeak = 0;
    float level = 3000;                    // how loud the other person is; soft voices are made louder for JARVIS
    volatile boolean talking = false;      // TalkActivity is in front as long as this is true
    void home() { SendService sv = SendService.instance; if (sv != null) sv.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); }

    int deaf = 0, all = 0;                 // how much of the talk the microphone was muted by Android

    void front() {
        Context x = SendService.instance != null ? SendService.instance : c;
        try { x.startActivity(new Intent(c, TalkActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)); } catch (Exception e) { note("front: " + e.getClass().getSimpleName()); }
    }

    void talk() {
        final AudioTrack p = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                new AudioFormat.Builder().setSampleRate(24000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(), 24000, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
        p.play();
        final Echo echo = new Echo(c);
        echo.speaking(true);      // off for the whole talk: it also takes the other person's voice away from JARVIS
        echo.look();
        final boolean[] on = {true};
        Thread mouth = new Thread(() -> {
            try {
                while (on[0]) {
                    byte[] b = v.out.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (b == null) continue;
                    playing = Math.max(playing, System.currentTimeMillis() + 150) + b.length / 48;
                    p.write(b, 0, b.length);
                }
            } catch (Exception e) { }
        }, "JMouth");
        mouth.start();
        AudioRecord r = null;
        long t0 = System.currentTimeMillis(), silent = t0, gone = 0;
        int asked = 0, at = 0;
        short[] q = new short[1600];
        AudioTrack ft = null;
        short[] before = new short[1600];
        float noise = 200;
        int open = 0, voiced = 0;
        byte[] d = new byte[3200];
        long shown = System.currentTimeMillis();
        int fronts = 1;
        if (pretend == null) { talking = true; front(); Ear.sleep(900); if (see(HANG) != null || see(CLOCK) != null) home(); }
        try {
            if (pretend == null) { r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, RATE); r.startRecording(); }
            v.note("(The call was just answered. Say your first words now, with the message.)");
            while (!v.over && !cancel) {
                long t = System.currentTimeMillis();
                boolean mine = t < playing + 250 || !v.out.isEmpty();
                if (pretend == null) {
                    echo.look();
                    AudioRecordingConfiguration rc = r.getActiveRecordingConfiguration();
                    boolean mute = rc != null && rc.isClientSilenced();
                    all++;
                    if (mute) deaf++;
                    if (mute && t - shown > 1500 && fronts < 5) { fronts++; shown = t; front(); }
                }
                if (pretend == null) { if (r.read(q, 0, q.length) <= 0) Ear.sleep(50); }
                else {                                      // a made-up person: speaks whenever JARVIS has finished
                    java.util.Arrays.fill(q, (short) 0);
                    if (!mine && playing > 0 && at < pretend.length) { int n = Math.min(q.length, pretend.length - at); System.arraycopy(pretend, at, q, 0, n); at += n; if (at >= pretend.length) at = pretend.length; }
                    Ear.sleep(100);
                }
                if (far != null && ft == null && v.me.length() > 40 && !mine && t > playing + 1500) {
                    ft = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                            new AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(), far.length * 2, AudioTrack.MODE_STATIC, 0);
                    ft.write(far, 0, far.length); ft.setVolume(0.35f); ft.play();
                    note("test person speaks, device " + (ft.getRoutedDevice() == null ? 0 : ft.getRoutedDevice().getType()) + ", loudest before " + peak);
                    peak = 0;
                }
                int top = 0;
                if (!mine) for (short x : q) top = Math.max(top, Math.abs(x));
                if (!mine) noise = Math.max(60, Math.min(noise * 1.02f, top));
                boolean voice = !mine && top > Math.max(400, noise * 3.5f);
                if (voice) { open = 6; voiced++; silent = t; level = top > level ? top : Math.max(900, level * 0.97f); }
                else if (open > 0) open--;
                float gain = open > 0 ? Math.max(1f, Math.min(8f, 10000f / level)) : 0.3f;
                short[] now = new short[q.length];
                for (int i = 0; i < q.length; i++) {
                    if (!mine) peak = Math.max(peak, Math.abs(q[i]));
                    now[i] = mine ? 0 : q[i];
                    short x = (short) Math.max(-32767, Math.min(32767, before[i] * gain));      // one step (0.1 s) late, so that the start of a word is not cut              // our own voice comes back from the loudspeaker: not for the other side of the talk
                    d[i * 2] = (byte) x; d[i * 2 + 1] = (byte) (x >> 8);
                }
                before = now;
                v.hear(d);
                if (v.bye && !mine) { Ear.sleep(500); break; }
                if (t - t0 > 240000) { v.stop("too long"); break; }
                if (pretend == null) { gone = inCall() ? 0 : gone == 0 ? t : gone; if (gone != 0 && t - gone > 1500) { v.stop("hung up"); break; } }
                if (mine) silent = t;
                if (t - Math.max(silent, v.heardAt) > 9000) {
                    silent = t;
                    if (++asked > 3) { v.stop("silent"); break; }
                    v.note("(It has been quiet for a while. Ask shortly if they can hear you.)");
                }
            }
        } finally {
            talking = false;
            on[0] = false;
            try { if (ft != null) ft.release(); } catch (Exception e) { }
            try { if (r != null) { r.stop(); r.release(); } } catch (Exception e) { }
            try { p.stop(); p.release(); } catch (Exception e) { }
            echo.free();
        }
        if (pretend != null || !link.isEmpty()) note("JARVIS said: " + v.me);       // only in tests
        if (!link.isEmpty()) { String t = chip(); note("call sign at the end: " + t + " " + (sign == null ? "" : sign.getViewIdResourceName())); }
        note("talk: " + v.how + ", they said " + v.them.length() + " letters, loudest " + peak + ", voice for " + voiced / 10 + " s, level " + (int) level + ", room " + (int) noise + ", microphone muted " + (all == 0 ? 0 : deaf * 100 / all) + "%");
    }

    String result(String none) {
        String how = v.how, heard = v.them.toString().trim();
        missed = how.equals("voicemail") || how.equals("silent") || how.equals("hung up") && heard.length() < 12;
        if (cancel) return "I stopped the call to " + name + ".";
        if (how.equals("told")) return "I talked with " + name + " and gave your message. " + (v.reply.isEmpty() ? "There was no special answer." : "The answer: " + v.reply);
        if (how.equals("wrong_person") || how.equals("voicemail")) return "I called " + name + ", but it was " + (how.equals("voicemail") ? "a voicemail." : "the wrong person.") + none;
        if (how.equals("refused")) return name + " did not want to talk with me." + (v.reply.isEmpty() ? "" : " They said: " + v.reply);
        if (heard.isEmpty() && all > 20 && deaf * 100 / all > 60) return "I called " + name + " and said your message, but this phone did not let me hear the call, so I don't know the answer.";
        if (how.equals("silent")) return "I called " + name + " and gave your message, but I heard no answer. I am not sure they heard me.";
        if (v.me.length() == 0) return "I called " + name + ", but the call ended before I could give your message.";
        if (!heard.isEmpty()) return "I gave " + name + " your message, but then the call was cut. I heard them say: " + heard.substring(Math.max(0, heard.length() - 250));
        return "I spoke to " + name + ", but the call was cut before I heard an answer, so I am not sure the message was understood.";
    }

    /** the call did not work: the message goes to the same person on WhatsApp */
    String after(String told) {
        String m = message.replaceFirst("(?i)^(?:to|that) ", "").trim();
        boolean ok = write(num, "This is " + Names.bot + ", the AI assistant of " + owner + ". I called you just now. Message from " + owner + ": " + m.substring(0, 1).toUpperCase() + m.substring(1));
        return told.replace(" Your message was not given.", "") + (ok ? " So I sent them your message on WhatsApp." : " I also could not write to them on WhatsApp, so they do not have your message.");
    }

    boolean write(String num, String msg) {
        SendService sv = SendService.instance;
        if (sv == null) return false;
        try {
            SendService.backToApp = false;
            final long t0 = System.currentTimeMillis();
            SendService.arm("whatsapp", msg);
            if (num.isEmpty()) {
                if (id("entry") == null || job == 2) { String no = chat(); if (no != null) { note(no); SendService.pending = 0; return false; } }
                SendService.arm("whatsapp", msg);
                if (!ScreenAgent.setText(id("entry"), msg)) { SendService.pending = 0; return false; }
            } else sv.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=" + num + "&text=" + URLEncoder.encode(msg, "UTF-8"))).setPackage("com.whatsapp").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            for (int i = 0; i < 60; i++) { Ear.sleep(300); if (SendService.sentAt > t0) { Ear.sleep(1200); return true; } if (SendService.pending == 0) { Ear.sleep(900); return SendService.sentAt > t0; } }
        } catch (Exception e) { note("write: " + e.getClass().getSimpleName()); }
        SendService.pending = 0;
        return false;
    }
}
