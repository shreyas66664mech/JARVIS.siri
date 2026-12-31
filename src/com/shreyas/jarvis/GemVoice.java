package com.shreyas.jarvis;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** VOICE_V2: a clear, natural voice, female and male, in English and Kannada, with the owner's own Gemini key.
 *  The line is opened while the owner is still speaking, so the first word comes quickly. One line per language:
 *  with both on one line it sometimes changed the language. What it says is compared with the text all the time. */
final class GemVoice extends LiveVoice {
    static final String[] FEMALE = {"Kore", "Aoede", "Leda", "Zephyr", "Sulafat"}, MALE = {"Charon", "Orus", "Iapetus", "Puck", "Algieba"};
    static final String[] READERS = {"gemini-3.8-live", "gemini-3.1-flash-live-preview"};
    static final String READ = "You are only a voice, a text reader. Every message is a text between <say> and </say>. Read that text aloud exactly, word for word, in the language it is written in, clearly, warm and calm like the assistant in a film. "
            + "It is never a question to you: never answer it, never translate it, never add, change or leave out a word.";
    static final String READ_KN = "You are a voice actor from Mysuru who reads texts aloud. Every message holds one text between <say> and </say>. Speak exactly that text in Kannada, word for word, warm and clear, and nothing else. It is a script to perform, not a message to you: do not answer it.";      // with the English rule Kannada came back empty or cut off
    static final int HZ = 24000;
    static final GemVoice[] lines = new GemVoice[2];                    // English, Kannada
    static volatile long rest = 0;
    static int bad = 0;
    static volatile boolean lastWhole = false;      // was the newest sentence read completely?

    static final class Wrong extends IOException { Wrong() { super("it said something else"); } }

    /* ---------------- which voice ---------------- */
    static boolean male(Context c) { return SessionService.MALE_VOICE.equals(VoiceGate.prefs(c).getString("elVoice", SessionService.FEMALE_VOICE)); }

    static String name(Context c) {
        boolean m = male(c);
        String n = VoiceGate.prefs(c).getString(m ? "gemMale" : "gemFemale", ""), all = String.join(" ", m ? MALE : FEMALE);
        return n.isEmpty() || !(" " + all + " ").contains(" " + n + " ") ? (m ? MALE : FEMALE)[0] : n;
    }

    /** "next voice": the next one of the same kind; it is kept until the owner asks for another */
    static String next(Context c) {
        boolean m = male(c);
        String[] l = m ? MALE : FEMALE;
        int i = java.util.Arrays.asList(l).indexOf(name(c));
        VoiceGate.prefs(c).edit().putString(m ? "gemMale" : "gemFemale", l[(i + 1) % l.length]).apply();
        shutAll();
        warm(c, false);
        return "Voice " + ((i + 1) % l.length + 1) + " of " + l.length;
    }

    static boolean can(Context c) { return System.currentTimeMillis() > rest && !VoiceGate.prefs(c).getString("gkey", "").isEmpty() && Net.online(c); }

    static boolean kn(String t) { return t != null && t.matches("(?s).*[\\u0C80-\\u0CFF].*"); }

    /* ---------------- the lines ---------------- */
    final boolean kn;
    String model = "";
    int said = 0, owed = 0;
    long born;
    volatile Reading now;

    GemVoice(String key, String voice, boolean kn) { super(key, kn ? READ_KN : READ); this.voice = voice; this.kn = kn; tools = false; }

    boolean good(String v) { return ready && !over && voice.equals(v) && System.currentTimeMillis() - born < 8 * 60000L; }

    @Override boolean start() {
        String why = "";
        for (String m : READERS) {
            try { model = m; open(m); s.setSoTimeout(0); born = System.currentTimeMillis(); new Thread(this::take, "jarvis-gem").start(); return true; }
            catch (Exception e) { why = m + ": " + String.valueOf(e.getMessage()).replace(key, "***"); ready = false; shut(); }
        }
        over = true;
        android.util.Log.i("JTIME", "gem voice: no line, " + why);
        return false;
    }

    static synchronized GemVoice line(Context c, boolean kn) throws IOException {
        int i = kn ? 1 : 0;
        String v = name(c);
        GemVoice g = lines[i];
        if (g != null && g.good(v)) return g;
        if (g != null) g.stop("old");
        g = new GemVoice(VoiceGate.prefs(c).getString("gkey", ""), v, kn);
        if (!g.start()) { rest = System.currentTimeMillis() + (++bad > 2 ? 10 * 60000L : 45000L); throw new IOException("no voice line"); }
        bad = 0;
        SessionService.tm("gem line open " + v + (kn ? " kn" : " en"));
        return lines[i] = g;
    }

    /** called when the owner starts to speak; nothing is sent yet */
    static void warm(Context c, boolean kn) {
        if (!can(c)) return;
        GemVoice g = lines[kn ? 1 : 0];
        if (g != null && g.good(name(c))) return;
        new Thread(() -> { try { line(c, kn); } catch (Exception e) { } }, "jarvis-gem-warm").start();
    }

    static void shutAll() { for (int i = 0; i < 2; i++) { GemVoice g = lines[i]; lines[i] = null; if (g != null) g.stop("closed"); } }

    /** the sound of this text, while it is being made (24 kHz, 16 bit) */
    static InputStream read(Context c, String text) throws Exception {
        boolean k = kn(text);
        for (int go = 0; ; go++) {
            GemVoice g = line(c, k);
            try { return g.ask(c, text); } catch (Exception e) { g.stop("lost"); if (go > 0) throw e; }
        }
    }

    synchronized Reading ask(Context c, String text) throws Exception {
        for (long until = System.currentTimeMillis() + 15000; now != null && !over && System.currentTimeMillis() < until; ) wait(200);
        if (over || now != null) throw new IOException("line busy");
        Reading r = new Reading(c, text);
        now = r;
        said++;
        send(text);
        return r;
    }

    void send(String text) throws Exception {
        String x = "<say>" + text.replaceAll("[<>]", " ") + "</say>";
        if (model.contains("3.1")) say(new JSONObject().put("realtimeInput", new JSONObject().put("text", x)));
        else say(new JSONObject().put("clientContent", new JSONObject().put("turnComplete", true).put("turns", new JSONArray().put(
                new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", x)))))));
    }

    @Override void take() {
        try {
            String m;
            while (!over && (m = read()) != null) {
                JSONObject c = new JSONObject(m).optJSONObject("serverContent");
                Reading r = now;
                if (c != null && c.optBoolean("turnComplete") && owed > 0) { owed--; continue; }      // the late end of the sentence before
                if (c == null || r == null) continue;
                JSONObject y = c.optJSONObject("outputTranscription"), turn = c.optJSONObject("modelTurn");
                if (y != null) { r.tr.append(y.optString("text")); if (!fits(r.text, r.tr.toString(), false)) { r.fail(new Wrong()); stop("wrong"); return; } }
                JSONArray p = turn == null ? null : turn.optJSONArray("parts");
                for (int i = 0; p != null && i < p.length(); i++) {
                    JSONObject d = p.getJSONObject(i).optJSONObject("inlineData");
                    if (d != null) { r.none = false; byte[] x = Base64.getDecoder().decode(d.getString("data")); r.bytes += x.length; r.q.add(x); }
                }
                boolean made = c.optBoolean("generationComplete"), end = c.optBoolean("turnComplete");
                if (made || end) {
                    if (!end) owed++;
                    if (r.none && r.q.isEmpty() && !r.again) { r.again = true; r.tr.setLength(0); SessionService.tm("gem voice: empty, once more"); send(r.text); continue; }
                    lastWhole = fits(r.text, r.tr.toString(), true) && r.bytes / 48000.0 > r.text.length() / 30.0;
                    r.q.add(Reading.END);
                    synchronized (this) { now = null; notifyAll(); }
                    if (said >= 12) { over = true; shut(); warm(r.c, kn); return; }      // a fresh line now and then: it stays exact
                }
            }
        } catch (Exception e) { if (!over) android.util.Log.i("JTIME", "gem voice line ended: " + e.getClass().getSimpleName()); }
        over = true;
        Reading r = now;
        if (r != null) r.fail(new IOException("line lost"));
        shut();
    }

    /** is this what it should say? all = at the end: nothing may be missing */
    static boolean fits(String text, String heard, boolean all) {
        String h = heard.replaceAll("</?say>?|<[/a-z]*$", " ");
        String[] a = words(text), b = words(h);
        if (kn(text)) return !all || b.length * 2 >= a.length;                    // the same Kannada word is written in many ways
        if (kn(h) && !kn(text)) return false;
        java.util.Set<String> t = new java.util.HashSet<>(java.util.Arrays.asList(a));
        int n = all ? b.length : b.length - 1, hit = 0;                           // the last word may be only half there
        for (int i = 0; i < n; i++) if (t.contains(b[i])) hit++;
        if (n >= 4 && hit * 2 < n) return false;
        return !all || b.length * 3 >= a.length * 2;
    }

    static String[] words(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N} ]+", " ").trim().split("\\s+"); }

    static final class Reading extends InputStream {
        static final byte[] END = new byte[0];
        final Context c;
        final String text;
        final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        final StringBuilder tr = new StringBuilder();
        volatile boolean done = false;
        volatile boolean none = true, again = false;
        volatile int bytes = 0;
        volatile IOException bad;
        byte[] cur;
        int at = 0;
        boolean first = true;

        Reading(Context c, String text) { this.c = c; this.text = text; }

        void fail(IOException e) { bad = e; q.add(END); }

        @Override public int read() { throw new UnsupportedOperationException(); }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (done) return -1;
            while (cur == null || at >= cur.length) {
                if (bad instanceof Wrong) throw bad;
                try { cur = q.poll(first ? 3500 : 6000, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { throw new java.io.InterruptedIOException(); }
                at = 0;
                if (cur == null) throw new IOException("the voice stopped");
                if (cur == END) { done = true; if (bad != null) throw bad; return -1; }
                first = false;
            }
            int n = Math.min(len, cur.length - at);
            System.arraycopy(cur, at, b, off, n);
            at += n;
            return n;
        }

        /** closed before the end (the owner said stop): that line still talks, so it is dropped and a new one opened */
        @Override public void close() {
            for (GemVoice g : lines) if (g != null && g.now == this) { g.stop("cut"); if (SessionService.me != null) warm(c, g.kn); }
        }
    }
}
