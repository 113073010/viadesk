package com.viadesk.launcher;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** 歌词：网易云接口（搜歌 → 取 LRC），按 标题|歌手 缓存。 */
public class Lyrics {
    public static class Line { public long t; public String text; }

    private static final HashMap<String, List<Line>> CACHE = new HashMap<String, List<Line>>();

    public interface Callback { void onLyrics(List<Line> lines); }

    public static String key(String title, String artist) {
        return (title == null ? "" : title.trim()) + "|" + (artist == null ? "" : artist.trim());
    }

    /** 有缓存（可能空列表 = 没歌词）返回列表，没缓存返回 null。 */
    public static List<Line> cached(String title, String artist) {
        synchronized (CACHE) { return CACHE.get(key(title, artist)); }
    }

    public static void fetch(final Context ctx, final String title, final String artist, final Callback cb) {
        final String k = key(title, artist);
        List<Line> c;
        synchronized (CACHE) { c = CACHE.get(k); }
        if (c != null) { post(cb, c); return; }
        new Thread(new Runnable() {
            public void run() {
                List<Line> lines = null;
                try {
                    String q = URLEncoder.encode((title + " " + (artist == null ? "" : artist)).trim(), "UTF-8");
                    String js = http("https://music.163.com/api/search/get/web?s=" + q + "&type=1&limit=1", 8000);
                    JSONObject o = new JSONObject(js);
                    JSONObject result = o.optJSONObject("result");
                    JSONArray songs = result == null ? null : result.optJSONArray("songs");
                    if (songs != null && songs.length() > 0) {
                        long id = songs.optJSONObject(0).optLong("id");
                        String lj = http("https://music.163.com/api/song/lyric?id=" + id + "&lv=1&kv=1&tv=-1", 8000);
                        JSONObject lo = new JSONObject(lj);
                        JSONObject lrc = lo.optJSONObject("lrc");
                        String text = lrc == null ? "" : lrc.optString("lyric", "");
                        lines = parseLrc(text);
                    }
                } catch (Throwable ignored) { }
                if (lines == null) lines = new ArrayList<Line>(); // 缓存空列表，避免反复请求
                final List<Line> fl = lines;
                synchronized (CACHE) { CACHE.put(k, fl); }
                post(cb, fl);
            }
        }).start();
    }

    private static void post(final Callback cb, final List<Line> lines) {
        if (cb == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() { cb.onLyrics(lines); }
        });
    }

    private static String http(String url, int timeout) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            c.setRequestProperty("Referer", "https://music.163.com/");
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    /** 播放器给的歌词：像 LRC 就按时间解析；纯文本合成一行显示。 */
    public static List<Line> parseAny(String s) {
        List<Line> out = new ArrayList<Line>();
        if (s == null) return out;
        String t = s.trim();
        if (t.length() == 0) return out;
        if (t.indexOf('[') >= 0 && t.indexOf(']') >= 0 && t.indexOf(':') >= 0) return parseLrc(t);
        String[] rows = t.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rows.length; i++) {
            String r = rows[i].trim();
            if (r.length() == 0) continue;
            if (sb.length() > 0) sb.append("   ");
            sb.append(r);
            if (sb.length() > 120) break;
        }
        if (sb.length() > 0) {
            Line ln = new Line();
            ln.t = 0;
            ln.text = sb.toString();
            out.add(ln);
        }
        return out;
    }

    /** 解析 LRC：[mm:ss.xx]歌词，同一行可多个时间戳；跳过 [ar:] 等元信息。 */
    public static List<Line> parseLrc(String lrc) {
        List<Line> out = new ArrayList<Line>();
        if (lrc == null) return out;
        String[] rows = lrc.split("\n");
        for (int i = 0; i < rows.length; i++) {
            String s = rows[i].trim();
            if (s.length() == 0) continue;
            List<Long> times = new ArrayList<Long>();
            int idx = 0;
            while (idx < s.length() && s.charAt(idx) == '[') {
                int end = s.indexOf(']', idx);
                if (end < 0) break;
                long t = parseTime(s.substring(idx + 1, end));
                if (t < 0) break;
                times.add(t);
                idx = end + 1;
            }
            if (times.isEmpty()) continue;
            String text = s.substring(idx).trim();
            if (text.length() == 0) continue;
            for (int k = 0; k < times.size(); k++) {
                Line ln = new Line();
                ln.t = times.get(k);
                ln.text = text;
                out.add(ln);
            }
        }
        Collections.sort(out, new Comparator<Line>() {
            public int compare(Line a, Line b) { return a.t < b.t ? -1 : (a.t > b.t ? 1 : 0); }
        });
        return out;
    }

    private static long parseTime(String tag) {
        try {
            int colon = tag.indexOf(':');
            if (colon <= 0) return -1;
            int min = Integer.parseInt(tag.substring(0, colon).trim());
            String sec = tag.substring(colon + 1).trim();
            int dot = sec.indexOf('.');
            double s;
            if (dot >= 0) s = Double.parseDouble(sec.substring(0, dot)) + Double.parseDouble("0." + sec.substring(dot + 1));
            else s = Double.parseDouble(sec);
            return Math.round((min * 60 + s) * 1000);
        } catch (Throwable t) { return -1; }
    }
}
