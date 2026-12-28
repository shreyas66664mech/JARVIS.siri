package com.shreyas.jarvis;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ROUTER_V1, agent 2: phone and car control. Everything here works without internet.
 *  A sentence becomes a JSON command {"tool":"set_brightness","args":{"percent":40}}; assets/agents/tools.json says which ones are allowed.
 *  Older commands (alarm, torch, music, open an app ...) stay in Brain.local(). */
final class Edge {
    private static JSONObject tools;

    static JSONObject cmd(String tool, Object... kv) {
        try {
            JSONObject a = new JSONObject();
            for (int i = 0; i + 1 < kv.length; i += 2) a.put((String) kv[i], kv[i + 1]);
            return new JSONObject().put("tool", tool).put("args", a);
        } catch (Exception e) { return null; }
    }

    static Boolean onOff(String l) {
        if (l.matches(".*\\b(off|disable|disconnect|stop)\\b.*")) return false;
        if (l.matches(".*\\b(on|enable|connect|start)\\b.*")) return true;
        return null;
    }

    /** the command, or null when this is no job for the phone itself */
    static JSONObject parse(String l) {
        Matcher m;
        l = l.replaceAll("^(please |can you |could you |will you )+", "").replaceAll("( please| for me| now)+$", "").trim();
        if (l.matches("(turn|switch|put|enable|disable|connect|disconnect|start|stop)?( on| off)?( the| my| to)* ?(wi ?-?fi|wifi)( on| off)?") && onOff(l) != null) return cmd("wifi", "on", onOff(l));
        if (l.matches("(turn|switch|put|enable|disable|start|stop)?( on| off)?( the| my)* ?blue ?tooth( on| off)?") && onOff(l) != null) return cmd("bluetooth", "on", onOff(l));
        if ((m = Pattern.compile("(?:set |change |put |turn )?(?:the |my )?(?:screen )?brightness (?:to |at |up to |down to )?(\\d{1,3})(?: ?%| percent)?").matcher(l)).matches())
            return cmd("set_brightness", "percent", Math.min(100, Integer.parseInt(m.group(1))));
        if (l.matches("(?:set |put )?(?:the |my )?(?:screen )?brightness (?:to )?(?:full|max|maximum)|full brightness")) return cmd("set_brightness", "percent", 100);
        if (l.matches("(?:set |put )?(?:the |my )?(?:screen )?brightness (?:to )?(?:low|lowest|min|minimum)")) return cmd("set_brightness", "percent", 10);
        if (l.matches("(increase|raise|turn up|more)( the| my)?( screen)? brightness|brightness up|(make )?(the )?screen brighter")) return cmd("change_brightness", "by", 20);
        if (l.matches("(decrease|reduce|lower|turn down|less)( the| my)?( screen)? brightness|brightness down|(make )?(the )?screen (darker|dimmer)|dim (the |my )?screen")) return cmd("change_brightness", "by", -20);
        if ((m = Pattern.compile("(?:set |change |put |turn )?(?:the |my )?volume (?:to |at |up to |down to )?(\\d{1,3})(?: ?%| percent)?").matcher(l)).matches())
            return cmd("set_volume", "percent", Math.min(100, Integer.parseInt(m.group(1))));
        if (l.matches("(?:set |put )?(?:the |my )?volume (?:to )?(?:full|max|maximum)|full volume")) return cmd("set_volume", "percent", 100);
        if (l.matches("(turn on |switch on |start |put (the |my )?(phone )?(on|in) )?(silent|vibrate|vibration)( mode)?( on)?|(put|set) (the |my )?phone (on|to|in) (silent|vibrate|vibration)( mode)?"))
            return cmd("ringer", "mode", l.contains("silent") ? "silent" : "vibrate");
        if (l.matches("(turn off |switch off |stop )(silent|vibrate|vibration)( mode)?|(silent|vibrate|vibration)( mode)? off|(put |set )?(the |my )?(phone |ringer )(back )?(on|to) (normal|ring|sound|loud)( mode)?|ringer on"))
            return cmd("ringer", "mode", "normal");
        if (l.matches("(turn on |switch on |start |enable )?(car|driving|drive) mode( on)?")) return cmd("car_mode", "on", true);
        if (l.matches("(turn off |switch off |stop |disable |exit )(car|driving|drive) mode|(car|driving|drive) mode off")) return cmd("car_mode", "on", false);
        if (l.matches("(this is an |it's an |its an )?emergency|call (an |the )?(ambulance|police|fire brigade|fire service|emergency( services| number)?)|(dial|call) (112|100|101|102|108)|i('ve| have)? (had|have|met with) an accident|help me i('m| am) (hurt|injured)"))
            return cmd("emergency", "number", l.matches(".*\\b(100|101|102|108)\\b.*") ? l.replaceAll("\\D", "") : "112");
        return null;
    }

    /** commands Brain.local() does at once and offline: safe to do beside a question */
    static boolean quick(String l) {
        return parse(l) != null || l.matches("(turn |switch )?(on |off )?(the |my )?(flash ?light|torch)( on| off)?|volume (up|down)|louder|quieter|(un)?mute|(increase|decrease|lower) (the )?volume"
                + "|(pause|stop|resume|next|skip|previous)( the)?( music| song| track)|(set (a |an )?)?timer( for)? .+|set (an |a )?alarm( for| at)? .+|(what('s| is) (the )?|tell me the )(time|date)( now)?|what time is it( now)?|(what('s| is) (the |my )?)?battery( level)?");
    }

    /** tools.json: does the command exist, and are its values allowed? */
    static String check(Context c, JSONObject cmd) {
        try {
            if (tools == null) {
                JSONObject all = new JSONObject();
                JSONArray a = new JSONObject(Brain.read(c.getAssets().open("agents/tools.json"))).getJSONArray("tools");
                for (int i = 0; i < a.length(); i++) all.put(a.getJSONObject(i).getString("name"), a.getJSONObject(i));
                tools = all;
            }
            JSONObject t = tools.optJSONObject(cmd.getString("tool")), args = cmd.getJSONObject("args");
            if (t == null) return "unknown tool";
            JSONObject s = t.getJSONObject("parameters"), p = s.getJSONObject("properties");
            JSONArray need = s.optJSONArray("required");
            for (int i = 0; need != null && i < need.length(); i++) if (!args.has(need.getString(i))) return "missing " + need.getString(i);
            for (java.util.Iterator<String> it = args.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject d = p.optJSONObject(k);
                Object v = args.get(k);
                if (d == null) return "unknown value " + k;
                String type = d.getString("type");
                if (type.equals("integer") && !(v instanceof Integer) || type.equals("boolean") && !(v instanceof Boolean) || type.equals("string") && !(v instanceof String)) return "wrong type " + k;
                if (type.equals("integer") && (d.has("minimum") && (Integer) v < d.getInt("minimum") || d.has("maximum") && (Integer) v > d.getInt("maximum"))) return "out of range " + k;
                if (d.has("enum") && !d.getJSONArray("enum").toString().contains("\"" + v + "\"")) return "not allowed " + k;
            }
            return null;
        } catch (Exception e) { return "" + e; }
    }

    static Brain.Reply run(Brain b, JSONObject cmd) {
        String bad = check(b.c, cmd);
        if (bad != null) { android.util.Log.w("JROUTE", "refused " + cmd + ": " + bad); return new Brain.Reply("Sorry, I can't do that one."); }
        final Context c = b.c;
        final JSONObject a = cmd.optJSONObject("args");
        final boolean on = a.optBoolean("on");
        Brain.Reply r;
        switch (cmd.optString("tool")) {
            case "wifi": {
                Boolean now = null;
                try { now = ((WifiManager) c.getSystemService(Context.WIFI_SERVICE)).isWifiEnabled(); } catch (Exception e) { }
                if (now != null && now == on) return new Brain.Reply("Wi-Fi is already " + (on ? "on." : "off."));
                return panel(b, Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS, "Wi-Fi", "wi-?fi", on);
            }
            case "bluetooth": {
                try { BluetoothAdapter ad = ((android.bluetooth.BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE)).getAdapter(); if (ad != null && ad.isEnabled() == on) return new Brain.Reply("Bluetooth is already " + (on ? "on." : "off.")); } catch (Exception e) { }
                return panel(b, Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth", "bluetooth", on);
            }
            case "set_brightness": return bright(b, a.optInt("percent"), true);
            case "change_brightness": return bright(b, a.optInt("by"), false);
            case "set_volume": {
                final int p = a.optInt("percent");
                r = new Brain.Reply("Volume " + p + " percent.");
                r.act = () -> { AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE); am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * p / 100f), AudioManager.FLAG_SHOW_UI); };
                return r;
            }
            case "ringer": {
                final String m = a.optString("mode");
                final AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                boolean may = ((android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).isNotificationPolicyAccessGranted();
                if (may || !m.equals("silent") && am.getRingerMode() != AudioManager.RINGER_MODE_SILENT) {      // only silent needs Android's okay
                    r = new Brain.Reply(m.equals("normal") ? "The ringer is on." : m.equals("silent") ? "Silent mode is on." : "Vibrate only.");
                    r.act = () -> am.setRingerMode(m.equals("silent") ? AudioManager.RINGER_MODE_SILENT : m.equals("vibrate") ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL);
                    return r;
                } else {
                    r = new Brain.Reply("Android wants your okay once. Allow JARVIS here, then ask me again.");
                    r.act = () -> b.start(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                    r.leaves = true;
                    return r;
                }
            }
            case "car_mode": {
                if (!b.byOwner) return new Brain.Reply("Sorry, only my owner can change that.");
                r = new Brain.Reply(on ? "Car mode is on. I'll keep it short. Drive safely." : "Car mode is off.");
                r.act = () -> {
                    boolean was = b.car(), ear = WakeService.isOn(c);
                    if (on && !was) { b.prefs.edit().putBoolean("carMode", true).putBoolean("carEar", ear).apply(); if (!ear) WakeService.setOn(c, true); }      // hands free: "Hey Jarvis"
                    if (!on && was) { b.prefs.edit().putBoolean("carMode", false).apply(); if (ear && !b.prefs.getBoolean("carEar", true)) WakeService.setOn(c, false); }   // as it was before
                };
                return r;
            }
            case "emergency": {
                final String n = a.optString("number");
                r = new Brain.Reply("Here is " + n + ". Tap the green button to call.");      // Android lets no app press this one
                r.card = "🆘 " + n;
                r.act = () -> b.start(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + n)));
                r.leaves = true;
                return r;
            }
        }
        return new Brain.Reply("Sorry, I can't do that one.");
    }

    static Brain.Reply bright(Brain b, int v, boolean exact) {
        final Context c = b.c;
        if (!Settings.System.canWrite(c)) {
            Brain.Reply r = new Brain.Reply("Android wants your okay once. Switch on JARVIS here, then ask me again.");
            r.act = () -> b.start(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + c.getPackageName())));
            r.leaves = true;
            return r;
        }
        int now = Math.round(Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) * 100 / 255f);
        final int p = Math.max(2, Math.min(100, exact ? v : now + v));
        Brain.Reply r = new Brain.Reply("Brightness " + p + " percent.");
        r.act = () -> {
            Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.round(p * 255 / 100f));
        };
        return r;
    }

    /** Since Android 10 no app may switch Wi-Fi or Bluetooth itself. JARVIS opens the phone's own switch, and with "JARVIS auto send" on he also taps it. */
    static Brain.Reply panel(Brain b, String page, String what, String rx, boolean on) {
        final boolean taps = ScreenAgent.enabled(b.c);
        Brain.Reply r = new Brain.Reply(taps ? "Switching " + what + (on ? " on." : " off.") : "Here is the " + what + " switch. Tap it once.");
        r.act = () -> {
            b.start(new Intent(page));
            if (taps) new Thread(() -> flip(rx, on)).start();
        };
        r.leaves = true;
        return r;
    }

    private static void flip(String rx, boolean on) {
        Pattern p = Pattern.compile(".*\\b(" + rx + ")\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        for (int i = 0; i < 12; i++) {
            ScreenAgent.nap(400);
            try {
                SendService sv = SendService.instance;
                AccessibilityNodeInfo root = sv == null ? null : sv.getRootInActiveWindow();
                if (root == null || !String.valueOf(root.getPackageName()).contains("settings") && !String.valueOf(root.getPackageName()).contains("systemui")) continue;
                List<AccessibilityNodeInfo> all = new ArrayList<>();
                ScreenAgent.checkables(root, all, 0);
                AccessibilityNodeInfo hit = null;
                for (AccessibilityNodeInfo n : all) if (p.matcher(near(n)).matches()) { hit = n; break; }
                if (hit == null && all.size() == 1 && p.matcher(ScreenAgent.visibleText(root, 600)).matches()) hit = all.get(0);      // the page's only switch
                if (hit == null) continue;
                if (hit.isChecked() != on) ScreenAgent.clickNode(sv, hit);
                android.util.Log.i("JROUTE", "switch " + rx + " -> " + on);
                ScreenAgent.nap(900);
                sv.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                return;
            } catch (Exception e) { }
        }
        android.util.Log.w("JROUTE", "switch for " + rx + " not found");
    }

    /** the words on a switch and right around it */
    private static String near(AccessibilityNodeInfo n) {
        StringBuilder s = new StringBuilder(ScreenAgent.label(n) == null ? "" : ScreenAgent.label(n));
        AccessibilityNodeInfo p = n.getParent();
        for (int k = 0; p != null && k < 2; k++, p = p.getParent()) {
            if (p.getChildCount() > 6) break;
            for (int i = 0; i < p.getChildCount(); i++) { AccessibilityNodeInfo q = p.getChild(i); if (q != null) s.append(' ').append(q.getText() == null ? "" : q.getText()).append(' ').append(q.getContentDescription() == null ? "" : q.getContentDescription()); }
        }
        return s.toString();
    }
}
