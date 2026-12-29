package com.shreyas.jarvis;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/** V8dots: the glowing dotted sphere (like the reference). Dots form a sphere, ripple with the voice frequency, and turn slowly. */
final class OrbDraw {
    static final int N = 900;
    static final int DEEP = 6, WIDE = 10;
    static final ThreadLocal<float[][]> PTS = ThreadLocal.withInitial(() -> { float[][] f = new float[DEEP * WIDE][]; for (int i = 0; i < f.length; i++) f[i] = new float[64]; return f; });
    static final float[] X = new float[N], Y = new float[N], Z = new float[N];
    static {
        double ga = Math.PI * (3 - Math.sqrt(5));
        for (int i = 0; i < N; i++) {
            double y = 1 - 2.0 * (i + 0.5) / N;
            double rr = Math.sqrt(1 - y * y);
            double th = ga * i;
            X[i] = (float) (Math.cos(th) * rr);
            Y[i] = (float) y;
            Z[i] = (float) (Math.sin(th) * rr);
        }
    }

    static int mix(int a, int b, float f) {
        return Color.rgb((int) (Color.red(a) + (Color.red(b) - Color.red(a)) * f),
                (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * f),
                (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f));
    }

    static void draw(Canvas cv, Paint p, float cx, float cy, float R, float t, float level, int mode) {
        // glow behind the sphere
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(cx, cy, R * 1.9f,
                new int[]{0x6022A0FF, 0x309040FF, 0x00000000}, new float[]{0.5f, 0.75f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, R * 1.9f, p);
        p.setShader(null);

        // how much the dots move: speaking = strong ripple, listening = follows your voice level
        float amp = mode == 3 ? 0.10f + 0.10f * (float) (Math.sin(t * 11) * 0.5 + 0.5)
                : mode == 1 ? 0.04f + Math.min(1f, level) * 0.20f
                : mode == 2 ? 0.05f * (float) (Math.sin(t * 5) * 0.5 + 0.5)
                : 0.02f;
        float speed = mode == 3 ? 12f : 6f;
        float ay = t * 0.6f, ax = 0.35f;
        float cyA = (float) Math.cos(ay), syA = (float) Math.sin(ay);
        float cxA = (float) Math.cos(ax), sxA = (float) Math.sin(ax);
        int blue = 0xFF2A6BFF, magenta = 0xFFB03CFF, red = 0xFFFF3A5C, light = 0xFF8FE0FF;

        final float[][] pts = PTS.get();
        final int[] cnt = new int[DEEP * WIDE];
        for (int i = 0; i < N; i++) {
            float x = X[i], y = Y[i], z = Z[i];
            float wave = (float) (Math.sin(y * 7 + t * speed) * Math.cos(x * 5 - t * 4));
            float rad = 1 + amp * wave;
            float x1 = x * cyA + z * syA, z1 = -x * syA + z * cyA;
            float y1 = y * cxA - z1 * sxA, z2 = y * sxA + z1 * cxA;
            float px = cx + x1 * R * rad, py = cy + y1 * R * rad;
            float depth = (z2 + 1) / 2;                  // 0 far side .. 1 near side
            float s = (x1 + 1) / 2;                      // left blue .. right red
            int g = Math.min(DEEP - 1, Math.max(0, (int) (depth * DEEP))) * WIDE + Math.min(WIDE - 1, Math.max(0, (int) (s * WIDE)));
            float[] a = pts[g];
            int n = cnt[g];
            if (n + 2 > a.length) pts[g] = a = java.util.Arrays.copyOf(a, a.length * 2);
            a[n] = px; a[n + 1] = py;
            cnt[g] = n + 2;
        }
        // FAST_V1: dots of the same colour and size are painted together: 900 single circles kept the phone busy all the time
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int g = 0; g < cnt.length; g++) {
            if (cnt[g] == 0) continue;
            float depth = (g / WIDE + 0.5f) / DEEP, s = (g % WIDE + 0.5f) / WIDE;
            int col = s < 0.5f ? mix(blue, magenta, s * 2) : mix(magenta, red, (s - 0.5f) * 2);
            col = mix(col, light, depth * 0.35f);
            p.setColor(Color.argb((int) (70 + 185 * depth), Color.red(col), Color.green(col), Color.blue(col)));
            p.setStrokeWidth(2 * R * (0.010f + 0.012f * depth) * (1 + amp));
            cv.drawPoints(pts[g], 0, cnt[g], p);
        }
        p.setStyle(Paint.Style.FILL);
    }
}
