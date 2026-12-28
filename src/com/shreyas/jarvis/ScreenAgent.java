package com.shreyas.jarvis;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Screen agent: lets the owner work whatever is on the screen by voice
 *  ("open accessibility", "skip ad", "read the screen", "go back", "scroll down", "type hello").
 *  It uses SendService (the accessibility service) as its hands. */
public class ScreenAgent {

    public static volatile boolean autoSkip = true;     // auto press "Skip ad" in YouTube
    /** true after a command that works best with the JARVIS panel out of the way (back, home, swipes) */
    public static volatile boolean lastNeedsScreen = false;

    static final String YT = "com.google.android.youtube";
    static final String NEED = "Please say turn on auto send and switch on JARVIS auto send first.";
    static final Handler h = new Handler(Looper.getMainLooper());
    static volatile String fgPkg = "";                  // app in front (not JARVIS)
    static volatile long skipUntil = 0;                 // watch for a Skip button until this time
    static boolean loaded = false;
    static String homePkg = null;

    /* ---------------- public API ---------------- */

    /** true when the accessibility service is running */
    public static boolean enabled(Context c) { return SendService.instance != null; }

    /** load saved settings (auto skip on/off) */
    public static void load(Context c) {
        try {
            SharedPreferences p = c.getApplicationContext().getSharedPreferences("jarvis", Context.MODE_PRIVATE);
            autoSkip = p.getBoolean("autoskip", true);
            loaded = true;
        } catch (Exception e) { }
    }

    /** Returns a short spoken reply if it handled the command, or null so Brain can try its own commands. */
    public static String handle(Context c, String command) {
        if (command == null) return null;
        if (!loaded) load(c);
        lastNeedsScreen = false;
        String raw = command.trim();
        String s = norm(raw);
        // V311c: "open screenshot" opens the gallery, it does not take another screenshot
        if ((s.contains("open") || s.contains("show")) && (s.contains("screenshot") || s.contains("screen shot"))) {
            try {
                Intent gi = c.getPackageManager().getLaunchIntentForPackage("com.sec.android.gallery3d");
                if (gi == null) gi = c.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.photos");
                if (gi == null) { gi = new Intent(Intent.ACTION_VIEW); gi.setType("image/*"); }
                gi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(gi);
                return "Opening your screenshots.";
            } catch (Exception e) { return "I couldn't open the gallery."; }
        }
        boolean saidJarvis = s.contains("jarvis");
        s = strip(s);
        if (s.isEmpty()) return null;

        // "go back jarvis" belongs to the panel (ends the talk), never BACK
        if (saidJarvis && (s.equals("go back") || s.equals("back"))) return null;

        // ---- auto skip on / off (works even when the service is off) ----
        if (s.matches("(turn |switch )?(on |off )?auto ?skip( ads?)?( on| off)?") && (s.contains("on") || s.contains("off"))) {
            boolean on = !s.contains("off");
            autoSkip = on;
            c.getApplicationContext().getSharedPreferences("jarvis", Context.MODE_PRIVATE).edit().putBoolean("autoskip", on).apply();
            String r = on ? "Auto skip is on. I'll skip YouTube ads for you." : "Auto skip is off.";
            return enabled(c) || !on ? r : r + " " + NEED;
        }

        SendService sv = SendService.instance;

        // ---- skip ad ----
        if (s.matches("skip( the| this| that)?( ad| ads| advert| advertisement| it)?( now)?")) {
            boolean adWord = s.contains(" ad");      // "skip ad", "skip the ads", "skip advert"
            if (sv == null) return adWord ? NEED : null;
            if (trySkip(sv, false)) return "Skipped.";
            // a bare "skip" outside YouTube may mean the next song: leave it to Brain
            if (!adWord && !YT.equals(fgPkg)) return null;
            skipUntil = System.currentTimeMillis() + 20000;
            watchSkip();
            return "I'll skip it as soon as the button shows.";
        }

        // ---- system buttons ----
        int g = -1; String gr = null;
        if (s.equals("go back") || s.equals("back") || s.equals("press back") || s.equals("go back once") || s.equals("previous screen") || s.equals("back button") || s.equals("go to previous screen")) { g = AccessibilityService.GLOBAL_ACTION_BACK; gr = "Going back."; }
        else if (s.equals("go home") || s.equals("home screen") || s.equals("go to home screen") || s.equals("go to the home screen") || s.equals("home") || s.equals("press home") || s.equals("home page") || s.equals("main screen") || s.equals("go to home") || s.equals("home button") || s.equals("press the home button")) { g = AccessibilityService.GLOBAL_ACTION_HOME; gr = "Going home."; }
        else if (s.matches("(show |open )?(the )?recent( apps| app| screens)?") || s.equals("recents") || s.equals("overview") || s.equals("show overview") || s.equals("open overview") || s.equals("recent") || s.equals("multitask") || s.equals("show recent apps") || s.equals("open recent apps") || s.equals("recent button")) { g = AccessibilityService.GLOBAL_ACTION_RECENTS; gr = "Here are your recent apps."; }
        else if (s.matches("(show |open |pull down )?(the |my )?notification(s| panel| shade| bar)") ) { g = AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS; gr = "Opening notifications."; }
        else if (s.matches("(show |open )?(the )?quick settings( panel)?")) { g = AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS; gr = "Opening quick settings."; }
        else if (s.contains("screenshot") || s.contains("screen shot")) {   // V311b: "take a screenshot of it" also works
            if (Build.VERSION.SDK_INT < 28) return "Screenshots need Android 9 or newer.";
            g = AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT; gr = "Taking a screenshot.";
        }
        else if (s.matches("lock( the| my)? (phone|screen|mobile|device)|lock it|lock screen")) {
            if (Build.VERSION.SDK_INT < 28) return "Locking needs Android 9 or newer.";
            g = AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN; gr = "Locking the phone.";
        }
        if (g >= 0) {
            if (sv == null) return NEED;
            final int act = g; final SendService fs = sv;
            lastNeedsScreen = true;
            h.postDelayed(() -> fs.performGlobalAction(act), 700);   // give the panel time to close
            return gr;
        }

        // ---- scroll / swipe ----
        if (s.matches("scroll( down| up| left| right)?( a bit| more| please)?") || s.matches("swipe (up|down|left|right)( please)?")
                || s.equals("next page") || s.equals("previous page")) {
            if (sv == null) return NEED;
            return scrollOrSwipe(sv, s);
        }

        // ---- copy the page text (V311b) ----
        if (s.matches("copy( the| this| my)?( whole)? (page|screen|text|article|this)( text)?( to clipboard)?|copy it|copy the page text|copy text")) {
            if (sv == null) return NEED;
            AccessibilityNodeInfo r = root(sv);
            if (r == null) return "I can't see the screen right now.";
            String t = visibleText(r, 20000);
            if (t.isEmpty()) return "I can't find any text on the screen to copy.";
            try {
                ClipboardManager cm = (ClipboardManager) sv.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("JARVIS page text", t));
            } catch (Exception e) { return "I couldn't copy the page. Please try again."; }
            return "Copied the page text. You can paste it anywhere now.";
        }

        // ---- read the screen ----
        if (s.matches("read( the| my| this)? (screen|page)|read this|read it out|whats on( the| my)? screen|what is on( the| my)? screen|what does the screen say|read screen")) {
            if (sv == null) return NEED;
            AccessibilityNodeInfo r = root(sv);
            if (r == null) return "I can't see the screen right now.";
            String t = visibleText(r, 800);
            return t.isEmpty() ? "I can't find any text on the screen." : "On screen: " + t;
        }

        // ---- what can I tap ----
        if (s.matches("what can i (tap|click|press|touch|select)( here| on this screen)?|whats here|what is here|what buttons are (here|there)")) {
            if (sv == null) return NEED;
            AccessibilityNodeInfo r = root(sv);
            if (r == null) return "I can't see the screen right now.";
            List<String> l = new ArrayList<>(tappable(r));
            if (l.isEmpty()) return "I can't find anything to tap here.";
            if (l.size() > 8) l = l.subList(0, 8);
            return "You can tap: " + String.join(", ", l) + ".";
        }

        // ---- search for X here ----
        java.util.regex.Matcher sm = java.util.regex.Pattern
                .compile("^search (?:for )?(.+?) (?:here|in this app|on this page|on this screen|in here)$").matcher(s);
        java.util.regex.Matcher sm2 = java.util.regex.Pattern.compile("^search (?:here|in this app|in here) (?:for )?(.+)$").matcher(s);
        String q = sm.find() ? sm.group(1) : (sm2.find() ? sm2.group(1) : null);
        if (q != null) {
            if (sv == null) return NEED;
            return searchHere(sv, q);
        }

        // ---- type X ----
        java.util.regex.Matcher tm = java.util.regex.Pattern.compile("^(type|write|enter)\\s+(.+)$").matcher(s);
        if (tm.find() && !s.matches("^(write|type) (a |an )?(message|msg|text|mail|email|sms|note|letter|story|poem|essay|code|song).*")
                && !s.startsWith("write to ") && !s.startsWith("enter the ") ) {
            if (sv == null) return tm.group(1).equals("type") ? NEED : null;
            AccessibilityNodeInfo r = root(sv);
            AccessibilityNodeInfo box = r == null ? null : r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (box == null || !box.isEditable()) box = r == null ? null : SendService.editable(r);
            if (box == null) return tm.group(1).equals("type") ? "I can't see a text box here." : null;
            String words = after(raw, tm.group(1));
            if (words.isEmpty()) words = tm.group(2);
            return setText(box, words) ? "Typed it." : "I couldn't type there.";
        }

        // ---- open / tap X on the screen ----
        java.util.regex.Matcher om = java.util.regex.Pattern
                .compile("^(open|tap|tap on|click|click on|go to|goto|select|press|choose|hit|touch)\\s+(?:the |on )?(.+?)(?: button| option| tab| menu| icon)?$").matcher(s);
        if (om.find()) {
            String verb = om.group(1), x = om.group(2).trim();
            boolean openish = verb.equals("open") || verb.startsWith("go");
            if (x.isEmpty()) return null;
            if (openish) {
                // long or app-like commands ("open youtube and play ...") are Brain's job
                if (x.split(" ").length > 5 || x.matches(".*\\b(and|play|send|call|message|search|website)\\b.*")) return null;
                if (sv == null) return null;          // Brain may open it as an app
            } else if (sv == null) return NEED;
            AccessibilityNodeInfo r = root(sv);
            if (r == null) return openish ? null : "I can't see the screen right now.";
            String pkg = r.getPackageName() == null ? "" : r.getPackageName().toString();
            if (openish && isHome(c, pkg)) return null;   // on the home screen Brain opens apps
            AccessibilityNodeInfo n = find(r, x);
            if (n == null) {
                // not on screen: scroll the list a few times, but not when X is an app name
                if (!openish || !isAppName(c, x)) n = scrollFind(sv, x);
            }
            if (n == null) return openish ? null : "I can't find " + x + " on the screen.";
            String label = label(n);
            if (label.isEmpty()) label = x;
            if (!clickNode(sv, n)) return "I found " + label + " but couldn't tap it.";
            return (openish ? "Opening " : "Tapped ") + label + ".";
        }
        return null;
    }

    /** current app + visible text, for Gemini context */
    public static String screenSummary(int maxChars) {
        SendService sv = SendService.instance;
        if (sv == null) return "";
        try {
            AccessibilityNodeInfo r = root(sv);
            if (r == null) return "";
            String pkg = r.getPackageName() == null ? "" : r.getPackageName().toString();
            if (Cost.moneyApp(pkg)) return "";            // AGENT_V1: payment and bank screens never leave the phone
            String head = "App: " + appLabel(sv, pkg) + " (" + pkg + "). Screen: ";
            return head + visibleText(r, Math.max(0, maxChars - head.length()));
        } catch (Exception e) { return ""; }
    }

    /* ---------------- events from SendService ---------------- */

    static void onEvent(SendService sv, AccessibilityEvent e) {
        CharSequence p = e.getPackageName();
        String pkg = p == null ? "" : p.toString();
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.isEmpty()
                && !pkg.equals(sv.getPackageName()) && !pkg.equals("com.android.systemui")) fgPkg = pkg;
        if (pkg.equals(YT)) lastYt = System.currentTimeMillis();   // the loop below does the skipping
    }

    static volatile long lastYt = 0, lastSkipTap = 0;

    /** AGENT_V1: the ONLY place that skips ads by itself. (Before, the event and the loop both tapped:
     *  the second tap landed on the video and paused it.) */
    static boolean ytLoopOn = false;
    static void startYtLoop() {
        if (ytLoopOn) return;
        ytLoopOn = true;
        h.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    SendService sv = SendService.instance;
                    if (sv != null && autoSkip && !Agent.running() && (YT.equals(fgPkg) || System.currentTimeMillis() - lastYt < 3000)) trySkip(sv, true);
                } catch (Exception e) { }
                h.postDelayed(this, 700);
            }
        }, 700);
    }

    /** press a visible Skip ad button once; ytOnly = only inside YouTube */
    static synchronized boolean trySkip(SendService sv, boolean ytOnly) {
        if (System.currentTimeMillis() - lastSkipTap < 4000) return !ytOnly;      // just pressed: never tap the video behind it
        AccessibilityNodeInfo r = root(sv);
        if (r == null) return false;
        String pkg = r.getPackageName() == null ? "" : r.getPackageName().toString();
        if (ytOnly && !pkg.equals(YT)) return false;
        AccessibilityNodeInfo b = pkg.equals(YT) ? SendService.byId(r, YT + ":id/skip_ad_button") : null;
        if (b == null) b = findSkip(r);
        if (b == null || !b.refresh() || !b.isVisibleToUser()) return false;
        Rect sb = new Rect();
        // press the button itself: the label, or a small clickable parent (never the big video area)
        boolean ok = false;
        AccessibilityNodeInfo c = b;
        for (int i = 0; c != null && i < 4 && !ok; i++, c = c.getParent()) {
            c.getBoundsInScreen(sb);
            if (sb.width() > 600 || sb.height() > 300) break;
            if (c.isClickable()) ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        if (!ok) {
            b.getBoundsInScreen(sb);
            if (sb.isEmpty() || sb.width() > 600 || sb.height() > 300) return false;
            ok = tap(sv, sb.centerX(), sb.centerY());
        }
        if (ok) { lastSkipTap = System.currentTimeMillis(); skipUntil = 0; android.util.Log.i("JSKIP", "pressed Skip once"); }
        return ok;
    }

    static AccessibilityNodeInfo findSkip(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isVisibleToUser()) {
            String t = norm(str(n.getText())), d = norm(str(n.getContentDescription()));
            if (isSkipWord(t) || isSkipWord(d)) return n;   // V312tap: the label itself, clickable or not
        }
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = findSkip(n.getChild(i)); if (r != null) return r; }
        return null;
    }

    static boolean isSkipWord(String t) {
        return t.equals("skip") || t.equals("skip ad") || t.equals("skip ads");   // exact words only: not "skip ad in 5"
    }

    /** keep looking for the Skip button for up to 20 seconds */
    static void watchSkip() {
        h.postDelayed(new Runnable() {
            @Override public void run() {
                SendService sv = SendService.instance;
                if (sv == null || skipUntil == 0 || System.currentTimeMillis() > skipUntil) { skipUntil = 0; return; }
                if (!trySkip(sv, false)) h.postDelayed(this, 600);
            }
        }, 600);
    }

    /* ---------------- finding things on screen ---------------- */

    /** the app window under the JARVIS panel (skips JARVIS's own windows) */
    static AccessibilityNodeInfo root(SendService sv) {
        String me = sv.getPackageName();
        try {
            List<AccessibilityWindowInfo> ws = sv.getWindows();
            AccessibilityNodeInfo firstApp = null;
            for (AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || r.getPackageName() == null || me.contentEquals(r.getPackageName())) continue;
                if (w.isActive() || w.isFocused()) return r;
                if (firstApp == null && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) firstApp = r;
            }
            if (firstApp != null) return firstApp;
        } catch (Exception e) { }
        AccessibilityNodeInfo r = sv.getRootInActiveWindow();
        if (r != null && r.getPackageName() != null && me.contentEquals(r.getPackageName())) return null;
        return r;
    }

    /** best visible node for what the owner said: exact > starts with > contains > similar */
    static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String want) {
        String w = norm(want);
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(root, all, 0);
        AccessibilityNodeInfo best = null; int bestScore = 0;
        for (AccessibilityNodeInfo n : all) {
            if (n.isEditable()) continue;
            int sc = Math.max(score(norm(str(n.getText())), w), score(norm(str(n.getContentDescription())), w));
            if (sc == 0) continue;
            if (clickableUp(n) != null) sc += 5;     // prefer things that can be tapped
            if (sc > bestScore) { bestScore = sc; best = n; }
        }
        return best;
    }

    static int score(String label, String w) {
        if (label.isEmpty() || w.isEmpty()) return 0;
        if (label.equals(w)) return 100;
        if (label.startsWith(w + " ") || label.startsWith(w)) return 80;
        if ((" " + label + " ").contains(" " + w + " ")) return 70;
        if (label.contains(w)) return 60;
        if (label.length() >= 4 && label.length() <= 40 && w.contains(label)) return 45;
        if (label.length() <= 40) {
            double sim = similar(label, w);
            if (sim >= 0.75) return (int) (sim * 50);
        }
        return 0;
    }

    static void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 60) return;
        if (n.isVisibleToUser() && !n.isPassword() && (n.getText() != null || n.getContentDescription() != null)) out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    static AccessibilityNodeInfo clickableUp(AccessibilityNodeInfo n) {
        for (int i = 0; n != null && i < 10; i++, n = n.getParent()) if (n.isClickable() && n.isEnabled()) return n;
        return null;
    }

    /** tap a node: its own click, the nearest clickable parent, or a finger tap at its centre */
    static boolean clickNode(SendService sv, AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = clickableUp(n);
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (b.isEmpty()) return false;
        return tap(sv, b.centerX(), b.centerY());
    }

    static boolean tap(SendService sv, float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(sv, p, 60);
    }

    static boolean gesture(SendService sv, Path p, long ms) {
        try {
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build();
            return sv.dispatchGesture(g, null, null);
        } catch (Exception e) { return false; }
    }

    /** the biggest scrollable thing on screen (the main list) */
    static AccessibilityNodeInfo mainScroll(AccessibilityNodeInfo n) {
        List<AccessibilityNodeInfo> l = new ArrayList<>();
        scrollables(n, l, 0);
        AccessibilityNodeInfo best = null; long area = 0;
        Rect b = new Rect();
        for (AccessibilityNodeInfo s : l) {
            s.getBoundsInScreen(b);
            long a = (long) b.width() * b.height();
            if (a > area) { area = a; best = s; }
        }
        return best;
    }

    static void scrollables(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 60) return;
        if (n.isScrollable() && n.isVisibleToUser()) out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) scrollables(n.getChild(i), out, depth + 1);
    }

    /** scroll the main list down up to 3 times looking for X; scrolls back if not found */
    static AccessibilityNodeInfo scrollFind(SendService sv, String x) {
        int moved = 0;
        for (int i = 0; i < 3; i++) {
            AccessibilityNodeInfo r = root(sv);
            AccessibilityNodeInfo list = r == null ? null : mainScroll(r);
            if (list == null || !list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
            moved++;
            try { Thread.sleep(450); } catch (InterruptedException e) { break; }
            r = root(sv);
            AccessibilityNodeInfo n = r == null ? null : find(r, x);
            if (n != null) return n;
        }
        for (int i = 0; i < moved; i++) {         // put the list back where it was
            AccessibilityNodeInfo r = root(sv);
            AccessibilityNodeInfo list = r == null ? null : mainScroll(r);
            if (list != null) list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        }
        return null;
    }

    static String scrollOrSwipe(SendService sv, String s) {
        DisplayMetrics dm = sv.getResources().getDisplayMetrics();
        float w = dm.widthPixels, ht = dm.heightPixels;
        Path p = new Path();
        String say;
        if (s.startsWith("scroll")) {
            boolean up = s.contains("up") || s.equals("previous page");
            boolean side = s.contains("left") || s.contains("right");
            AccessibilityNodeInfo r = root(sv);
            AccessibilityNodeInfo list = r == null ? null : mainScroll(r);
            if (!side && list != null && list.performAction(up ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                return up ? "Scrolling up." : "Scrolling down.";
            // no list: drag with a finger (scroll down = finger moves up)
            if (side) { boolean left = s.contains("left"); p.moveTo(left ? w * 0.2f : w * 0.8f, ht * 0.5f); p.lineTo(left ? w * 0.8f : w * 0.2f, ht * 0.5f); say = "Scrolling."; }
            else if (up) { p.moveTo(w / 2, ht * 0.3f); p.lineTo(w / 2, ht * 0.75f); say = "Scrolling up."; }
            else { p.moveTo(w / 2, ht * 0.75f); p.lineTo(w / 2, ht * 0.3f); say = "Scrolling down."; }
        } else if (s.equals("next page")) { p.moveTo(w / 2, ht * 0.8f); p.lineTo(w / 2, ht * 0.2f); say = "Next page."; }
        else if (s.equals("previous page")) { p.moveTo(w / 2, ht * 0.2f); p.lineTo(w / 2, ht * 0.8f); say = "Previous page."; }
        else if (s.contains("left")) { p.moveTo(w * 0.85f, ht * 0.5f); p.lineTo(w * 0.15f, ht * 0.5f); say = "Swiping left."; }
        else if (s.contains("right")) { p.moveTo(w * 0.15f, ht * 0.5f); p.lineTo(w * 0.85f, ht * 0.5f); say = "Swiping right."; }
        else if (s.contains("up")) { p.moveTo(w / 2, ht * 0.75f); p.lineTo(w / 2, ht * 0.25f); say = "Swiping up."; }
        else { p.moveTo(w / 2, ht * 0.25f); p.lineTo(w / 2, ht * 0.75f); say = "Swiping down."; }
        lastNeedsScreen = true;
        final Path fp = p;
        h.postDelayed(() -> gesture(sv, fp, 300), 700);   // after the panel moves away
        return say;
    }

    static String searchHere(SendService sv, String q) {
        AccessibilityNodeInfo r = root(sv);
        if (r == null) return "I can't see the screen right now.";
        AccessibilityNodeInfo box = searchBox(r);
        if (box == null) {
            // tap the search icon first, then look again
            AccessibilityNodeInfo icon = find(r, "search");
            if (icon == null) return "I can't find a search box here.";
            clickNode(sv, icon);
            try { Thread.sleep(700); } catch (InterruptedException e) { }
            r = root(sv);
            box = r == null ? null : searchBox(r);
            if (box == null && r != null) box = SendService.editable(r);
        }
        if (box == null) return "I can't find a search box here.";
        if (!setText(box, q)) return "I couldn't type in the search box.";
        boolean sent = false;
        if (Build.VERSION.SDK_INT >= 30)
            sent = box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        if (!sent) {                                // older phones: press a Search / Go button
            AccessibilityNodeInfo r2 = root(sv);
            AccessibilityNodeInfo go = r2 == null ? null : SendService.byDesc(r2, "search");
            if (go != null && !go.isEditable()) sent = clickNode(sv, go);
        }
        return sent ? "Searching for " + q + "." : "I typed " + q + ". Tap search to finish.";
    }

    static AccessibilityNodeInfo searchBox(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isEditable() && n.isVisibleToUser()) {
            String all = (str(n.getViewIdResourceName()) + " " + str(n.getHintText()) + " "
                    + str(n.getContentDescription()) + " " + str(n.getText())).toLowerCase(Locale.ROOT);
            if (all.contains("search") || all.contains("query")) return n;
        }
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = searchBox(n.getChild(i)); if (r != null) return r; }
        return null;
    }

    static boolean setText(AccessibilityNodeInfo box, String t) {
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        box.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t);
        return box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }

    /** visible text in screen order, no repeats */
    static String visibleText(AccessibilityNodeInfo r, int max) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        collect(r, all, 0);
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : all) {
            String t = str(n.getText()).trim();
            if (t.isEmpty()) t = str(n.getContentDescription()).trim();
            t = t.replaceAll("\\s+", " ");
            if (t.isEmpty() || !seen.add(t.toLowerCase(Locale.ROOT))) continue;
            if (sb.length() + t.length() + 2 > max) {
                int room = max - sb.length() - 2;
                if (room > 20) sb.append(sb.length() > 0 ? ". " : "").append(t, 0, room);
                break;
            }
            if (sb.length() > 0) sb.append(". ");
            sb.append(t);
        }
        return sb.toString();
    }

    /** names of things that can be tapped */
    static LinkedHashSet<String> tappable(AccessibilityNodeInfo n) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        tapWalk(n, out, 0);
        return out;
    }

    static void tapWalk(AccessibilityNodeInfo n, LinkedHashSet<String> out, int depth) {
        if (n == null || depth > 60 || out.size() >= 8) return;
        if (n.isClickable() && n.isVisibleToUser() && !n.isEditable()) {
            String l = label(n);
            if (!l.isEmpty() && l.length() <= 40) out.add(l);
        }
        for (int i = 0; i < n.getChildCount(); i++) tapWalk(n.getChild(i), out, depth + 1);
    }

    /** a node's name: its text, its description, or the first text inside it */
    static String label(AccessibilityNodeInfo n) {
        if (n == null) return "";
        String t = str(n.getText()).trim();
        if (t.isEmpty()) t = str(n.getContentDescription()).trim();
        if (!t.isEmpty()) return t.replaceAll("\\s+", " ");
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo ch = n.getChild(i);
            if (ch == null) continue;
            String s = label(ch);
            if (!s.isEmpty()) return s;
        }
        return "";
    }

    /* ---------------- alarms in the Clock app ---------------- */

    /** switch off the alarms at this time (null = all) in the open Clock list. Returns what is now off, or null if the list can't be read. */
    static List<String> alarmsOff(String time) {
        SendService sv = SendService.instance;
        AccessibilityNodeInfo list = null;
        for (int i = 0; i < 12 && list == null; i++) {
            nap(350);
            AccessibilityNodeInfo r = sv == null ? null : root(sv);
            if (r != null && str(r.getPackageName()).contains("clock")) list = mainScroll(r);
        }
        if (list == null) return null;
        for (int i = 0; i < 12 && list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD); i++) nap(200);
        nap(300);
        LinkedHashSet<String> off = new LinkedHashSet<>();
        java.util.regex.Pattern want = java.util.regex.Pattern.compile("(^|.*, )(" + (time == null ? "\\d{1,2}(:\\d\\d)? [ap]m" : time) + ")(,.*|$)");
        for (int page = 0; page < 15; page++) {
            AccessibilityNodeInfo r = root(sv);
            if (r == null || !str(r.getPackageName()).contains("clock")) break;
            List<AccessibilityNodeInfo> sw = new ArrayList<>();
            checkables(r, sw, 0);
            for (AccessibilityNodeInfo n : sw) {
                String d = str(n.getContentDescription()).toLowerCase(Locale.ROOT).replace('\u202f', ' ').replace('\u00a0', ' ').trim();
                java.util.regex.Matcher m = want.matcher(d);
                if (!n.isChecked() || !m.matches()) continue;
                if (!n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) continue;
                nap(500);
                if (n.refresh() && !n.isChecked()) off.add(m.group(2) + (d.contains("every day") ? " every day" : ""));   // only what really went off
            }
            if (time != null && !off.isEmpty()) break;
            list = mainScroll(r);
            if (list == null || !list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
            nap(450);
        }
        return new ArrayList<>(off);
    }

    static void checkables(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 60) return;
        if (n.isCheckable() && n.isVisibleToUser()) out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) checkables(n.getChild(i), out, depth + 1);
    }

    static void nap(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { } }

    /* ---------------- small helpers ---------------- */

    static boolean isHome(Context c, String pkg) {
        if (pkg.isEmpty()) return true;
        if (pkg.contains("launcher")) return true;
        if (homePkg == null) {
            try {
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                ResolveInfo ri = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
                homePkg = ri != null && ri.activityInfo != null ? ri.activityInfo.packageName : "";
            } catch (Exception e) { homePkg = ""; }
        }
        return pkg.equals(homePkg);
    }

    /** true when X is the name of an installed app (then Brain should open the app) */
    static boolean isAppName(Context c, String x) {
        try {
            PackageManager pm = c.getPackageManager();
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            String w = norm(x);
            if (w.endsWith(" app")) w = w.substring(0, w.length() - 4).trim();   // "youtube app" -> "youtube"
            for (ResolveInfo ri : pm.queryIntentActivities(i, 0))
                if (norm(String.valueOf(ri.loadLabel(pm))).equals(w)) return true;
        } catch (Exception e) { }
        return false;
    }

    static String appLabel(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) { return pkg; }
    }

    /** words after the keyword, keeping the owner's own spelling */
    static String after(String raw, String key) {
        String low = raw.toLowerCase(Locale.ROOT);
        int i = low.indexOf(key + " ");
        return i < 0 ? "" : raw.substring(i + key.length() + 1).trim();
    }

    static String str(CharSequence c) { return c == null ? "" : c.toString(); }

    /** lower case, no punctuation, single spaces */
    static String norm(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.ROOT).replace("'", "").replace("\u2019", "");
        return s.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** drop polite words and the wake word around the command */
    static String strip(String s) {
        String[] front = {"hey jarvis ", "ok jarvis ", "okay jarvis ", "jarvis ", "please ", "can you ", "could you ", "will you ", "now ", "just "};
        boolean again = true;
        while (again) {
            again = false;
            for (String f : front) if (s.startsWith(f)) { s = s.substring(f.length()).trim(); again = true; }
        }
        String[] back = {" please", " for me", " jarvis", " now"};
        again = true;
        while (again) {
            again = false;
            for (String b : back) if (s.endsWith(b)) { s = s.substring(0, s.length() - b.length()).trim(); again = true; }
        }
        return s;
    }

    /** 0..1, how alike two words are */
    static double similar(String a, String b) {
        int n = a.length(), m = b.length();
        if (n == 0 || m == 0) return 0;
        int[] prev = new int[m + 1], cur = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return 1.0 - (double) prev[m] / Math.max(n, m);
    }
}
