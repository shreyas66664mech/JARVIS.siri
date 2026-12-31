package com.shreyas.jarvis;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.LinkedBlockingQueue;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** PHONETALK: a live conversation by voice with Gemini (the owner's own key). Sound goes in at 16 kHz and comes out at 24 kHz. The same rules as jarvis_talk.py on the laptop. */
class LiveVoice {
    static final String[] MODELS = {"gemini-3.8-live", "gemini-3.1-flash-live-preview", "gemini-2.5-flash-native-audio-latest"};
    static final String HOST = "generativelanguage.googleapis.com";
    static final String RULES = "You are {me}, the AI assistant of {owner}. You are on a live phone call with {who}, whom {owner} asked you to call.\n"
            + "Speak like a warm, polite person on the phone: one or two short sentences at a time, then listen.\n"
            + "1. Your very first words, all in one go: hello, I am {me}, the AI assistant of {owner}; {owner} told me to tell you this: then THE MESSAGE; then: would you like to say anything to {owner}? Turn the message round: \"I'm coming late\" becomes \"{owner} is coming late\". If the message is a question, ask it.\n"
            + "2. Then be silent and listen to the whole answer. Repeat it in a few words and say you will tell {owner} right now.\n"
            + "3. Say goodbye, and then use the tool end_call.\n"
            + "THE MESSAGE FROM {owner}: <<{message}>>\n"
            + "Start in {language}. If they speak another language (Kannada, Hindi, English...), go on in theirs.\n"
            + "Never pretend to be {owner} or a human. You know NOTHING more than the message: if they ask something else (when, where, why), say you don't know and will ask {owner}. Never guess.\n"
            + "Never give out phone numbers, addresses, passwords, codes or money matters, and never promise anything for {owner}. What they ask you to do, you only pass on as a message.\n"
            + "If it is a wrong person, a voicemail or a recording, use end_call at once. If they are busy, be brief and end.";

    final String key, rules;
    String voice = "Charon";                      // VOICE_V2
    boolean tools = true;

    LiveVoice(String key, String rules) { this.key = key; this.rules = rules; }

    final LinkedBlockingQueue<byte[]> out = new LinkedBlockingQueue<>();      // what to play
    volatile String how = "", reply = "", error = "";
    volatile boolean ready = false, over = false, bye = false;
    volatile long heardAt = 0;
    final StringBuilder them = new StringBuilder(), me = new StringBuilder();
    SSLSocket s;
    OutputStream o;
    final SecureRandom rnd = new SecureRandom();

    LiveVoice(String key, String who, String message, String owner, String language) {
        this.key = key;
        rules = RULES.replace("{me}", Names.bot).replace("{owner}", owner).replace("{who}", who).replace("{language}", language).replace("{message}", message);
    }

    boolean start() {
        for (String m : MODELS) {
            try { open(m); if (ready) { new Thread(this::take, "JVoice").start(); return true; } } catch (Exception e) { error = m + ": " + e; android.util.Log.i("JTALK", error.replace(key, "***")); }
            shut();
        }
        over = true;
        how = "no connection";
        return false;
    }

    void open(String model) throws Exception {
        s = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
        s.connect(new java.net.InetSocketAddress(HOST, 443), 7000);
        s.setSoTimeout(12000);
        s.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, s.getSession())) throw new Exception("wrong server");
        o = s.getOutputStream();
        in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
        byte[] n = new byte[16];
        rnd.nextBytes(n);
        o.write(("GET /ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent HTTP/1.1\r\nHost: " + HOST + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nx-goog-api-key: " + key
                + "\r\nSec-WebSocket-Key: " + Base64.getEncoder().encodeToString(n) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        o.flush();
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) { int c = in.read(); if (c < 0 || head.length() > 8000) throw new Exception("no answer"); head.append((char) c); }
        if (!head.toString().startsWith("HTTP/1.1 101")) throw new Exception(head.substring(0, Math.min(40, head.indexOf("\r\n"))));
        JSONObject prop = new JSONObject().put("result", new JSONObject().put("type", "STRING").put("enum", new JSONArray().put("told").put("wrong_person").put("voicemail").put("refused")))
                .put("answer", new JSONObject().put("type", "STRING").put("description", "In English: everything the other person said that the owner should know. Empty when they said nothing special. Never invent."));
        JSONObject fn = new JSONObject().put("name", "end_call").put("description", "Hang up, after goodbye was said.")
                .put("parameters", new JSONObject().put("type", "OBJECT").put("properties", prop).put("required", new JSONArray().put("result").put("answer")));
        JSONObject setup = new JSONObject().put("model", "models/" + model)
                .put("generationConfig", new JSONObject().put("responseModalities", new JSONArray().put("AUDIO"))
                        .put("speechConfig", new JSONObject().put("voiceConfig", new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", voice)))))
                .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", rules))))
                .put("outputAudioTranscription", new JSONObject());
        if (tools) setup.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", new JSONArray().put(fn)))).put("inputAudioTranscription", new JSONObject());
        say(new JSONObject().put("setup", setup));
        String a = read();
        if (a == null || !a.contains("setupComplete")) throw new Exception("setup: " + why);
        ready = true;
        android.util.Log.i("JTALK", "voice ready: " + model);
        s.setSoTimeout(60000);
    }

    /* ---------------- the line (WebSocket) ---------------- */
    DataInputStream in;
    String why = "";

    void say(JSONObject j) throws Exception { frame(1, j.toString().getBytes(StandardCharsets.UTF_8)); }

    synchronized void frame(int op, byte[] d) throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(d.length + 14);
        b.write(0x80 | op);
        if (d.length < 126) b.write(0x80 | d.length);
        else if (d.length < 65536) { b.write(0x80 | 126); b.write(d.length >> 8); b.write(d.length); }
        else { b.write(0x80 | 127); for (int i = 7; i >= 0; i--) b.write((int) ((long) d.length >> (8 * i))); }
        byte[] k = new byte[4];
        rnd.nextBytes(k);
        b.write(k);
        for (int i = 0; i < d.length; i++) b.write(d[i] ^ k[i & 3]);
        o.write(b.toByteArray());
        o.flush();
    }

    /** the next whole message, or null when the line is closed */
    String read() throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        while (true) {
            int a = in.readUnsignedByte(), l = in.readUnsignedByte() & 127, op = a & 15;
            long n = l == 126 ? in.readUnsignedShort() : l == 127 ? in.readLong() : l;
            if (n < 0 || n > 20000000) throw new Exception("too long");
            byte[] d = new byte[(int) n];
            in.readFully(d);
            if (op == 8) { why = d.length > 2 ? new String(d, 2, d.length - 2, StandardCharsets.UTF_8) : "closed"; return null; }
            if (op == 9) { frame(10, d); continue; }
            if (op == 10) continue;
            b.write(d);
            if ((a & 128) != 0) return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    void hear(byte[] pcm) {
        if (over || !ready) return;
        try { say(new JSONObject().put("realtimeInput", new JSONObject().put("audio", new JSONObject().put("data", Base64.getEncoder().encodeToString(pcm)).put("mimeType", "audio/pcm;rate=16000")))); }
        catch (Exception e) { stop("line lost"); }
    }

    void note(String t) { try { say(new JSONObject().put("realtimeInput", new JSONObject().put("text", t))); } catch (Exception e) { stop("line lost"); } }

    void take() {
        try {
            String m;
            while (!over && (m = read()) != null) {
                JSONObject j = new JSONObject(m), c = j.optJSONObject("serverContent"), t = j.optJSONObject("toolCall");
                if (c != null) {
                    JSONObject x = c.optJSONObject("inputTranscription"), y = c.optJSONObject("outputTranscription"), turn = c.optJSONObject("modelTurn");
                    if (x != null && !x.optString("text").trim().isEmpty()) { them.append(x.optString("text")); heardAt = System.currentTimeMillis(); }
                    if (y != null) me.append(y.optString("text"));
                    JSONArray p = turn == null ? null : turn.optJSONArray("parts");
                    for (int i = 0; p != null && i < p.length(); i++) {
                        JSONObject d = p.getJSONObject(i).optJSONObject("inlineData");
                        if (d != null) out.add(Base64.getDecoder().decode(d.getString("data")));
                    }
                }
                JSONArray f = t == null ? null : t.optJSONArray("functionCalls");
                for (int i = 0; f != null && i < f.length(); i++) if (f.getJSONObject(i).optString("name").equals("end_call")) {
                    JSONObject a = f.getJSONObject(i).optJSONObject("args");
                    how = a == null ? "told" : a.optString("result", "told");
                    reply = a == null ? "" : a.optString("answer").trim();
                    if (reply.length() > 600) reply = reply.substring(0, 600);
                    bye = true;                       // the goodbye is still being played
                    return;
                }
            }
            if (!over) stop("line lost");
        } catch (Exception e) { if (!over) { android.util.Log.i("JTALK", "voice: " + e.getClass().getSimpleName()); stop("line lost"); } }
    }

    void stop(String w) { if (how.isEmpty()) how = w; over = true; shut(); }

    void shut() { final SSLSocket x = s; if (x != null) new Thread(() -> { try { x.close(); } catch (Exception e) { } }).start(); }
}
