package com.shreyas.jarvis;

import android.Manifest;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** CALL_V1: the call screen. The laptop rings; the owner answers, hears what is finished, and says what to do next. */
public class CallActivity extends Activity implements SessionService.Ui {
    static volatile CallActivity me;
    static volatile boolean shown = false;
    final Handler h = new Handler(Looper.getMainLooper());
    TextView stateV, heardV, sayV, hintV, noT, yesT;
    LinearLayout yesBox;
    Orb orb;
    boolean talking = false;
    long t0;

    static void shut() { CallActivity a = me; if (a != null) a.runOnUiThread(a::leave); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        me = this;
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();
        take(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); take(i); }

    void take(Intent i) {
        if (i != null && i.getBooleanExtra("answer", false)) { i.removeExtra("answer"); if (!talking && !LinkService.call.isEmpty()) { answer(); return; } }
        if (LinkService.state == 0 && !talking) leave();                // opened late: nobody is calling any more
    }

    /* ---------------- answering ---------------- */
    void answer() {
        if (talking) return;
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        // until JARVIS knows the owner's voice, the phone's own lock proves who it is
        if (!VoiceGate.enrolled(this) && km != null && km.isDeviceLocked()) {
            hint("Unlock your phone to answer");
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override public void onDismissSucceeded() { go(); }
            });
            return;
        }
        go();
    }

    void go() {
        if (talking) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7); return; }
        talking = true;
        t0 = System.currentTimeMillis();
        LinkService.answer(this);
        yesBox.setVisibility(View.GONE);
        noT.setText("Hang up");
        clock();
        SessionService.attach(this, this);
        if (!SessionService.active()) SessionService.start(this);
        watchLive();
        h.postDelayed(() -> greet(0), 300);
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        super.onRequestPermissionsResult(c, p, r);
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) go(); else hint("Without the microphone I can't hear you.");
    }

    /** as soon as the voice is ready, say what the laptop has to tell */
    void greet(int tries) {
        if (!LinkService.live()) return;
        SessionService s = SessionService.me;
        boolean ready = s != null && (s.ttsReady || !VoiceGate.prefs(this).getString("elKey", "").isEmpty());
        if (!ready && tries < 25) { h.postDelayed(() -> greet(tries + 1), 200); return; }
        if (s == null) { hint("I couldn't start listening. Please hang up and try again."); return; }
        SessionService.attach(this, this);
        if (!LinkService.text.isEmpty()) s.say(LinkService.text);
    }

    void clock() {
        if (!talking || isFinishing()) return;
        long s = (System.currentTimeMillis() - t0) / 1000;
        stateV.setText(String.format(java.util.Locale.ROOT, "On the call  %d:%02d", s / 60, s % 60));
        h.postDelayed(this::clock, 1000);
    }

    void stop() {
        if (!talking) { LinkService.decline(this); leave(); return; }
        LinkService.over(this);
        SessionService.end(this);
        leave();
    }

    void leave() {
        talking = false;
        SessionService.detach(this);
        if (!isFinishing()) finishAndRemoveTask();
    }

    @Override protected void onResume() {
        super.onResume();
        shown = true;
        SessionService.attach(this, this);          // also hides the floating ball
        h.postDelayed(() -> { if (shown) LinkService.screen(true); }, 400);
    }

    /** it rings again while this screen is still open */
    void fresh() { if (!talking) { stateV.setText("Your laptop is calling"); sayV.setText(""); heardV.setText(""); hint(""); } }
    @Override protected void onPause() { super.onPause(); shown = false; SessionService.detach(this); if (!isFinishing()) LinkService.screen(false); }
    @Override protected void onDestroy() { if (me == this) me = null; if (live != null) live.off(); h.removeCallbacksAndMessages(null); SessionService.detach(this); super.onDestroy(); }
    @Override public void onBackPressed() { if (live != null && live.big) live.size(false); else moveTaskToBack(true); }

    /* ---------------- SessionService.Ui ---------------- */
    // before the call is answered, an older conversation must not write on this screen
    @Override public void state(int m) { if (talking) runOnUiThread(() -> { orb.mode = m; if (m != 1) orb.level = 0; }); }
    @Override public void level(float v) { orb.level = v; }
    @Override public void heard(String s) { if (talking) runOnUiThread(() -> heardV.setText(s == null ? "" : s)); }
    @Override public void reply(String say, String card) { if (talking) runOnUiThread(() -> sayV.setText(say == null ? "" : say)); }
    @Override public void hint(String s) { runOnUiThread(() -> hintV.setText(s == null ? "" : s.replace(Names.out("“go back Jarvis” when you're done"), "goodbye to hang up"))); }
    @Override public void closePanel() { if (talking) runOnUiThread(this::leave); }
    @Override public void runAction(Brain.Reply r) { }

    /* ---------------- the look ---------------- */
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    TextView text(LinearLayout to, float size, int color, int top) {
        TextView t = new TextView(this);
        t.setTextSize(size); t.setTextColor(color); t.setGravity(Gravity.CENTER); t.setPadding(dp(8), dp(top), dp(8), 0);
        to.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    LinearLayout button(LinearLayout to, String sign, String label, int color, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextView b = new TextView(this);
        b.setText(sign); b.setTextSize(30); b.setTextColor(Color.WHITE); b.setGravity(Gravity.CENTER); b.setContentDescription(label);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL); g.setColor(color);
        b.setBackground(g);
        b.setOnClickListener(l);
        box.addView(b, new LinearLayout.LayoutParams(dp(76), dp(76)));
        TextView t = text(box, 15, 0xCCFFFFFF, 10);
        t.setText(label);
        box.setTag(t);
        to.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        return box;
    }

    /* ---------------- LIVE_V1: the laptop's screen ---------------- */
    LiveView live;
    LinearLayout root;
    android.widget.FrameLayout all;

    void watchLive() {
        LiveLink l = LiveLink.me;
        if (l == null || live != null && live.link == l) return;
        if (live != null) live.off();
        orb.setVisibility(View.GONE);
        sayV.setMaxLines(3);
        live = new LiveView(l);
        live.size(false);
        hint("Connecting the live screen…");
    }

    /** Small in the middle of the call; a tap makes it fill the phone (turned sideways). Two fingers zoom, one finger moves. */
    class LiveView extends View implements LiveLink.Watch {
        final LiveLink link;
        final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Path arrow = new android.graphics.Path();
        boolean big = false, first = true;
        float zoom = 1, mx = 0, my = 0, ax = -1, ay = -1;
        final android.view.ScaleGestureDetector pinch;
        final android.view.GestureDetector touch;

        LiveView(LiveLink l) {
            super(CallActivity.this);
            link = l;
            l.watch = this;
            setContentDescription("Live laptop screen");
            float[] a = {0, 0, 0, 17, 4, 13.5f, 6.8f, 20, 9.6f, 18.8f, 6.9f, 12.5f, 12.2f, 12.2f};
            arrow.moveTo(0, 0);
            for (int i = 2; i < a.length; i += 2) arrow.lineTo(a[i], a[i + 1]);
            arrow.close();
            pinch = new android.view.ScaleGestureDetector(CallActivity.this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(android.view.ScaleGestureDetector d) { zoom = Math.max(1, Math.min(5, zoom * d.getScaleFactor())); invalidate(); return true; }
            });
            touch = new android.view.GestureDetector(CallActivity.this, new android.view.GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(android.view.MotionEvent e) { return true; }
                @Override public boolean onSingleTapUp(android.view.MotionEvent e) { size(!big); return true; }
                @Override public boolean onScroll(android.view.MotionEvent a, android.view.MotionEvent b, float dx, float dy) {
                    if (big) { mx -= dy; my += dx; } else { mx -= dx; my -= dy; }        // the big picture is turned by 90 degrees
                    invalidate();
                    return true;
                }
            });
        }

        void size(boolean b) {
            big = b; zoom = 1; mx = my = 0;
            if (getParent() != null) ((android.view.ViewGroup) getParent()).removeView(this);
            if (b) all.addView(this, new android.widget.FrameLayout.LayoutParams(-1, -1));
            else {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(230));
                lp.topMargin = dp(20);
                root.addView(this, root.indexOfChild(orb) + 1, lp);
            }
            setBackgroundColor(b ? 0xFF000000 : 0);
        }

        void off() {
            link.watch = null;
            if (getParent() != null) ((android.view.ViewGroup) getParent()).removeView(this);
            orb.setVisibility(View.VISIBLE);
            sayV.setMaxLines(7);
            live = null;
        }

        @Override public void changed() {
            if (first && link.pic != null) { first = false; hint("Tap the picture to make it big"); }
            postInvalidateOnAnimation();
        }

        @Override public void state(String s) { runOnUiThread(() -> { if (s != null) hint(s); else if (live == this) { off(); hint(""); } }); }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) { pinch.onTouchEvent(e); if (!pinch.isInProgress()) touch.onTouchEvent(e); return true; }

        @Override protected void onDraw(Canvas c) {
            android.graphics.Bitmap b = link.pic;
            if (b == null) return;
            float vw = big ? getHeight() : getWidth(), vh = big ? getWidth() : getHeight(), bw = b.getWidth(), bh = b.getHeight();
            float k = Math.min(vw / bw, vh / bh) * zoom, fx = Math.max(0, (bw * k - vw) / 2), fy = Math.max(0, (bh * k - vh) / 2);
            mx = Math.max(-fx, Math.min(fx, mx)); my = Math.max(-fy, Math.min(fy, my));
            c.save();
            if (big) { c.translate(getWidth(), 0); c.rotate(90); }
            c.translate((vw - bw * k) / 2 + mx, (vh - bh * k) / 2 + my);
            c.clipRect(0, 0, bw * k, bh * k);
            c.save();
            c.scale(k, k);
            synchronized (b) { c.drawBitmap(b, 0, 0, p); }
            c.restore();
            if (link.cx >= 0) {
                if (ax < 0) { ax = link.cx; ay = link.cy; }
                ax += (link.cx - ax) * 0.45f; ay += (link.cy - ay) * 0.45f;          // smooth between two messages
                float x = ax * bw * k, y = ay * bh * k, s = getResources().getDisplayMetrics().density * (big ? 1.1f : 0.8f);
                if (link.down) { p.setColor(0x6600E5FF); c.drawCircle(x, y, 16 * s, p); }
                c.save();
                c.translate(x, y);
                c.scale(s, s);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.WHITE); c.drawPath(arrow, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.3f); p.setColor(Color.BLACK); c.drawPath(arrow, p);
                p.setStyle(Paint.Style.FILL);
                c.restore();
                if (Math.abs(link.cx - ax) + Math.abs(link.cy - ay) > 0.0008f) postInvalidateOnAnimation();
            }
            c.restore();
        }
    }

    void build() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF0A1526, 0xFF05080F}));
        root.setPadding(dp(20), dp(64), dp(20), dp(48));
        text(root, 34, Color.WHITE, 0).setText(Names.out("JARVIS"));
        stateV = text(root, 16, 0xFF8FF0FF, 4);
        stateV.setText("Your laptop is calling");
        orb = new Orb();
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(dp(230), dp(230));
        op.topMargin = dp(20);
        root.addView(orb, op);
        heardV = text(root, 18, Color.WHITE, 8);
        sayV = text(root, 17, 0xFF8FF0FF, 10);
        sayV.setMaxLines(7);
        hintV = text(root, 13, 0x99FFFFFF, 10);
        root.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout row = new LinearLayout(this);
        LinearLayout no = button(row, "✕", "Decline", 0xFFE5383B, v -> stop());
        noT = (TextView) no.getTag();
        yesBox = button(row, "✓", "Answer", 0xFF2DC653, v -> answer());
        yesT = (TextView) yesBox.getTag();
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        all = new android.widget.FrameLayout(this);
        all.addView(root, new android.widget.FrameLayout.LayoutParams(-1, -1));
        setContentView(all);
        getWindow().setStatusBarColor(0xFF0A1526);
        getWindow().setNavigationBarColor(0xFF05080F);
    }

    class Orb extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float level = 0, shown = 0;
        int mode = 0;
        final long s0 = System.currentTimeMillis();
        Orb() { super(CallActivity.this); }
        @Override protected void onDraw(Canvas cv) {
            shown += (level - shown) * 0.3f;
            float w = getWidth(), hh = getHeight(), t = (System.currentTimeMillis() - s0) / 1000f;
            float ringing = talking ? 0 : (float) (Math.sin(t * 6) * 0.5 + 0.5) * 0.05f;
            OrbDraw.draw(cv, p, w / 2, hh / 2, Math.min(w, hh) * (0.25f + ringing), t, shown, mode);
            postInvalidateOnAnimation();
        }
    }
}
