package com.shreyas.jarvis;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** OWNER_V1: keeps the owner's voice print (inside the app only), decides "is this the owner?", and remembers guest mode.
 *  Guest mode off (normal): only the owner's voice is obeyed. Guest mode on: everybody is.
 *  Only the owner's voice can switch it, and it stays as it is until the owner changes it again. */
public final class VoiceGate {
    static VoicePrint.Model model;
    static boolean loaded = false;
    // for tests over the USB cable: a pretend owner, in memory only, the real voice print is not touched
    static volatile VoicePrint.Model testModel;
    static volatile boolean testGuest = false;
    private static volatile int guestNow = -1;

    static File file(Context c) { return new File(c.getFilesDir(), "voiceprint.txt"); }
    static android.content.SharedPreferences prefs(Context c) { return c.getSharedPreferences("jarvis", Context.MODE_PRIVATE); }

    static synchronized VoicePrint.Model model(Context c) {
        if (testModel != null) return testModel;
        if (!loaded) {
            loaded = true;
            try {
                File f = file(c);
                if (f.exists()) model = VoicePrint.Model.load(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            } catch (Exception e) { model = null; }
        }
        return model;
    }

    /** does JARVIS know its owner's voice? Until then it listens to everybody, so nobody is locked out. */
    static boolean enrolled(Context c) { return LiveWords.can() && model(c) != null; }     // phones before Android 13 cannot share the sound: no lock there

    /** the setup still has to be done (voice, or the face when there is a front camera) */
    static boolean setupNeeded(Context c) {
        if (testModel != null || !LiveWords.can()) return false;
        return !enrolled(c) || (!FaceGate.enrolled(c) && FaceCam.front(c) != null);
    }

    /** show the setup now? Not over the lock screen, and not for an hour after "Later". */
    static boolean setupNow(Context c) {
        android.app.KeyguardManager km = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return setupNeeded(c) && System.currentTimeMillis() > prefs(c).getLong("setupLater", 0) && (km == null || !km.isKeyguardLocked());
    }

    static synchronized boolean save(Context c, VoicePrint.Model m) {
        if (testModel != null) { testModel = m; log(c, "test voice print, limit " + m.thr); return true; }
        if (!write(c, m)) return false;
        model = m; loaded = true;
        log(c, String.format(java.util.Locale.ROOT, "new voice print from %d sentences, limit %.2f", m.own.size(), m.thr));
        return true;
    }

    private static boolean write(Context c, VoicePrint.Model m) {
        File t = new File(c.getFilesDir(), "voiceprint.new");
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(m.save().getBytes(StandardCharsets.UTF_8)); } catch (Exception e) { return false; }
        return t.renameTo(file(c));
    }

    /** the owner was recognized for sure: remember how the voice sounds today */
    static synchronized void learn(Context c, VoicePrint.Result r) {
        VoicePrint.Model m = model(c);
        if (m == null || r == null || r.emb == null || r.voiced < 700) return;
        m.learn(r.emb);
        if (testModel == null) write(c, m);
    }

    static synchronized void forget(Context c) {
        if (testModel != null) { testModel = null; return; }
        try { file(c).delete(); } catch (Exception e) { }
        model = null; loaded = true;
        guest(c, false);
        FaceGate.forget(c);
        prefs(c).edit().putLong("setupLater", System.currentTimeMillis() + 3600000L).apply();
        log(c, "voice and face print removed");
    }

    static boolean guest(Context c) {
        if (testModel != null) return testGuest;
        if (guestNow < 0) guestNow = prefs(c).getBoolean("guest", false) ? 1 : 0;
        return guestNow == 1;
    }

    static void guest(Context c, boolean on) {
        if (testModel != null) { testGuest = on; log(c, "test guest mode " + (on ? "on" : "off")); return; }
        guestNow = on ? 1 : 0;
        prefs(c).edit().putBoolean("guest", on).apply();
        log(c, "guest mode " + (on ? "on" : "off"));
    }

    /** the check. Returns null when there is no voice print. */
    static VoicePrint.Result check(Context c, short[] pcm, int len) {
        VoicePrint.Model m = model(c);
        if (m == null) return null;
        long t = System.currentTimeMillis();
        VoicePrint.Result r = VoicePrint.check(c, m, pcm, len);
        log(c, r + " (" + (System.currentTimeMillis() - t) + " ms)");
        return r;
    }

    /** a short diary of checks (scores only, never the sound or the words), newest at the end, kept small */
    static synchronized void log(Context c, String line) {
        android.util.Log.i("JOWNER", line);
        try {
            File f = new File(c.getFilesDir(), "voice_log.txt");
            if (f.length() > 40000) f.delete();
            try (FileOutputStream o = new FileOutputStream(f, true)) {
                o.write((new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) { }
    }
}
