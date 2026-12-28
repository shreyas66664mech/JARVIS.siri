package com.shreyas.jarvis;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** OWNER_V1: the owner's "voice print". The open speaker model (SpeakerNet) turns a sentence into 512 numbers that
 *  describe WHO is talking. The print keeps the numbers of every sentence read in the setup, plus a few newer ones
 *  learnt while the owner uses JARVIS. A new sentence is compared with all of them.
 *
 *  Why the old check always said "not the owner": it wanted 92 % similarity. The same person saying two different
 *  sentences normally gets 45-80 %, so nobody could pass. The limit is now 45-55 %, set from the owner's own sentences.
 *
 *  This is a light lock, not bank security: a very similar voice or a recording can pass, and a cold or a noisy
 *  room can make the owner fail (then the face, or saying it again, helps). */
public final class VoicePrint {
    public static final int RATE = 16000;
    static final double MIN = 0.45, MAX = 0.55;     // where the owner's limit may lie
    static final double UNSURE = 0.15;              // this much below the limit = "maybe"
    static final int EXTRA = 12;

    public static final class Model {
        final List<double[]> own = new ArrayList<>();       // from the setup
        final List<double[]> extra = new ArrayList<>();     // learnt later, newest last
        double thr = MAX;
        private double[] mean;

        synchronized double score(double[] e) {
            if (mean == null) {
                mean = new double[e.length];
                for (double[] v : own) for (int i = 0; i < mean.length; i++) mean[i] += v[i];
                unit(mean);
            }
            double a = -1, b = -1;                          // the two best matching sentences
            for (int k = 0; k < own.size() + extra.size(); k++) {
                double s = dot(k < own.size() ? own.get(k) : extra.get(k - own.size()), e);
                if (s > a) { b = a; a = s; } else if (s > b) b = s;
            }
            return 0.5 * dot(mean, e) + 0.25 * (a + b);
        }

        synchronized void learn(double[] e) { extra.add(e); while (extra.size() > EXTRA) extra.remove(0); }

        public synchronized String save() {
            StringBuilder b = new StringBuilder("v4\n").append(thr).append('\n');
            for (double[] v : own) line(b.append("o;"), v);
            for (double[] v : extra) line(b.append("x;"), v);
            return b.toString();
        }
        private static void line(StringBuilder b, double[] v) { for (int i = 0; i < v.length; i++) b.append(i > 0 ? "," : "").append((float) v[i]); b.append('\n'); }

        public static Model load(String s) {
            try {
                String[] p = s.split("\n");
                if (!p[0].trim().equals("v4")) return null;          // older prints do not fit: the setup runs again
                Model m = new Model();
                m.thr = Double.parseDouble(p[1].trim());
                for (int k = 2; k < p.length; k++) {
                    if (p[k].length() < 10) continue;
                    String[] v = p[k].substring(2).trim().split(",");
                    double[] e = new double[v.length];
                    for (int i = 0; i < v.length; i++) e[i] = Double.parseDouble(v[i]);
                    (p[k].charAt(0) == 'o' ? m.own : m.extra).add(e);
                }
                return m.own.size() >= 3 ? m : null;
            } catch (Exception e) { return null; }
        }
    }

    public static final class Result {
        public boolean ok, unsure;
        public double score, thr;
        public int voiced;                  // milliseconds of talking
        public double[] emb;
        public String why = "";
        public String toString() { return String.format(Locale.ROOT, "%s score=%.2f limit=%.2f talking=%d ms %s", ok ? "OWNER" : unsure ? "NOT-SURE" : "NOT-OWNER", score, thr, voiced, why); }
    }

    static double dot(double[] a, double[] b) { double s = 0; for (int i = 0; i < a.length && i < b.length; i++) s += a[i] * b[i]; return s; }
    static void unit(double[] a) { double n = Math.sqrt(dot(a, a)) + 1e-12; for (int i = 0; i < a.length; i++) a[i] /= n; }

    /** cut the quiet beginning and end away: {start, end, milliseconds of talking} */
    static int[] talk(short[] pcm, int len) {
        int n = len / 320;
        double[] db = new double[n];
        double top = 0;
        for (int k = 0; k < n; k++) {
            double s = 0;
            for (int i = 0; i < 320; i++) { double x = pcm[k * 320 + i]; s += x * x; }
            db[k] = 10 * Math.log10(s / 320 + 1e-3);
            if (db[k] > top) top = db[k];
        }
        double gate = Math.max(30, top - 25);
        int a = -1, b = -1, c = 0;
        for (int k = 0; k < n; k++) if (db[k] > gate) { if (a < 0) a = k; b = k; c++; }
        if (a < 0) return new int[]{0, 0, 0};
        return new int[]{Math.max(0, (a - 5) * 320), Math.min(len, (b + 6) * 320), c * 20};
    }

    /** the numbers of one sentence. Short ones are repeated up to 3 s: the model is much surer then. */
    static double[] embed(Context c, short[] pcm, int len) throws Exception {
        int[] t = talk(pcm, len);
        int n = t[1] - t[0];
        if (t[2] < 240) return null;
        int want = Math.max(n, 3 * RATE);
        short[] x = new short[want];
        for (int i = 0; i < want; i += n) System.arraycopy(pcm, t[0], x, i, Math.min(n, want - i));
        return SpeakerNet.embed(c, x, want);
    }

    /** make the voice print from the setup's recordings, or null if they are too few or do not fit together */
    public static Model enroll(Context c, List<short[]> clips) {
        List<double[]> vs = new ArrayList<>();
        try { for (short[] k : clips) { double[] e = embed(c, k, k.length); if (e != null) vs.add(e); } } catch (Throwable e) { VoiceGate.log(c, "speaker model error: " + e); return null; }
        // leave out a sentence that does not sound like the others (a cough, a door, another person)
        while (vs.size() >= 5) {
            int bad = -1; double low = 0.40;
            for (int i = 0; i < vs.size(); i++) { double s = fit(vs, i); if (s < low) { low = s; bad = i; } }
            if (bad < 0) break;
            vs.remove(bad);
        }
        if (vs.size() < 5) return null;
        double sum = 0;
        for (int i = 0; i < vs.size(); i++) sum += fit(vs, i);
        Model m = new Model();
        m.own.addAll(vs);
        m.thr = Math.max(MIN, Math.min(MAX, sum / vs.size() - 0.20));
        return m;
    }

    /** how well sentence i fits the other ones */
    private static double fit(List<double[]> vs, int i) {
        Model m = new Model();
        for (int k = 0; k < vs.size(); k++) if (k != i) m.own.add(vs.get(k));
        return m.score(vs.get(i));
    }

    /** is this recording the owner? */
    public static Result check(Context c, Model m, short[] pcm, int len) {
        Result r = new Result();
        r.thr = m.thr;
        r.voiced = talk(pcm, len)[2];
        try {
            r.emb = embed(c, pcm, len);
            if (r.emb == null) { r.why = "too short"; return r; }
            r.score = m.score(r.emb);
            r.ok = r.score >= m.thr;
            r.unsure = !r.ok && r.score >= m.thr - UNSURE;
        } catch (Throwable e) { r.unsure = true; r.why = "speaker model error: " + e; }
        return r;
    }
}
