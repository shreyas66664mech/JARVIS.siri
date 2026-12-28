package com.shreyas.jarvis;

import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor;
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Speaker voice vector from an open model (WeSpeaker CAM++, via sherpa-onnx), running on the phone. No account, no key. */
final class SpeakerNet {
    private static SpeakerEmbeddingExtractor extractor;

    static synchronized void load(Context c) throws Exception {
        if (extractor != null) return;
        File f = new File(c.getFilesDir(), "speaker_cam.onnx");
        if (!f.exists() || f.length() < 1000000) {
            try (InputStream in = c.getAssets().open("speaker.onnx"); OutputStream out = new FileOutputStream(f)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
        }
        SpeakerEmbeddingExtractorConfig cfg = SpeakerEmbeddingExtractorConfig.builder()
                .setModel(f.getAbsolutePath())
                .setNumThreads(2)
                .setDebug(false)
                .build();
        extractor = new SpeakerEmbeddingExtractor(cfg);
    }

    /** unit-length speaker vector for 16 kHz audio (samples are 16-bit PCM) */
    static synchronized double[] embed(Context c, short[] pcm, int len) throws Exception {
        load(c);
        float[] x = new float[len];
        for (int i = 0; i < len; i++) x[i] = pcm[i] / 32768f;
        OnlineStream s = extractor.createStream();
        s.acceptWaveform(x, 16000);
        s.inputFinished();
        float[] e = extractor.compute(s);
        s.release();
        double[] v = new double[e.length];
        double n = 0;
        for (int i = 0; i < e.length; i++) { v[i] = e[i]; n += v[i] * v[i]; }
        n = Math.sqrt(n) + 1e-12;
        for (int i = 0; i < v.length; i++) v[i] /= n;
        return v;
    }
}
