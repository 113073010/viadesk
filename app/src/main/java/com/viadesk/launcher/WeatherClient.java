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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 天气：Open-Meteo（免费无 key），城市名：BigDataCloud 反地理。 */
public class WeatherClient {

    public static class Hour { public String time; public double temp; public int code; public boolean day; }
    public static class Day { public String date; public double hi, lo; public int code; public int rain = -1; }

    public static class Now {
        public double temp, feels, wind, hi, lo;
        public int code, humidity = -1, rain = -1;
        public boolean day = true;
        public String city = "";
        public String sunset = "";
        public long fetchedAt;
        public final List<Hour> hours = new ArrayList<Hour>();
        public final List<Day> days = new ArrayList<Day>();
    }

    public interface Callback { void onResult(Now now, String error); }

    public static void fetch(final Context ctx, final double lat, final double lon, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                Now n = null; String err = null;
                try {
                    Prefs p = new Prefs(app);
                    StringBuilder q = new StringBuilder();
                    q.append("https://api.open-meteo.com/v1/forecast?latitude=").append(String.format(Locale.US, "%.4f", lat));
                    q.append("&longitude=").append(String.format(Locale.US, "%.4f", lon));
                    q.append("&current=temperature_2m,weather_code,is_day,apparent_temperature,relative_humidity_2m,wind_speed_10m");
                    q.append("&hourly=temperature_2m,weather_code,is_day");
                    q.append("&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunset");
                    q.append("&forecast_days=5&timezone=auto");
                    if (p.fahrenheit()) q.append("&temperature_unit=fahrenheit&wind_speed_unit=mph");
                    String body = http(q.toString(), 10000);
                    n = parse(body);
                    n.fetchedAt = System.currentTimeMillis();

                    String manual = p.cityManual();
                    if (manual.length() > 0) {
                        n.city = manual;
                    } else {
                        String c = reverseCity(app, p, lat, lon);
                        if (c != null) n.city = c;
                    }
                    p.sp.edit().putString("wx_body", body).putString("wx_city", n.city).apply();
                } catch (Throwable t) {
                    err = "天气获取失败";
                }
                final Now fn = n; final String fe = err;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() { cb.onResult(fn, fe); }
                });
            }
        }).start();
    }

    /** 上次成功的缓存（不联网）。 */
    public static Now cached(Context ctx) {
        try {
            Prefs p = new Prefs(ctx);
            String body = p.sp.getString("wx_body", "");
            if (body.length() == 0) return null;
            Now n = parse(body);
            n.city = p.sp.getString("wx_city", "");
            return n;
        } catch (Throwable t) { return null; }
    }

    private static Now parse(String body) throws Exception {
        JSONObject root = new JSONObject(body);
        Now n = new Now();
        JSONObject cur = root.optJSONObject("current");
        if (cur != null) {
            n.temp = cur.optDouble("temperature_2m", Double.NaN);
            n.code = cur.optInt("weather_code", 0);
            n.day = cur.optInt("is_day", 1) == 1;
            n.feels = cur.optDouble("apparent_temperature", Double.NaN);
            n.humidity = cur.optInt("relative_humidity_2m", -1);
            n.wind = cur.optDouble("wind_speed_10m", Double.NaN);
        }

        JSONObject hourly = root.optJSONObject("hourly");
        if (hourly != null) {
            JSONArray ht = hourly.optJSONArray("time");
            JSONArray htemp = hourly.optJSONArray("temperature_2m");
            JSONArray hcode = hourly.optJSONArray("weather_code");
            JSONArray hday = hourly.optJSONArray("is_day");
            String nowHour = new SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US).format(new Date());
            int start = 0;
            if (ht != null) {
                start = ht.length();
                for (int i = 0; i < ht.length(); i++) {
                    if (ht.optString(i).compareTo(nowHour) >= 0) { start = i; break; }
                }
            }
            for (int k = 0; k < 4 && ht != null && start + k < ht.length(); k++) {
                Hour h = new Hour();
                String t = ht.optString(start + k);
                h.time = t.length() >= 16 ? t.substring(11, 16) : t;
                h.temp = htemp != null ? htemp.optDouble(start + k, Double.NaN) : Double.NaN;
                h.code = hcode != null ? hcode.optInt(start + k, 0) : 0;
                h.day = hday == null || hday.optInt(start + k, 1) == 1;
                n.hours.add(h);
            }
        }

        JSONObject daily = root.optJSONObject("daily");
        if (daily != null) {
            JSONArray time = daily.optJSONArray("time");
            JSONArray code = daily.optJSONArray("weather_code");
            JSONArray hi = daily.optJSONArray("temperature_2m_max");
            JSONArray lo = daily.optJSONArray("temperature_2m_min");
            JSONArray rain = daily.optJSONArray("precipitation_probability_max");
            JSONArray sun = daily.optJSONArray("sunset");
            int len = time == null ? 0 : time.length();
            for (int i = 0; i < len && i < 5; i++) {
                Day d = new Day();
                d.date = time.optString(i);
                d.code = code != null ? code.optInt(i, 0) : 0;
                d.hi = hi != null ? hi.optDouble(i, Double.NaN) : Double.NaN;
                d.lo = lo != null ? lo.optDouble(i, Double.NaN) : Double.NaN;
                d.rain = rain != null ? rain.optInt(i, -1) : -1;
                n.days.add(d);
            }
            if (!n.days.isEmpty()) { n.hi = n.days.get(0).hi; n.lo = n.days.get(0).lo; n.rain = n.days.get(0).rain; }
            if (sun != null && sun.length() > 0) {
                String s = sun.optString(0);
                if (s.length() >= 16) n.sunset = s.substring(11, 16);
            }
        }
        return n;
    }

    private static String reverseCity(Context app, Prefs p, double lat, double lon) {
        String key = String.format(Locale.US, "%.2f,%.2f", lat, lon);
        if (key.equals(p.sp.getString("city_key", ""))) {
            String c = p.sp.getString("city_name", "");
            if (c.length() > 0) return c;
        }
        try {
            String body = http("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude="
                    + String.format(Locale.US, "%.4f", lat) + "&longitude=" + String.format(Locale.US, "%.4f", lon)
                    + "&localityLanguage=zh", 8000);
            JSONObject o = new JSONObject(body);
            String name = o.optString("city", "");
            if (name.length() == 0) name = o.optString("locality", "");
            if (name.length() == 0) name = o.optString("principalSubdivision", "");
            if (name.length() > 0) {
                p.sp.edit().putString("city_key", key).putString("city_name", name).apply();
                return name;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static String http(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "ViaDesk/0.1");
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    public static String codeLabel(int code) {
        if (code == 0) return "晴";
        if (code <= 2) return "多云";
        if (code == 3) return "阴";
        if (code == 45 || code == 48) return "雾";
        if (code >= 51 && code <= 57) return "毛毛雨";
        if (code >= 61 && code <= 67) return "雨";
        if (code >= 71 && code <= 77) return "雪";
        if (code >= 80 && code <= 82) return "阵雨";
        if (code == 85 || code == 86) return "阵雪";
        if (code >= 95) return "雷雨";
        return "—";
    }

    public static String codeIcon(int code, boolean day) {
        if (code == 0) return day ? "wb_sunny" : "nights_stay";
        if (code <= 2) return "filter_drama";
        if (code == 3) return "cloud";
        if (code == 45 || code == 48) return "dehaze";
        if (code >= 51 && code <= 57) return "water_drop";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "ac_unit";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "umbrella";
        if (code >= 95) return "thunderstorm";
        return "cloud";
    }

    public static String weekdayLabel(String date) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            Date d = f.parse(date);
            Calendar c = Calendar.getInstance();
            c.setTime(d);
            String[] w = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
            return w[c.get(Calendar.DAY_OF_WEEK) - 1];
        } catch (Throwable t) {
            return "";
        }
    }
}
