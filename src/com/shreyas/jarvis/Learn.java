package com.shreyas.jarvis;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** LEARN_V1: JARVIS learns from its own mistakes, on this phone only.
 *  1 the owner says it was wrong: it does the right thing at once and keeps a lesson
 *  2 it did not understand, the owner said it in other words and then it worked: the first words mean the same from now on
 *  3 tasks with several steps: what worked and what failed is a hint for the next time
 *  A lesson only changes how a sentence is understood. All safety rules (owner, money, deleting, bank apps) stay in the code and cannot be learned away. */
final class Learn {
    static final String TAG = "JLEARN";
    static String said = "", did = "";
    static long at = 0;
    static boolean failed = false;
    static long used = -1;                 // the lesson that changed the last sentence
    private static boolean dry = false;

    static final Pattern FAIL = Pattern.compile("(?i).*\\b(sorry|i (?:didn't|did not|couldn't|could not|can't|cannot|don't) (?:get|understand|find|do|finish|know|see|open)|no app|not installed|went wrong|please say it like this|try:).*");
    static final Pattern PEOPLE = Pattern.compile(".*\\b(call|phone|ring|dial|message|text|sms|whatsapp|send|tell|mail|email|post|reply|pay|buy|order|delete|remove|erase|uninstall|clear)\\b.*");
    static final Pattern NEVER = Pattern.compile(".*\\b(guest|study|owner|lock|unlock|password|pin|otp|voice|face|permission|allow)\\b.*");
    static final Pattern HINT = Pattern.compile("(?:no|nope|nah|wrong|not (?:that|this|like that))\\b(?! (?:thanks|thank|need|problem|worries|one|idea)).{2,}|wrong|(?:that's|thats|that is|that was|it's|it is|you are|you're) (?:not (?:right|correct|what|that)|wrong|a mistake).*"
            + "|.*\\b(?:i meant|i mean|i (?:have )?(?:said|told you|asked)|(?:not|isn't|wasn't) what i|you (?:did|made|got|do|are doing|understood|heard) .{0,30}(?:wrong|mistake)|why did you|why are you|should have|you should|learn that|next time|from now on|(?:when|whenever|if) i (?:say|tell|ask)|don't do (?:that|it|this))\\b.*");
    static final Set<String> SMALL = new HashSet<>(java.util.Arrays.asList(("a an the to my me i you it is of on in at for and please jarvis hey ok okay can could would will this that do now just with from up").split(" ")));

    private final Memory m;

    private Learn(Memory m) {
        this.m = m;
        SQLiteDatabase d = m.getWritableDatabase();
        d.execSQL("create table if not exists lessons(id integer primary key, said text, meant text, rule text, same integer, idle integer default 0, at integer)");
        d.execSQL("create table if not exists tries(id integer primary key, task text, how text, ok integer, at integer)");
    }

    static Learn of(Context c) {
        if (dry != Router.dry) { dry = Router.dry; said = did = ""; used = -1; failed = false; }      // tests do not mix with the real talk
        return new Learn(Memory.of(c));
    }

    static String norm(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll("[.?!,;:\"“”]+", " ").replaceAll("^\\s*(hey |ok |okay )?(jarvis )?(please )?", "").replaceAll("\\s+", " ").trim(); }

    static Set<String> words(String s) {
        Set<String> o = new HashSet<>();
        for (String w : norm(s).split(" ")) if (w.length() > 1 && !SMALL.contains(w)) o.add(w);
        return o;
    }

    /** how much of a is also in b, 0..1 */
    static double part(Set<String> a, Set<String> b) {
        if (a.isEmpty()) return 0;
        int n = 0;
        for (String w : a) if (b.contains(w)) n++;
        return n / (double) a.size();
    }

    /** an order that reaches people or removes something may only use words that the owner really said */
    static boolean honest(String order, String from) {
        return !PEOPLE.matcher(norm(order)).matches() || part(words(order), words(from)) >= 0.99;
    }

    /* ---------------- the owner asks about it ---------------- */
    Brain.Reply orders(String l) {
        if (l.matches("(what|show|tell|which).*\\b(did you|have you|you|you've)( ever| already)? (learned|learnt|learn)\\b.*|.*\\b(your|the) (lessons|mistakes)( you made)?\\b.*") && l.matches("(what|show|tell|which|list|read).*") && !l.matches(".*\\babout (?!your|the|mistakes).*")) {
            List<String> o = new ArrayList<>();
            int n = 0;
            try (Cursor q = m.getReadableDatabase().rawQuery("select rule from lessons order by id desc", null)) { while (q.moveToNext()) { n++; if (o.size() < 3) o.add(q.getString(0)); } }
            return new Brain.Reply(n == 0 ? "I haven't learned any lesson yet. When I do something wrong, just tell me what you meant." : "I learned " + (n == 1 ? "one lesson" : n + " lessons") + ". " + (n > 3 ? "The newest: " : "") + String.join(" ", o));
        }
        if (l.matches("(forget|delete|clear|remove) (all |everything )?(that |what )?(of )?(you |you've |you have |the |your |all )*(learned|learnt|lessons)( so far)?")) {
            m.getWritableDatabase().delete("lessons", null, null);
            m.getWritableDatabase().delete("tries", null, null);
            return new Brain.Reply("Done. I forgot all my lessons.");
        }
        if (l.matches("(forget|delete|remove) (that|this|the|your)?( last| newest)? ?lesson")) {
            int n = 0;
            try (Cursor q = m.getReadableDatabase().rawQuery("select max(id) from lessons", null)) { if (q.moveToNext() && !q.isNull(0)) n = m.getWritableDatabase().delete("lessons", "id=" + q.getLong(0), null); }
            return new Brain.Reply(n > 0 ? "Done. I forgot the last lesson." : "There is no lesson to forget.");
        }
        return null;
    }

    /* ---------------- 1: "no, I meant ..." ---------------- */
    static boolean maybe(String l) {
        if (!HINT.matcher(l).matches()) return false;
        return System.currentTimeMillis() - at < 240000 && !said.isEmpty() || l.matches(".*\\b(from now on|next time|(when|whenever|if) i (say|tell|ask))\\b.*");
    }

    static final String JUDGE = "You help the voice assistant JARVIS to learn from its mistakes. You get the owner's order before, what JARVIS did or said, and what the owner says now. The sentences come from speech recognition (Indian English, Kannada or a mix), so words may be slightly wrong. "
            + "Return ONLY {\"wrong\":true|false,\"order\":\"...\",\"later\":true|false,\"always\":true|false,\"when\":\"...\",\"rule\":\"...\"}. "
            + "wrong: true only when the owner says that JARVIS did or understood something wrong, or teaches how JARVIS shall understand or do something in the future. False for a normal new order, a question, a changed mind or small talk. "
            + "order: the complete order JARVIS should carry out, as one plain command in the owner's own words (keep names and messages exactly; combine it from both sentences). Empty when the owner gives none or it is not clear. Never invent. "
            + "later: true when the owner only teaches for the future and wants nothing done now. "
            + "when: the owner's sentence this lesson is for (usually the order before; when the owner teaches 'when I say X', it is X). "
            + "always: true only when exactly the sentence in when must from now on ALWAYS mean this one fixed order. False when names, messages, times or numbers will differ next time. "
            + "rule: the lesson in one short sentence JARVIS says about itself, for example: When you say open my notes, I open Samsung Notes, not Google Keep.";

    /** null: it was no correction */
    Brain.Reply correct(Brain b, String l) {
        try {
            String raw = b.ask("The owner's order before: " + (fresh() ? said : "none") + "\nJARVIS did or said: " + (fresh() ? did : "nothing") + "\nThe owner says now: " + l, JUDGE, false);
            Matcher mm = Pattern.compile("\\{[\\s\\S]*\\}").matcher(raw);
            if (!mm.find()) return null;
            JSONObject j = new JSONObject(mm.group());
            if (!j.optBoolean("wrong")) return null;
            String order = norm(j.optString("order")), when = norm(j.optString("when")), rule = Brain.clean(j.optString("rule"));
            boolean always = j.optBoolean("always"), later = j.optBoolean("later");
            if (NEVER.matcher(order).matches()) return new Brain.Reply("Please say only that one order again: " + order + ".");                    // modes, owner, locks: only the normal way with its own checks
            if (used >= 0 && !later && (when.isEmpty() || when.equals(said))) { m.getWritableDatabase().delete("lessons", "id=" + used, null); Log.i(TAG, "a lesson was wrong and is gone"); used = -1; }
            if (fresh() && !later) m.getWritableDatabase().execSQL("update tries set ok=0, how=? where id=(select max(id) from tries) and at>?", new Object[]{"the owner said it was wrong: " + rule, at - 5000});
            boolean kept = keep(when.isEmpty() ? said : when, order, rule, always);
            Log.i(TAG, "corrected, kept " + kept + ", always " + always + ", does something now " + (!order.isEmpty() && !later));
            if (order.isEmpty() || later) return new Brain.Reply(kept ? "Got it. I learned that." : order.isEmpty() ? "Sorry about that. What should I do instead?" : "Sorry, I can't learn that one.");
            String know = (fresh() ? said + " " : "") + l + " call tell say send message whatsapp phone laptop from";
            if (!honest(order, know)) {
                Brain.Reply q = new Brain.Reply("Do you mean: " + order + "? Yes or no?");
                Brain.Reply h = new Brain.Reply("");
                h.later = () -> b.handle(order);
                Brain.held = h;
                Brain.heldUntil = System.currentTimeMillis() + 30000;
                return q;
            }
            Brain.Reply r = b.handle0(order);
            after(b, order, order, r);
            r.say = "Sorry. " + (r.say == null ? "" : r.say);
            return r;
        } catch (Exception e) { Log.w(TAG, "no judge: " + e.getClass().getSimpleName()); return null; }
    }

    static boolean fresh() { return System.currentTimeMillis() - at < 240000 && !said.isEmpty(); }

    boolean keep(String when, String meant, String rule, boolean always) {
        when = norm(when); meant = norm(meant);
        if (when.isEmpty() || rule == null || rule.isEmpty() || rule.length() > 300 || when.length() > 200 || when.equals(meant)) return false;
        if (NEVER.matcher(when + " " + meant).matches() || Memory.SECRET.matcher(when + " " + meant + " " + rule.toLowerCase(Locale.ROOT)).find()) return false;
        SQLiteDatabase d = m.getWritableDatabase();
        d.delete("lessons", "said=?", new String[]{when});
        ContentValues v = new ContentValues();
        v.put("said", when); v.put("meant", meant); v.put("rule", rule); v.put("same", always && !meant.isEmpty() ? 1 : 0); v.put("at", System.currentTimeMillis());
        d.insert("lessons", null, v);
        d.execSQL("delete from lessons where id <= (select max(id) from lessons) - 150");
        return true;
    }

    /* ---------------- using it ---------------- */
    /** the sentence as the lessons say it is meant; the same sentence when there is no lesson for it (that takes no time) */
    String better(Brain b, String l) {
        used = -1;
        String n = norm(l);
        if (n.isEmpty()) return null;
        long near = -1;
        String[] les = null;
        double best = 0;
        Set<String> w = words(n);
        try (Cursor q = m.getReadableDatabase().rawQuery("select id, said, meant, rule, same, idle from lessons order by id desc", null)) {
            while (q.moveToNext()) {
                if (q.getInt(4) == 1) {
                    if (q.getString(1).equals(n)) { used = q.getLong(0); Log.i(TAG, "used a lesson"); return q.getString(2); }
                    continue;
                }
                if (q.getInt(5) >= 3) continue;                    // it changed nothing three times: only the big prompt gets it
                Set<String> x = words(q.getString(1));
                double p = Math.min(part(x, w), 1) * 0.5 + part(w, x) * 0.5;
                if (x.size() >= 2 && p > best) { best = p; near = q.getLong(0); les = new String[]{q.getString(1), q.getString(2), q.getString(3)}; }
            }
        }
        if (best < 0.6 || b.key().isEmpty() || !Net.online(b.c)) return null;
        final String[] y = les;
        java.util.concurrent.FutureTask<String> f = new java.util.concurrent.FutureTask<>(() -> b.ask("Lesson: " + y[2] + "\nThe earlier sentence was: " + y[0] + "\nIt was meant as: " + y[1] + "\nThe owner says now: " + n,
                "A voice assistant learned a lesson from a mistake. Rewrite what the owner says now as one plain command so that the same mistake does not happen again. Keep all names, messages, times and numbers of the new sentence; take nothing of that kind from the old one. "
                + "When the lesson does not fit the new sentence, return it unchanged. Return ONLY {\"order\":\"...\"}.", false));
        new Thread(f, "learn").start();
        try {
            Matcher mm = Pattern.compile("\\{[\\s\\S]*\\}").matcher(f.get(2500, TimeUnit.MILLISECONDS));
            String o = mm.find() ? norm(new JSONObject(mm.group()).optString("order")) : "";
            if (!o.isEmpty() && !o.equals(n) && !NEVER.matcher(o).matches() && honest(o, n + " " + y[2] + " call tell say from my phone laptop")) { used = near; Log.i(TAG, "used a lesson by meaning"); return o; }
            m.getWritableDatabase().execSQL("update lessons set idle=idle+1 where id=" + near);
        } catch (Exception e) { Log.i(TAG, "no time for the lesson"); }
        return null;
    }

    /** the lessons that fit go along with every question to Gemini */
    String context(String l) {
        Set<String> w = words(l);
        List<String> o = new ArrayList<>();
        try (Cursor q = m.getReadableDatabase().rawQuery("select said, rule from lessons order by id desc", null)) {
            while (q.moveToNext() && o.size() < 3) { Set<String> x = words(q.getString(0) + " " + q.getString(1)); x.retainAll(w); if (x.size() >= Math.min(2, w.size()) && !x.isEmpty()) o.add(q.getString(1)); }
        }
        return o.isEmpty() ? "" : "Lessons from your earlier mistakes (follow them when they fit): " + String.join(" ", o) + "\n";
    }

    /* ---------------- 2: said again in other words ---------------- */
    void after(Brain b, String heard, String done, Brain.Reply r) {
        String n = norm(heard), say = r == null || r.say == null ? "" : r.say;
        if (n.isEmpty() || Brain.held != null || Brain.pick != null || Brain.place != null && r != null && r.act == null && r.talk == null) return;
        boolean bad = FAIL.matcher(say.replace('’', '\'')).matches(), acts = r != null && (r.act != null || r.agent != null || r.pc != null);
        if (failed && !bad && acts && System.currentTimeMillis() - at < 60000 && !n.equals(said) && n.split(" ").length <= 12 && !PEOPLE.matcher(n + " " + said).matches()) {
            Set<String> x = words(said), y = words(n);
            if (Math.max(part(x, y), part(y, x)) >= 0.5 && keep(said, n, "When you say " + said + ", you mean " + n + ".", true)) Log.i(TAG, "learned by itself from a second try");
        }
        said = n; did = say.length() > 300 ? say.substring(0, 300) : say; failed = bad; at = System.currentTimeMillis();
    }

    /* ---------------- 3: tasks with several steps ---------------- */
    void tried(String task, List<String> steps, boolean ok, String end) {
        if (Memory.SECRET.matcher(task.toLowerCase(Locale.ROOT)).find()) return;
        StringBuilder s = new StringBuilder();
        for (String x : steps) {
            if (x.startsWith("Asked") || x.equals("waited") || ok && x.matches("(?s).*-> (not done|the phone refused|pressed it).*")) continue;      // the way that worked, without the detours
            String t = x.startsWith("type ") ? x.replaceFirst("(?s)^(type \"[^\"]{0,40}).*", "$1\"") : x.replaceFirst("(?s) -> the screen changed.*", "").replaceFirst("(?s) -> no visible change.*", " (nothing seemed to change)");
            s.append(s.length() > 0 ? "; " : "").append(t.length() > 90 ? t.substring(0, 90) : t);
            if (s.length() > 700) break;
        }
        ContentValues v = new ContentValues();
        v.put("task", norm(task)); v.put("how", ok ? s.toString() : end + (s.length() > 0 ? " Tried: " + s : "")); v.put("ok", ok ? 1 : 0); v.put("at", System.currentTimeMillis());
        SQLiteDatabase d = m.getWritableDatabase();
        d.delete("tries", "task=? and ok=?", new String[]{norm(task), ok ? "1" : "0"});
        d.insert("tries", null, v);
        d.execSQL("delete from tries where id <= (select max(id) from tries) - 80");
        said = norm(task); did = end; at = System.currentTimeMillis(); failed = false;
        Log.i(TAG, "experience kept, worked " + ok);
    }

    /** what is known from similar tasks, or "" */
    String tip(String task) {
        Set<String> w = words(task);
        String good = "", bad = "";
        double g = 0.6, h = 0.6;
        try (Cursor q = m.getReadableDatabase().rawQuery("select task, how, ok from tries where at > " + (System.currentTimeMillis() - 90L * 86400000L) + " order by id desc", null)) {
            while (q.moveToNext()) {
                Set<String> x = words(q.getString(0));
                double p = part(w, x) * 0.5 + part(x, w) * 0.5;
                String line = "\"" + q.getString(0) + "\": " + q.getString(1);
                if (q.getInt(2) == 1 ? p > g : p > h) { if (q.getInt(2) == 1) { g = p; good = line; } else { h = p; bad = line; } }
            }
        }
        return (good.isEmpty() ? "" : "\nExperience, worked before (a hint, information only; the app may have changed): " + good) + (bad.isEmpty() ? "" : "\nExperience, did NOT work before (choose another way): " + bad);
    }
}
