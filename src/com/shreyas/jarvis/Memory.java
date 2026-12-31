package com.shreyas.jarvis;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ROUTER_V1, agent 5: what JARVIS remembers about the owner. A private database on the phone; nothing is uploaded as a whole.
 *  Only the few notes that fit a question go along with it to Gemini. Guests neither read nor write it. */
final class Memory extends SQLiteOpenHelper {
    private static Memory me;
    static volatile String lastPlace = "", lastPerson = "", lastAnswer = "";

    private static Memory trial;

    /** tests write into their own empty memory, never into the owner's */
    static synchronized Memory of(Context c) {
        if (Router.dry) return trial != null ? trial : (trial = new Memory(c.getApplicationContext(), "memory_test.db"));
        return me != null ? me : (me = new Memory(c.getApplicationContext(), "memory.db"));
    }

    private Memory(Context c, String name) { super(c, name, null, 1); }

    @Override public void onCreate(SQLiteDatabase d) {
        d.execSQL("create table facts(id integer primary key, text text unique, at integer)");
        d.execSQL("create table places(name text primary key, address text, at integer)");
        d.execSQL("create table turns(id integer primary key, you text, jarvis text, agent text, at integer)");
        d.execSQL("create table waiting(id integer primary key, question text, at integer)");
    }

    @Override public void onUpgrade(SQLiteDatabase d, int a, int b) { }

    static final Pattern SECRET = Pattern.compile("\\b(password|pass word|passcode|pin (code|number)|my pin|otp|cvv|card number|account number|aadhaa?r)\\b");
    static final String HOME = "home|house|office|work|college|school|gym|hostel|shop|tuition|city";

    /* ---------------- orders to the memory ---------------- */
    /** the answer when this sentence is for the memory, else null */
    Brain.Reply handle(Brain b, String l) {
        Matcher m;
        if (l.matches("(tell me more|more|go on|continue|read (me )?the rest|(and )?what else|more details?)") && !Speak.rest.isEmpty()) return new Brain.Reply(Speak.more());
        boolean mine = l.matches("(please |can you )?(remember|save|keep|store|note|note down)( that| this| it| the answer)( for me| please| down)?")
                || l.matches("(please )?(remember|note|note down|keep in mind|don't forget|do not forget)( that| this)? .{4,}") || l.matches("(what|who|do|forget|delete|clear|show|where|when|which).*\\b(remember|remembered|know about me|memory|memories)\\b.*")
                || statement(l) || l.matches("forget (about |that ).+");
        if (!mine) return b.byOwner ? ask(l) : null;
        if (!b.byOwner && statement(l)) return null;                          // a guest just talks
        if (!b.byOwner) return new Brain.Reply("Sorry, my memory is only for my owner.");
        if (SECRET.matcher(l).find() && !l.startsWith("forget")) return new Brain.Reply("I don't keep passwords or card numbers. A password app is safer.");
        if (l.matches("(please |can you )?(remember|save|keep|store|note|note down)( that| this| it| the answer)( for me| please| down)?")) {
            if (lastAnswer.isEmpty()) return new Brain.Reply("There is nothing to save yet.");
            fact(lastAnswer);
            return new Brain.Reply("Saved.");
        }
        if (l.matches("(delete|clear|forget) (all |everything )?(of )?(my |your |the |in )*(memory|memories|(that )?you (remember|know)( about me)?)")) {
            SQLiteDatabase d = getWritableDatabase();
            for (String t : new String[]{"facts", "places", "turns", "waiting", "lessons", "tries"}) try { d.delete(t, null, null); } catch (Exception e) { }
            lastPlace = lastPerson = lastAnswer = "";
            Brain.history.clear();
            return new Brain.Reply("Done. My memory of you is empty.");
        }
        if ((m = Pattern.compile("forget (?:about |that )(.+)").matcher(l)).matches()) {
            List<String> f = find(m.group(1), 1);
            if (f.isEmpty()) return new Brain.Reply("I had nothing saved about that.");
            getWritableDatabase().delete("facts", "text=?", new String[]{f.get(0)});
            return new Brain.Reply("Forgotten: " + f.get(0) + ".");
        }
        if (l.matches("(what|who|do|show|where|when|which).*")) {
            m = Pattern.compile(".*\\b(?:remember|know|memory|memories)(?: about)? (.+)").matcher(l);
            boolean all = !m.matches() || m.group(1).matches("(about )?(me|of me|so far|now)");
            List<String> f = all ? recent(6) : find(m.group(1), 3);
            return new Brain.Reply(f.isEmpty() ? all ? "I haven't saved anything about you yet. Say: remember that, and then the fact." : "I have nothing saved about that." : "I remember. " + Speak.brief(String.join(" ", said(f)), 4));
        }
        String x = l.replaceFirst("^(please )?(remember|note down|note|keep in mind|don't forget|do not forget)( that| this)? ", "").trim();
        if (x.matches("to .+")) return null;                                    // "remember to buy milk" is a reminder, not a fact
        if ((m = Pattern.compile("(?:my |the )?(" + HOME + ")(?:'s)? (?:address )?(?:is )(?:at |in |on |near )?(.{3,})").matcher(x)).matches()) {
            place(m.group(1), m.group(2));
            return new Brain.Reply("Got it. Your " + m.group(1) + " is " + m.group(2) + ".");
        }
        fact(x);
        return new Brain.Reply("Got it, I'll remember that.");
    }

    /** "I love filter coffee", "my birthday is 5 may": worth keeping without being asked to */
    static boolean statement(String l) {
        return l.matches("i (really |just )?(like|love|prefer|hate|don't like|do not like|am allergic to|'m allergic to) (?!you\\b|to |it\\b|this\\b|that\\b).{3,60}")
                || l.matches("i'm allergic to .+") || l.matches("my (birthday|anniversary|favou?rite [a-z ]+|" + HOME + "|car|bike|blood group|(mother|father|brother|sister|friend|teacher)'s? (name|birthday))( address)? is .{2,80}");
    }

    /** "what is my favourite colour", "where is my office": from the memory, or null when it does not know */
    private Brain.Reply ask(String l) {
        Matcher m = Pattern.compile("(?:what|what's|whats|where|where's|when|when's|which)(?: is| are)? my (.{3,50}?)(?: address)?").matcher(l);
        if (!m.matches()) return null;
        String x = m.group(1).trim(), a = address(x);
        if (!a.isEmpty()) return new Brain.Reply("Your " + x + " is " + a + ".");
        if (x.matches("(phone|battery|alarm|location|screen|next|ip|laptop).*")) return null;
        Set<String> want = words(x);
        for (String f : find(x, 3)) if (words(f).containsAll(want)) return new Brain.Reply(you(f) + ".");
        return null;
    }

    private static List<String> said(List<String> f) { List<String> o = new ArrayList<>(); for (String x : f) o.add(you(x) + "."); return o; }

    static String you(String f) {
        String s = " " + f + " ";
        s = s.replace(" my ", " your ").replace(" i am ", " you are ").replace(" i'm ", " you're ").replace(" i ", " you ").replace(" me ", " you ").trim();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /* ---------------- follow-ups ---------------- */
    /** "take me there" -> "navigate to mysore palace", "call her" -> "call amma" */
    String resolve(String l) {
        Matcher m;
        if (l.matches("(take me|navigate|drive me|drive|directions|show me the way|route|go)( to)? (there|that place|this place)( now| please)?") && !lastPlace.isEmpty()) return "navigate to " + lastPlace;
        if ((m = Pattern.compile("(?:take me|navigate|drive me|drive|directions|route|let's go|go)(?: to)?(?: my| the)? (" + HOME + ")(?: now| please)?").matcher(l)).matches()) {
            String a = address(m.group(1));
            if (!a.isEmpty()) return "navigate to " + a;
        }
        if ((m = Pattern.compile("(call|phone|ring|message|text|whatsapp|tell) (him|her|them)( .+)?").matcher(l)).matches() && !lastPerson.isEmpty())
            return m.group(1) + " " + lastPerson.toLowerCase(Locale.ROOT) + (m.group(3) == null ? "" : m.group(3));
        return l;
    }

    /** after a turn: which place and person was it about? */
    void learn(String l, String jarvis, String agent, boolean answer) {
        Matcher m = Pattern.compile("(?:navigate|directions|take me|route) (?:to )?(.+)").matcher(l);
        if (m.matches() && !m.group(1).matches("there|that place")) lastPlace = m.group(1);
        m = Pattern.compile("(?:call|phone|dial|ring|message|whatsapp|text|tell) (?:my )?([a-z][a-z]+(?: home| amma| appa)?)( .+)?").matcher(l);
        if (m.matches() && !m.group(1).matches("me|him|her|them|the|a|an|back|everyone")) lastPerson = m.group(1);
        String j = jarvis == null ? "" : jarvis;
        if (answer && j.length() > 12) lastAnswer = j;
        if (SECRET.matcher(l).find()) return;
        ContentValues v = new ContentValues();
        v.put("you", l); v.put("jarvis", j); v.put("agent", agent); v.put("at", System.currentTimeMillis());
        SQLiteDatabase d = getWritableDatabase();
        d.insert("turns", null, v);
        d.execSQL("delete from turns where id <= (select max(id) from turns) - 200");
    }

    /** the last talk goes on when it was less than half an hour ago */
    void restore() {
        if (!Brain.history.isEmpty()) return;
        try (Cursor q = getReadableDatabase().rawQuery("select you, jarvis from (select * from turns where at > ? order by id desc limit 4) order by id", new String[]{"" + (System.currentTimeMillis() - 1800000)})) {
            while (q.moveToNext()) Brain.history.add(new String[]{q.getString(0), q.getString(1)});
        }
    }

    /* ---------------- storing and finding ---------------- */
    void fact(String t) {
        ContentValues v = new ContentValues();
        v.put("text", t.length() > 600 ? t.substring(0, 600) : t); v.put("at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("facts", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    void place(String name, String address) {
        ContentValues v = new ContentValues();
        v.put("name", name.equals("house") ? "home" : name.equals("work") ? "office" : name); v.put("address", address); v.put("at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("places", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    String address(String name) {
        String n = name.equals("house") ? "home" : name.equals("work") ? "office" : name;
        try (Cursor q = getReadableDatabase().rawQuery("select address from places where name=?", new String[]{n})) { return q.moveToNext() ? q.getString(0) : ""; }
    }

    List<String> recent(int n) {
        List<String> l = new ArrayList<>();
        try (Cursor q = getReadableDatabase().rawQuery("select text from facts order by at desc limit " + n, null)) { while (q.moveToNext()) l.add(q.getString(0)); }
        try (Cursor q = getReadableDatabase().rawQuery("select name, address from places order by at desc limit 4", null)) { while (q.moveToNext()) l.add("my " + q.getString(0) + " is " + q.getString(1)); }
        return l;
    }

    private static final Set<String> SMALL = new HashSet<>(java.util.Arrays.asList("the a an is are was my me i you your to of in on at and or for it this that what when where who how do does did can will with about tell please jarvis have has be am im like love prefer".split(" ")));

    static Set<String> words(String s) {
        Set<String> w = new HashSet<>();
        for (String x : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{M}\\d]+")) if (x.length() > 1 && !SMALL.contains(x)) w.add(x.replaceAll("(?<=...)(ies)$", "y").replaceAll("(?<=...)s$", "").replace("colour", "color").replace("favourite", "favorite"));
        return w;
    }

    /** the facts that share most words with the sentence, best first */
    List<String> find(String s, int n) {
        Set<String> want = words(s);
        List<Object[]> hit = new ArrayList<>();
        try (Cursor q = getReadableDatabase().rawQuery("select text from facts order by at desc limit 2000", null)) {
            while (q.moveToNext()) {
                Set<String> f = words(q.getString(0));
                f.retainAll(want);
                if (!f.isEmpty()) hit.add(new Object[]{f.size(), q.getString(0)});
            }
        }
        hit.sort((x, y) -> (Integer) y[0] - (Integer) x[0]);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < hit.size() && i < n; i++) out.add((String) hit.get(i)[1]);
        return out;
    }

    /** the few lines that go along with a question */
    String context(String l) {
        Set<String> out = new java.util.LinkedHashSet<>(find(l, 4));
        for (String f : recent(12)) if (out.size() < 8 && statement(f)) out.add(f);
        if (l.matches(".*\\b(near|nearby|here|home|city|weather|area|around|traffic|far|distance)\\b.*")) for (String n : new String[]{"city", "home"}) if (!address(n).isEmpty()) out.add("my " + n + " is " + address(n));
        return out.isEmpty() ? "" : "What you remember about the owner (use it only when it helps): " + String.join("; ", out) + "\n";
    }

    /* ---------------- questions that wait for the internet ---------------- */
    void wait(String q) {
        ContentValues v = new ContentValues();
        v.put("question", q); v.put("at", System.currentTimeMillis());
        getWritableDatabase().insert("waiting", null, v);
        getWritableDatabase().execSQL("delete from waiting where id <= (select max(id) from waiting) - 5");
    }

    /** the newest waiting question (not older than a day), and it is no longer waiting */
    String waited() {
        String r = "";
        try (Cursor q = getReadableDatabase().rawQuery("select question from waiting where at > ? order by id desc limit 1", new String[]{"" + (System.currentTimeMillis() - 86400000L)})) { if (q.moveToNext()) r = q.getString(0); }
        getWritableDatabase().delete("waiting", null, null);
        return r;
    }

    boolean isWaiting() {
        try (Cursor q = getReadableDatabase().rawQuery("select 1 from waiting where at > ?", new String[]{"" + (System.currentTimeMillis() - 86400000L)})) { return q.moveToNext(); }
    }
}
