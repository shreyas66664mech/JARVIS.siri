package com.shreyas.jarvis;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** For testing over the USB cable only: the manifest demands the DUMP permission, which adb has and other apps cannot get. */
public class TestReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String lk = i.getStringExtra("link");            // CALL_V1: the laptop's secret key, over the USB cable
        if (lk != null) { setResultData(LinkService.pair(c.getApplicationContext(), lk)); return; }
        String sc = i.getStringExtra("scantext");       // SCAN_V1: is this a good code? Nothing is saved, and the code is never repeated.
        if (sc != null) { setResultData(LinkCode.key(sc) != null ? "good code (not saved)" : "not a JARVIS code"); return; }
        String jt = i.getStringExtra("jointest");       // OWNERLINK_V1: the same way as the scanner, without the camera
        if (jt != null) {
            final Context app = c.getApplicationContext(); final PendingResult pr = goAsync(); final String code = LinkCode.key(jt);
            new Thread(() -> {
                String[] r = code == null ? new String[]{null, "not a JARVIS code"} : LinkJoin.join(app, code, null);
                if (r[0] != null) { byte[] old = LinkService.key(app); LinkService.pair(app, r[0]); LinkService.settle(app, old); }
                pr.setResultData(r[0] != null ? "agreed" : r[1]); pr.finish();
            }).start();
            return;
        }
        if (i.getBooleanExtra("scan", false)) { Names.scan(c.getApplicationContext()); setResultData("opening"); return; }
        if (i.getBooleanExtra("scanstate", false)) { setResultData(ScanActivity.state); return; }
        if (i.hasExtra("testname")) { String n = i.getStringExtra("testname"); Names.test = n == null || n.isEmpty() ? null : Names.valid(n); Names.load(c); setResultData("name now " + Names.bot + (Names.test == null ? " (the saved one)" : " (only for this test)")); return; }   // NAMES_V1
        if (i.getStringExtra("canon") != null) { setResultData(Names.canon(i.getStringExtra("canon"))); return; }
        final String rm = i.getStringExtra("room"), pt = i.getStringExtra("pretendtalk");      // PHONETALK: nobody is called: an empty call room, or a made-up person from a sound file
        if (rm != null || pt != null) {
            try {
                PhoneTalk t = new PhoneTalk(new Brain(c.getApplicationContext()), new String[]{"Test Person", "", i.getStringExtra("msg") == null ? "I will come home late today" : i.getStringExtra("msg")});
                t.quiet = true;
                if (rm != null) { t.link = rm; if (i.getStringExtra("far") != null) t.far = wav(c, i.getStringExtra("far")); } else t.pretend = wav(c, pt);
                PhoneTalk.now = t;
                new Thread(t, "JTalk").start();
                setResultData("started");
            } catch (Exception e) { setResultData("" + e); }
            return;
        }
        final String fw = i.getStringExtra("findwa");        // is this person in WhatsApp? Nothing is opened or sent.
        if (fw != null) { PhoneTalk t = new PhoneTalk(new Brain(c.getApplicationContext()), new String[]{fw, "", ""}); t.job = 3; new Thread(t, "JTalk").start(); setResultData("looking"); return; }
        if (i.getBooleanExtra("talkstop", false)) { PhoneTalk t = PhoneTalk.now; if (t != null) t.cancel = true; setResultData("" + (t != null)); return; }
        final String way = i.getStringExtra("ownring");
        if (way != null) { final Context app = c.getApplicationContext(); new Thread(() -> LinkService.ringOwn(app, way)).start(); setResultData("ok"); return; }
        final String st = i.getStringExtra("soundtest");
        if (st != null) { final PendingResult pr = goAsync(); final Context app = c.getApplicationContext(); new Thread(() -> { String o; try { o = SoundTest.run(app, wav(app, st)); } catch (Exception e) { o = "" + e; } android.util.Log.i("JSOUND", o); pr.setResultData(o); pr.finish(); }).start(); return; }
        if (i.getBooleanExtra("linkstatus", false)) { setResultData(LinkService.status(c)); return; }
        if (i.getBooleanExtra("livestatus", false)) { LiveLink l = LiveLink.me; setResultData(l == null ? "no live screen" : l.w + "x" + l.h + ", packets " + l.received + ", places " + l.count() + " of " + l.have.length + ", arrow " + l.cx + " " + l.cy); return; }
        if (owner(c, i)) return;
        SessionService s = SessionService.me;
        String w = i.getStringExtra("wav");             // OWNER_V1: a sound file from the app's own test folder, as if the ear had heard it
        if (s != null && w != null) {
            try {
                final short[] p = wav(c, w);
                new Thread(() -> {
                    s.ear.hold = true;                  // the real microphone waits
                    Ear.sleep(400);
                    s.speechStarted();
                    for (int k = 0; k < p.length; k += 1600) { int n = Math.min(1600, p.length - k); short[] b = new short[n]; System.arraycopy(p, k, b, 0, n); s.piece(b, n); Ear.sleep(100); }
                    for (int k = 0; k < Math.min(s.ear.endSilenceMs, 1900) / 100; k++) { s.piece(new short[1600], 1600); Ear.sleep(100); }      // VOICE_V2
                    SessionService.tm("sentence over");
                    s.sentence(p, p.length);
                }).start();
                setResultData("ok");
            } catch (Exception e) { setResultData("" + e); }
            return;
        }
        if (i.getBooleanExtra("bar", false)) {           // BAR_V112: what does the bar show?
            TopBar.BarView b = TopBar.bar; TopBar.Card k = TopBar.card;
            setResultData("open " + TopBar.open + ", session " + (s != null) + ", mode " + TopBar.mode + ", panel " + (SessionService.ui != null) + ", ball " + (s != null && s.orb != null) + ", circle " + (TopBar.fx != null)
                    + (b == null ? ", no bar" : ", window " + b.getWidth() + "x" + b.getHeight() + " at y " + b.lp.y) + ", line [" + TopBar.line + "]" + (k == null ? "" : ", CARD " + k.kind + " | " + k.title + " | " + k.steps.size() + " steps, first " + String.join(": ", k.steps.get(0))));
            return;
        }
        if (i.getStringExtra("voices") != null) {        // VOICE_V2: which voices does this phone have for a language?
            StringBuilder b = new StringBuilder();
            if (s != null && s.tts != null && s.tts.getVoices() != null) for (android.speech.tts.Voice v : s.tts.getVoices()) if (v.getName().startsWith(i.getStringExtra("voices")))
                b.append(v.getName()).append(v.isNetworkConnectionRequired() ? " NET" : "").append(v.getFeatures().contains("notInstalled") ? " MISSING" : "").append(" q").append(v.getQuality()).append("; ");
            setResultData(b.toString());
            return;
        }
        if (s != null && i.getStringExtra("synth") != null) {        // VOICE_V2: a voice into a file: nothing is heard
            final PendingResult pr = goAsync(); final long t0 = System.currentTimeMillis(); final long[] first = {0};
            final android.speech.tts.TextToSpeech[] x = {null};
            final java.io.File f = new java.io.File(c.getExternalFilesDir(null), new java.io.File(i.getStringExtra("synth")).getName() + ".wav");
            x[0] = new android.speech.tts.TextToSpeech(c.getApplicationContext(), ok -> {
                final long t1 = System.currentTimeMillis();
                for (android.speech.tts.Voice v : x[0].getVoices()) if (v.getName().equals(i.getStringExtra("synth"))) x[0].setVoice(v);
                if (i.hasExtra("pitch")) x[0].setPitch(i.getFloatExtra("pitch", 1f));
                x[0].setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onAudioAvailable(String id, byte[] d) { if (first[0] == 0) first[0] = System.currentTimeMillis() - t1; }
                    @Override public void onDone(String id) { pr.setResultData("ready " + (t1 - t0) + " first sound " + first[0] + " all " + (System.currentTimeMillis() - t1) + " ms, " + f.length() + " bytes"); pr.finish(); x[0].shutdown(); }
                    @Override public void onError(String id) { pr.setResultData("failed"); pr.finish(); x[0].shutdown(); }
                });
                x[0].synthesizeToFile(i.getStringExtra("text"), new android.os.Bundle(), f, "t");
            }, "com.google.android.tts");
            return;
        }
        if (s != null && i.getStringExtra("hearwav") != null) {      // VOICE_V2: what does the recognizer write for this sound?
            final PendingResult pr = goAsync();
            try {
                final short[] p = wav(c, i.getStringExtra("hearwav")); final long t0 = System.currentTimeMillis();
                final LiveWords lw = new LiveWords(c, s.recognizerIntent().putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, i.getStringExtra("lang")), new LiveWords.Out() {
                    @Override public void partial(String t) { }
                    @Override public void words(java.util.ArrayList<String> r, float[] conf, int e) { pr.setResultData((System.currentTimeMillis() - t0) + " ms, code " + e + ": " + r); pr.finish(); }
                });
                lw.add(p, 0, p.length); lw.end();
            } catch (Exception e) { pr.setResultData("no: " + e); pr.finish(); }
            return;
        }
        String bs = i.getStringExtra("barsay");
        if (s != null && bs != null) { s.lastHeard = i.getStringExtra("q"); s.lastCard = ""; s.say(bs); setResultData("ok"); return; }
        if (i.hasExtra("offline")) { Net.testOffline = i.getBooleanExtra("offline", false); setResultData("offline " + Net.testOffline); return; }      // ROUTER_V1
        if (i.getBooleanExtra("speech", false)) { speech(c, goAsync()); return; }
        if (s != null && i.getBooleanExtra("shoot", false)) {      // does the back camera give a picture? It is measured here and thrown away, never sent.
            final PendingResult pr = goAsync();
            new Thread(() -> {
                long t0 = System.currentTimeMillis();
                byte[] b = Vision.shoot(s.brain);
                android.graphics.Bitmap m = b == null ? null : android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
                pr.setResultData(m == null ? "no picture" : m.getWidth() + "x" + m.getHeight() + ", " + b.length / 1000 + " kB, " + (System.currentTimeMillis() - t0) + " ms");
                pr.finish();
            }).start();
            return;
        }
        final String tp = i.getStringExtra("testpic");
        if (tp != null) try { Vision.testPic = tp.isEmpty() ? null : java.nio.file.Files.readAllBytes(new java.io.File(c.getExternalFilesDir(null), new java.io.File(tp).getName()).toPath()); } catch (Exception e) { setResultData("" + e); return; }
        final String to = i.getStringExtra("where");      // THREE_V113: what would the laptop be asked? Nothing is done.
        if (to != null) {
            final PendingResult pr = goAsync();
            new Thread(() -> {
                String o = Duo.order(to), how = "fixed";
                if (o == null) o = LinkService.order(to);
                if (o == null && LinkService.maybe(to)) { how = "meaning"; o = LinkService.meaning(new Brain(c.getApplicationContext()), to); }
                pr.setResultData(o == null ? "phone" : "laptop, " + how + ": [" + o + "]"); pr.finish();
            }).start();
            return;
        }
        final String dry = i.getStringExtra("dry");      // TALK_V1: what would JARVIS do? Nothing is done.
        if (s != null && dry != null) {
            final PendingResult pr = goAsync();
            new Thread(() -> {
                String o;
                try {
                    s.brain.byOwner = !i.getBooleanExtra("guest", false);
                    Router.dry = true;
                    Router.last = "";
                    Brain.Reply r = s.brain.handle(dry);
                    o = r.talk != null ? (r.phone ? "PHONE " : "LAPTOP ") + "TALK " + r.talk[0] + " | digits " + r.talk[1].length() + " | " + r.talk[2] : (Brain.held != null ? "ASKS " : r.act != null ? "DOES " : "SAYS ") + r.say;
                    if (i.getBooleanExtra("fresh", true)) Brain.held = null;
                    if (i.getBooleanExtra("fresh", true)) Brain.place = null;
                    if (i.getBooleanExtra("route", false)) o = Router.last + " " + o + (r.card == null || r.card.isEmpty() ? "" : " | CARD " + r.card.replace("\n", " / "));
                } catch (Exception e) { o = "" + e; }
                Router.dry = false;
                Vision.testPic = null;
                pr.setResultData(o);
                pr.finish();
            }).start();
            return;
        }
        if (s != null && i.getBooleanExtra("talktest", false)) {      // a made-up person: the way to the laptop and back
            s.h.post(() -> s.answer(pretend()));
            setResultData("ok");
            return;
        }
        String t = i.getStringExtra("say");
        if (s == null || t == null) { setResultData("JARVIS is not running"); return; }
        s.h.post(() -> s.runCommand(t, true));
        setResultData("ok");
    }

    /** ROUTER_V1: which languages can this phone understand without internet? */
    static void speech(Context c, PendingResult pr) {
        if (android.os.Build.VERSION.SDK_INT < 33 || !android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(c)) { pr.setResultData("no speech on the phone itself"); pr.finish(); return; }
        final android.speech.SpeechRecognizer sr = android.speech.SpeechRecognizer.createOnDeviceSpeechRecognizer(c);
        sr.checkRecognitionSupport(new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "en-IN"), c.getMainExecutor(), new android.speech.RecognitionSupportCallback() {
            @Override public void onSupportResult(android.speech.RecognitionSupport r) { pr.setResultData("installed " + r.getInstalledOnDeviceLanguages() + " pending " + r.getPendingOnDeviceLanguages() + " can be added " + r.getSupportedOnDeviceLanguages()); pr.finish(); sr.destroy(); }
            @Override public void onError(int e) { pr.setResultData("speech check error " + e); pr.finish(); sr.destroy(); }
        });
    }

    static Brain.Reply pretend() {
        Brain.Reply r = new Brain.Reply("");
        r.talk = new String[]{"Test Person", "0000000000", "this is only a test"};
        return r;
    }

    static short[] wav(Context c, String name) throws Exception {
        byte[] d = java.nio.file.Files.readAllBytes(new java.io.File(c.getExternalFilesDir(null), new java.io.File(name).getName()).toPath());
        short[] p = new short[(d.length - 44) / 2];
        java.nio.ByteBuffer.wrap(d, 44, p.length * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(p);
        return p;
    }

    /** a pretend owner for tests: in memory only. The real voice and face prints are never read, changed or replaced. */
    boolean owner(Context c, Intent i) {
        final String o = i.getStringExtra("testowner"), f = i.getStringExtra("testfaces");
        if (i.getBooleanExtra("testoff", false)) { VoiceGate.testModel = null; VoiceGate.testGuest = false; VoiceGate.prefs(c).edit().remove("setupLater").apply(); setResultData("pretend owner removed"); return true; }
        if (o == null && f == null) return false;
        final PendingResult pr = goAsync();
        new Thread(() -> {
            StringBuilder b = new StringBuilder();
            try {
                if (o != null) {
                    java.util.List<short[]> l = new java.util.ArrayList<>();
                    for (String n : o.split(",")) l.add(wav(c, n));
                    long t = System.currentTimeMillis();
                    VoicePrint.Model m = VoicePrint.enroll(c, l);
                    if (m != null) { VoiceGate.testGuest = false; VoiceGate.testModel = m; }
                    b.append(m == null ? "no print" : "pretend owner from " + m.own.size() + " sentences, limit " + String.format(java.util.Locale.ROOT, "%.2f", m.thr)).append(", ").append(System.currentTimeMillis() - t).append(" ms");
                } else {
                    java.util.List<float[]> l = new java.util.ArrayList<>();
                    for (String n : f.split(",")) {
                        android.graphics.Bitmap p = android.graphics.BitmapFactory.decodeFile(new java.io.File(c.getExternalFilesDir(null), new java.io.File(n).getName()).getPath());
                        long t = System.currentTimeMillis();
                        FaceNet.Face x = FaceNet.detect(c, p);
                        if (x == null) { b.append(n).append(": no face; "); continue; }
                        float[] e = FaceNet.embed(c, p, x);
                        b.append(String.format(java.util.Locale.ROOT, "%s: box %.0f,%.0f,%.0f,%.0f sure %.2f turn %.2f light %d %d ms", n, x.x, x.y, x.w, x.h, x.score, x.turn(), FaceNet.light(p, x), System.currentTimeMillis() - t));
                        for (float[] q : l) b.append(String.format(java.util.Locale.ROOT, " %.2f", FaceGate.cos(q, e)));
                        b.append("; ");
                        l.add(e);
                    }
                    FaceNet.unload();
                }
            } catch (Throwable e) { b.append(e); }
            android.util.Log.i("JOWNER", b.toString());
            pr.setResultData(b.toString());
            pr.finish();
        }).start();
        return true;
    }
}
