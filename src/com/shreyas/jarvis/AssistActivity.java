package com.shreyas.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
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
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** ASSISTANT_V3: "Ask JARVIS" - a small panel that pops up over any app (or the lock screen), like Alexa.
 *  V32: the panel is only the face. The listening, the owner's voice check, thinking and speaking happen in
 *  SessionService, which keeps going after JARVIS opens another app, until the owner says "go back Jarvis".
 *  Opened by: holding the home / power button (when JARVIS is the digital assistant app),
 *  the "Ask JARVIS" icon, the quick-settings tile, the floating circle, or "Hey Jarvis". */
public class AssistActivity extends Activity implements SessionService.Ui {
    final Handler h = new Handler(Looper.getMainLooper());
    Orb orb;
    TextView heardV, replyV, hintV, cardV, titleV, setupV;
    LightBar bar;
    GradientDrawable cardBg;
    boolean closing = false, started = false, quick = false;      // quick (BAR_V112): only starts the conversation; the bar at the top is the face
    int tries = 0;
    boolean checked = false;        // the full-screen dashboard already checked the owner's voice
    String pending = null;          // a command that came with "Hey Jarvis ..."

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // V37: before anything else, JARVIS must learn the owner's voice (every time until it is learned)
        if (VoiceGate.setupNow(this)) {   // OWNER_V1: the owner's voice and face
            SessionService.end(this);
            startActivity(new Intent(this, EnrollActivity.class).putExtra("thenPanel", true));
            finish();
            return;
        }
        // V38: after the voice is learned, the owner's name and Gemini key must be saved once (SetupActivity)
        String gkey = getSharedPreferences("jarvis", MODE_PRIVATE).getString("gkey", "");
        String elk = getSharedPreferences("jarvis", MODE_PRIVATE).getString("elKey", "");   // V8eleven: ElevenLabs key too
        if (gkey == null || gkey.trim().isEmpty() || elk == null || elk.trim().isEmpty()) {
            SessionService.end(this);
            startActivity(new Intent(this, SetupActivity.class));
            finish();
            return;
        }
        WakeService.quietUntil = System.currentTimeMillis() + 60000;   // the conversation uses the microphone now
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        buildUi();
        pending = ownCommand(getIntent());
        quick = quick(getIntent());
        if (quick) {
            findViewById(android.R.id.content).setVisibility(View.INVISIBLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            getWindow().setNavigationBarColor(0);
            getWindow().setWindowAnimations(0);
            if (!LinkService.live()) TopBar.open(this, true);
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            hint("JARVIS needs the microphone. Tap Allow.");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE}, 7);
        }
    }

    /** "Hey Jarvis", the power button or the icon: the bar. A locked phone, driving mode and a tap on the bar: the big panel. */
    boolean quick(Intent i) {
        if (i == null || !TopBar.can(this) || checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        if (getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("carMode", false)) return false;
        String a = String.valueOf(i.getAction());
        return i.getBooleanExtra("wake", false) || a.equals(Intent.ACTION_ASSIST) || a.equals(Intent.ACTION_VOICE_COMMAND) || a.equals("android.intent.action.SEARCH_LONG_PRESS") || a.equals(Intent.ACTION_MAIN);
    }

    /** the conversation could not start behind the bar: show the panel after all */
    void slow() {
        if (!quick) return;
        quick = false;
        TopBar.close(null, false);
        findViewById(android.R.id.content).setVisibility(View.VISIBLE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
    }

    /** AGENT_V1: other apps can open this panel, but only JARVIS itself can give it a command */
    static final String KEY = java.util.UUID.randomUUID().toString();
    String ownCommand(Intent i) {
        boolean ours = i != null && KEY.equals(i.getStringExtra("key"));
        checked = ours && i.getBooleanExtra("checked", false);
        return ours ? i.getStringExtra("command") : null;
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String cmd = ownCommand(i);
        if (cmd != null && !cmd.isEmpty()) { pending = cmd; if (started) sendPending(); }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin();
        else hint("Without the microphone I can't hear you.");
    }

    @Override
    protected void onResume() {
        super.onResume();
        LinkService.begin(this);            // CALL_V1: the line to the laptop
        if (WakeService.isOn(this) && WakeService.me == null && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)      // after a restart of the phone nothing else starts it
            try { startForegroundService(new Intent(this, WakeService.class)); } catch (Exception e) { }
        if (LinkService.live()) {           // a call is going on (Back was pressed): the floating ball leads back to it
            startActivity(new Intent(this, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            close();
            return;
        }
        if (!quick) SessionService.attach(this, this);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin();
    }

    @Override
    protected void onPause() {
        super.onPause();
        SessionService.detach(this);       // the floating circle takes over
    }

    /** start (or join) the conversation; the first time, learn the owner's voice */
    void begin() {
        if (closing) return;
        android.content.SharedPreferences prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        if (VoiceGate.setupNow(this)) {   // OWNER_V1
            SessionService.end(this);
            startActivity(new Intent(this, EnrollActivity.class).putExtra("thenPanel", true));
            closing = true;
            finish();
            return;
        }
        if (!SessionService.active()) {
            tries = 0;
            SessionService.start(this);       // started while the panel is on screen, so Android allows the microphone
            h.postDelayed(this::joined, 400);
        } else {
            if (quick && !started && pending == null) SessionService.me.listenNow();
            joined();
        }
    }

    void joined() {
        SessionService s = SessionService.me;
        if (s == null) { if (!closing && ++tries < 15) h.postDelayed(this::joined, 300); else { slow(); hint("I couldn't start listening. Tap the circle to try again."); } return; }
        if (quick) {
            started = true;
            s.graceUntil = System.currentTimeMillis() + 15000;
            sendPending();
            h.postDelayed(this::close, 300);
            return;
        }
        SessionService.attach(this, this);
        if (!started) {
            started = true;
            if (!android.provider.Settings.canDrawOverlays(this) && !getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("overlayAsked", false)) {
                s.explainOverlay(this);
                return;
            }
        }
        sendPending();
    }

    /** "Hey Jarvis, open YouTube": the words came from the wake listener, so the voice was not checked */
    void sendPending() {
        SessionService s = SessionService.me;
        if (pending == null || s == null) return;
        String cmd = pending;
        pending = null;
        if (VoiceGate.enrolled(this) && !VoiceGate.guest(this) && !checked) s.say("Yes? Please say that once more, so I know it's you.");
        else s.runCommand(cmd, checked || !VoiceGate.enrolled(this));       // guest mode: anyone may talk, but nobody becomes the owner by it
    }

    /* ---------------- SessionService.Ui: show what the conversation is doing ---------------- */
    @Override public void state(int m) { runOnUiThread(() -> { orb.mode = m; if (m != 1) orb.level = 0; recolour(); }); }
    @Override public void level(float v) { orb.level = v; }
    @Override public void heard(String s) { runOnUiThread(() -> heardV.setText(s == null ? "" : s)); }
    @Override public void reply(String say, String card) {
        runOnUiThread(() -> {
            replyV.setText(say == null ? "" : say);
            boolean car = getSharedPreferences("jarvis", MODE_PRIVATE).getBoolean("carMode", false);      // ROUTER_V1
            replyV.setTextSize(car ? 30 : 17);
            if (car) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (card != null && !card.isEmpty()) { cardV.setText(card); cardV.setVisibility(View.VISIBLE); } else cardV.setVisibility(View.GONE);
        });
    }
    @Override public void closePanel() { runOnUiThread(this::close); }

    /** OWNER_V1: the voice was refused 3 times. The real owner can open the phone's own lock and set up the voice again. */
    @Override public void offerSetup() {
        runOnUiThread(() -> {
            if (setupV.getVisibility() == View.VISIBLE) return;
            setupV.setText("Are you my owner? Tap here to teach me your voice again. Your phone's PIN or fingerprint is needed.");
            setupV.setVisibility(View.VISIBLE);
            setupV.setOnClickListener(v -> {
                android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
                Intent i = km == null ? null : km.createConfirmDeviceCredentialIntent("JARVIS", "Unlock to teach JARVIS your voice again");
                if (i == null) { setupV.setText("This phone has no screen lock, so I can't check that it is you."); return; }
                try { startActivityForResult(i, 9); } catch (Exception e) { }
            });
        });
    }

    @Override protected void onActivityResult(int code, int result, Intent d) {
        super.onActivityResult(code, result, d);
        if (code != 9 || result != RESULT_OK) return;
        startActivity(new Intent(this, EnrollActivity.class).putExtra("redo", "voice").putExtra("thenPanel", true));
        close();
    }

    /** open the other app; unlock the phone first when it is locked. The conversation keeps listening. */
    @Override public void runAction(Brain.Reply r) {
        runOnUiThread(() -> {
            if (r == null || r.act == null) return;
            final Runnable a = r.act;
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                hint("Unlock your phone to continue");
                km.requestDismissKeyguard(this, new android.app.KeyguardManager.KeyguardDismissCallback() {
                    @Override public void onDismissSucceeded() { try { a.run(); } catch (Exception e) { } h.postDelayed(AssistActivity.this::close, 400); }
                    @Override public void onDismissCancelled() { }
                    @Override public void onDismissError() { try { a.run(); } catch (Exception e) { } close(); }
                });
                return;
            }
            try { a.run(); } catch (Exception e) { replyV.setText("Sorry, I couldn't open it."); }
            h.postDelayed(this::close, 600);
        });
    }

    /* ---------------- the look ---------------- */
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0x99000000);
        root.setOnClickListener(v -> close());
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(22), dp(18), dp(22), dp(26));
        GradientDrawable bg = new GradientDrawable();
        cardBg = bg;
        bg.setColor(0xF2081422);
        bg.setCornerRadii(new float[]{dp(26), dp(26), dp(26), dp(26), 0, 0, 0, 0});
        bg.setStroke(dp(1), 0x6622E0FF);
        card.setBackground(bg);
        card.setOnClickListener(v -> { });          // taps on the card don't close it

        bar = new LightBar(this);
        card.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)));
        TextView title = new TextView(this);
        titleV = title;
        title.setText("J.A.R.V.I.S.");
        title.setTextColor(0xFF4FE3FF);
        title.setTextSize(13);
        title.setLetterSpacing(0.3f);
        card.addView(title);

        orb = new Orb(this);
        orb.setOnClickListener(v -> { SessionService s = SessionService.me; if (s != null) { Agent.stop(); s.listenNow(); } else begin(); });
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(dp(120), dp(120));
        op.topMargin = dp(8);
        card.addView(orb, op);

        heardV = text(18, Color.WHITE);
        replyV = text(17, 0xFF8FF0FF);
        hintV = text(13, 0x99FFFFFF);
        card.addView(heardV);
        card.addView(replyV);
        cardV = text(15, Color.WHITE);
        cardV.setVisibility(View.GONE);
        card.addView(cardV);
        card.addView(hintV);
        setupV = text(14, 0xFFFFD166);
        setupV.setVisibility(View.GONE);
        card.addView(setupV);
        hint("Listening…");

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(card, cp);
        setContentView(root);
        recolour();
    }

    /** V31: the light colour the owner chose by voice ("change colour to blue") */
    void recolour() {
        int c = Brain.color(this);
        orb.color = c; bar.color = c;
        titleV.setTextColor(c);
        replyV.setTextColor(blend(c, 0xFFFFFFFF, 0.45f));
        cardBg.setStroke(dp(1), (c & 0x00FFFFFF) | 0x66000000);
        GradientDrawable cb = new GradientDrawable();
        cb.setCornerRadius(dp(12));
        cb.setColor((c & 0x00FFFFFF) | 0x26000000);
        cb.setStroke(dp(1), (c & 0x00FFFFFF) | 0x80000000);
        cardV.setBackground(cb);
        cardV.setPadding(dp(14), dp(8), dp(14), dp(8));
    }

    static int blend(int a, int b, float t) {
        int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t), g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t), bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }

    /** V31: Alexa-style light bar: glows and moves while JARVIS listens, thinks or speaks */
    class LightBar extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int color = 0xFF22E0FF;
        LightBar(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight(), t = (System.currentTimeMillis() % 100000) / 1000f;
            int mode = orb.mode;
            float lvl = mode == 1 ? 0.35f + orb.shown * 0.65f : mode == 2 ? 0.6f : mode == 3 ? 0.7f + 0.3f * (float) Math.sin(t * 8) : 0.25f;
            float span = w * (mode == 2 ? 0.3f : 0.35f + 0.6f * lvl);
            float cx = mode == 2 ? (float) (w / 2 + Math.sin(t * 4) * (w / 2 - span / 2)) : w / 2;
            p.setColor(color);
            p.setAlpha((int) (80 + 175 * lvl));
            cv.drawRoundRect(cx - span / 2, 0, cx + span / 2, hh, hh / 2, hh / 2, p);
            postInvalidateDelayed(mode == 0 ? 400 : 33);        // FAST_V1
        }
    }

    TextView text(float size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    @Override public void hint(String s) { runOnUiThread(() -> hintV.setText(s == null ? "" : s)); }

    /** the glowing circle: breathes while idle, grows with your voice, spins while thinking */
    class Orb extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float level = 0, shown = 0;
        int mode = 0;                       // 0 idle, 1 listening, 2 thinking, 3 speaking
        int color = 0xFF22E0FF;
        long t0 = System.currentTimeMillis();
        Orb(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight(), cx = w / 2, cy = hh / 2, r = Math.min(w, hh) * 0.28f;
            float t = (System.currentTimeMillis() - t0) / 1000f;
            shown += (level - shown) * 0.3f;
            float grow = mode == 1 ? shown * r * 0.6f : mode == 3 ? (float) (Math.sin(t * 9) * 0.5 + 0.5) * r * 0.15f : (float) (Math.sin(t * 2) * 0.5 + 0.5) * r * 0.06f;
            // V8orb: glowing blue-to-red sphere with rotating light arcs (like the reference), pulsing when listening or speaking
            float br = r + grow * 0.5f;
            p.setStyle(Paint.Style.FILL);
            OrbDraw.draw(cv, p, cx, cy, br, t, shown, mode);
            postInvalidateDelayed(mode == 0 ? 90 : 25);        // FAST_V1
        }
    }


    /** hide the panel; the conversation goes on with the floating circle (until "go back Jarvis") */
    void close() {
        if (closing) return;
        closing = true;
        SessionService.detach(this);
        finish();
        overridePendingTransition(0, android.R.anim.fade_out);
    }

    @Override
    protected void onDestroy() {
        SessionService.detach(this);
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
