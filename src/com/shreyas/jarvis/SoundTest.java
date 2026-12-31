package com.shreyas.jarvis;

import android.content.Context;
import android.media.*;

/** For testing over the cable: does the microphone still hear JARVIS's own voice from the loudspeaker while a call is on? Only loudness is measured; nothing is kept. */
class SoundTest {
    static String run(Context c, short[] w) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        StringBuilder b = new StringBuilder("volume music " + am.getStreamVolume(3) + "/" + am.getStreamMaxVolume(3) + ", call " + am.getStreamVolume(0) + "/" + am.getStreamMaxVolume(0) + "\n");
        int[][] ways = {{0, 6, 1}, {1, 7, 1}, {1, 7, 2}, {1, 7, 16}, {1, 7, 11}, {1, 7, 4}};       // call mode?, microphone, what the sound is called
        try {
            for (int[] x : ways) {
                am.setMode(x[0] == 1 ? AudioManager.MODE_IN_COMMUNICATION : AudioManager.MODE_NORMAL);
                am.setSpeakerphoneOn(x[0] == 1);
                Ear.sleep(500);
                b.append(x[0] == 1 ? "call" : "normal").append(" mic ").append(x[1]).append(" sound ").append(x[2]).append(": ").append(one(w, x[1], x[2])).append("\n");
            }
        } catch (Throwable e) { b.append(e); }
        am.setSpeakerphoneOn(false);
        am.setMode(AudioManager.MODE_NORMAL);
        return b.toString();
    }

    static String one(short[] w, int src, int usage) throws Exception {
        int R = 16000, S = 800;
        AudioRecord r = new AudioRecord(src, R, AudioFormat.CHANNEL_IN_MONO, 2, R * 2);
        AudioTrack t = new AudioTrack(new AudioAttributes.Builder().setUsage(usage).setContentType(1).build(),
                new AudioFormat.Builder().setSampleRate(R).setEncoding(2).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(), w.length * 2, AudioTrack.MODE_STATIC, 0);
        t.write(w, 0, w.length);
        r.startRecording();
        short[] q = new short[S];
        double quiet = 0;
        for (int i = 0; i < 20; i++) { r.read(q, 0, S); if (i >= 10) quiet += pow(q, 0, S) / 10; }
        t.play();
        int n = w.length / S;
        double[] in = new double[n + 12];
        double all = 0;
        for (int i = 0; i < in.length; i++) { r.read(q, 0, S); in[i] = pow(q, 0, S); all += in[i] / in.length; }
        t.stop(); t.release(); r.stop(); r.release();
        double[] src1 = new double[n];
        for (int i = 0; i < n; i++) src1[i] = Math.log10(pow(w, i * S, S) + 1);
        double best = 0;
        for (int d = 0; d <= 12; d++) best = Math.max(best, cor(src1, in, d));
        return String.format(java.util.Locale.ROOT, "quiet %.0f dB, with voice %.0f dB, same shape %.2f", db(quiet), db(all), best);
    }

    static double pow(short[] a, int at, int n) { double s = 0; for (int i = at; i < at + n && i < a.length; i++) s += (double) a[i] * a[i]; return s / n; }
    static double db(double p) { return 10 * Math.log10(p + 1e-3); }
    static double cor(double[] a, double[] b, int d) {
        int n = Math.min(a.length, b.length - d); double ma = 0, mb = 0, ab = 0, aa = 0, bb = 0;
        for (int i = 0; i < n; i++) { ma += a[i] / n; mb += Math.log10(b[i + d] + 1) / n; }
        for (int i = 0; i < n; i++) { double x = a[i] - ma, y = Math.log10(b[i + d] + 1) - mb; ab += x * y; aa += x * x; bb += y * y; }
        return ab / Math.sqrt(aa * bb + 1e-9);
    }
}
