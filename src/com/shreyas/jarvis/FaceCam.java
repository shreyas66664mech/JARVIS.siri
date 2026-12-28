package com.shreyas.jarvis;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;

import java.nio.ByteBuffer;
import java.util.Collections;

/** OWNER_V1: the front camera as a stream of upright pictures. Pictures stay in memory only and are never saved or sent. */
final class FaceCam {
    interface Frames {
        void frame(Bitmap pic);           // on the camera thread: while this runs, newer pictures are skipped
        void failed(String why);
    }

    final Context c;
    final Frames out;
    HandlerThread t;
    Handler h;
    CameraDevice cam;
    CameraCaptureSession ses;
    ImageReader rd;
    int turn = 270;
    volatile boolean stopped = false;
    boolean back = false;               // ROUTER_V1: the back camera, for "what is in front of me"

    FaceCam(Context c, Frames f) { this.c = c.getApplicationContext(); out = f; }

    static String front(Context c) { return find(c, CameraCharacteristics.LENS_FACING_FRONT); }

    static String find(Context c, int side) {
        try {
            CameraManager m = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            for (String id : m.getCameraIdList()) {
                Integer f = m.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == side) return id;
            }
        } catch (Exception e) { }
        return null;
    }

    @SuppressLint("MissingPermission")
    void start() {
        t = new HandlerThread("jarvis-face");
        t.start();
        h = new Handler(t.getLooper());
        h.post(() -> {
            try {
                String id = back ? find(c, CameraCharacteristics.LENS_FACING_BACK) : front(c);
                if (id == null) { out.failed("no such camera"); return; }
                CameraManager m = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
                Integer so = m.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION);
                turn = so == null ? 270 : so;
                int pw = 640, ph = 480;
                if (back) for (android.util.Size z : m.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(ImageFormat.YUV_420_888))
                    if (z.getWidth() <= 1920 && z.getWidth() * 3 == z.getHeight() * 4 && z.getWidth() > pw) { pw = z.getWidth(); ph = z.getHeight(); }
                rd = ImageReader.newInstance(pw, ph, ImageFormat.YUV_420_888, 2);
                rd.setOnImageAvailableListener(r -> {
                    Bitmap b = null;
                    try (Image im = r.acquireLatestImage()) { if (im != null && !stopped) b = upright(im); } catch (Exception e) { }
                    if (b != null && !stopped) out.frame(b);
                }, h);
                m.openCamera(id, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice d) {
                        cam = d;
                        if (stopped) { close(); return; }
                        try {
                            d.createCaptureSession(Collections.singletonList(rd.getSurface()), new CameraCaptureSession.StateCallback() {
                                @Override public void onConfigured(CameraCaptureSession s) {
                                    ses = s;
                                    if (stopped) { close(); return; }
                                    try {
                                        CaptureRequest.Builder q = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                        q.addTarget(rd.getSurface());
                                        if (back) q.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                        s.setRepeatingRequest(q.build(), null, h);
                                    } catch (Exception e) { out.failed("camera: " + e.getMessage()); }
                                }
                                @Override public void onConfigureFailed(CameraCaptureSession s) { out.failed("the camera did not start"); }
                            }, h);
                        } catch (Exception e) { out.failed("camera: " + e.getMessage()); }
                    }
                    @Override public void onDisconnected(CameraDevice d) { d.close(); cam = null; if (!stopped) out.failed("another app is using the camera"); }
                    @Override public void onError(CameraDevice d, int e) { d.close(); cam = null; if (!stopped) out.failed("camera error " + e); }
                }, h);
            } catch (Exception e) { out.failed("camera: " + e.getMessage()); }
        });
    }

    void stop() {
        if (stopped) return;
        stopped = true;
        if (h != null) h.post(() -> { close(); t.quitSafely(); });
    }

    private void close() {
        try { if (ses != null) ses.close(); } catch (Exception e) { }
        try { if (cam != null) cam.close(); } catch (Exception e) { }
        try { if (rd != null) rd.close(); } catch (Exception e) { }
        ses = null; cam = null; rd = null;
    }

    private byte[] y, u, v;

    private static byte[] plane(Image.Plane p, byte[] old) {
        ByteBuffer b = p.getBuffer();
        int n = b.remaining();
        byte[] a = old != null && old.length >= n ? old : new byte[n];
        b.get(a, 0, n);
        return a;
    }

    /** the camera's picture as a normal upright bitmap (not mirrored) */
    private Bitmap upright(Image im) {
        Image.Plane[] p = im.getPlanes();
        y = plane(p[0], y); u = plane(p[1], u); v = plane(p[2], v);
        int w = im.getWidth(), hh = im.getHeight(), ys = p[0].getRowStride(), cs = p[1].getRowStride(), cp = p[1].getPixelStride();
        boolean side = turn == 90 || turn == 270;
        int W = side ? hh : w, H = side ? w : hh;
        int[] o = new int[W * H];
        for (int r = 0; r < hh; r++) for (int q = 0; q < w; q++) {
            int Y = y[r * ys + q] & 255, ci = (r >> 1) * cs + (q >> 1) * cp, U = (u[ci] & 255) - 128, V = (v[ci] & 255) - 128;
            int R = Y + (359 * V >> 8), G = Y - ((88 * U + 183 * V) >> 8), B = Y + (454 * U >> 8);
            int col = 0xFF000000 | (R < 0 ? 0 : R > 255 ? 255 : R) << 16 | (G < 0 ? 0 : G > 255 ? 255 : G) << 8 | (B < 0 ? 0 : B > 255 ? 255 : B);
            int at = turn == 270 ? (w - 1 - q) * W + r : turn == 90 ? q * W + (hh - 1 - r) : turn == 180 ? (hh - 1 - r) * W + (w - 1 - q) : r * W + q;
            o[at] = col;
        }
        return Bitmap.createBitmap(o, W, H, Bitmap.Config.ARGB_8888);
    }
}
