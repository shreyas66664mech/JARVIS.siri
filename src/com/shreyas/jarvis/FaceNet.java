package com.shreyas.jarvis;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.FloatBuffer;
import java.util.Collections;

/** OWNER_V1: finds a face in a picture (YuNet) and turns it into 128 numbers (SFace). Runs on the phone, no internet. */
final class FaceNet {
    static final class Face {
        float score, x, y, w, h;
        final float[] k = new float[10];          // right eye, left eye, nose, right mouth corner, left mouth corner
        /** how far the head is turned: 0 = straight, minus / plus = to one side or the other */
        float turn() {
            float eye = Math.max(1, Math.abs(k[2] - k[0]));
            return (k[4] - (k[0] + k[2]) / 2) / eye;
        }
    }

    private static OrtSession det, rec;
    static final int N = 640;

    private static String copy(Context c, String name) throws Exception {
        File f = new File(c.getFilesDir(), "face_" + name);
        if (!f.exists() || f.length() < 100000) {
            File t = new File(c.getFilesDir(), "face_" + name + ".part");
            try (InputStream in = c.getAssets().open("face/" + name); OutputStream out = new FileOutputStream(t)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
            if (!t.renameTo(f)) throw new Exception("could not save the face model");
        }
        return f.getAbsolutePath();
    }

    static synchronized void load(Context c) throws Exception {
        if (det != null && rec != null) return;
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions o = new OrtSession.SessionOptions()) {
            o.setIntraOpNumThreads(4);
            if (det == null) det = env.createSession(copy(c, "detect.onnx"), o);
            if (rec == null) rec = env.createSession(copy(c, "face.onnx"), o);
        }
    }

    /** give the memory back (about 80 MB) when faces are not needed */
    static synchronized void unload() {
        try { if (det != null) det.close(); } catch (Exception e) { }
        try { if (rec != null) rec.close(); } catch (Exception e) { }
        det = null; rec = null;
    }

    private static float[] flat(OrtSession.Result r, String name) throws Exception {
        FloatBuffer b = ((OnnxTensor) r.get(name).get()).getFloatBuffer();
        float[] a = new float[b.remaining()];
        b.get(a);
        return a;
    }

    /** the biggest clear face in an upright picture, or null */
    static synchronized Face detect(Context c, Bitmap pic) throws Exception {
        load(c);
        float s = (float) N / Math.max(pic.getWidth(), pic.getHeight());
        Bitmap sq = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(sq);
        cv.drawColor(0xFF000000);
        cv.scale(s, s);
        cv.drawBitmap(pic, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        int[] px = new int[N * N];
        sq.getPixels(px, 0, N, 0, 0, N, N);
        sq.recycle();
        float[] in = new float[3 * N * N];
        for (int i = 0; i < px.length; i++) {             // this model wants blue, green, red
            int p = px[i];
            in[i] = p & 255; in[N * N + i] = (p >> 8) & 255; in[2 * N * N + i] = (p >> 16) & 255;
        }
        Face best = null;
        double bestRank = 0;
        try (OnnxTensor t = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(in), new long[]{1, 3, N, N});
             OrtSession.Result r = det.run(Collections.singletonMap("input", t))) {
            for (int st : new int[]{8, 16, 32}) {
                float[] cls = flat(r, "cls_" + st), obj = flat(r, "obj_" + st), box = flat(r, "bbox_" + st), kp = flat(r, "kps_" + st);
                int cols = N / st;
                for (int i = 0; i < cls.length; i++) {
                    float sc = (float) Math.sqrt(Math.max(0, Math.min(1, cls[i])) * Math.max(0, Math.min(1, obj[i])));
                    if (sc < 0.8f) continue;
                    int col = i % cols, row = i / cols;
                    float w = (float) Math.exp(box[i * 4 + 2]) * st, hh = (float) Math.exp(box[i * 4 + 3]) * st;
                    double rank = Math.sqrt(w * hh) * Math.pow(sc, 6);      // big faces first, then the surest box around the same face
                    if (rank <= bestRank) continue;
                    bestRank = rank;
                    Face f = new Face();
                    f.score = sc; f.w = w / s; f.h = hh / s;
                    f.x = ((col + box[i * 4]) * st - w / 2) / s;
                    f.y = ((row + box[i * 4 + 1]) * st - hh / 2) / s;
                    for (int j = 0; j < 5; j++) {
                        f.k[j * 2] = (kp[i * 10 + j * 2] + col) * st / s;
                        f.k[j * 2 + 1] = (kp[i * 10 + j * 2 + 1] + row) * st / s;
                    }
                    best = f;
                }
            }
        }
        return best;
    }

    static final float[] PLACE = {38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f};

    /** turn, scale and move the picture so eyes, nose and mouth sit where the model expects them (112 x 112) */
    static Bitmap align(Bitmap pic, Face f) {
        float mx = 0, my = 0, ux = 0, uy = 0;
        for (int i = 0; i < 5; i++) { mx += f.k[i * 2] / 5; my += f.k[i * 2 + 1] / 5; ux += PLACE[i * 2] / 5; uy += PLACE[i * 2 + 1] / 5; }
        float a = 0, b = 0, d = 0;
        for (int i = 0; i < 5; i++) {
            float px = f.k[i * 2] - mx, py = f.k[i * 2 + 1] - my, qx = PLACE[i * 2] - ux, qy = PLACE[i * 2 + 1] - uy;
            a += px * qx + py * qy; b += px * qy - py * qx; d += px * px + py * py;
        }
        a /= d; b /= d;
        Matrix m = new Matrix();
        m.setValues(new float[]{a, -b, ux - a * mx + b * my, b, a, uy - b * mx - a * my, 0, 0, 1});
        Bitmap out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawColor(0xFF000000);
        cv.drawBitmap(pic, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /** 128 numbers (unit length) that describe this face */
    static synchronized float[] embed(Context c, Bitmap pic, Face f) throws Exception {
        load(c);
        Bitmap al = align(pic, f);
        int[] px = new int[112 * 112];
        al.getPixels(px, 0, 112, 0, 0, 112, 112);
        al.recycle();
        float[] in = new float[3 * px.length];
        for (int i = 0; i < px.length; i++) {             // and this one red, green, blue
            int p = px[i];
            in[i] = (p >> 16) & 255; in[px.length + i] = (p >> 8) & 255; in[2 * px.length + i] = p & 255;
        }
        try (OnnxTensor t = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(in), new long[]{1, 3, 112, 112});
             OrtSession.Result r = rec.run(Collections.singletonMap("data", t))) {
            float[] e = flat(r, "fc1");
            double n = 0;
            for (float x : e) n += x * x;
            n = Math.sqrt(n) + 1e-12;
            for (int i = 0; i < e.length; i++) e[i] /= n;
            return e;
        }
    }

    /** average brightness of the face, 0..255 */
    static int light(Bitmap pic, Face f) {
        long s = 0; int n = 0;
        for (int j = 1; j < 12; j++) for (int i = 1; i < 12; i++) {
            int x = (int) (f.x + f.w * i / 12), y = (int) (f.y + f.h * j / 12);
            if (x < 0 || y < 0 || x >= pic.getWidth() || y >= pic.getHeight()) continue;
            int p = pic.getPixel(x, y);
            s += (((p >> 16) & 255) * 3 + ((p >> 8) & 255) * 6 + (p & 255)) / 10; n++;
        }
        return n == 0 ? 0 : (int) (s / n);
    }
}
