package com.shreyas.jarvis;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;

/** In front while JARVIS talks to somebody on WhatsApp: Android lets JARVIS hear the call only then. It shows what is said, and has one button to end the call. */
public class TalkActivity extends Activity {
    static volatile TalkActivity me = null;
    final Handler h = new Handler(Looper.getMainLooper());
    TextView words, title, end;
    LinearLayout page;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        me = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        final float d = getResources().getDisplayMetrics().density;
        PhoneTalk t = PhoneTalk.now;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setBackgroundColor(Color.BLACK);
        l.setPadding((int) (26 * d), (int) (70 * d), (int) (26 * d), (int) (40 * d));
        TextView a = new TextView(this);
        a.setText(Names.bot + " is talking with\n" + (t == null ? "" : t.name));
        a.setTextColor(0xFFFF4A3D); a.setTextSize(22); a.setGravity(Gravity.CENTER);
        l.addView(a);
        words = new TextView(this);
        words.setTextColor(0xFFE8E8E8); words.setTextSize(17); words.setGravity(Gravity.BOTTOM); words.setLineSpacing(0, 1.2f);
        l.addView(words, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView e = new TextView(this);
        e.setText("End call"); e.setTextColor(Color.WHITE); e.setTextSize(17); e.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(); g.setColor(0xFFD32F2F); g.setCornerRadius(40 * d); e.setBackground(g);
        e.setOnClickListener(v -> { PhoneTalk n = PhoneTalk.now; if (n != null) n.cancel = true; finish(); });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams((int) (170 * d), (int) (54 * d)); p.topMargin = (int) (24 * d);
        l.addView(e, p);
        page = l; title = a; end = e;
        setContentView(l);
        look.run();
        small();
    }

    /** a tiny window: the owner can use the phone, and Android still lets JARVIS hear the call */
    void small() {
        try {
            android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder().setAspectRatio(new android.util.Rational(21, 9));
            if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(true).setSeamlessResizeEnabled(false);
            setPictureInPictureParams(b.build());
            h.postDelayed(() -> { try { if (!isInPictureInPictureMode()) enterPictureInPictureMode(b.build()); } catch (Exception e) { PhoneTalk.note("small window: " + e.getClass().getSimpleName()); } }, 250);
        } catch (Exception e) { PhoneTalk.note("small window: " + e.getClass().getSimpleName()); }
    }

    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); small(); }

    @Override public void onPictureInPictureModeChanged(boolean in, android.content.res.Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        final float d = getResources().getDisplayMetrics().density;
        words.setVisibility(in ? View.GONE : View.VISIBLE);
        end.setVisibility(in ? View.GONE : View.VISIBLE);
        title.setTextSize(in ? 11 : 22);
        page.setGravity(in ? Gravity.CENTER : Gravity.CENTER_HORIZONTAL);
        page.setPadding((int) ((in ? 4 : 26) * d), (int) ((in ? 2 : 70) * d), (int) ((in ? 4 : 26) * d), (int) ((in ? 2 : 40) * d));
    }

    final Runnable look = new Runnable() {
        @Override public void run() {
            PhoneTalk t = PhoneTalk.now;
            if (t == null || !t.talking) { finish(); return; }
            LiveVoice v = t.v;
            if (v != null) { String j = v.me.toString().trim(), o = v.them.toString().trim(); words.setText(Names.bot + ": " + j.substring(Math.max(0, j.length() - 350)) + (o.isEmpty() ? "" : "\n\n" + t.name + ": " + o.substring(Math.max(0, o.length() - 350)))); }
            h.postDelayed(this, 300);
        }
    };

    @Override protected void onDestroy() { h.removeCallbacksAndMessages(null); if (me == this) me = null; super.onDestroy(); }
}
