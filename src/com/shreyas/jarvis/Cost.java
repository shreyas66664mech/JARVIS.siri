package com.shreyas.jarvis;

import java.util.Locale;
import java.util.regex.Pattern;

/** Decides whether a mistake would cost something (idea from Opensky, MIT licence).
 *  The button's own name on this phone comes first. Gemini may add a question, but can never remove one. */
class Cost {
    static final Pattern PAY = words("pay(ment)?|buy|purchase|check ?out|subscribe|donate|transfer|withdraw|bid|recharge|"
            + "book( (now|it|this|room|flight|ticket|table).*)?|reserve|order( now)?$|proceed to (pay|buy).*|add money|"
            + "(place|complete|submit|confirm) (your |my |the )?(order|booking|payment|purchase)");
    static final Pattern DELETE = words("delete|remove|erase|trash|discard|uninstall|wipe|clear (all|history|data|chat|storage)|"
            + "(close|deactivate) account|factory reset|reset (all|everything|settings|phone)|format");
    static final Pattern SEND = words("send|post|publish|share|submit|tweet|invite|reply|call|video call|voice call");
    static final Pattern AGREE = words("allow|authori[sz]e|approve|grant|install|i agree|accept|sign out|log ?out|block|report");
    static final Pattern SAFE = Pattern.compile("^(orders|order (by|history)|your orders|posts|bookings|payments?|shared|sent|calls|call history|payment history).*");

    static Pattern words(String w) { return Pattern.compile("(?<![\\p{L}\\p{N}])(" + w + ")(?![\\p{L}\\p{N}])"); }

    /** "pay", "delete", "send", "agree", or null when a mistake would cost nothing */
    static String named(String label) {
        String l = label == null ? "" : label.toLowerCase(Locale.ROOT).trim();
        // a long text is a message, a video title or a list row, not the name of a button
        if (l.isEmpty() || l.length() > 45 || SAFE.matcher(l).matches()) return null;
        if (PAY.matcher(l).find()) return "pay";
        if (DELETE.matcher(l).find()) return "delete";
        if (SEND.matcher(l).find()) return "send";
        if (AGREE.matcher(l).find()) return "agree";
        return null;
    }

    static String worst(String a, String b) {
        for (String k : new String[]{"pay", "delete", "send", "agree"}) if (k.equals(a) || k.equals(b)) return k;
        return null;
    }

    /** payment and bank apps: JARVIS never reads, sends or taps anything inside them */
    static boolean moneyApp(String pkg) {
        String p = pkg == null ? "" : pkg.toLowerCase(Locale.ROOT);
        return p.matches(".*(phonepe|paytm|paisa|walletnfcrel|samsung\\.android\\.spay|samsungpay|bhim|\\.upi|npci|bank|cred\\.|dreamplug|mobikwik|freecharge|"
                + "fampay|triotech|yono|sbi|hdfc|icici|axis|kotak|zerodha|groww|angel|upstox|paypal|authenticator).*");
    }

    static boolean messenger(String pkg) {
        return pkg != null && pkg.matches(".*(whatsapp|telegram|instagram|messaging|messenger|facebook\\.orca|signal|snapchat|discord|slack|gm|email).*");
    }
}
