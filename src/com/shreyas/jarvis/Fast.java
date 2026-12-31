package com.shreyas.jarvis;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** FAST_V1: quick answers. The first good answer of two models wins, lines to the servers stay open, and the voice starts while it is still loading. */
final class Fast {
    /* ---------------- the first good answer wins ---------------- */
    interface One<T> { T ask(String model) throws Exception; }

    static final ConcurrentHashMap<String, Long> rest = new ConcurrentHashMap<>();      // the free limit of a model is reached: leave it alone for a while

    static <T> T race(String[] models, long second, long third, long longest, One<T> one) throws Exception {
        long now = System.currentTimeMillis();
        List<String> l = new ArrayList<>(), tired = new ArrayList<>();
        for (String m : models) (rest.getOrDefault(m, 0L) > now ? tired : l).add(m);
        l.addAll(tired);
        final ArrayDeque<String> todo = new ArrayDeque<>(l);
        final LinkedBlockingQueue<Object[]> got = new LinkedBlockingQueue<>();
        final long t0 = System.nanoTime() / 1000000;
        int asked = 0, open = 0;
        Exception last = new Exception("busy");
        while (true) {
            long past = System.nanoTime() / 1000000 - t0;
            if (!todo.isEmpty() && (open == 0 || asked == 1 && past >= second || asked == 2 && past >= third)) {
                final String m = todo.poll();
                asked++; open++;
                new Thread(() -> {
                    try { got.add(new Object[]{one.ask(m), null, m}); } catch (Exception e) { got.add(new Object[]{null, e, m}); }
                }, "fast-" + m).start();
                continue;
            }
            if (open == 0) throw last;
            long next = todo.isEmpty() || asked > 2 ? longest : asked == 1 ? second : third;
            Object[] r = got.poll(Math.max(1, Math.min(next, longest) - past), TimeUnit.MILLISECONDS);
            if (r == null) { if (past >= longest) throw new java.net.SocketTimeoutException("no answer in time"); continue; }
            open--;
            if (r[1] == null) { SessionService.tm("answer " + r[2] + (asked > 1 ? ", " + asked + " asked" : "")); @SuppressWarnings("unchecked") T t = (T) r[0]; return t; }
            last = (Exception) r[1];
            String why = String.valueOf(last.getMessage());
            if (last instanceof SecurityException || why.matches("(?s)(401|403) .*") || why.startsWith("400") && why.contains("API key")) throw last;      // the key is wrong: another model says the same
            if (why.startsWith("429")) rest.put((String) r[2], System.currentTimeMillis() + (why.contains("PerDay") ? 3600000L : 40000L));
        }
    }

    /* ---------------- lines that are already open ---------------- */
    static final String[] HOSTS = {"https://generativelanguage.googleapis.com/", "https://api.elevenlabs.io/"};
    static volatile long warmAt = 0;

    /** called when the owner starts to speak: greeting a server costs half a second or more, so it is done before the question is ready. Nothing about the owner is sent. */
    static void warm(Context c) {
        long now = System.currentTimeMillis();
        if (now - warmAt < 50000 || !Net.online(c)) return;
        warmAt = now;
        for (String u : HOSTS) new Thread(() -> {
            try {
                HttpURLConnection x = (HttpURLConnection) new URL(u).openConnection();
                x.setRequestMethod("HEAD");
                x.setInstanceFollowRedirects(false);
                x.setConnectTimeout(4000); x.setReadTimeout(4000);
                int code = x.getResponseCode();
                Brain.read(code < 400 ? x.getInputStream() : x.getErrorStream());      // read to the end = the line stays open
            } catch (Exception e) { }
        }, "fast-warm").start();
    }

    /* ---------------- the ElevenLabs voice, played while it loads ---------------- */
    static final int HZ = 22050;

    static File kept(Context c, String voice, String text) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest((voice + "|" + text).getBytes(StandardCharsets.UTF_8));
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 12; i++) s.append(String.format("%02x", d[i]));
        File dir = new File(c.getCacheDir(), "voice");
        dir.mkdirs();
        return new File(dir, s + ".pcm");
    }

    /** short sentences ("Opening YouTube.") are said again and again: the newest 80 are kept inside the app */
    static void keep(File f, byte[] pcm) {
        try {
            File part = new File(f.getPath() + ".new");
            Files.write(part.toPath(), pcm);
            part.renameTo(f);
            File[] all = f.getParentFile().listFiles();
            if (all != null && all.length > 80) {
                List<File> l = new ArrayList<>(java.util.Arrays.asList(all));
                Collections.sort(l, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
                for (int i = 0; i < l.size() - 80; i++) l.get(i).delete();
            }
        } catch (Exception e) { }
    }

    /** loads a whole sentence before it is needed; Voice.speak() then finds it kept */
    static void preload(Context c, String text, String key, String voice) throws Exception {
        File f = kept(c, voice, text);
        final boolean gem = voice.startsWith("gem:");       // VOICE_V2
        if (f.length() > 2000 || !gem && System.currentTimeMillis() < voiceRest) return;
        try (InputStream s = gem ? GemVoice.read(c, text) : ask(text, key, voice).getInputStream()) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = s.read(b)) > 0; ) all.write(b, 0, n);
            if (all.size() > 2000) keep(f, all.toByteArray());
        }
    }

    static volatile long voiceRest = 0;

    static HttpURLConnection ask(String text, String key, String voice) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL("https://api.elevenlabs.io/v1/text-to-speech/" + voice + "/stream?output_format=pcm_22050").openConnection();
        con.setRequestMethod("POST");
        con.setConnectTimeout(3000);
        con.setReadTimeout(4500);
        con.setDoOutput(true);
        con.setRequestProperty("xi-api-key", key);
        con.setRequestProperty("Content-Type", "application/json");
        try (OutputStream o = con.getOutputStream()) { o.write(new JSONObject().put("text", text).put("model_id", "eleven_flash_v2_5").toString().getBytes(StandardCharsets.UTF_8)); }
        int code = con.getResponseCode();
        if (code != 200) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"status\"\\s*:\\s*\"([a-z_]{3,60})\"").matcher(Brain.read(con.getErrorStream()));
            if (code == 401 || code == 402 || code == 403) voiceRest = System.currentTimeMillis() + 6 * 3600000L;      // no credit left or the key is refused: the phone's own voice, without asking each time
            throw new Exception("elevenlabs " + code + (m.find() ? " " + m.group(1) : ""));
        }
        return con;
    }

    static final class Voice {
        volatile boolean stop = false;
        private AudioTrack track;
        private long frames = 0;
        private int gaps = 0;
        private int hz = HZ;            // VOICE_V2: ElevenLabs 22050, Gemini 24000

        synchronized void release() {
            stop = true;
            AudioTrack t = track;
            track = null;
            if (t != null) try { t.pause(); t.flush(); t.release(); } catch (Exception e) { }
        }

        private synchronized AudioTrack open() {
            if (stop) return null;
            int min = AudioTrack.getMinBufferSize(hz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(hz).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(min, hz * 2)).setTransferMode(AudioTrack.MODE_STREAM).build();
            track.play();
            return track;
        }

        /** true = spoken to the end or stopped; false = nothing was heard, so the phone's own voice says it */
        boolean speak(Context c, String text, String key, String voice) {
            boolean heard = false;
            HttpURLConnection con = null;
            final boolean gem = voice.startsWith("gem:");
            if (gem) hz = GemVoice.HZ;
            try {
                File f = kept(c, voice, text);
                if (text.length() > 60 && f.length() <= 2000) f = null;      // long sentences are kept only when they were loaded ahead
                ByteArrayOutputStream all = f == null ? null : new ByteArrayOutputStream();
                InputStream in;
                boolean old = f != null && f.length() > 2000;
                if (old) { in = Files.newInputStream(f.toPath()); f.setLastModified(System.currentTimeMillis()); }
                else {
                    if (gem) in = GemVoice.read(c, text);
                    else { con = ask(text, key, voice); in = con.getInputStream(); }
                }
                byte[] buf = new byte[4096];
                byte[] first = new byte[gem ? hz / 4 * 2 : hz * 2 / 5 * 2];            // 0.4 seconds in hand; Tank refills it when the internet is slow for a moment
                int have = 0, n;
                AudioTrack t = null;
                try (InputStream s = old ? in : new Tank(in)) {
                    while (!stop && have < first.length && (n = s.read(first, have, first.length - have)) > 0) have += n;
                    if (stop) return true;
                    if (have < 200) throw new Exception("elevenlabs sent nothing");
                    t = open();
                    if (t == null) return true;
                    heard = true;
                    SessionService.tm(old ? "voice starts (kept)" : "voice starts");
                    int odd = have & 1;                             // a sample has two bytes
                    write(t, first, have - odd);
                    if (all != null) all.write(first, 0, have);
                    byte left = odd == 1 ? first[have - 1] : 0;
                    while (!stop) {
                        if (s instanceof Tank && ((Tank) s).empty()) {      // the voice would run dry and crackle: one clean, short pause instead
                            long played;
                            synchronized (this) { if (track == null) break; played = track.getPlaybackHeadPosition(); }
                            if (frames - played < hz / 8) {
                                gaps++;
                                synchronized (this) { if (track != null) track.pause(); }
                                ((Tank) s).fill(hz * 2 * 7 / 10, 4000);
                                synchronized (this) { if (track != null && !stop) track.play(); }
                            } else { Thread.sleep(15); continue; }
                        }
                        if ((n = s.read(buf, odd, buf.length - odd)) <= 0) break;
                        if (all != null) all.write(buf, odd, n);
                        if (odd == 1) buf[0] = left;
                        int len = n + odd;
                        odd = len & 1;
                        if (odd == 1) left = buf[len - 1];
                        write(t, buf, len - odd);
                    }
                }
                if (stop) return true;
                if (all != null && !old && (!gem || GemVoice.lastWhole)) keep(f, all.toByteArray());
                write(t, new byte[hz / 5 * 2], hz / 5 * 2);          // so that the last word leaves the buffer
                long end = System.currentTimeMillis() + 3000 + frames * 1000 / hz;
                while (!stop && System.currentTimeMillis() < end) {
                    int at;
                    synchronized (this) { if (track == null) break; at = track.getPlaybackHeadPosition(); }
                    if (at >= frames - hz / 6) break;
                    Thread.sleep(20);
                }
                if (gaps > 0) SessionService.tm("voice waited for the internet " + gaps + " times");
                return true;
            } catch (Exception e) {
                if (!stop) VoiceGate.log(c, "voice failed: " + e.getMessage());
                if (con != null) con.disconnect();
                if (e instanceof GemVoice.Wrong) return stop;
                return stop || heard;
            }
        }

        private void write(AudioTrack t, byte[] b, int len) {
            int at = 0;
            while (!stop && at < len) {
                int n;
                try { n = t.write(b, at, Math.min(2048, len - at)); } catch (IllegalStateException e) { return; }      // stopped meanwhile
                if (n <= 0) return;
                at += n; frames += n / 2;
            }
        }
    }

    /** reads the internet in its own thread, as fast as it comes; the player takes from here */
    static final class Tank extends InputStream {
        private final InputStream in;
        private final ArrayDeque<byte[]> l = new ArrayDeque<>();
        private int size = 0, at = 0;
        private boolean end = false;
        private java.io.IOException bad;

        Tank(InputStream in) {
            this.in = in;
            new Thread(() -> {
                try {
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) > 0; ) synchronized (this) { if (end) return; l.add(java.util.Arrays.copyOf(b, n)); size += n; notifyAll(); }
                } catch (java.io.IOException e) { synchronized (this) { bad = e; } }
                synchronized (this) { end = true; notifyAll(); }
            }, "jarvis-voice-load").start();
        }

        /** nothing here now, but more will come */
        synchronized boolean empty() { return size == 0 && !end; }

        synchronized void fill(int want, long ms) throws InterruptedException {
            long until = System.currentTimeMillis() + ms;
            for (long left; size < want && !end && (left = until - System.currentTimeMillis()) > 0; ) wait(left);
        }

        @Override public int read() { throw new UnsupportedOperationException(); }

        @Override public synchronized int read(byte[] b, int off, int len) throws java.io.IOException {
            while (size == 0 && !end) try { wait(); } catch (InterruptedException e) { throw new java.io.InterruptedIOException(); }
            if (size == 0) { if (bad != null) throw bad; return -1; }
            byte[] f = l.peek();
            int n = Math.min(len, f.length - at);
            System.arraycopy(f, at, b, off, n);
            at += n; size -= n;
            if (at == f.length) { l.poll(); at = 0; }
            return n;
        }

        @Override public void close() throws java.io.IOException { synchronized (this) { end = true; } in.close(); }
    }

    /** is this about something that changes every day? "How are you today?" is not. */
    static boolean live(String heard) {
        String t = " " + heard.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{M}0-9 ]+", " ").replaceAll("\\s+", " ").trim() + " ";
        if (t.matches(".*\\b(call|phone|ring|dial|send|message|text|whatsapp)\\b (up |to |my |a )*(?!price|rate|stock)\\p{L}+.*")) return false;      // an order about a person is no web search
        if (t.matches(".*(weather|news|latest|score|price|rate |rates |stock|match |temperature|briefing|forecast|ಹವಾಮಾನ|ಸುದ್ದಿ).*")) return true;
        return t.matches(".* (today|tonight|tomorrow|yesterday) .*") && t.matches(".* (who|what|which|where|when|is|will|did|does|are|has|any) .*")
                && !t.matches(".* (you|your|i|me|my|we|our|date|day|time|remind|alarm) .*");
    }
}
