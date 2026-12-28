package com.shreyas.jarvis;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ROUTER_V1: fresh facts without any key: weather (Open-Meteo), news (Google News), knowledge (Wikipedia). Only the topic is sent. */
final class Web {
    static final Pattern LIVE = Pattern.compile("\\b(weather|rain\\w*|temperature|forecast|umbrella|news|headlines?|latest|score|who won|price|rate|stock|today|tonight|tomorrow|yesterday|this week|recent\\w*|right now|currently)\\b");

    static String e(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    /** facts for the model to answer from; "" when nothing was found; "?city" when the place is missing */
    static String facts(String l, String city) {
        try {
            if (l.matches(".*\\b(weather|rain\\w*|temperature|forecast|umbrella)\\b.*")) {
                Matcher m = Pattern.compile("\\b(?:in|at|for|of) (?!the (?:morning|evening|afternoon)|today|tomorrow|tonight|next|this)([\\p{L} ]{3,30}?)(?: today| tomorrow| tonight| now| this .+| next .+)?$").matcher(l);
                String p = m.find() ? m.group(1) : city;
                return p.isEmpty() ? "?city" : weather(p);
            }
            if (!LIVE.matcher(l).find()) return wiki(l);
            String q = l.replaceAll("\\b(tell me|what is|what's|whats|the|latest|news|headlines?|about|on|today|please|give me|any|is there)\\b", " ").replaceAll("\\s+", " ").trim();
            return news(q);
        } catch (Exception x) { android.util.Log.i("JROUTE", "web: " + x); return ""; }
    }

    static String weather(String place) throws Exception {
        JSONArray g = new JSONObject(Cloud.get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + e(place), 5000)).optJSONArray("results");
        if (g == null || g.length() == 0) return "";
        JSONObject p = g.getJSONObject(0);
        JSONObject w = new JSONObject(Cloud.get("https://api.open-meteo.com/v1/forecast?timezone=auto&forecast_days=3&latitude=" + p.getDouble("latitude") + "&longitude=" + p.getDouble("longitude")
                + "&current=temperature_2m,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code", 5000));
        JSONObject n = w.getJSONObject("current"), d = w.getJSONObject("daily");
        StringBuilder s = new StringBuilder("Weather in " + p.getString("name") + ", " + p.optString("country") + ": now " + n.getDouble("temperature_2m") + " C, " + sky(n.getInt("weather_code")) + ", wind " + n.getDouble("wind_speed_10m") + " km/h.");
        for (int i = 0; i < 3; i++) s.append(i == 0 ? " Today: " : i == 1 ? " Tomorrow: " : " Day after: ").append(d.getJSONArray("temperature_2m_min").getDouble(i)).append(" to ").append(d.getJSONArray("temperature_2m_max").getDouble(i))
                .append(" C, ").append(sky(d.getJSONArray("weather_code").getInt(i))).append(", chance of rain ").append(d.getJSONArray("precipitation_probability_max").optInt(i)).append(" percent.");
        return s.toString();
    }

    static String sky(int c) { return c == 0 ? "clear" : c <= 3 ? "partly cloudy" : c <= 48 ? "foggy" : c <= 57 ? "drizzle" : c <= 67 ? "rain" : c <= 77 ? "snow" : c <= 82 ? "rain showers" : c <= 86 ? "snow showers" : "thunderstorm"; }

    static String news(String q) throws Exception {
        String x = Cloud.get("https://news.google.com/rss" + (q.length() > 1 ? "/search?q=" + e(q) + "&" : "?") + "hl=en-IN&gl=IN&ceid=IN:en", 6000);
        Matcher m = Pattern.compile("(?s)<item>.*?<title>(.*?)</title>.*?<pubDate>(.*?)</pubDate>").matcher(x);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 6 && m.find(); i++) s.append("- ").append(m.group(1).replaceAll("<!\\[CDATA\\[|\\]\\]>", "").replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")).append(" (").append(m.group(2)).append(")\n");
        return s.length() == 0 ? "" : "News headlines:\n" + s;
    }

    static String wiki(String q) throws Exception {
        q = q.replaceAll("\\b(what|who|where|when|why|how|is|are|was|were|the|a|an|tell me|about|explain|do you know|does|did|in detail|step by step|please|research|think|hard|deeply|carefully|and|compare)\\b", " ").replaceAll("\\s+", " ").trim();
        if (q.length() < 3) return "";
        JSONObject r = new JSONObject(Cloud.get("https://en.wikipedia.org/w/api.php?action=query&format=json&prop=extracts&exintro=1&explaintext=1&exchars=900&generator=search&gsrlimit=2&gsrsearch=" + e(q), 5000)).optJSONObject("query");
        if (r == null) return "";
        StringBuilder s = new StringBuilder("Wikipedia (use only what fits):\n");
        JSONObject p = r.getJSONObject("pages");
        for (java.util.Iterator<String> it = p.keys(); it.hasNext(); ) { JSONObject o = p.getJSONObject(it.next()); s.append(o.optString("title")).append(": ").append(o.optString("extract")).append("\n"); }
        return s.toString();
    }
}
