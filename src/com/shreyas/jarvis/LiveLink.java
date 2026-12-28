package com.shreyas.jarvis;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** LIVE_V1: the laptop's screen, live, straight from the laptop (UDP). Every packet is locked with a key made for this one viewing. */
class LiveLink {
    static volatile LiveLink me;
    static volatile long until = 0;                      // the call stays open while the owner watches, at most 15 minutes after the last word
    interface Watch { void changed(); void state(String s); }

    final SecretKeySpec key;
    final JSONArray at;
    volatile Watch watch;
    volatile boolean run = true;
    volatile Bitmap pic;
    volatile float cx = -1, cy = -1;
    volatile boolean down = false;
    volatile int w = 0, h = 0, cols = 0, rows = 0;
    volatile long last = 0;
    volatile int received = 0;
    DatagramSocket s;
    long n = 0, seen = 0;
    byte[] have = new byte[0];
    int[] ver = new int[0];
    byte[][][] parts = new byte[0][][];
    final Paint copy = new Paint();

    LiveLink(JSONObject o) throws Exception {
        String k = o.getString("key");
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) b[i] = (byte) Integer.parseInt(k.substring(i * 2, i * 2 + 2), 16);
        key = new SecretKeySpec(b, "AES");
        at = o.getJSONArray("at");
        copy.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
    }

    static void begin(LinkService c, JSONObject o) {
        stop();
        try { LiveLink l = new LiveLink(o); me = l; until = System.currentTimeMillis() + 900000; new Thread(() -> l.go(c), "JLive").start(); }
        catch (Exception e) { android.util.Log.i("JLINK", "live: " + e); }
    }

    static void stop() {
        LiveLink l = me;
        me = null;
        if (l == null) return;
        l.run = false;
        Watch x = l.watch;
        if (x != null) x.state(null);
    }

    static boolean on() { LiveLink l = me; return l != null && l.run && System.currentTimeMillis() < until; }

    /* ---------------- packets ---------------- */
    synchronized byte[] lock(byte[] d) throws Exception {
        byte[] iv = ByteBuffer.allocate(12).put(new byte[]{'p', 'h', 0, 0}).putLong(++n).array();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] x = c.doFinal(d), all = new byte[8 + x.length];
        System.arraycopy(iv, 4, all, 0, 8);
        System.arraycopy(x, 0, all, 8, x.length);
        return all;
    }

    byte[] open(byte[] d, int len) throws Exception {
        byte[] iv = new byte[12];
        iv[0] = 'p'; iv[1] = 'c';
        System.arraycopy(d, 0, iv, 4, 8);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return c.doFinal(d, 8, len - 8);
    }

    void out(byte[] d, InetSocketAddress to) { try { byte[] p = lock(d); s.send(new DatagramPacket(p, p.length, to)); } catch (Exception e) { } }

    /** our address as the internet sees it */
    Object[] stun(String host, int port) {
        try {
            InetAddress a = null;
            for (InetAddress x : InetAddress.getAllByName(host)) if (x instanceof Inet4Address) a = x;
            if (a == null) return null;
            byte[] q = new byte[20], d = new byte[600];
            new SecureRandom().nextBytes(q);
            q[0] = 0; q[1] = 1; q[2] = 0; q[3] = 0; q[4] = 0x21; q[5] = 0x12; q[6] = (byte) 0xA4; q[7] = 0x42;
            s.setSoTimeout(1500);
            for (int t = 0; t < 2; t++) {
                s.send(new DatagramPacket(q, 20, a, port));
                DatagramPacket p = new DatagramPacket(d, d.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                if (!Arrays.equals(Arrays.copyOfRange(d, 8, 20), Arrays.copyOfRange(q, 8, 20))) continue;
                for (int i = 20; i + 12 <= p.getLength(); ) {
                    int kind = (d[i] & 255) << 8 | d[i + 1] & 255, l = (d[i + 2] & 255) << 8 | d[i + 3] & 255;
                    if (kind == 0x20) return new Object[]{(d[i + 8] & 255 ^ 0x21) + "." + (d[i + 9] & 255 ^ 0x12) + "." + (d[i + 10] & 255 ^ 0xA4) + "." + (d[i + 11] & 255 ^ 0x42), ((d[i + 6] & 255) << 8 | d[i + 7] & 255) ^ 0x2112};
                    i += 4 + l + (4 - l % 4) % 4;
                }
            }
        } catch (Exception e) { android.util.Log.i("JLINK", "stun: " + e.getClass().getSimpleName()); }
        return null;
    }

    /* ---------------- the connection ---------------- */
    void go(LinkService c) {
        try {
            s = new DatagramSocket(new InetSocketAddress("0.0.0.0", 0));
            s.setReceiveBufferSize(1 << 20);
            JSONArray mine = new JSONArray();
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress() && mine.length() < 2) mine.put(new JSONArray().put(a.getHostAddress()).put(s.getLocalPort()));
            }
            Object[] p = stun("stun.l.google.com", 19302);
            if (p == null) p = stun("stun.cloudflare.com", 3478);
            if (p != null) mine.put(new JSONArray().put(p[0]).put((int) p[1]));
            LinkService.send(c, "live", new JSONObject().put("at", mine).toString());
            InetSocketAddress[] to = new InetSocketAddress[Math.min(4, at.length())];
            for (int i = 0; i < to.length; i++) to[i] = new InetSocketAddress(InetAddress.getByName(at.getJSONArray(i).getString(0)), at.getJSONArray(i).getInt(1));
            InetSocketAddress peer = null;
            long begin = System.currentTimeMillis(), tick = 0;
            byte[] buf = new byte[2000];
            s.setSoTimeout(100);
            while (run) {
                long now = System.currentTimeMillis();
                if (now - tick > 200) {
                    tick = now;
                    byte[] ack;
                    synchronized (this) { ack = ByteBuffer.allocate(5 + have.length).put((byte) 4).putInt(received).put(have).array(); }
                    if (peer == null) for (InetSocketAddress x : to) out(ack, x); else out(ack, peer);
                    if (peer == null && now - begin > 28000 || peer != null && now - last > 9000) { say("The live screen was cut off. Say show my screen again."); break; }
                    if (now > until) break;
                }
                DatagramPacket d = new DatagramPacket(buf, buf.length);
                try { s.receive(d); } catch (SocketTimeoutException e) { continue; }
                byte[] m;
                try { m = open(buf, d.getLength()); } catch (Exception e) { continue; }      // not from our laptop
                long no = ByteBuffer.wrap(buf).getLong();
                if (no <= seen - 2000) continue;
                boolean late = no <= seen;
                seen = Math.max(seen, no);
                peer = new InetSocketAddress(d.getAddress(), d.getPort());
                last = now;
                received++;
                take(m, late);
                if (m[0] == 5) break;
            }
        } catch (Exception e) { android.util.Log.i("JLINK", "live: " + e); }
        try { for (int i = 0; i < 3; i++) out(new byte[]{5}, new InetSocketAddress(InetAddress.getByName(at.getJSONArray(at.length() - 1).getString(0)), at.getJSONArray(at.length() - 1).getInt(1))); } catch (Exception e) { }
        if (s != null) s.close();
        android.util.Log.i("JLINK", "live ended, packets " + received);
        if (me == this) stop();
    }

    synchronized int count() { int k = 0; for (byte b : have) if (b != 0) k++; return k; }

    void say(String t) { Watch x = watch; if (x != null) x.state(t); }

    void take(byte[] m, boolean late) {
        ByteBuffer b = ByteBuffer.wrap(m);
        int k = b.get();
        if (k == 3 && m.length >= 7) {
            int nw = b.getShort() & 0xffff, nh = b.getShort() & 0xffff, nc = b.get() & 255, nr = b.get() & 255;
            if (nw == 0 || nw > 4096 || nh > 4096 || nc * nr > 2000 || nw == w && nh == h && nc == cols) return;
            synchronized (this) { have = new byte[nc * nr]; ver = new int[nc * nr]; parts = new byte[nc * nr][][]; }
            Bitmap x = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
            w = nw; h = nh; cols = nc; rows = nr; pic = x;
            until = Math.max(until, System.currentTimeMillis() + 1000);
            android.util.Log.i("JLINK", "live picture " + nw + "x" + nh);
        } else if (k == 2 && m.length >= 6 && !late) {
            cx = (b.getShort() & 0xffff) / 65535f; cy = (b.getShort() & 0xffff) / 65535f; down = b.get() == 1;
        } else if (k == 1 && m.length > 6 && pic != null) {
            int i = b.getShort() & 0xffff, v = b.get() & 255, p = b.get() & 255, all = b.get() & 255;
            if (i >= have.length || p >= all || (have[i] & 255) == v) return;
            if (ver[i] != 0 && ver[i] != v && ((v - ver[i]) & 255) > 128) return;            // an older picture of this place
            if (ver[i] != v || parts[i] == null || parts[i].length != all) { ver[i] = v; parts[i] = new byte[all][]; }
            parts[i][p] = Arrays.copyOfRange(m, 6, m.length);
            int size = 0;
            for (byte[] x : parts[i]) { if (x == null) return; size += x.length; }
            ByteBuffer j = ByteBuffer.allocate(size);
            for (byte[] x : parts[i]) j.put(x);
            parts[i] = null;
            Bitmap t = BitmapFactory.decodeByteArray(j.array(), 0, size);
            synchronized (this) { have[i] = (byte) v; }
            if (t == null) return;
            Bitmap full = pic;
            synchronized (full) { new Canvas(full).drawBitmap(t, (i % cols) * 80, (i / cols) * 80, copy); }
            t.recycle();
        } else return;
        Watch x = watch;
        if (x != null) x.changed();
    }
}
