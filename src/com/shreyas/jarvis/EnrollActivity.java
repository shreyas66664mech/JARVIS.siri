package com.shreyas.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** OWNER_V1: JARVIS meets its owner, once after installing.
 *  Step 1: the owner reads 8 short sentences (voice). Step 2: the owner looks at the front camera (face).
 *  Only numbers are kept, inside this app. "learn my voice" / "learn my face" does a step again. */
public class EnrollActivity extends Activity implements TextToSpeech.OnInitListener, Ear.Listener, FaceCam.Frames {
    static final String[] SENTENCES = {
            "Hello Jarvis, this is my voice. Please remember it.",
            "Open YouTube and play my favourite song.",
            "Send a message to my friend saying I will be late.",
            "What is the weather like this evening?",
            "Set an alarm for six thirty tomorrow morning.",
            "Hey Jarvis, guest mode on.",
            "Hey Jarvis, guest mode off.",
            "Stop. Go back, Jarvis."};
    static final int STRAIGHT = 5, SIDE = 2;          // pictures: 5 looking straight, 2 with the head a little to each side
    final Handler h = new Handler(Looper.getMainLooper());
    final List<short[]> clips = new ArrayList<>();
    TextToSpeech tts;
    boolean ttsOk = false;
    Ear ear;
    FaceCam cam;
    TextView titleV, infoV, stepV, sentenceV, statusV, laterV;
    ImageView faceV;
    Level level;
    int at = 0;
    boolean needVoice, needFace, recording = false, left = false, faceStep = false;
    boolean front = true, making = false;          // on the screen now? making the print now?
    int phase = 0;                                     // face: 0 straight, 1 one side, 2 the other side
    float side = 0;
    long phaseAt = 0, lastPic = 0;
    final List<float[]> faces = new ArrayList<>();
    int inPhase = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String redo = getIntent().getStringExtra("redo");       // "voice", "face", "both", or null = whatever is missing
        needVoice = redo == null ? !VoiceGate.enrolled(this) : !redo.equals("face");
        needFace = FaceCam.front(this) != null && (redo == null ? !FaceGate.enrolled(this) : !redo.equals("voice"));
        SessionService.end(this);                                // free the microphone
        WakeService.quietUntil = System.currentTimeMillis() + 10 * 60000L;
        WakeService.holdNow();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        tts = new TextToSpeech(this, this);
        List<String> ask = new ArrayList<>();
        for (String p : new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA}) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) ask.add(p);
        if (!ask.isEmpty()) requestPermissions(ask.toArray(new String[0]), 3);
    }

    boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    void buildUi() {
        int c = Brain.color(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFF050A12);
        root.setPadding(dp(24), dp(48), dp(24), dp(24));
        titleV = text(24, c);
        root.addView(titleV);
        infoV = text(15, 0xCCFFFFFF);
        root.addView(infoV);
        faceV = new ImageView(this);
        faceV.setScaleType(ImageView.ScaleType.CENTER_CROP);
        faceV.setBackgroundColor(0xFF101A28);
        faceV.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); } });
        faceV.setClipToOutline(true);
        faceV.setVisibility(View.GONE);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(dp(250), dp(250));
        fp.topMargin = dp(24);
        root.addView(faceV, fp);
        stepV = text(14, 0x99FFFFFF);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(28);
        root.addView(stepV, sp);
        sentenceV = text(25, 0xFF000000);
        sentenceV.setPadding(dp(16), dp(20), dp(16), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(0xFFFFFFFF);
        bg.setStroke(dp(1), (c & 0x00FFFFFF) | 0x88000000);
        sentenceV.setBackground(bg);
        root.addView(sentenceV, new LinearLayout.LayoutParams(-1, -2));
        level = new Level(this);
        level.color = c;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(10));
        lp.topMargin = dp(20);
        root.addView(level, lp);
        statusV = text(16, c);
        root.addView(statusV);
        laterV = text(14, 0x88FFFFFF);
        laterV.setText("Later");
        laterV.setPadding(dp(30), dp(32), dp(30), dp(12));
        laterV.setOnClickListener(v -> {
            VoiceGate.prefs(this).edit().putLong("setupLater", System.currentTimeMillis() + 3600000L).apply();
            leave();
        });
        root.addView(laterV);
        setContentView(root);
        if (needVoice || !needFace) showVoice(); else showFace();
    }

    TextView text(float size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(8), 0, 0);
        return t;
    }

    /* ---------------- step 1: the voice ---------------- */
    void showVoice() {
        titleV.setText("Who is my owner?");
        infoV.setText((needFace ? "Step 1 of 2: your voice. " : "Your voice. ") + "Read each sentence aloud in your normal voice, in a quiet room. "
                + "After this I obey only you. Your voice print stays on this phone.");
        show();
    }

    void show() {
        stepV.setText("Sentence " + (at + 1) + " of " + SENTENCES.length);
        sentenceV.setText(SENTENCES[at]);
    }

    @Override
    public void onInit(int status) {
        ttsOk = status == TextToSpeech.SUCCESS;
        if (left) return;
        if (ttsOk) {
            tts.setLanguage(new Locale("en", "IN"));
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { h.post(EnrollActivity.this::spoken); }
                @Override public void onError(String id) { h.post(EnrollActivity.this::spoken); }
            });
        }
        if (needVoice) speak("Hello. Let's learn your voice. Read the sentence in the white box out loud.", this::startRecording);
        else if (needFace) startFace();
        else leave();
    }

    Runnable next;

    void speak(String s, Runnable then) {
        if (!front) return;                            // onRestart goes on from here
        if (ear != null) ear.hold = true;
        next = then;
        // many phones never say "done speaking": carry on anyway after the words should be over
        final Runnable mine = then;
        h.postDelayed(() -> { if (next == mine) spoken(); }, ttsOk ? 1500 + s.length() * 75L : 300);
        if (!ttsOk) return;
        Bundle p = new Bundle();
        p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
        tts.speak(s, TextToSpeech.QUEUE_FLUSH, p, "e");
    }

    void spoken() {
        Runnable r = next;
        next = null;
        if (r != null && !left && front) h.postDelayed(r, 400);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        if (faceStep) openCam(); else if (needVoice && next == null) startRecording();
    }

    void startRecording() {
        if (left || faceStep || !front || making || !needVoice) return;
        if (!has(Manifest.permission.RECORD_AUDIO)) { statusV.setText("JARVIS needs the microphone to learn your voice."); return; }
        if (ear == null) { ear = new Ear(this, this); ear.endSilenceMs = 1000; ear.start(); }
        ear.hold = false;
        recording = true;
        statusV.setText("● Speak now");
    }

    @Override public void level(float v) { if (!faceStep) level.level = v; }
    @Override public void speechStarted() { h.post(() -> { if (recording) statusV.setText("● Listening…"); }); }

    @Override public void sentence(short[] pcm, int len) {
        int talk = VoicePrint.talk(pcm, len)[2];
        h.post(() -> {
            if (!recording || left) return;
            if (talk < Math.min(1100, 260 + SENTENCES[at].length() * 22)) {       // a word is missing, or it was only a noise
                statusV.setText("That was too short or too quiet. Please read the whole sentence.");
                return;
            }
            clips.add(pcm);
            at++;
            if (at < SENTENCES.length) { show(); statusV.setText("✓ Got it. Next one."); return; }
            recording = false;
            ear.hold = true;
            makeVoice();
        });
    }

    void makeVoice() {
        making = true;
        statusV.setText("Making your voice print…");
        new Thread(() -> {
            VoicePrint.Model m = VoicePrint.enroll(this, clips);
            boolean ok = m != null && VoiceGate.save(this, m);
            h.post(() -> {
                making = false;
                if (left) return;
                clips.clear();
                if (!ok) {
                    at = 0; show();
                    statusV.setText("The sentences did not sound like one clear voice. Let's try again in a quieter place.");
                    speak("I couldn't hear you clearly. Let's try once more, in a quiet place.", this::startRecording);
                    return;
                }
                needVoice = false;
                if (ear != null) { ear.stop(); ear = null; }
                if (needFace) speak("I know your voice now. Next, your face.", this::startFace); else finished();
            });
        }).start();
    }

    /* ---------------- step 2: the face ---------------- */
    static final String[] LOOK = {"Look straight at the phone", "Turn your head a little to one side", "Now a little to the other side"};

    void showFace() {
        faceStep = true;
        titleV.setText("Show me your face");
        infoV.setText("Hold the phone in front of you, in good light. I use your face only when I am not sure about your voice. "
                + "No picture is saved, only numbers, on this phone.");
        faceV.setVisibility(View.VISIBLE);
        level.color = Brain.color(this);
        look();
    }

    void look() {
        stepV.setText("Face " + (phase + 1) + " of 3");
        sentenceV.setText(LOOK[phase]);
    }

    void startFace() {
        if (left || !front || faceStep) return;
        showFace();
        WindowManager.LayoutParams w = getWindow().getAttributes();
        w.screenBrightness = 1f;                      // the screen lights the face
        getWindow().setAttributes(w);
        speak("Look straight at the phone.", null);
        openCam();
    }

    void openCam() {
        if (left || cam != null || !front || !faceStep) return;
        if (!has(Manifest.permission.CAMERA)) { statusV.setText("JARVIS needs the camera to see your face."); return; }
        statusV.setText("Looking for you…");
        phaseAt = System.currentTimeMillis();
        cam = new FaceCam(this, this);
        cam.start();
    }

    @Override public void failed(String why) {
        VoiceGate.log(this, "face setup: " + why);
        h.post(() -> { if (left) return; if (cam != null) { cam.stop(); cam = null; } statusV.setText("I can't use the front camera (" + why + ")."); h.postDelayed(this::openCam, 3000); });
    }

    /** one picture from the camera (camera thread) */
    @Override public void frame(Bitmap pic) {
        if (left || !faceStep) return;
        String say = null;
        boolean took = false;
        try {
            FaceNet.Face f = FaceNet.detect(this, pic);
            long now = System.currentTimeMillis();
            if (f == null) say = "I can't see a face. Hold the phone in front of you.";
            else if (f.w < pic.getWidth() * 0.22f) say = "Come a little closer.";
            else if (FaceNet.light(pic, f) < 45) say = "It is too dark. Please find more light.";
            else {
                float t = f.turn();
                boolean right = phase == 0 ? Math.abs(t) < 0.18f : phase == 1 ? Math.abs(t) > 0.20f : t * side < 0 && Math.abs(t) > 0.20f;
                if (!right) {
                    say = phase == 0 ? "Look straight at the phone." : "A little more to the side…";
                    if (phase > 0 && now - phaseAt > 15000) { h.post(this::nextPhase); return; }      // cannot turn: straight pictures are enough
                } else if (now - lastPic > 350) {
                    float[] e = FaceNet.embed(this, pic, f);
                    if (faces.size() >= 2 && FaceGate.score(faces, e) < 0.40f) say = "Only one person please, the owner.";
                    else {
                        lastPic = now; took = true;
                        if (phase == 1 && inPhase == 0) side = t;
                        h.post(() -> {
                            if (left) return;
                            faces.add(e); inPhase++;
                            level.level = Math.min(1f, faces.size() / (float) (STRAIGHT + 2 * SIDE));
                            statusV.setText("✓ Good, hold still…");
                            if (inPhase >= (phase == 0 ? STRAIGHT : SIDE)) nextPhase();
                        });
                    }
                }
            }
        } catch (Throwable e) { VoiceGate.log(this, "face setup error: " + e); say = "Something went wrong with the face check."; }
        Matrix m = new Matrix();
        m.setScale(-1, 1);                            // like a mirror
        Bitmap mir = Bitmap.createBitmap(pic, 0, 0, pic.getWidth(), pic.getHeight(), m, false);
        final String fs = took ? null : say;
        h.post(() -> { if (left || !faceStep) return; faceV.setImageBitmap(mir); if (fs != null) statusV.setText(fs); });
        if (faces.size() > 0 && phase == 0 && System.currentTimeMillis() - phaseAt > 40000 && System.currentTimeMillis() - lastPic > 20000) h.post(() -> { faces.clear(); inPhase = 0; phaseAt = System.currentTimeMillis(); });
    }

    void nextPhase() {
        if (left || !faceStep) return;
        if (phase >= 2) { doneFace(); return; }
        phase++; inPhase = 0; phaseAt = System.currentTimeMillis();
        look();
        statusV.setText("");
        speak(LOOK[phase] + ".", null);
    }

    void doneFace() {
        faceStep = false;
        if (cam != null) { cam.stop(); cam = null; }
        boolean ok = FaceGate.save(this, new ArrayList<>(faces));
        if (!ok) { statusV.setText("I could not save your face print."); return; }
        needFace = false;
        finished();
    }

    void finished() {
        VoiceGate.prefs(this).edit().remove("setupLater").apply();
        laterV.setVisibility(View.GONE);
        faceV.setVisibility(View.GONE);
        stepV.setText("");
        titleV.setText("I know you now");
        infoV.setText("I obey only your voice.");
        sentenceV.setText("✓ Done");
        statusV.setText("Say “guest mode on” to let others talk to me, and “guest mode off” to listen only to you again.");
        speak("Done. I know you now, and I will listen only to you. Say guest mode on, when others may talk to me.", this::leave);
    }

    void leave() {
        if (left) return;
        left = true;
        if (ear != null) ear.stop();
        if (cam != null) cam.stop();
        WakeService.quietUntil = System.currentTimeMillis() + 1500;
        if (getIntent().getBooleanExtra("thenPanel", true))
            try { startActivity(new Intent(this, AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { }
        finish();
    }

    /** another app came to the front: let go of the microphone and the camera, and start this step again on return */
    @Override protected void onStop() {
        super.onStop();
        if (left) return;
        front = false;
        next = null;
        try { tts.stop(); } catch (Exception e) { }
        recording = false;
        if (ear != null) { ear.stop(); ear = null; }
        if (cam != null) { cam.stop(); cam = null; }
        WakeService.quietUntil = System.currentTimeMillis() + 1500;
    }

    @Override protected void onRestart() {
        super.onRestart();
        front = true;
        if (left) return;
        SessionService.end(this);
        WakeService.quietUntil = System.currentTimeMillis() + 10 * 60000L;
        WakeService.holdNow();
        if (faceStep) h.postDelayed(this::openCam, 500);
        else if (needVoice) h.postDelayed(this::startRecording, 800);      // waits if the print is being made just now
        else if (needFace) h.postDelayed(this::startFace, 500);
        else leave();
    }

    /** asked for again while already open: one setup screen only */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        String a = getIntent().getStringExtra("redo"), b = i.getStringExtra("redo");
        if (left || a == null ? b != null || left : !a.equals(b)) { setIntent(i); recreate(); }
    }

    @Override
    protected void onDestroy() {
        left = true;
        if (ear != null) ear.stop();
        if (cam != null) cam.stop();
        try { tts.shutdown(); } catch (Exception e) { }
        h.removeCallbacksAndMessages(null);
        WakeService.quietUntil = System.currentTimeMillis() + 1500;
        new Thread(FaceNet::unload).start();
        super.onDestroy();
    }

    /** a bar that grows with the voice (and fills up while the face is learnt) */
    static class Level extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        volatile float level = 0;
        float shown = 0;
        int color = 0xFF22E0FF;
        Level(android.content.Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            shown += (level - shown) * 0.3f;
            float w = getWidth(), hh = getHeight(), span = w * (0.05f + 0.95f * shown);
            p.setColor(0x22FFFFFF);
            cv.drawRoundRect(0, 0, w, hh, hh / 2, hh / 2, p);
            p.setColor(color);
            cv.drawRoundRect((w - span) / 2, 0, (w + span) / 2, hh, hh / 2, hh / 2, p);
            postInvalidateOnAnimation();
        }
    }
}
