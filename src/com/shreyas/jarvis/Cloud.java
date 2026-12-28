package com.shreyas.jarvis;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ROUTER_V1: one call to the thinking model, with or without a picture. Another provider can take its place here. */
final class Cloud {
    /** measured with the owner's free key: the first answers in 2 to 5 seconds, the others are the spare wheels */
    static final String[] THINK = {"gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-3.6-flash"}, LOOK = {"gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.6-flash"};

    static JSONObject call(String key, String system, String text, String jpegBase64, String[] models, boolean think, int maxTokens, int readMs) throws Exception {
        Exception last = new Exception("busy");
        for (String model : models) {
            HttpURLConnection con = null;
            try {
                JSONArray parts = new JSONArray();
                if (jpegBase64 != null) parts.put(new JSONObject().put("inlineData", new JSONObject().put("mimeType", "image/jpeg").put("data", jpegBase64)));
                parts.put(new JSONObject().put("text", text));
                JSONObject gen = new JSONObject().put("temperature", 0.3).put("maxOutputTokens", maxTokens).put("responseMimeType", "application/json");
                if (think) gen.put("thinkingConfig", new JSONObject().put("thinkingLevel", "high"));
                JSONObject body = new JSONObject().put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts)))
                        .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system)))).put("generationConfig", gen);
                con = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
                con.setRequestMethod("POST");
                con.setConnectTimeout(5000);
                con.setReadTimeout(readMs);
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/json");
                con.setRequestProperty("x-goog-api-key", key);
                try (OutputStream o = con.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
                int code = con.getResponseCode();
                String resp = Brain.read(code < 400 ? con.getInputStream() : con.getErrorStream());
                if (code != 200) {
                    last = new Exception(code + " " + resp);
                    if (code == 401 || code == 403 || code == 400 && resp.contains("API key")) throw new SecurityException(last.getMessage());
                    continue;
                }
                JSONArray p = new JSONObject(resp).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < p.length(); i++) if (!p.getJSONObject(i).optBoolean("thought")) sb.append(p.getJSONObject(i).optString("text", ""));
                Matcher m = Pattern.compile("\\{[\\s\\S]*\\}").matcher(sb);
                if (m.find()) return new JSONObject(m.group());
                last = new Exception("no answer");
            } catch (java.io.IOException | org.json.JSONException e) { last = e; }      // slow or broken: the next model
            finally { if (con != null) con.disconnect(); }
        }
        throw last;
    }

    static String get(String url, int ms) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(4000);
        con.setReadTimeout(ms);
        con.setRequestProperty("User-Agent", "JarvisAssistant/1.0");
        try { if (con.getResponseCode() != 200) throw new Exception("" + con.getResponseCode()); return Brain.read(con.getInputStream()); }
        finally { con.disconnect(); }
    }
}
