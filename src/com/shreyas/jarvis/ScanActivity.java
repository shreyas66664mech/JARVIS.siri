package com.shreyas.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** SCAN_V1: point the phone at the code on the laptop, and both JARVIS are connected.
 *  OWNERLINK_V1: the code works once. The scanner opens only after the phone's own lock (fingerprint or PIN, shown by Android itself). */
public class ScanActivity extends Activity implements FaceCam.Frames {
    static volatile ScanActivity me;
    static volatile String state = "closed";         // for the test over the cable: never the code itself
    final Handler h = new Handler(Looper.getMainLooper());
    FaceCam cam;
    View view;
    volatile Bitmap pic;
    TextView title, note;
    Button again;
    volatile boolean got = false;
    long linkedAt = 0, warned = 0;
    boolean shown = false;
    static volatile long provenAt = 0;
    byte[] old = null;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        me = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFF050A12);
        root.setPadding((int) (20 * d), (int) (44 * d), (int) (20 * d), (int) (20 * d));
        title = text(root, 21, 0xFF22D3EE);
        note = text(root, 16, 0xFFDEE6EB);
        view = new View(this) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            @Override protected void onDraw(Canvas c) {
                Bitmap m = pic;
                float w = getWidth(), hh = getHeight();
                if (m != null && !got) {              // the middle of the picture, as big as the view
                    float k = Math.min(m.getWidth() / w, m.getHeight() / hh);
                    int sw = (int) (w * k), sh = (int) (hh * k), x = (m.getWidth() - sw) / 2, y = (m.getHeight() - sh) / 2;
                    c.drawBitmap(m, new Rect(x, y, x + sw, y + sh), new RectF(0, 0, w, hh), p);
                }
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * d); p.setColor(got ? 0xFF2DFF7A : 0xFF22D3EE);
                float s = Math.min(w, hh) * 0.72f, x = (w - s) / 2, y = (hh - s) / 2;
                c.drawRoundRect(x, y, x + s, y + s, 16 * d, 16 * d, p);
                p.setStyle(Paint.Style.FILL);
            }
        };
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1);
        lp.topMargin = lp.bottomMargin = (int) (16 * d);
        root.addView(view, lp);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        again = button(row, "Scan again", v -> restart());
        again.setVisibility(View.GONE);
        button(row, "Close", v -> finish());
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root, new FrameLayout.LayoutParams(-1, -1));
        first();
        prove();
    }

    boolean proving = false;

    /** only the owner of the phone: Android itself asks for the fingerprint or PIN */
    void prove() {
        if (proving) return;
        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        Intent lock = km == null || proven() ? null : km.createConfirmDeviceCredentialIntent("Are you the owner?", "Only the owner of this phone can connect a laptop.");
        if (lock != null) { state = "asks for the owner"; proving = true; startActivityForResult(lock, 2); }
        else { provenAt = System.currentTimeMillis(); camera(); }
    }

    static boolean proven() { return System.currentTimeMillis() - provenAt < 180000; }

    void camera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { state = "asks for the camera"; requestPermissions(new String[]{Manifest.permission.CAMERA}, 1); }
        else if (shown) look();
    }

    @Override protected void onActivityResult(int q, int r, Intent i) {
        if (q != 2) return;
        proving = false;
        if (r != RESULT_OK) { finish(); return; }
        provenAt = System.currentTimeMillis();
        camera();
    }

    void first() {
        title.setText("Connect your laptop");
        note.setText("On the laptop open " + Names.bot + "'s settings and choose Connect phone. Then hold the phone in front of the square code.");
    }

    TextView text(LinearLayout to, int size, int col) {
        TextView t = new TextView(this);
        t.setTextSize(size); t.setTextColor(col); t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = (int) (6 * getResources().getDisplayMetrics().density);
        to.addView(t, lp);
        return t;
    }

    Button button(LinearLayout to, String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s); b.setTextColor(Color.WHITE); b.setOnClickListener(l);
        to.addView(b);
        return b;
    }

    @Override public void onRequestPermissionsResult(int q, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) { if (shown) look(); }
        else { state = "no camera permission"; note.setText("I need the camera to read the code. Allow it for JARVIS in the phone's settings, then try again."); }
    }

    @Override protected void onResume() { super.onResume(); shown = true; if (!got) { if (proven()) look(); else prove(); } }
    @Override protected void onPause() { super.onPause(); shown = false; stopCam(); }          // a closed page never keeps the camera
    @Override protected void onDestroy() { stopCam(); h.removeCallbacksAndMessages(null); if (me == this) { me = null; state = "closed"; } pic = null; super.onDestroy(); }

    void look() {
        if (cam != null || got || !proven() || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        state = "looking for the code";
        cam = new FaceCam(this, this);
        cam.back = FaceCam.find(this, android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) != null;
        cam.start();
    }

    void stopCam() { FaceCam x = cam; cam = null; if (x != null) x.stop(); }

    void restart() { got = false; linkedAt = 0; again.setVisibility(View.GONE); h.removeCallbacks(wait); first(); if (proven()) look(); else prove(); }

    /* ---------------- on the camera's thread ---------------- */
    @Override public void frame(Bitmap m) {
        if (got) return;
        pic = m;
        view.postInvalidate();
        Bitmap s = m;
        int big = Math.max(m.getWidth(), m.getHeight());
        if (big > 1280) s = Bitmap.createScaledBitmap(m, m.getWidth() * 1280 / big, m.getHeight() * 1280 / big, true);
        int w = s.getWidth(), hh = s.getHeight();
        int[] px = new int[w * hh];
        s.getPixels(px, 0, w, 0, 0, w, hh);
        String t = LinkCode.read(px, w, hh);
        if (t == null || got) return;
        final String k = LinkCode.key(t);
        if (k == null) {
            long now = System.currentTimeMillis();
            if (now - warned > 2500) { warned = now; h.post(() -> { state = "another code"; if (!got) note.setText("That is not " + Names.bot + "'s code. Point me at the code on your laptop."); }); }
            return;
        }
        got = true;
        h.post(() -> agree(k));
    }

    @Override public void failed(String why) { h.post(() -> { stopCam(); if (got || isFinishing()) return; state = "camera failed"; note.setText("The camera did not start: " + why + ". Close other camera apps and try again."); again.setVisibility(View.VISIBLE); }); }

    /* ---------------- joining ---------------- */
    void agree(String code) {
        stopCam();
        pic = null;
        view.invalidate();
        if (LinkService.live()) LinkService.over(this);
        state = "agreeing";
        title.setText("Code read");
        note.setText("Making a secret key with your laptop…");
        old = LinkService.key(this);
        final android.content.Context c = getApplicationContext();
        new Thread(() -> {
            String[] r = LinkJoin.join(c, code, w -> h.post(() -> { state = "waiting for the owner"; title.setText("Asking the owner"); note.setText("This laptop already has an owner. I asked the owner's phone. Please wait…"); }));
            final boolean saved = r[0] != null && LinkService.pair(c, r[0]).equals("linked");
            if (saved) LinkService.settle(c, old);          // goes on, also when this page is closed
            h.post(() -> {
                if (isDestroyed()) return;
                if (r[0] != null) { join(saved); return; }
                state = r[1];
                title.setText("Not connected");
                note.setText(r[1].equals("refused") ? "This laptop belongs to another phone, and its owner did not allow yours."
                        : r[1].equals("offline") ? "This phone has no internet. Check Wi-Fi or mobile data, then scan again."
                        : "The laptop did not answer. Every code works only once and for 2 minutes: press Connect phone on the laptop for a new one, then scan again.");
                again.setVisibility(View.VISIBLE);
            });
        }).start();
    }

    void join(boolean saved) {
        if (!saved) { state = "bad code"; note.setText("I could not save the connection. Please scan again."); again.setVisibility(View.VISIBLE); return; }
        state = "waiting for the laptop";
        linkedAt = System.currentTimeMillis();
        title.setText("Code read");
        note.setText("Saying hello to your laptop…");
        h.postDelayed(wait, 900);
    }

    final Runnable wait = new Runnable() {
        @Override public void run() {
            if (linkedAt == 0 || isFinishing()) return;
            long now = System.currentTimeMillis();
            LinkService s = LinkService.me;
            boolean line = s != null && s.lastLine > linkedAt;
            if (now - linkedAt > 20000) {
                state = line ? "no answer from the laptop" : "no line";
                title.setText("Not connected yet");
                note.setText(line ? "Your laptop stopped answering. Check that JARVIS is running there and that it has internet. Then press Connect phone on the laptop again and scan the new code."
                        : "This phone has no line to the internet. Check Wi-Fi or mobile data, then scan again.");
                again.setVisibility(View.VISIBLE);
                linkedAt = 0;                       // LinkService.settle() decides which key stays
                return;
            }
            h.postDelayed(this, 500);
        }
    };

    /** the laptop answered (called on the main thread by LinkService) */
    static void linked(String name) {
        ScanActivity a = me;
        if (a == null || !a.got) return;
        a.linkedAt = 0;
        a.h.removeCallbacks(a.wait);
        String n = name == null ? "" : name.replaceAll("[^\\p{L}\\p{N} ._-]", "").trim();
        if (n.length() > 40) n = n.substring(0, 40);
        state = "connected";
        a.again.setVisibility(View.GONE);
        a.title.setText("You are the owner now");
        a.note.setText("Connected to " + (n.isEmpty() ? "your laptop" : n) + ".\n\nNo other phone can connect unless you allow it here. Now you can say: call my laptop. And your laptop can call you.");
        a.view.invalidate();
        SessionService s = SessionService.me;
        if (s != null && !s.ending) s.say("Connected to your laptop.");
        else if (MainActivity.current != null) MainActivity.current.speakShort("Connected to your laptop.");
        LinkService.begin(a);                       // asks once to be left awake, so the laptop can always call
    }
}
