package com.shreyas.jarvis;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** OWNER_V1: the owner's face, kept as numbers inside this app only (no picture is stored).
 *  It is the second proof: JARVIS looks with the front camera only when it is not sure about the voice
 *  and its panel is open on the screen. A good photo of the owner could fool it, like any simple face check. */
final class FaceGate {
    static final float SAME = 0.42f;              // same person is usually 0.45-0.8, other people below 0.3
    private static List<float[]> prints;

    static File file(Context c) { return new File(c.getFilesDir(), "faceprint.txt"); }

    static synchronized List<float[]> prints(Context c) {
        if (prints == null) {
            prints = new ArrayList<>();
            try {
                File f = file(c);
                if (f.exists()) for (String line : new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                    String[] p = line.trim().split(",");
                    if (p.length != 128) continue;
                    float[] e = new float[128];
                    for (int i = 0; i < 128; i++) e[i] = Float.parseFloat(p[i]);
                    prints.add(e);
                }
            } catch (Exception e) { prints.clear(); }
        }
        return prints;
    }

    static boolean enrolled(Context c) { return prints(c).size() >= 3; }

    static synchronized boolean save(Context c, List<float[]> l) {
        if (VoiceGate.testModel != null) { VoiceGate.log(c, "test face print, not saved"); return true; }
        StringBuilder b = new StringBuilder();
        for (float[] e : l) { for (int i = 0; i < e.length; i++) b.append(i > 0 ? "," : "").append(e[i]); b.append('\n'); }
        try (FileOutputStream o = new FileOutputStream(file(c))) { o.write(b.toString().getBytes(StandardCharsets.UTF_8)); } catch (Exception e) { return false; }
        prints = new ArrayList<>(l);
        VoiceGate.log(c, "new face print from " + l.size() + " pictures");
        return true;
    }

    static synchronized void forget(Context c) { file(c).delete(); prints = new ArrayList<>(); }

    static float cos(float[] a, float[] b) { float s = 0; for (int i = 0; i < a.length; i++) s += a[i] * b[i]; return s; }

    /** how much a face looks like the owner: the average of the 3 best matching pictures */
    static float score(List<float[]> l, float[] e) {
        if (l.isEmpty()) return 0;
        float[] s = new float[l.size()];
        for (int i = 0; i < s.length; i++) s[i] = cos(l.get(i), e);
        Arrays.sort(s);
        float t = 0; int n = Math.min(3, s.length);
        for (int i = 0; i < n; i++) t += s[s.length - 1 - i];
        return t / n;
    }

    static boolean ready(Context c) {
        return enrolled(c) && c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    interface Answer { void is(boolean owner); }

    /** look for up to 3 seconds; the answer comes on the main thread, once. Two matching pictures are needed. */
    static void look(Context c, Answer a) {
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] done = {false};
        final int[] good = {0}, seen = {0};
        final float[] best = {0};
        final FaceCam[] cam = {null};
        final java.util.function.Consumer<Boolean> end = ok -> h.post(() -> {
            if (done[0]) return;
            done[0] = true;
            cam[0].stop();
            VoiceGate.log(c, String.format(java.util.Locale.ROOT, "face check: %s best=%.2f", ok ? "OWNER" : "no match", best[0]));
            a.is(ok);
            h.removeCallbacks(FREE);
            h.postDelayed(FREE, 60000);
        });
        cam[0] = new FaceCam(c, new FaceCam.Frames() {
            @Override public void frame(Bitmap b) {
                if (done[0]) return;
                try {
                    FaceNet.Face f = FaceNet.detect(c, b);
                    if (f == null || f.w < 70) return;
                    seen[0]++;
                    float s = score(prints(c), FaceNet.embed(c, b, f));
                    if (s > best[0]) best[0] = s;
                    if (s >= SAME && ++good[0] >= 2) end.accept(true);
                } catch (Throwable e) { VoiceGate.log(c, "face check failed: " + e); end.accept(false); }
            }
            @Override public void failed(String why) { VoiceGate.log(c, "face check: " + why); end.accept(false); }
        });
        cam[0].start();
        h.postDelayed(() -> { if (seen[0] == 0) end.accept(false); }, 1700);      // VOICE_V2: nobody is in front of the camera: do not wait longer
        h.postDelayed(() -> end.accept(false), 3500);
    }
    static final Runnable FREE = () -> new Thread(FaceNet::unload).start();
}
