package com.shreyas.jarvis;

import java.util.ArrayList;
import java.util.List;

/** ROUTER_V1: turns any answer into something that sounds good aloud. The part left out is kept for "tell me more". */
final class Speak {
    static final String RULES = "How to speak: this is read aloud. Give the answer in the first sentence. At most two short sentences, about 30 words. "
            + "Plain spoken words: no lists, no markdown, no web addresses, no symbols, no emoji. Say numbers the way people say them and round them when that is enough. "
            + "Never repeat the question. No filler such as 'Certainly' or 'As an AI'. If you are not sure, say so in a few words. ";
    static volatile String rest = "";

    static String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("(?s)```.*?```", " ").replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1").replaceAll("https?://\\S+", "")
                .replaceAll("(?m)^\\s*(?:[-*•]|\\d+[.)])\\s+", "").replaceAll("[*#`_>|~]+", "")
                .replaceAll("(\\d)\\s*°\\s*C\\b", "$1 degrees").replace("°", " degrees").replaceAll("(\\d)\\s*km/h", "$1 kilometres an hour").replaceAll("(\\d) ?km\\b", "$1 kilometres")
                .replaceAll("(\\d)\\s*%", "$1 percent").replaceAll("₹\\s*([\\d,.]*\\d)", "$1 rupees").replace("&", " and ").replaceAll("\\s+", " ").trim();
    }

    /** at most `max` sentences; in car mode only one */
    static String brief(String text, int max) {
        String s = clean(text);
        List<String> l = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(".+?(?:[.!?।](?=\\s|$)|$)").matcher(s);
        while (m.find()) if (!m.group().trim().isEmpty()) l.add(m.group().trim());
        StringBuilder a = new StringBuilder(), b = new StringBuilder();
        int words = 0;
        for (int i = 0; i < l.size(); i++) {
            int n = l.get(i).split(" ").length;
            if (b.length() == 0 && (i == 0 || i < max && words + n <= 45)) { a.append(a.length() > 0 ? " " : "").append(l.get(i)); words += n; }
            else b.append(b.length() > 0 ? " " : "").append(l.get(i));
        }
        rest = b.toString();
        return a.toString();
    }

    /** the next part of a long answer */
    static String more() {
        if (rest.isEmpty()) return "That was all of it.";
        return brief(rest, 3);
    }
}
