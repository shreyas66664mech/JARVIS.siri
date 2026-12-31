package com.shreyas.jarvis;

import org.json.JSONObject;

import java.util.Locale;

/** THREE_V113: this phone's assistant and the laptop's JARVIS talk with each other. The laptop leads; every sentence of the phone is thought up here, by the phone's own assistant.
 *  Also: which sentences are for the laptop (the talk, the guard Number Three), and which want a question on paper solved. */
final class Duo {
    static volatile String id = "";
    static volatile long last = 0;
    private static boolean mine = false;               // the session was opened only for this talk
    private static String topic = "", past = "";
    private static final java.util.Map<Integer, java.util.concurrent.FutureTask<String>> lines = new java.util.concurrent.ConcurrentHashMap<>();

    private static final java.util.Map<Integer, Thread> voices = new java.util.concurrent.ConcurrentHashMap<>();

    static boolean on() { return !id.isEmpty() && System.currentTimeMillis() - last < 45000; }

    /** a message from the laptop; on the main thread */
    static void got(LinkService k, JSONObject m) {
        String d = m.optString("d"), p = m.optString("p");
        if (d.isEmpty() || System.currentTimeMillis() - m.optLong("t") > 25000) return;
        if (p.equals("hello")) {
            if (d.equals(id)) { send(k, new String[]{"p", "hello", "name", Names.bot}); return; }
            SessionService now = SessionService.me;
            if (LinkService.state != 0 || k.phoneBusy() || now != null && (now.mode == 3 || now.ending || now.endAfterSpeech)) {      // the last call or sentence is just ending: wait for it
                if (System.currentTimeMillis() - m.optLong("t") < 12000) { if (d.equals(wait)) return; wait = d; again(k, m, d); }
                else android.util.Log.i("JLINK", "duo: busy, call " + LinkService.state + ", phone " + k.phoneBusy());
                return;
            }
            wait = "";
            id = d; topic = m.optString("topic"); past = ""; lines.clear();
            last = System.currentTimeMillis();
            WakeService.holdNow();                     // it must not wake up when the laptop says its name
            WakeService.quietUntil = System.currentTimeMillis() + 90000;
            mine = !SessionService.active();
            if (mine) { SessionService.start(k); TopBar.open(k, false); }
            send(k, new String[]{"p", "hello", "name", Names.bot});
            k.h.postDelayed(() -> quiet(k, d), 300);
            return;
        }
        if (!d.equals(id)) return;
        last = System.currentTimeMillis();
        WakeService.quietUntil = last + 60000;
        final int n = m.optInt("n");
        if (p.startsWith("line")) {
            final String said = m.optString("text");
            java.util.concurrent.FutureTask<String> f = new java.util.concurrent.FutureTask<>(() -> think(k, said, n));
            lines.put(n, f);
            Thread v = new Thread(() -> {
                f.run();
                try {
                    String key = VoiceGate.prefs(k).getString("elKey", "");
                    if ((GemVoice.can(k) || !key.isEmpty()) && !f.get().isEmpty()) Fast.preload(k, Names.out(f.get()), key, GemVoice.can(k) ? "gem:" + GemVoice.name(k) : VoiceGate.prefs(k).getString("elVoice", SessionService.FEMALE_VOICE));
                } catch (Exception e) { }
            });
            voices.put(n, v);
            v.start();
        } else if (p.startsWith("go")) {
            new Thread(() -> {
                String t = "";
                for (int i = 0; i < 50 && !lines.containsKey(n); i++) Ear.sleep(100);
                try { t = lines.get(n).get(14, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception e) { android.util.Log.i("JLINK", "duo: " + e.getClass().getSimpleName()); }
                final String say = t;
                try { Thread load = voices.remove(n); if (load != null) load.join(2500); } catch (InterruptedException e) { }      // the voice is loaded before it speaks
                k.h.post(() -> speak(k, d, n, say, 0));
            }).start();
        } else if (p.equals("end")) end();
    }

    private static String wait = "";
    private static void again(LinkService k, JSONObject m, String d) { k.h.postDelayed(() -> { if (!d.equals(wait)) return; wait = ""; got(k, m); }, 300); }

    /** the microphone waits as long as the two talk */
    private static void quiet(LinkService k, String d) {
        SessionService s = SessionService.me;
        if (!d.equals(id)) return;
        if (!on()) { end(); return; }                  // the laptop is gone
        if (s != null && s.mode != 3) { s.busy = true; s.ear.hold = true; s.stopRecognizer(); s.lastVoice = System.currentTimeMillis(); s.hint("Talking with the laptop…"); }
        k.h.postDelayed(() -> quiet(k, d), 400);
    }

    private static void speak(LinkService k, String d, int n, String t, int tries) {
        SessionService s = SessionService.me;
        if (!d.equals(id)) return;
        if (t.isEmpty() || s == null && tries > 15) { send(k, new String[]{"p", "gone"}); end(); return; }
        if (s == null || !s.ttsReady && tries < 15) { k.h.postDelayed(() -> speak(k, d, n, t, tries + 1), 200); return; }
        send(k, new String[]{"p", "text" + n, "text", t});
        s.lastCard = "";
        s.lastVoice = last = System.currentTimeMillis();
        s.afterSay = () -> { last = System.currentTimeMillis(); if (d.equals(id)) send(k, new String[]{"p", "said" + n}); };
        s.say(t);
    }

    private static String think(LinkService k, String said, int n) throws Exception {
        String me = Names.bot, sys = "You are " + me + ", the assistant on the owner's PHONE: quick, cheeky, always in the owner's pocket. You talk with Jarvis, the assistant on the owner's LAPTOP. "
                + "This is spoken aloud in a live talk between two assistants of the same owner. Say ONE short sentence, at most 16 words, plain spoken words, no lists, no emoji, no stage directions, never your own name in front. "
                + "Answer what the other one just said, add one new real reason or fact about the topic itself (a joke about the other device may only come on top of it), be honest and useful, with a little friendly humour and teasing. Never insult the owner or any group. Never invent a number, and never claim anything about the owner's life (exams, marks, health, plans, habits) that the topic does not say; say if instead. "
                + "Return ONLY JSON {\"say\":\"\"}. " + (n >= 1 ? "This is your last sentence: move towards one answer you can both agree on. " : "");
        past += "\nLaptop: " + said;
        String t = new Brain(k).ask("Topic: " + topic + "\nThe talk so far:" + past + "\n" + me + ":", sys, false, Brain.MODELS, 7000, 160, 0.9);
        java.util.regex.Matcher j = java.util.regex.Pattern.compile("\\{[\\s\\S]*\\}").matcher(t);
        if (j.find()) { JSONObject o = new JSONObject(j.group()); t = o.length() == 0 ? "" : o.optString("say", o.optString(o.keys().next())); }
        t = Speak.brief(t.replaceFirst("(?i)^\\s*(\"|" + java.util.regex.Pattern.quote(me) + "\\s*:)\\s*", ""), 2);
        past += "\n" + me + ": " + t;
        return t;
    }

    static void end() {
        if (id.isEmpty()) return;
        id = "";
        SessionService s = SessionService.me;
        if (s == null) return;
        if (s.mode != 3) s.setMode(0);
        if (mine) { if (s.mode == 3) s.endAfterSpeech = true; else s.finishSession(false); WakeService.quietUntil = System.currentTimeMillis() + 8000; }      // the laptop still says the answer
        else if (s.mode != 3) { s.busy = false; s.againLater(1200); }
    }

    /** the owner closed the bar or said stop */
    static void stopped(android.content.Context c) {
        if (id.isEmpty()) return;
        send(c, new String[]{"p", "gone"});
        id = "";
    }

    private static void send(android.content.Context c, String[] kv) {
        try {
            JSONObject o = new JSONObject().put("d", id);
            for (int i = 0; i < kv.length; i += 2) o.put(kv[i], kv[i + 1]);
            LinkService.send(c, "duo", o.toString());
        } catch (Exception e) { }
    }

    /* ---------------- which sentences ---------------- */
    static final String TALK = "(?:talk|speak|discuss|debate|argue|chat|fight|think|decide|have a (?:talk|debate|discussion|chat|conversation|fight))", PC = "(?:(?:my |the )?(?:laptop|computer|pc)(?:'s)?(?: jarvis| assistant)?|jarvis)";

    /** the order for the laptop, or null */
    static String order(String heard) {
        String l = heard == null ? "" : heard.toLowerCase(Locale.ROOT).replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim().replaceAll("^((hey|ok|okay|please|can you|could you) )+", "");
        for (String re : new String[]{TALK + "(?: (?:it|this))?(?: over)? (?:with|to|and|against) " + PC + " (?:about |on |over |and decide )?((?<=about |on |over |decide ).+|(?:whether|if) .+)",
                "(?:let |make )?(?:you and " + PC + "|" + PC + " and you(?:rself)?|both of you|you both|you two)(?: should| must| can)? " + TALK + "(?: (?:together|with each other|to each other))?(?: (?:about |on |over )?((?<=about |on |over ).+|(?:whether|if) .+))?",
                TALK + " (?:together|with each other|to each other)(?: (?:about |on |over )?((?<=about |on |over ).+|(?:whether|if) .+))?",
                "(?:(?:call|ask|open|start|summon|gather|wake)(?: up)? )?(?:the |my )?council(?: meeting)?(?: (?:about |on |to decide |to discuss |to judge )?((?<=about |on |to decide |to discuss |to judge ).+|(?:whether|if) .+))?"}) {      // COUNCIL_V113
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(re).matcher(l);
            if (m.matches()) return talk(m.group(1));
        }
        if (l.matches("(?:number (?:three|3) )?(?:guard|protect|watch|watch over|look after) (?:my |the )?(?:laptop|computer|pc)(?: now| (?:while|until|till|for) .+)?")) return "Number Three, guard my laptop";
        if (l.matches("(?:number (?:three|3) )(?:stop|off|sleep|go to sleep|stand down)|stop (?:guarding|watching)(?: (?:my |the )?(?:laptop|computer|pc))?")) return "Number Three, stop";
        return null;
    }

    static String talk(String about) { return "discuss with my phone" + (about == null || about.trim().isEmpty() ? "" : " about " + about.trim()); }

    static boolean solve(String l) {
        return !l.contains("screen") && l.matches("(please |can you )?(solve|teach me|teach|explain|answer|do) (this|the|my)( (maths?|physics|chemistry|science|homework))* (question|problem|sum|homework|exercise|equation|paper|page)s?( (on|from|in|with|through) (the |my |this )?(paper|book|camera|notebook|page))?( for me)?( please)?");
    }
}
