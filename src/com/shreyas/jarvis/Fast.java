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

    static final class Voice {
        volatile boolean stop = false;
        private AudioTrack track;
        private long frames = 0;

        synchronized void release() {
            stop = true;
            AudioTrack t = track;
            track = null;
            if (t != null) try { t.pause(); t.flush(); t.release(); } catch (Exception e) { }
        }

        private synchronized AudioTrack open() {
            if (stop) return null;
            int min = AudioTrack.getMinBufferSize(HZ, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(HZ).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(min, HZ * 2)).setTransferMode(AudioTrack.MODE_STREAM).build();
            track.play();
            return track;
        }

        /** true = spoken to the end or stopped; false = nothing was heard, so the phone's own voice says it */
        boolean speak(Context c, String text, String key, String voice) {
            boolean heard = false;
            HttpURLConnection con = null;
            try {
                File f = text.length() <= 60 ? kept(c, voice, text) : null;
                ByteArrayOutputStream all = f == null ? null : new ByteArrayOutputStream();
                InputStream in;
                boolean old = f != null && f.length() > 2000;
                if (old) { in = Files.newInputStream(f.toPath()); f.setLastModified(System.currentTimeMillis()); }
                else {
                    con = (HttpURLConnection) new URL("https://api.elevenlabs.io/v1/text-to-speech/" + voice + "/stream?output_format=pcm_22050").openConnection();
                    con.setRequestMethod("POST");
                    con.setConnectTimeout(3000);
                    con.setReadTimeout(4500);
                    con.setDoOutput(true);
                    con.setRequestProperty("xi-api-key", key);
                    con.setRequestProperty("Content-Type", "application/json");
                    try (OutputStream o = con.getOutputStream()) { o.write(new JSONObject().put("text", text).put("model_id", "eleven_flash_v2_5").toString().getBytes(StandardCharsets.UTF_8)); }
                    if (con.getResponseCode() != 200) { Brain.read(con.getErrorStream()); throw new Exception("elevenlabs " + con.getResponseCode()); }
                    in = con.getInputStream();
                }
                byte[] buf = new byte[4096];
                byte[] first = new byte[HZ / 2];                    // a quarter of a second in hand, so that it does not stutter
                int have = 0, n;
                AudioTrack t = null;
                try (InputStream s = in) {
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
                    while (!stop && (n = s.read(buf, odd, buf.length - odd)) > 0) {
                        if (all != null) all.write(buf, odd, n);
                        if (odd == 1) buf[0] = left;
                        int len = n + odd;
                        odd = len & 1;
                        if (odd == 1) left = buf[len - 1];
                        write(t, buf, len - odd);
                    }
                }
                if (stop) return true;
                if (all != null && !old) keep(f, all.toByteArray());
                write(t, new byte[HZ / 5 * 2], HZ / 5 * 2);          // so that the last word leaves the buffer
                long end = System.currentTimeMillis() + 3000 + frames * 1000 / HZ;
                while (!stop && System.currentTimeMillis() < end) {
                    int at;
                    synchronized (this) { if (track == null) break; at = track.getPlaybackHeadPosition(); }
                    if (at >= frames - HZ / 6) break;
                    Thread.sleep(20);
                }
                return true;
            } catch (Exception e) {
                if (!stop) VoiceGate.log(c, "voice failed: " + e.getMessage());
                if (con != null) con.disconnect();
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

    /** is this about something that changes every day? "How are you today?" is not. */
    static boolean live(String heard) {
        String t = " " + heard.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{M}0-9 ]+", " ").replaceAll("\\s+", " ").trim() + " ";
        if (t.matches(".*\\b(call|phone|ring|dial|send|message|text|whatsapp)\\b (up |to |my |a )*(?!price|rate|stock)\\p{L}+.*")) return false;      // an order about a person is no web search
        if (t.matches(".*(weather|news|latest|score|price|rate |rates |stock|match |temperature|briefing|forecast|ಹವಾಮಾನ|ಸುದ್ದಿ).*")) return true;
        return t.matches(".* (today|tonight|tomorrow|yesterday) .*") && t.matches(".* (who|what|which|where|when|is|will|did|does|are|has|any) .*")
                && !t.matches(".* (you|your|i|me|my|we|our|date|day|time|remind|alarm) .*");
    }
}
