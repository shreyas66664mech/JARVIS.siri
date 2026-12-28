package com.shreyas.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.RingtoneManager;
import android.os.Build;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** OWNERLINK_V1: the code on the laptop is a password for one use. With it both sides agree on a new secret key (ECDH), which never travels.
 *  The first phone becomes the owner of that JARVIS; every other phone, and every new computer, needs the owner's Allow. */
final class LinkJoin {
    interface Tell { void now(String what); }
    static final String CH = "jarvis_ask";

    static byte[] hmac(byte[] key, byte[]... parts) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    static HttpURLConnection open(byte[] k, String way, String more, int read) throws Exception {
        HttpURLConnection x = (HttpURLConnection) new URL(LinkService.RELAY + LinkService.topic(k, way) + more).openConnection();
        x.setConnectTimeout(8000);
        x.setReadTimeout(read);
        x.setRequestProperty("Accept-Encoding", "identity");
        x.setRequestProperty("User-Agent", "JarvisAssistant/1.0");
        return x;
    }

    /** the server's time of the message, 0 = it could not be sent */
    static long post(byte[] k, JSONObject o) throws Exception {
        HttpURLConnection x = open(k, "ph", "", 8000);
        try {
            x.setRequestMethod("POST");
            x.setDoOutput(true);
            try (OutputStream out = x.getOutputStream()) { out.write(LinkService.lock(k, "ph", o).getBytes(StandardCharsets.UTF_8)); }
            if (x.getResponseCode() != 200) return 0;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(x.getInputStream(), StandardCharsets.UTF_8))) { return new JSONObject(r.readLine()).getLong("time"); }
        } finally { x.disconnect(); }
    }

    /** never on the main thread. {the new key as base64} or {null, the reason: offline, silent, refused} */
    static String[] join(Context c, String code, Tell tell) {
        try {
            byte[] once = Base64.getDecoder().decode(code), mine = LinkService.key(c);
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair me = g.generateKeyPair();
            JSONObject o = new JSONObject().put("k", "join").put("p", Base64.getEncoder().encodeToString(me.getPublic().getEncoded()))
                    .put("name", Build.MODEL).put("owner", Names.owner(c));
            if (mine != null) o.put("proof", Base64.getEncoder().encodeToString(hmac(mine, "again".getBytes(StandardCharsets.UTF_8), once)));
            byte[] older = LinkService.older(c);         // the last connection was never confirmed: either key may be the right one
            if (older != null) o.put("proof2", Base64.getEncoder().encodeToString(hmac(older, "again".getBytes(StandardCharsets.UTF_8), once)));
            long since = 0;
            for (int i = 0; i < 3 && since == 0; i++) { try { since = post(once, o); } catch (java.io.IOException e) { Ear.sleep(1500); } }
            if (since == 0) return new String[]{null, "offline"};
            long end = System.currentTimeMillis() + 45000, nap = 1500;
            while (System.currentTimeMillis() < end) {
                HttpURLConnection x = null;
                try {
                    x = open(once, "pc", "/json?since=" + since, (int) Math.max(1000, end - System.currentTimeMillis()));
                    BufferedReader r = new BufferedReader(new InputStreamReader(x.getInputStream(), StandardCharsets.UTF_8));
                    String l;
                    while (System.currentTimeMillis() < end && (l = r.readLine()) != null) {
                        JSONObject m;
                        try { JSONObject e = new JSONObject(l); if (!"message".equals(e.optString("event"))) continue; m = LinkService.unlock(once, "pc", e.getString("message")); } catch (Exception bad) { continue; }
                        String k = m.optString("k");
                        if (k.equals("no")) return new String[]{null, "refused"};
                        if (k.equals("wait")) {
                            if (tell != null) tell.now("wait");
                            x.setReadTimeout(110000);
                            end = Math.max(end, m.optLong("t") + 110000);
                            end = Math.min(end, System.currentTimeMillis() + 115000);
                        }
                        if (k.equals("yes")) {
                            ECPublicKey theirs = (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(m.getString("p"))));
                            KeyAgreement a = KeyAgreement.getInstance("ECDH");
                            a.init(me.getPrivate());
                            a.doPhase(theirs, true);
                            byte[] key = hmac(hmac(once, a.generateSecret()), "jarvis owner 1".getBytes(StandardCharsets.UTF_8), new byte[]{1});       // HKDF, 32 bytes
                            return new String[]{Base64.getEncoder().encodeToString(Arrays.copyOf(key, 32)), ""};
                        }
                    }
                } catch (java.io.IOException e) { Ear.sleep(nap); nap = Math.min(6000, nap * 2); }
                finally { if (x != null) x.disconnect(); }
            }
            return new String[]{null, "silent"};
        } catch (Exception e) { android.util.Log.i("JLINK", "join: " + e.getClass().getSimpleName()); return new String[]{null, "silent"}; }
    }

    /* ---------------- the laptop asks its owner ---------------- */
    static volatile String open = "";

    static void ask(Context c, JSONObject m) {
        String id = m.optString("c"), name = m.optString("name").replaceAll("[^\\p{L}\\p{N} ._-]", " ").trim();
        long left = 88000 - (System.currentTimeMillis() - m.optLong("t"));
        if (!id.matches("[0-9a-f]{32}") || left < 3000) return;
        if (name.length() > 40) name = name.substring(0, 40);
        boolean pc = m.optString("kind").equals("computer");
        open = id;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "Questions to the owner", NotificationManager.IMPORTANCE_HIGH);
        ch.enableVibration(true);
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), Notification.AUDIO_ATTRIBUTES_DEFAULT);
        nm.createNotificationChannel(ch);
        String t = Names.out(pc ? "Start JARVIS on a new computer?" : "Another phone wants your JARVIS");
        String s = Names.out(pc ? "Your JARVIS was opened on the computer “" + name + "”. Allow it only if that is you."
                : "“" + name + "” wants to be the owner of your laptop's JARVIS. If you allow it, this phone is no longer connected.");
        nm.notify(35, new Notification.Builder(c, CH).setSmallIcon(R.mipmap.ic_launcher).setContentTitle(t).setContentText(s)
                .setStyle(new Notification.BigTextStyle().bigText(s)).setCategory(Notification.CATEGORY_CALL).setTimeoutAfter(left).setOnlyAlertOnce(false)
                .addAction(button(c, "Refuse", "deny", id, 36)).addAction(button(c, "Allow", "allow", id, 37)).build());
    }

    static Notification.Action button(Context c, String s, String what, String id, int n) {
        Intent i = new Intent(c, LinkReceiver.class).setAction(what + id).putExtra("answer", what).putExtra("id", id);
        Notification.Action.Builder b = new Notification.Action.Builder(null, s, PendingIntent.getBroadcast(c, n, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        if (Build.VERSION.SDK_INT >= 31 && what.equals("allow")) b.setAuthenticationRequired(true);      // on a locked phone Android first asks for the PIN
        return b.build();
    }

    static void answer(Context c, String what, String id) {
        android.app.KeyguardManager km = (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        if (id != null && id.equals(open) && what.equals("allow") && km != null && km.isDeviceLocked()) {       // the question stays
            android.widget.Toast.makeText(c, "Unlock your phone first, then press Allow again.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        c.getSystemService(NotificationManager.class).cancel(35);
        if (id == null || !id.equals(open)) return;
        open = "";
        LinkService.send(c, what, id);
    }
}
