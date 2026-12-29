package com.shreyas.jarvis;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** BAR_V112: "Hey Jarvis": the round JARVIS ball jumps through a circle of orange light, three lines of light fly to the
 *  top of the screen and the small black bar opens there. While JARVIS explains something the bar grows into a card.
 *  Tap the bar = the big panel. Swipe it up = close JARVIS.
 *  PILL_V1: it is a small pill round the camera: red for the owner, blue in guest mode. */
final class TopBar {
    static final String VERSION = "1.13";
    static final int WHITE = 0xFFF0F7FA, GREY = 0xFF80929C;
    /** PILL_V1: the colour of JARVIS now: red for the owner, blue in guest mode */
    static volatile int acc = 0xFFFF3B3B, acc2 = 0xFFFF8A80;
    static void tint(Context c) { int n = Brain.color(c); if (n != acc) { acc = n; acc2 = AssistActivity.blend(n, 0xFFFFFFFF, 0.38f); } }
    static final Handler h = new Handler(Looper.getMainLooper());
    static BarView bar;
    static volatile FxView fx;
    static Handler fxH;                          // the circle has its own thread
    static volatile boolean open = false;

    // what JARVIS is doing
    static volatile int mode = 0;               // 0 waiting, 1 hearing, 2 thinking, 3 speaking
    static volatile float level = 0;
    static String line = "";
    static boolean mine = false;
    static long lineEnd = 0, active = 0, cardEnd = 0, sayAt = 0, sayMs = 1;
    static int turn = 0;
    static Card card = null;

    static class Card { String kind = "ANSWER", title = "JARVIS"; List<String[]> steps = new ArrayList<>(); long born; }

    static boolean can(Context c) {
        android.app.KeyguardManager k = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return Settings.canDrawOverlays(c) && (k == null || !k.isKeyguardLocked());
    }

    static long now() { return android.os.SystemClock.uptimeMillis(); }
    static float dp(Context c, float v) { return v * c.getResources().getDisplayMetrics().density; }

    static float ease(float x) { x = Math.max(0, Math.min(1, x)); return x * x * (3 - 2 * x); }

    /* ---------------- open and close ---------------- */
    static void open(Context ctx, boolean portal) {
        final Context c = ctx.getApplicationContext();
        if (open || !Settings.canDrawOverlays(c)) return;
        open = true;
        tint(c);
        active = now();
        card = null; line = ""; lineEnd = 0;
        dropFx();
        if (bar != null) dropBar();
        BarView b = new BarView(c);
        b.from = now() + (portal ? 1350 : 0);
        try { b.wm.addView(b, b.lp); bar = b; } catch (Exception e) { open = false; return; }
        if (portal) startFx(c, false);
    }

    /** the bar closes; with the circle the ball comes out again and says goodbye */
    static void close(Context ctx, boolean portal) {
        if (!open) return;
        open = false;
        turn++;
        card = null;
        BarView b = bar;
        if (b != null) { b.shut = now(); b.kick(); }
        final BarView was = b;
        h.postDelayed(() -> { if (bar == was && !open) dropBar(); }, 420);
        if (portal && ctx != null && can(ctx)) h.postDelayed(() -> { if (!open) startFx(ctx.getApplicationContext(), true); }, 230);
    }

    static void dropBar() { BarView b = bar; bar = null; if (b != null) try { b.wm.removeViewImmediate(b); } catch (Exception e) { } }
    static void dropFx() { FxView f = fx; fx = null; if (f != null && fxH != null) fxH.post(() -> { try { f.wm.removeViewImmediate(f); } catch (Exception e) { } }); }

    static void startFx(Context c, boolean back) {
        dropFx();
        if (fxH == null) { android.os.HandlerThread t = new android.os.HandlerThread("jarvis-circle", android.os.Process.THREAD_PRIORITY_DISPLAY); t.start(); fxH = new Handler(t.getLooper()); }
        fxH.post(() -> addFx(c, back));
    }

    static void addFx(Context c, boolean back) {
        FxView f = new FxView(c, back);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.alpha = 0.8f;                        // Android lets touches through such a window only up to 80 %
        if (android.os.Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        try { f.wm.addView(f, lp); fx = f; } catch (Exception e) { }
    }

    /* ---------------- what JARVIS tells the bar ---------------- */
    static void mode(int m) { if (m != 0 && m != mode) active = now(); mode = m; BarView b = bar; if (b != null) b.kick(); }

    static void heard(String s) { line = s == null ? "" : s; mine = true; lineEnd = now() + 60000; active = now(); }

    static void note(String s) { line = s; mine = false; lineEnd = now() + 3500; active = now(); BarView b = bar; if (b != null) b.kick(); }

    static boolean explains(String t) { return t != null && (t.trim().split("\\s+").length >= 14 || t.length() >= 95); }

    static void say(Context c, Brain brain, String question, String text, String extra) {
        final int my = ++turn;
        card = null;
        line = text == null ? "" : text.trim(); mine = false;
        active = sayAt = now();
        lineEnd = sayAt + 600000;
        sayMs = Math.max(1000, (long) (Math.max(line.split("\\s+").length, line.length() / 7f) / 2.6f * 1000) + 700);
        if (bar != null) bar.kick();
        if (!open || line.isEmpty()) return;
        final String q = question == null ? "" : question.replaceAll("[“”]", "");
        if (extra != null && !extra.trim().isEmpty()) { show(my, plain(q, extra.replaceAll("\\s*\\n\\s*", "\n"))); return; }     // the full answer that is already there
        if (!explains(line)) return;
        final String said = line;
        h.postDelayed(() -> show(my, plain(q, said)), 3200);        // it speaks already; without the AI the sentences themselves are shown
        if (brain != null && Net.online(c)) new Thread(() -> {
            Card k = outline(brain, q, said);
            if (k != null) h.post(() -> show(my, k));
        }).start();
    }

    static void said() {
        long t = now();
        active = t;
        lineEnd = t + 2000;
        Card k = card;
        int words = 0;
        if (k != null) for (String[] s : k.steps) words += (s[0] + " " + s[1]).split(" ").length;
        cardEnd = t + Math.max(5000, Math.min(20000, words * 160L));
        if (bar != null) bar.kick();
    }

    static void show(int my, Card k) {
        if (turn != my || !open || card != null) return;
        if (mode != 3 && now() > cardEnd) return;
        k.born = now();
        card = k;
        BarView b = bar;
        if (b != null) b.kick();
    }

    static Card outline(Brain b, String q, String text) {
        try {
            JSONObject j = Cloud.call(b.key(), "You make the picture card that is shown while JARVIS speaks. Return ONLY JSON {\"kind\":\"\",\"title\":\"\",\"steps\":[{\"name\":\"\",\"text\":\"\"}]}. "
                            + "kind = 1 or 2 words for what this is, such as CONCEPT EXPLANATION, HOW TO, NEWS, WEATHER, YOUR DAY, ANSWER. title = the topic in 1 to 4 words. "
                            + "steps = 2 to 4 points in the order JARVIS says them. name = 1 to 3 words. text = at most 9 words. "
                            + "Only facts from what JARVIS says; for a school or science concept you may add well-known facts. Never invent personal facts. Write in the language of what JARVIS says.",
                    "Owner asked: " + q + "\nJARVIS says: " + text, null, new String[]{"gemini-3.5-flash-lite", "gemini-3.1-flash-lite"}, false, 500, 3000);
            Card k = new Card();
            k.kind = cut(j.optString("kind"), 24, "ANSWER");
            k.title = cut(j.optString("title"), 60, "");
            JSONArray a = j.optJSONArray("steps");
            for (int i = 0; a != null && i < Math.min(4, a.length()); i++) {
                JSONObject s = a.optJSONObject(i);
                if (s != null && !(s.optString("name") + s.optString("text")).trim().isEmpty()) k.steps.add(new String[]{cut(s.optString("name"), 40, ""), cut(s.optString("text"), 120, "")});
            }
            return k.title.isEmpty() || k.steps.isEmpty() ? null : k;
        } catch (Exception e) { return null; }
    }

    static String cut(String s, int n, String or) { s = s == null ? "" : s.replaceAll("\\s+", " ").trim(); return s.isEmpty() ? or : s.length() > n ? s.substring(0, n) : s; }

    static Card plain(String q, String text) {
        Card k = new Card();
        List<String> p = new ArrayList<>();
        for (String s : text.split(text.contains("\n") ? "\n" : "(?<=[.!?।])(?<!\\b[A-Z]\\.)(?<!\\b(?:Mr|Dr|Ms|St|Mrs)\\.)\\s+")) if (!s.trim().isEmpty()) p.add(s.trim());
        while (p.size() > 5) {                                      // join short neighbours instead of losing the end
            int at = 0;
            for (int i = 0; i + 1 < p.size(); i++) if (p.get(i).length() + p.get(i + 1).length() < p.get(at).length() + p.get(at + 1).length()) at = i;
            p.set(at, p.get(at) + " " + p.remove(at + 1));
        }
        for (String s : p) k.steps.add(new String[]{"", s});
        String t = q.trim().replaceAll("(?i)^(hey |ok |okay )?(jarvis[ ,]*)?((please|can you|could you|tell me|explain|what is|what are|who is|about|the|a|an|me|to)\\s+)*", "").replaceAll("[?.! ]+$", "");
        String[] w = t.split("\\s+");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(5, w.length); i++) b.append(i > 0 ? " " : "").append(w[i]);
        if (b.length() > 0) k.title = b.toString();
        return k;
    }

    static int fade(int col, float k) { return (col & 0x00FFFFFF) | ((int) (Color.alpha(col) * Math.max(0, Math.min(1, k))) << 24); }

    /** is this point under the bar? */
    static boolean covers(int x, int y) {
        BarView b = bar;
        if (b == null || !open) return false;
        int[] at = new int[2];
        b.getLocationOnScreen(at);
        return x >= at[0] && x <= at[0] + b.getWidth() && y >= at[1] && y <= at[1] + b.getHeight();
    }

    /* ======================= the bar and the card ======================= */
    static class BarView extends View {
        final WindowManager wm;
        final WindowManager.LayoutParams lp;
        final float d;
        final int full, barH, pill;                 // width of the open card, height and width of the pill
        final boolean high;                         // it lies over the status bar, round the camera, and still feels your finger
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Typeface bold = Typeface.create("sans-serif", Typeface.BOLD), body = Typeface.create("sans-serif", Typeface.NORMAL);
        volatile long from = 0;
        long shut = 0, last = now();
        float k = 0, lv = 0;
        float w = 0, hh = 0, w0, h0, tw, th; long turnAt = 0;      // PILL_V1: size now, size before, size it goes to
        StaticLayout words = null; String wordsOf = "";
        long lockAt = 0; boolean locked = false;
        Card shown = null; int shownH = 0;
        List<Row> rows = new ArrayList<>();
        float downX, downY; int homeY; boolean drag = false;      // DRAG_V1: hold the bar, pull it down, drop it on the X

        static class Row { StaticLayout l; float x, y; int step; boolean dot; }

        BarView(Context c) {
            super(c);
            android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
            d = m.density;
            android.app.KeyguardManager g = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            SendService up = SendService.instance;              // only this one may lie over the clock and the battery
            high = up != null && (g == null || !g.isKeyguardLocked());
            wm = (WindowManager) (high ? up : c).getSystemService(Context.WINDOW_SERVICE);
            int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
            int sb = id > 0 ? c.getResources().getDimensionPixelSize(id) : (int) (24 * d);
            full = (int) Math.min(m.widthPixels - 48 * d, 316 * d);
            barH = (int) Math.max(30 * d, Math.min(36 * d, sb + 3 * d));
            pill = (int) (138 * d);
            w = w0 = tw = pill; hh = h0 = th = barH;
            lp = new WindowManager.LayoutParams(pill, barH, high ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = high ? Math.max(0, (sb - barH) / 2) : sb + (int) (3 * d);
            if (android.os.Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            setContentDescription(Names.out("JARVIS bar"));
        }

        void kick() { postInvalidateOnAnimation(); }

        /** the window is only as big as what is seen, so the app below keeps its touches */
        void fit(int w, int hh) {
            if (lp.width == w && lp.height == hh) return;
            lp.width = w; lp.height = hh;
            try { wm.updateViewLayout(this, lp); } catch (Exception e) { }
        }

        /** let go somewhere else: the bar glides back to its place */
        void home() {
            final int x = lp.x, y = lp.y;
            android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(1, 0).setDuration(220);
            a.addUpdateListener(v -> { float f = (float) v.getAnimatedValue(); lp.x = (int) (x * f); lp.y = homeY + (int) ((y - homeY) * f); try { wm.updateViewLayout(this, lp); } catch (Exception q) { } });
            a.start(); drag = false; kick();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!open || locked) return false;
            SessionService s = SessionService.me;
            if (e.getAction() == MotionEvent.ACTION_DOWN) { downX = e.getRawX(); downY = e.getRawY(); return true; }
            if (e.getAction() == MotionEvent.ACTION_MOVE && s != null) {
                if (!drag && e.getRawY() - downY > 16 * d) { drag = true; homeY = lp.y; }
                if (drag) {
                    lp.x = (int) (e.getRawX() - getResources().getDisplayMetrics().widthPixels / 2f);
                    lp.y = (int) (e.getRawY() - barH / 2f);
                    try { wm.updateViewLayout(this, lp); } catch (Exception x) { }
                    s.showBin(true, s.inBin(e)); kick();
                }
                return true;
            }
            if (drag && (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL)) {
                boolean out = s != null && e.getAction() == MotionEvent.ACTION_UP && s.inBin(e);
                if (s != null) s.showBin(false, false);
                if (out) { s.finishSession(true); return true; }       // taken out by hand: JARVIS closes
                home(); return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float dy = e.getRawY() - downY;
                if (dy < -10 * d && s != null) s.finishSession(true);
                else if (Math.abs(dy) < 10 * d && Math.abs(e.getRawX() - downX) < 14 * d && s != null) s.openPanel();
            }
            return true;
        }

        @Override protected void onDraw(Canvas cv) {
            long t = now();
            last = t;
            if (shut > 0) k = 1 - ease((t - shut) / 300f);
            else k = ease((t - from) / 330f);
            if (k <= 0) { if (shut == 0) postInvalidateDelayed(Math.max(16, from - t)); return; }
            if (high && t - lockAt > 700) {                             // on the lock screen nothing of JARVIS is shown
                lockAt = t;
                android.app.KeyguardManager g = (android.app.KeyguardManager) getContext().getSystemService(Context.KEYGUARD_SERVICE);
                locked = g != null && g.isKeyguardLocked();
            }
            if (locked) { postInvalidateDelayed(700); return; }
            tint(getContext());
            Card c = card;
            if (c != null && mode != 3 && t > cardEnd) c = card = null;
            if (drag) c = null;                                         // in the hand it is only the small pill
            boolean say = c == null && !drag && !mine && t < lineEnd && !line.isEmpty();     // only what JARVIS says, never what it hears
            if (c != null && c != shown) { shown = c; plan(c); }
            if (say && !line.equals(wordsOf)) {
                wordsOf = line;
                words = lay(line, body, 13, 0xFFF1F3F5, Math.min(full - 28 * d, 240 * d), 2);
            }
            float gw = pill, gh = barH;
            if (c != null) { gw = full; gh = shownH; }
            else if (say) { float lw = 0; for (int i = 0; i < words.getLineCount(); i++) lw = Math.max(lw, words.getLineWidth(i)); gw = Math.max(pill, lw + 30 * d); gh = barH + words.getHeight() + 9 * d; }
            if (gw != tw || gh != th) { w0 = w; h0 = hh; tw = gw; th = gh; turnAt = t; }
            float q = ease((t - turnAt) / 260f);
            w = w0 + (tw - w0) * q; hh = h0 + (th - h0) * q;
            boolean turning = q < 1;
            fit((int) Math.ceil(turning ? Math.max(w0, tw) : tw), (int) Math.ceil(turning ? Math.max(h0, th) : th));
            float ww = Math.max(barH, w * k), x0 = (getWidth() - ww) / 2, r = barH / 2f - Math.min(1, (hh - barH) / (30 * d)) * 1.5f * d;
            float ts = (t % 1000000) / 1000f;
            p.setStyle(Paint.Style.FILL); p.setColor(0xFF08090C);
            cv.drawRoundRect(x0, 0, x0 + ww, hh, r, r, p);
            lv += (level - lv) * 0.3f;
            lines(cv, getWidth() / 2f + (x0 + 19 * d - getWidth() / 2f) * k, barH / 2f, ts);
            float f = Math.max(0, q * 2.2f - 1.2f);
            if (f > 0 && k >= 1 && (c != null || say)) {
                cv.save(); cv.clipRect(x0, 0, x0 + ww, hh);
                if (c != null) inside(cv, x0, t, f);
                else {
                    float lw = 0; for (int i = 0; i < words.getLineCount(); i++) lw = Math.max(lw, words.getLineWidth(i));
                    cv.translate((getWidth() - lw) / 2, barH); words.getPaint().setAlpha((int) (255 * Math.min(1, f))); words.draw(cv);
                }
                cv.restore();
            }
            // PILL_V1: it only draws again when something moves; waiting, it costs nothing
            if (k < 1 || turning) postInvalidateOnAnimation();
            else if (c != null && t - c.born < 2200) postInvalidateDelayed(25);
            else if (mode != 0) postInvalidateDelayed(33);
            else postInvalidateDelayed(Math.max(30, Math.min(1000, Math.min(say ? lineEnd - t : 1000, c != null ? cardEnd - t : 1000))));
        }

        /** three lines of light that move with the voice */
        void lines(Canvas cv, float cx, float cy, float t) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
            for (int i = -1; i <= 1; i++) {
                double v = mode == 1 ? 0.55 + Math.min(1, lv * 1.6) * 0.45 * Math.sin(t * 17 + i * 2.1) : mode == 3 ? 0.60 + 0.40 * Math.sin(t * 11 + i * 1.7) * Math.sin(t * 3.1 + i)
                        : mode == 2 ? 0.40 + 0.5 * Math.max(0, Math.sin(t * 6 - i * 1.1)) : 0.62;
                float l = (float) (7.2f * d * Math.max(0.2, Math.min(1, v))), x = cx + i * 5.2f * d;
                p.setStrokeWidth(5 * d); p.setColor(fade(acc, 0.20f)); cv.drawLine(x, cy - l, x, cy + l, p);
                p.setStrokeWidth(2.5f * d); p.setColor(acc); cv.drawLine(x, cy - l, x, cy + l, p);
            }
        }

        StaticLayout lay(CharSequence s, Typeface f, float size, int col, float room, int most) {
            TextPaint q = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            q.setTypeface(f); q.setTextSize(size * d); q.setColor(col);
            return StaticLayout.Builder.obtain(s, 0, s.length(), q, (int) room).setMaxLines(most).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        }

        void row(StaticLayout l, float x, float y, int step, boolean dot) { Row r = new Row(); r.l = l; r.x = x; r.y = y; r.step = step; r.dot = dot; rows.add(r); }

        /** where every line of text goes; the height follows the text */
        void plan(Card c) {
            rows.clear();
            float x = 16 * d, room = full - 2 * x, y = barH + 5 * d;      // the text has the whole width
            StaticLayout l = lay(c.kind.toUpperCase(Locale.ROOT) + ":", bold, 10.5f, GREY, room, 1);
            row(l, x, y, -1, false); y += l.getHeight();
            l = lay(Names.out(c.title).toUpperCase(Locale.ROOT), bold, 13.5f, acc, room, 1);
            row(l, x, y, -1, false); y += l.getHeight() + 5 * d;
            float most = getResources().getDisplayMetrics().heightPixels * 0.28f;
            for (int i = 0; i < c.steps.size() && y < most; i++) {
                String[] s = c.steps.get(i);
                float in = 11 * d;
                if (!s[0].isEmpty()) {
                    String n = String.format(Locale.ROOT, "STEP %02d: ", i + 1);
                    android.text.SpannableString sp = new android.text.SpannableString(n + s[0].toUpperCase(Locale.ROOT) + (s[1].isEmpty() ? "" : " —"));
                    sp.setSpan(new android.text.style.ForegroundColorSpan(acc), 0, n.length(), 0);
                    l = lay(sp, bold, 11.5f, WHITE, room - in, 2);
                    row(l, x + in, y, i, true); y += l.getHeight() + d;
                }
                if (!s[1].isEmpty()) { l = lay(s[1], body, 12.5f, 0xFFDEE6EB, room - in, s[0].isEmpty() ? 3 : 2); row(l, x + in, y, i, s[0].isEmpty()); y += l.getHeight(); }
                y += 5 * d;
            }
            shownH = (int) (y + 20 * d);
        }

        void inside(Canvas cv, float x0, long t, float f) {
            tp.setTypeface(bold); tp.setTextSize(9 * d); tp.setColor(fade(acc, f));
            String on = "ONLINE";
            float ox = x0 + full - 16 * d - tp.measureText(on);
            cv.drawText(on, ox, barH / 2f + 3.2f * d, tp);
            p.setStyle(Paint.Style.FILL); p.setColor(fade(acc, f)); cv.drawCircle(ox - 7 * d, barH / 2f, 2.6f * d, p);
            int n = shown.steps.size(), at = mode == 3 ? Math.max(0, Math.min(n - 1, (int) ((t - sayAt) * n / Math.max(1, sayMs)))) : n - 1;
            for (Row r : rows) {
                float a = f * ease((t - shown.born - 300 - 260 * Math.max(0, r.step)) / 220f);
                if (a <= 0.01f) continue;
                if (r.dot) { p.setStyle(Paint.Style.FILL); p.setColor(fade(acc, a)); cv.drawCircle(x0 + r.x - 6.5f * d, r.y + 7.5f * d, 2.1f * d, p); }
                int sv = a < 1 ? cv.saveLayerAlpha(x0 + r.x, r.y, x0 + full, r.y + r.l.getHeight(), (int) (a * 255)) : cv.save();
                cv.translate(x0 + r.x, r.y); r.l.draw(cv);
                cv.restoreToCount(sv);
            }
            tp.setColor(fade(0xFF70808A, f)); tp.setTextSize(8.5f * d);
            cv.drawText(Names.out("JARVIS v") + VERSION + " // " + (n > 1 ? "STEP " + (at + 1) + " OF " + n + " // " : "") + (mode == 3 ? "SPEAKING" : "READY"), x0 + 16 * d, shownH - 9 * d, tp);
        }
    }

    /* ======================= the circle of light and the flying lines ======================= */
    static class FxView extends View {
        final WindowManager wm;
        final boolean back;
        long t0 = 0;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float d, R;
        final float[][] th = new float[100][];
        final float[][] sp = new float[60][];
        final int[] cols = {0xFFFF8C1A, 0xFFFFB034, 0xFFFF7010, 0xFFFFCD6E};
        final SessionService.Orb ball;
        float ox, oy;

        static final float SHARP = 0.8f;
        static android.graphics.Bitmap[] rings;      // made once, on the circle's own thread

        void threads() {
            if (rings != null) return;
            int n = (int) (R * SHARP * 2 * 1.32f);
            android.graphics.Bitmap[] m = new android.graphics.Bitmap[4];
            RectF q = new RectF();
            Paint o = new Paint(Paint.ANTI_ALIAS_FLAG);
            o.setStyle(Paint.Style.STROKE); o.setStrokeCap(Paint.Cap.ROUND); o.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
            for (int g = 0; g < 4; g++) {
                m[g] = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
                Canvas v = new Canvas(m[g]);
                v.translate(n / 2f, n / 2f); v.scale(SHARP, SHARP);
                for (int i = g; i < th.length; i += 4) {
                    float[] a = th[i];
                    float rr = R * Math.min(1.28f, a[2]);
                    q.set(-rr * (1 + a[3]), -rr * (1 - a[3]), rr * (1 + a[3]), rr * (1 - a[3]));
                    v.save(); v.rotate(a[4]);
                    int col = cols[(int) a[7]];
                    o.setStrokeWidth(d * 0.8f); o.setColor(fade(col, 0.45f * a[6])); v.drawArc(q, a[0], a[1], false, o);
                    o.setStrokeWidth(d * 1.2f); o.setColor(fade(col, a[6])); v.drawArc(q, a[0] + a[1] * 0.6f, a[1] * 0.4f, false, o);
                    v.restore();
                }
            }
            rings = m;
        }

        FxView(Context c, boolean back) {
            super(c);
            this.back = back;
            wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            d = c.getResources().getDisplayMetrics().density;
            R = 84 * d;
            ball = new SessionService.Orb(c);
            Random r = new Random(7);
            for (int i = 0; i < th.length; i++) {
                boolean wild = r.nextFloat() < 0.28f;
                th[i] = new float[]{r.nextFloat() * 360, wild ? 28 + r.nextFloat() * 40 : 35 + r.nextFloat() * 115, 1 + (float) r.nextGaussian() * (wild ? 0.10f : 0.035f),
                        r.nextFloat() * (wild ? 0.16f : 0.05f), r.nextFloat() * 360, 280 + r.nextFloat() * 350, (0.35f + 0.65f * r.nextFloat()) * (wild ? 0.6f : 1), r.nextInt(4)};
            }
            for (int i = 0; i < sp.length; i++) sp[i] = new float[]{r.nextFloat() * 6.28f, 0.5f + r.nextFloat() * 1.1f, r.nextFloat(), 0.05f + r.nextFloat() * 0.11f};
            threads();
            SharedPreferences s = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            android.util.DisplayMetrics m = c.getResources().getDisplayMetrics();
            ox = s.getInt("orbX", (int) (m.widthPixels - 128 * d)) + 60 * d;                 // where the ball lives
            oy = s.getInt("orbY", m.heightPixels / 3) + 60 * d;
            ox = Math.max(R * 1.15f, Math.min(m.widthPixels - R * 1.15f, ox));              // the whole circle stays on the screen
            oy = Math.max(R * 1.3f + 110 * d, Math.min(m.heightPixels - R * 1.3f, oy));
        }

        @Override protected void onDraw(Canvas cv) {
            if (t0 == 0) {
                t0 = now();
                BarView w = bar;
                if (!back && w != null) w.from = t0 + 1350;             // the bar opens when the lines arrive
            }
            float e = (now() - t0) / 1000f;
            int[] at = new int[2];
            getLocationOnScreen(at);
            cv.translate(-at[0], -at[1]);
            float gx = getResources().getDisplayMetrics().widthPixels / 2f, gy = 60 * d;
            BarView b = bar;
            if (b != null) gy = b.lp.y + b.barH / 2f;
            if (!back) {
                float in = ease(e / 0.45f), out = ease((e - 0.80f) / 0.25f);
                if (e < 1.05f) circle(cv, e + 1, in * (1 - out), 1 - ease((e - 0.40f) / 0.40f));
                if (e >= 0.85f && e < 1.40f) comet(cv, ease((e - 0.85f) / 0.5f), gx, gy, false);
                if (e > 1.45f) { post(() -> { if (fx == this) dropFx(); }); return; }
            } else {
                if (e < 0.48f) comet(cv, 1 - ease(e / 0.45f), gx, gy, true);
                float z = e - 0.28f, in = ease(z / 0.3f), out = ease((e - 1.35f) / 0.25f), pop = ease((e - 0.6f) / 0.35f);
                if (z > 0 && e < 1.6f) circle(cv, z + 1, in * (1 - out), pop * (1 - ease((e - 1.45f) / 0.15f)));
                if (e > 1.65f) { post(() -> { if (fx == this) dropFx(); }); return; }
            }
            postInvalidateOnAnimation();
        }

        void circle(Canvas cv, float t, float grow, float ballK) {
            float r = R * Math.max(0.02f, grow);
            p.setXfermode(null); p.setStyle(Paint.Style.FILL);
            p.setShader(new RadialGradient(ox, oy, r, new int[]{0xFF05060A, 0xFF05060A, 0x0005060A}, new float[]{0, 0.93f, 1}, Shader.TileMode.CLAMP));
            cv.drawCircle(ox, oy, r, p);
            p.setShader(new RadialGradient(ox, oy, r * 1.35f, new int[]{0, fade(0xFFFF8C1A, 0.35f * grow), fade(0xFFFF7010, 0.12f * grow), 0}, new float[]{0.62f, 0.75f, 0.85f, 1}, Shader.TileMode.CLAMP));
            cv.drawCircle(ox, oy, r * 1.35f, p);
            p.setShader(null);
            if (ballK > 0.03f) ball.drawGlass(cv, ox, oy, 30 * d * ballK);
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
            float z = r / R / SHARP;
            for (int g = 0; g < rings.length; g++) {
                cv.save(); cv.translate(ox, oy); cv.rotate(t * (300 + 95 * g)); cv.scale(z, z);
                p.setAlpha(255); p.setFilterBitmap(true);
                cv.drawBitmap(rings[g], -rings[g].getWidth() / 2f, -rings[g].getHeight() / 2f, p);
                cv.restore();
            }
            for (float[] a : sp) {
                float k = (a[2] + t * a[1]) % 1, an = a[0] + t * 5, r0 = r * (1 + k * 0.45f), r1 = r * (1 + k * 0.5f);
                p.setStrokeWidth(d); p.setColor(fade(0xFFFFBE5A, 1 - k));
                cv.drawLine(ox + r0 * (float) Math.cos(an), oy + r0 * (float) Math.sin(an), ox + r1 * (float) Math.cos(an + a[3]), oy + r1 * (float) Math.sin(an + a[3]), p);
            }
            p.setXfermode(null);
        }

        float[] way(float k, float gx, float gy, float off, float swing) {
            float ax = ox + off, ay = oy, bx = gx + off, by = gy, bend = (ox - gx) * 0.35f + swing + 40 * d * Math.signum(ox - gx), u = 1 - k;
            float m1x = ax + bend, m1y = ay * 0.45f + by * 0.55f, m2x = bx + bend * 0.6f, m2y = by + (ay - by) * 0.10f;
            return new float[]{u * u * u * ax + 3 * u * u * k * m1x + 3 * u * k * k * m2x + k * k * k * bx, u * u * u * ay + 3 * u * u * k * m1y + 3 * u * k * k * m2y + k * k * k * by};
        }

        void comet(Canvas cv, float at, float gx, float gy, boolean back) {
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
            int col = AssistActivity.blend(0xFFFFA032, acc, ease((back ? 1 - at : at) * 1.5f - 0.2f));
            for (int i = -1; i <= 1; i++) {
                float[] o = null;
                for (int j = 0; j <= 24; j++) {
                    float k = Math.max(0, Math.min(1, at + (back ? 0.3f : -0.3f) * (1 - j / 24f)));
                    float[] n = way(k, gx, gy, i * 5.2f * d, i * 26 * d * (float) Math.sin(Math.PI * at));
                    if (o != null) {
                        float a = (j / 24f) * (j / 24f);
                        p.setStrokeWidth(8 * d); p.setColor(fade(col, 0.16f * a)); cv.drawLine(o[0], o[1], n[0], n[1], p);
                        p.setStrokeWidth(2 * d); p.setColor(fade(col, a)); cv.drawLine(o[0], o[1], n[0], n[1], p);
                    }
                    o = n;
                }
                p.setStyle(Paint.Style.FILL); p.setColor(0xFFFFFFFF); cv.drawCircle(o[0], o[1], 2.2f * d, p); p.setStyle(Paint.Style.STROKE);
            }
            p.setXfermode(null);
        }
    }
}
