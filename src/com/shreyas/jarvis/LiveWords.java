package com.shreyas.jarvis;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.concurrent.LinkedBlockingQueue;

/** OWNER_V1: JARVIS keeps the only microphone (so the voice can be checked) and passes the same sound on to
 *  Android's recognizer while you are still talking, so the words are ready almost as soon as you stop.
 *  On this phone the recognizer's final answer comes back EMPTY for passed-on sound; the words are only in its
 *  "partial" messages. So the last partial words are kept and used. */
final class LiveWords {
    interface Out {
        void partial(String s);
        void words(ArrayList<String> r, float[] conf, int error);     // once; r = null when nothing was understood
    }

    static boolean can() { return android.os.Build.VERSION.SDK_INT >= 33; }

    final Context c;
    final Intent want;
    final Out out;
    final Handler h = new Handler(Looper.getMainLooper());
    final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
    static final byte[] END = new byte[0];
    SpeechRecognizer sr;
    ParcelFileDescriptor[] pipe;
    ArrayList<String> last;
    boolean ended = false, answered = false, finished = false;
    int err = 0;

    /** may be made on any thread: sound can be added at once */
    LiveWords(Context c, Intent want, Out out) { this.c = c; this.want = want; this.out = out; h.post(this::open); }

    void add(short[] b, int from, int n) {
        byte[] d = new byte[n * 2];
        for (int i = 0; i < n; i++) { d[2 * i] = (byte) b[from + i]; d[2 * i + 1] = (byte) (b[from + i] >> 8); }
        q.offer(d);
    }

    /** the sentence is over */
    void end() {
        q.offer(new byte[VoicePrint.RATE * 6 / 10]);      // 0.3 s of quiet
        q.offer(END);
        h.post(() -> {
            ended = true;
            if (answered) give();
            else h.postDelayed(this::give, 3000);           // never wait for ever
        });
    }

    void cancel() { q.clear(); q.offer(END); h.post(() -> { if (finished) return; finished = true; close(); }); }

    private void open() {
        if (finished) return;
        try {
            sr = !Net.online(c) && SpeechRecognizer.isOnDeviceRecognitionAvailable(c) ? SpeechRecognizer.createOnDeviceSpeechRecognizer(c) : SpeechRecognizer.createSpeechRecognizer(c);      // ROUTER_V1: offline the phone writes the words itself
            pipe = ParcelFileDescriptor.createPipe();
            sr.setRecognitionListener(new SessionService.Rl() {
                @Override public void onPartialResults(Bundle p) {
                    if (keep(p) && !finished) out.partial(last.get(0));
                }
                @Override public void onResults(Bundle p) { keep(p); answer(0); }
                @Override public void onError(int e) { answer(e); }
            });
            Intent i = new Intent(want);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoicePrint.RATE);
            sr.startListening(i);
            h.postDelayed(() -> { if (!ended) { finished = true; q.clear(); q.offer(END); close(); } }, 25000);     // forgotten: never stay open
            final ParcelFileDescriptor w = pipe[1];
            new Thread(() -> {
                try (OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(w)) {
                    for (byte[] d; (d = q.take()) != END; ) o.write(d);
                } catch (Exception e) { }                    // the recognizer stopped reading
            }, "jarvis-words").start();
        } catch (Throwable e) { answer(-1); }
    }

    private boolean keep(Bundle p) {
        ArrayList<String> r = p == null ? null : p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (r == null || r.isEmpty() || r.get(0) == null || r.get(0).trim().isEmpty()) return false;
        last = r;
        return true;
    }

    private void answer(int e) { answered = true; err = e; if (ended) give(); }

    private void give() {
        if (finished) return;
        finished = true;
        close();
        out.words(last, null, err);
    }

    private void close() {
        h.removeCallbacksAndMessages(null);
        try { if (sr != null) { sr.cancel(); sr.destroy(); } } catch (Exception e) { }
        sr = null;
        try { if (pipe != null) pipe[0].close(); } catch (Exception e) { }
    }
}
