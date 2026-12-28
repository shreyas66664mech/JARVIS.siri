package com.shreyas.jarvis;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;

/** SCAN_V1: reads the square code on the laptop's screen (ZXing, Apache License 2.0). Nothing is saved or logged here. */
final class LinkCode {
    static final String HEAD = "JARVIS-LINK:2:";

    /** the text of a code in the picture, or null */
    static String read(int[] px, int w, int h) {
        Map<DecodeHintType, Object> m = new EnumMap<>(DecodeHintType.class);
        m.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        try { return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w, h, px))), m).getText(); } catch (Exception e) { return null; }
    }

    /** the password for one use as base64 (OWNERLINK_V1), only from a JARVIS code; anything else = null */
    static String key(String text) {
        if (text == null || !text.matches("JARVIS-LINK:2:[A-Za-z0-9+/]{43}=")) return null;
        String k = text.substring(HEAD.length());
        try { return Base64.getDecoder().decode(k).length == 32 ? k : null; } catch (Exception e) { return null; }
    }
}
