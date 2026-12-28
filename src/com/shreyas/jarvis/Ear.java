package com.shreyas.jarvis;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;

/** V32: JARVIS's own ear. It records the microphone itself (16 kHz, mono) so the voice can be checked.
 *  Mode "talk": waits for speech, then hands over one whole sentence (ends after a pause, max 10 s).
 *  Mode "collect": just keeps everything it hears (used while Android's recognizer listens at the same time).
 *  It never sends sound anywhere and keeps nothing after the check. */
public class Ear implements Runnable {
    public interface Listener {
        void level(float v);                       // 0..1, for the glowing circle
        void speechStarted();
        void sentence(short[] pcm, int len);       // one whole sentence ("talk" mode)
        default void piece(short[] pcm, int len) { }   // OWNER_V1: the sentence so far, piece by piece, while it is spoken
        default void dropped() { }                 // OWNER_V1: it was only a short noise
    }

    static final int RATE = VoicePrint.RATE, STEP = 320;     // 20 ms pieces
    final Listener l;
    final Context c;
    volatile boolean running = true;
    volatile boolean hold = false;                 // true = pause (JARVIS speaks, a phone call, thinking...)
    volatile boolean collect = false;              // true = keep everything (no sentence cutting)
    volatile int endSilenceMs = 1000;              // how long a pause ends a sentence
    volatile long restUntil = 0;                   // battery saver: short naps while nobody talks
    volatile boolean gotSound = false;             // did the microphone give us any real sound?
    Thread t;
    android.media.audiofx.AcousticEchoCanceler aec;

    void freeAec() { if (aec != null) { try { aec.release(); } catch (Exception e) { } aec = null; } }

    // the "collect" buffer (12 s at most)
    final short[] col = new short[RATE * 12];
    int colLen = 0;

    Ear(Context c, Listener l) { this.c = c.getApplicationContext(); this.l = l; }

    void start() { t = new Thread(this, "jarvis-ear"); t.start(); }
    void stop() { running = false; if (t != null) t.interrupt(); }

    synchronized void startCollect() { colLen = 0; collect = true; }
    /** stop collecting and give back what was heard */
    synchronized short[] takeCollect() {
        collect = false;
        short[] out = new short[colLen];
        System.arraycopy(col, 0, out, 0, colLen);
        colLen = 0;
        return out;
    }

    AudioRecord open() {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        try {
            AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, RATE));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) { r.release(); return null; }
            // remove the phone's own sound (music, JARVIS's voice) where the phone can
            try { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) { aec = android.media.audiofx.AcousticEchoCanceler.create(r.getAudioSessionId()); if (aec != null) aec.setEnabled(true); } } catch (Exception e) { }
            return r;
        } catch (Exception e) { return null; }
    }

    /** someone else (a call, a voice note, a video call) is using the microphone: step aside */
    boolean micBusy(AudioManager am, AudioRecord mine) {
        if (am.getMode() == AudioManager.MODE_IN_CALL || am.getMode() == AudioManager.MODE_IN_COMMUNICATION || am.getMode() == AudioManager.MODE_RINGTONE) return true;
        if (collect || SessionService.recognizerOn) return false;      // the recognizer is ours
        try {
            int id = mine == null ? -1 : mine.getAudioSessionId();
            for (android.media.AudioRecordingConfiguration rc : am.getActiveRecordingConfigurations())
                if (rc.getClientAudioSessionId() != id) return true;
        } catch (Exception e) { }
        return false;
    }

    @Override
    public void run() {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        AudioRecord rec = null;
        boolean on = false;
        short[] buf = new short[STEP];
        short[] sent = new short[RATE * 10];       // the sentence being heard (10 s at most)
        short[] pre = new short[RATE * 3 / 10];    // the last 0.3 s before the voice began
        int preAt = 0, len = 0, quietMs = 0, loudMs = 0;
        boolean inSpeech = false;
        double floor = 40;                         // the room's background noise in dB, learnt as we go
        long lastBusyCheck = 0;
        boolean busy = false;
        while (running) {
            long now = System.currentTimeMillis();
            if (now - lastBusyCheck > 1000) { lastBusyCheck = now; busy = micBusy(am, rec); }
            boolean nap = !collect && !inSpeech && now < restUntil;
            if (hold || busy || nap) {
                if (on) { try { rec.stop(); } catch (Exception e) { } on = false; }
                if (busy && rec != null) { rec.release(); rec = null; freeAec(); }
                if (inSpeech) l.dropped();
                inSpeech = false; len = 0; l.level(0);
                try { Thread.sleep(150); } catch (InterruptedException e) { }
                continue;
            }
            if (rec == null) { rec = open(); if (rec == null) { try { Thread.sleep(1000); } catch (InterruptedException e) { } continue; } }
            if (!on) { try { rec.startRecording(); on = true; } catch (Exception e) { rec.release(); rec = null; sleep(1000); continue; } }
            int n = rec.read(buf, 0, STEP);
            if (n <= 0) { sleep(50); continue; }
            double s = 0;
            int max = 0;
            for (int i = 0; i < n; i++) { s += (double) buf[i] * buf[i]; int a = Math.abs(buf[i]); if (a > max) max = a; }
            if (max > 60) gotSound = true;
            double db = 10 * Math.log10(s / n + 1e-3);
            l.level((float) Math.max(0, Math.min(1, (db - floor - 3) / 30)));
            if (collect) {
                synchronized (this) { int k = Math.min(n, col.length - colLen); System.arraycopy(buf, 0, col, colLen, k); colLen += k; }
                continue;
            }
            // learn the background noise slowly (only from the quiet moments)
            if (!inSpeech) floor = db < floor ? floor * 0.9 + db * 0.1 : floor * 0.995 + db * 0.005;
            floor = Math.max(20, Math.min(floor, 70));
            boolean loud = db > floor + 12 && db > 42;
            if (!inSpeech) {
                for (int i = 0; i < n; i++) { pre[preAt] = buf[i]; preAt = (preAt + 1) % pre.length; }
                loudMs = loud ? loudMs + 20 : 0;
                if (loudMs >= 60) {                     // 60 ms of voice: a sentence begins
                    inSpeech = true; quietMs = 0; len = 0;
                    for (int i = 0; i < pre.length; i++) sent[len++] = pre[(preAt + i) % pre.length];
                    l.speechStarted();
                    l.piece(sent, len);
                }
            } else {
                int k = Math.min(n, sent.length - len);
                System.arraycopy(buf, 0, sent, len, k);
                len += k;
                if (k > 0) l.piece(buf, k);
                quietMs = db > floor + 7 ? 0 : quietMs + 20;
                if (quietMs >= endSilenceMs || len >= sent.length) {
                    inSpeech = false; loudMs = 0;
                    int speechMs = len * 1000 / RATE - quietMs - 300;
                    if (speechMs >= 250) {
                        short[] out = new short[len];
                        System.arraycopy(sent, 0, out, 0, len);
                        l.sentence(out, len);
                    } else l.dropped();
                    len = 0;
                }
            }
        }
        if (inSpeech) l.dropped();                 // OWNER_V1: switched off in the middle of a sentence
        if (rec != null) { try { if (on) rec.stop(); } catch (Exception e) { } rec.release(); }
        freeAec();
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { } }
}
