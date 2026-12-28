package com.shreyas.jarvis;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** NAMES_V1: what JARVIS calls the owner, and what the owner calls JARVIS ("Hey Ultron").
 *  Everything heard goes through canon(): the chosen name becomes "Jarvis", so every order works the same with any name.
 *  Everything said or shown goes through out(): "Jarvis" becomes the chosen name. "Hey Jarvis" itself always works too. */
final class Names {
    static volatile String bot = "JARVIS";
    static volatile String test = null;               // tests over the cable: a name in memory only

    /* ---------------- saving ---------------- */
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("jarvis", Context.MODE_PRIVATE); }

    static void load(Context c) {
        String n = test != null ? test : valid(prefs(c).getString("botName", ""));
        bot = n == null ? "JARVIS" : n;
    }

    static String owner(Context c) { return prefs(c).getString("name", ""); }

    /** only the owner: with guest mode on, nobody changes a name by typing */
    static boolean locked(Context c) { return VoiceGate.enrolled(c) && VoiceGate.guest(c); }

    static void setBot(Context c, String n) {
        prefs(c).edit().putString("botName", n.equalsIgnoreCase("jarvis") ? "" : n).apply();
        test = null;
        load(c);
        tell(c);
        WakeService w = WakeService.me;
        if (w != null) w.h.post(w::note);
    }

    static void setOwner(Context c, String n) { prefs(c).edit().putString("name", n).apply(); tell(c); }

    /** the open dashboard shows the new names at once */
    static void tell(Context c) {
        MainActivity m = MainActivity.current;
        if (m != null) m.js("window.__ajNames&&__ajNames(" + org.json.JSONObject.quote(owner(c)) + "," + org.json.JSONObject.quote(bot) + ")");
    }

    /* ---------------- which names are possible ---------------- */
    private static final Set<String> SMALL = new HashSet<>(Arrays.asList(("a an the and or but if so of in on at to for from with by as is are was be am it its this that these those there here then than when while where what who why how which "
            + "i me my you your he she him her his we us our they them their yes no ok okay hey hi hello bye please thanks thank sorry not now later soon again back up down off over out in after before until once "
            + "open close stop start go come play pause call ring dial phone send message text tell say ask show read write set turn switch make get give take put search find look scroll tap click help cancel delete add remind reminder "
            + "alarm timer time date day night morning evening today tomorrow yesterday weather news music song video volume anytime asap urgently daily everyday whenever when there else screen camera laptop computer mobile whatsapp youtube google instagram android assistant "
            + "one two three four five six seven eight nine ten minute minutes hour hours second seconds something anything nothing everything someone name names good bad new old").split(" ")));

    /** the name as it is saved, or null when it cannot be a name */
    static String valid(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replaceAll("^[\"'“”‘’]+|[\"'“”‘’.!?,]+$", "").replaceAll("\\s+", " ").trim();
        if (s.length() < 2 || s.length() > 20 || !s.matches("[\\p{L}\\p{M}\\p{N}]+( [\\p{L}\\p{M}\\p{N}]+){0,2}") || !s.matches(".*\\p{L}.*")) return null;
        for (String w : s.toLowerCase(Locale.ROOT).split(" ")) if (SMALL.contains(w)) return null;
        return s;
    }

    static String nice(String s) {
        StringBuilder b = new StringBuilder();
        for (String w : s.split(" ")) b.append(b.length() > 0 ? " " : "").append(w.substring(0, 1).toUpperCase(Locale.ROOT)).append(w.substring(1));
        return b.toString();
    }

    static boolean custom() { return !bot.equalsIgnoreCase("jarvis"); }

    /* ---------------- hearing the name ---------------- */
    /** how a word sounds, roughly: "ultron", "altron", "ultran" and "ultra on" are all the same */
    static String sound(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]", "");
        if (!t.matches("[a-z0-9]+")) return t;
        return t.replace("ph", "f").replace("ck", "k").replace("x", "ks").replaceAll("[cq]", "k").replace("z", "s").replace("w", "v")
                .replaceAll("(?<=.)h", "").replaceAll("[aeiouy]+", "a").replaceAll("(.)\\1+", "$1");
    }

    static int far(String a, String b) {
        int[] p = new int[b.length() + 1];
        for (int j = 0; j < p.length; j++) p[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int d = p[0];
            p[0] = i;
            for (int j = 1; j < p.length; j++) { int k = p[j]; p[j] = Math.min(Math.min(p[j], p[j - 1]) + 1, d + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1)); d = k; }
        }
        return p[b.length()];
    }

    /** real words that would call JARVIS by mistake when they are said without "hey" */
    private static final Set<String> ALSO = new HashSet<>(Arrays.asList("friday monday sunday echo max nova sky boss computer buddy bro dear friend angel king queen tiger lion star sun moon mini lucky happy".split(" ")));

    static boolean same(String said, String name, boolean hey) {
        String a = said.toLowerCase(Locale.ROOT), n = name.toLowerCase(Locale.ROOT);
        if (a.replace(" ", "").equals(n.replace(" ", ""))) return hey || !ALSO.contains(n);
        String x = sound(a), y = sound(n);
        if (x.isEmpty()) return false;
        if (hey && x.equals(y) && far(a, n) <= 1) return true;      // Zoe, Zoey
        if (y.length() < (hey ? 3 : 5)) return false;
        return x.equals(y) || hey && y.length() >= 5 && x.charAt(0) == y.charAt(0) && far(x, y) <= 1;
    }

    /** how many of the words from this place on are the name; 0 = it is not there */
    static int here(String[] w, int at, boolean hey) {
        int n = bot.split(" ").length;
        for (int pass = 0; pass < (hey ? 2 : 1); pass++) for (int k : new int[]{n, n + 1, n - 1, n + 2}) {
            if (k < 1 || at + k > w.length) continue;
            StringBuilder b = new StringBuilder();
            for (int i = at; i < at + k; i++) b.append(b.length() > 0 ? " " : "").append(w[i].replaceAll("[^\\p{L}\\p{M}\\p{N}]", ""));
            String a = b.toString();
            if (pass == 1 ? same(a, bot, hey) : a.replace(" ", "").equalsIgnoreCase(bot.replace(" ", "")) ? same(a, bot, hey) : same(a, bot, hey) && sound(a).equals(sound(bot))) return k;
        }
        return 0;
    }

    private static final Pattern CALLS = Pattern.compile("(?i)(hey|hay|hi|hai|ok|okay|hello|a|eh)[,.!]*");
    private static final String ENDS = "(?i)(.*\\b)?(go back|come back|back to|return to|bye|bye bye|goodbye|good night|stop|stop it|stop listening|cancel|go to sleep|sleep|that's all|thats all|see you|now|please|thanks|thank you)[,.!]*";

    /** the chosen name becomes "Jarvis": at the beginning, after "hey", or at the end of a goodbye */
    static String canon(String heard) {
        if (heard == null || !custom()) return heard;
        String t = heard.trim();
        if (t.isEmpty()) return heard;
        String[] w = t.split("\\s+");
        for (int i = 0; i < w.length; i++) {
            boolean hey = i > 0 && CALLS.matcher(w[i - 1]).matches() && (i == 1 || w[i - 1].toLowerCase(Locale.ROOT).startsWith("hey"));
            if (i > 0 && !hey) continue;
            int k = here(w, i, hey);
            if (k == 0) continue;
            return (join(w, 0, i) + " Jarvis " + join(w, i + k, w.length)).trim();
        }
        for (int k = 1; k <= Math.min(4, w.length - 1); k++) {
            if (here(w, w.length - k, true) != k) continue;
            String head = join(w, 0, w.length - k);
            if (head.matches(ENDS)) return head + " Jarvis";
        }
        return heard;
    }

    static ArrayList<String> canon(List<String> l) { if (l == null) return null; ArrayList<String> o = new ArrayList<>(); for (String s : l) o.add(canon(s)); return o; }

    private static String join(String[] w, int a, int b) { return String.join(" ", Arrays.copyOfRange(w, Math.min(a, w.length), Math.max(Math.min(a, w.length), b))); }

    /** words the recognizer should expect */
    static ArrayList<String> hints(List<String> base) {
        ArrayList<String> o = new ArrayList<>();
        if (custom()) { o.add(bot); o.add("hey " + bot); o.add("go back " + bot); }
        o.addAll(base);
        return o;
    }

    /* ---------------- saying and showing the name ---------------- */
    // the app, its switch and its tile keep their real name, because that is what stands on the phone's own pages
    private static final Pattern OUT = Pattern.compile("(?<!\\bfor )(?<!\\bAllow )\\b(JARVIS|Jarvis|jarvis)\\b(?! (app|auto send|tile|pet|here)\\b)");

    static String out(String s) {
        if (s == null || !custom()) return s;
        Matcher m = OUT.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(m.group(1).equals("JARVIS") ? bot.toUpperCase(Locale.ROOT) : bot));
        return m.appendTail(b).toString();
    }

    /* ---------------- "call me X", "your name is Ultron now" ---------------- */
    /** {"owner" or "bot", name}, or null. Freer words are understood by Gemini (actions call_me and rename_you). */
    static String[] order(String heard) {
        String t = heard == null ? "" : heard.trim().replaceAll("[.?!,]+", " ").replaceAll("\\s+", " ").trim().replaceAll("(?i)^((hey|hi|ok|okay|jarvis|please|now|and|from now on|i want you to|can you|could you) )+", "")
                .replaceAll("(?i)( (please|(?<!\\b(is|be|you|to|as|me|now|yourself|called) )jarvis|okay|from now on|now|from today))+$", "");
        Matcher m = Pattern.compile("(?i)^(?:call|address|name) me(?: as| by the name)? (.{2,24})$|^you (?:can|should|must|may) call me (.{2,24})$|^(?:change|set) my name to (.{2,24})$|^my name is (.{2,24})$").matcher(t);
        if (m.matches()) { String[] o = pair("owner", m); return o == null || o[1].matches("(?i).*\\b(mon|tues|wednes|thurs|fri|satur|sun)day\\b.*") ? null : o; }
        m = Pattern.compile("(?i)^your (?:new )?name (?:is|will be|should be|shall be)(?: now)? (.{2,24})$|^(?:i will|i'll|i want to|i would like to|let me) call you (?:as )?(.{2,24})$|^(?:change|set) your name (?:to|as) (.{2,24})$|^rename yourself (?:to |as )?(.{2,24})$|^you are (?:now )?called (.{2,24})$").matcher(t);
        return m.matches() ? pair("bot", m) : null;
    }

    private static String[] pair(String who, Matcher m) {
        for (int i = 1; i <= m.groupCount(); i++) if (m.group(i) != null) { String n = valid(m.group(i)); return n == null ? null : new String[]{who, nice(n)}; }
        return null;
    }

    /** the sentence is about a name or about joining phone and laptop: the talking JARVIS takes it, not the dashboard page */
    static boolean maybe(String heard) {
        String l = heard == null ? "" : heard.toLowerCase(Locale.ROOT);
        return order(heard) != null || l.matches(".*\\b(your (new )?name|my name|rename (you|me)\\w*|(call|address) you)\\b.*")
                || l.matches(".*\\b(laptop|computer|pc)\\b.*") && l.matches(".*\\b(connect|link|pair|scan|join|qr|code)\\b.*");
    }

    static Brain.Reply change(Brain b, String who, String name) {
        if (!b.byOwner && VoiceGate.enrolled(b.c)) return new Brain.Reply("Sorry, only my owner can change that.");
        String n = valid(name);
        if (n == null) return new Brain.Reply(who.equals("bot") ? "I can't use that as my name. Choose a name of 2 to 20 letters that is not an everyday word." : "I didn't get the name. Please say it again, like: call me Tony.");
        n = nice(n);
        final String x = n;
        if (who.equals("owner")) { Brain.Reply r = new Brain.Reply("Okay, I will call you " + n + "."); r.act = () -> setOwner(b.c, x); return r; }
        Brain.Reply r = new Brain.Reply(n.equalsIgnoreCase("jarvis") ? "Okay, my name is Jarvis again." : "Okay, my name is " + n + " now. Say hey " + n + " to call me. My old name still works too.");
        r.act = () -> setBot(b.c, x);
        return r;
    }

    /* ---------------- the scanner ---------------- */
    static void scan(Context c) {
        c.startActivity(new Intent(c, ScanActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }
}
