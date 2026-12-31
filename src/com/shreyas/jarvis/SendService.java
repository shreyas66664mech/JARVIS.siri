package com.shreyas.jarvis;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Locale;

/** JARVIS auto send: for 20 seconds after JARVIS opens a WhatsApp or Instagram chat (only after the
 *  owner said "yes"), it puts the message in and presses Send, then brings JARVIS back.
 *  It is also the hands of ScreenAgent (tap, read the screen, go back, skip ads). */
public class SendService extends AccessibilityService {
    static volatile SendService instance;      // the running service, or null when it is off
    static volatile long pending = 0;          // when JARVIS opened the chat
    static volatile String app = "whatsapp";   // "whatsapp" or "instagram"
    static volatile String text = "";
    static volatile long sentAt = 0;           // PHONETALK: Send was really pressed
    static volatile boolean backToApp = true;   // V31: false when the Ask JARVIS panel sent it (stay in WhatsApp)
    final Handler h = new Handler(Looper.getMainLooper());
    boolean typed = false;

    static void arm(String which, String msg) { app = which; text = msg == null ? "" : msg; pending = System.currentTimeMillis(); }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        ScreenAgent.startYtLoop();                                        // V312ad: keep watching for YouTube's Skip button
        try { ScreenAgent.onEvent(this, e); } catch (Exception ex) { }   // ad skip, which app is in front
        if (pending == 0) return;
        if (System.currentTimeMillis() - pending > 20000) { pending = 0; typed = false; return; }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        String pkg = root.getPackageName() == null ? "" : root.getPackageName().toString();
        if ("whatsapp".equals(app)) {
            if (!pkg.startsWith("com.whatsapp")) return;
            AccessibilityNodeInfo btn = byId(root, "com.whatsapp:id/send");
            if (btn == null) btn = byId(root, "com.whatsapp.w4b:id/send");
            if (btn == null) btn = byDesc(root, "send");
            if (btn == null) return;
            // AGENT_V1: press Send only when the box holds exactly the message JARVIS wrote
            AccessibilityNodeInfo entry = byId(root, pkg + ":id/entry");
            String typedNow = entry == null || entry.getText() == null ? "" : entry.getText().toString().replaceAll("\\s+", " ").trim();
            if (text.trim().isEmpty() || !typedNow.equals(text.replaceAll("\\s+", " ").trim())) return;
            done(btn);
        } else {
            if (!pkg.equals("com.instagram.android")) return;
            AccessibilityNodeInfo box = byId(root, "com.instagram.android:id/row_thread_composer_edittext");
            if (box == null) box = editable(root);
            if (box == null) return;
            if (!typed) {
                Bundle b = new Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                box.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                typed = box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                return;                                   // the Send button appears after the text is in
            }
            AccessibilityNodeInfo btn = byId(root, "com.instagram.android:id/row_thread_composer_send_button_container");
            if (btn == null) btn = byId(root, "com.instagram.android:id/row_thread_composer_button_send");
            if (btn == null) btn = byDesc(root, "send");
            if (btn == null) btn = byText(root, "send");
            if (btn == null) return;
            done(btn);
        }
    }

    void done(AccessibilityNodeInfo btn) {
        pending = 0; typed = false;
        AccessibilityNodeInfo n = btn;
        while (n != null && !n.isClickable()) n = n.getParent();
        if ((n != null ? n : btn).performAction(AccessibilityNodeInfo.ACTION_CLICK)) sentAt = System.currentTimeMillis();
        if (backToApp) h.postDelayed(() -> MainActivity.backToJarvis(this), 1100);
        backToApp = true;
    }

    static AccessibilityNodeInfo byId(AccessibilityNodeInfo root, String id) {
        List<AccessibilityNodeInfo> l = root.findAccessibilityNodeInfosByViewId(id);
        if (l == null) return null;
        for (AccessibilityNodeInfo n : l) if (n.isEnabled() && n.isVisibleToUser()) return n;
        return null;
    }

    /** a visible node whose description is exactly "Send" (any capitals) */
    static AccessibilityNodeInfo byDesc(AccessibilityNodeInfo n, String want) {
        if (n == null) return null;
        CharSequence d = n.getContentDescription();
        if (d != null && d.toString().trim().toLowerCase(Locale.ROOT).equals(want) && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = byDesc(n.getChild(i), want); if (r != null) return r; }
        return null;
    }

    static AccessibilityNodeInfo byText(AccessibilityNodeInfo n, String want) {
        if (n == null) return null;
        CharSequence t = n.getText();
        if (t != null && t.toString().trim().toLowerCase(Locale.ROOT).equals(want) && n.isVisibleToUser() && !n.isEditable()) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = byText(n.getChild(i), want); if (r != null) return r; }
        return null;
    }

    static AccessibilityNodeInfo editable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isEditable() && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = editable(n.getChild(i)); if (r != null) return r; }
        return null;
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        ScreenAgent.load(this);
    }

    @Override public boolean onUnbind(android.content.Intent i) { instance = null; return super.onUnbind(i); }

    @Override public void onDestroy() { instance = null; super.onDestroy(); }

    @Override public void onInterrupt() { }
}
