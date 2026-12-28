package com.viadesk.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 本地配置。 */
public class Prefs {

    /** 一张卡片的定义。type: weather / music / map / speed / car */
    public static class Card {
        public String type;
        public int alpha;      // 0..100
        public int color;      // 0xRRGGBB
        public float radius;   // dp
        public int size;       // 0=1×1  1=2×1  2=2×2  3=2×4  4=2×3（宽×高，单位：格子）
        public String app;     // 单击打开的应用（音乐 / 地图卡片）
        public String carModel = "s311"; // 车模：carphotos/<key>.png
        public int carPaint;   // 车漆颜色（0 = 原色）
        public float cx = -1f, cy = -1f; // 旧版自由坐标（0.2/0.3），保留兼容
        public int gx = -1, gy = -1;      // 网格列/行（左上角；-1 = 未设置）

        public Card(String type) { this(type, 33, 0x000000, 24f, defaultSize(type), ""); }

        public static int defaultSize(String type) {
            if ("weather".equals(type)) return 2; // 2×2
            if ("music".equals(type)) return 3;   // 2×4
            if ("map".equals(type)) return 2;     // 2×2
            if ("speed".equals(type)) return 1;   // 2×1
            if ("car".equals(type)) return 1;     // 2×1
            return 0;                             // 1×1
        }

        public Card(String type, int alpha, int color, float radius) {
            this(type, alpha, color, radius, defaultSize(type), "");
        }

        public Card(String type, int alpha, int color, float radius, int size, String app) {
            this.type = type;
            this.alpha = alpha;
            this.color = color;
            this.radius = radius;
            this.size = size;
            this.app = app == null ? "" : app;
        }

        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("t", type);
                o.put("a", alpha);
                o.put("c", color);
                o.put("r", radius);
                o.put("s", size);
                o.put("p", app);
                o.put("cm", carModel);
                o.put("cp", carPaint);
                o.put("x", cx);
                o.put("y", cy);
                o.put("gx", gx);
                o.put("gy", gy);
            } catch (Exception ignored) { }
            return o;
        }

        static Card parse(JSONObject o) {
            if (o == null) return new Card("weather");
            String t = o.optString("t", "weather");
            int ds = defaultSize(t);
            Card c = new Card(t, o.optInt("a", 33),
                    o.optInt("c", 0x000000), (float) o.optDouble("r", 24),
                    o.has("s") ? o.optInt("s", ds) : ds, o.optString("p", ""));
            c.cx = (float) o.optDouble("x", -1);
            c.cy = (float) o.optDouble("y", -1);
            c.gx = o.optInt("gx", -1);
            c.gy = o.optInt("gy", -1);
            c.carModel = o.optString("cm", "s311");
            c.carPaint = o.optInt("cp", 0);
            return c;
        }
    }

    public final SharedPreferences sp;

    public Prefs(Context c) { sp = c.getSharedPreferences("desk", Context.MODE_PRIVATE); }

    /** 没存过就返回 5 张默认卡片。 */
    public List<Card> cards() {
        boolean v2 = sp.getBoolean("layout_v2", false);
        String s = sp.getString("cards", null);
        if (s == null) {
            List<Card> d = new ArrayList<>();
            String[] types = {"weather", "music", "map", "speed", "car"};
            int[][] pos = {{4, 0}, {0, 0}, {6, 0}, {4, 3}, {4, 2}};
            for (int i = 0; i < types.length; i++) {
                Card c = new Card(types[i]);
                c.gx = pos[i][0];
                c.gy = pos[i][1];
                d.add(c);
            }
            sp.edit().putBoolean("layout_v2", true).apply();
            saveCards(d);
            return d;
        }
        List<Card> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) out.add(Card.parse(a.optJSONObject(i)));
        } catch (Exception ignored) { }
        if (!v2) {
            // 0.5 → 0.6：尺寸改成 1×1 / 2×1 / 2×2 / 2×4，位置重置为默认
            for (int i = 0; i < out.size(); i++) {
                Card c = out.get(i);
                c.size = c.size <= 0 ? 0 : 2;
                c.gx = -1;
                c.gy = -1;
            }
            sp.edit().putBoolean("layout_v2", true).apply();
            saveCards(out);
        }
        return out;
    }

    public void saveCards(List<Card> list) {
        JSONArray a = new JSONArray();
        for (Card c : list) a.put(c.json());
        sp.edit().putString("cards", a.toString()).apply();
    }

    /** dock 里的应用（包名），默认空。 */
    public List<String> dock() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("dock", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i, ""));
        } catch (Exception ignored) { }
        return out;
    }

    public void saveDock(List<String> pkgs) {
        JSONArray a = new JSONArray();
        for (String p : pkgs) a.put(p);
        sp.edit().putString("dock", a.toString()).apply();
    }

    // 背景：map / color / image
    public String bgMode() { return sp.getString("bg_mode", "map"); }

    public void setBgMode(String m) { sp.edit().putString("bg_mode", m).apply(); }

    public int bgColor() { return sp.getInt("bg_color", 0xFFE9ECEA); }

    public void setBgColor(int c) { sp.edit().putInt("bg_color", c).apply(); }

    public String bgImage() { return sp.getString("bg_image", ""); }

    public void setBgImage(String path) { sp.edit().putString("bg_image", path == null ? "" : path).apply(); }

    // 应用栏（dock）外观（单独设置）
    public int dockAlpha() { return sp.getInt("dock_alpha", 33); }
    public void setDockAlpha(int a) { sp.edit().putInt("dock_alpha", a).apply(); }
    public int dockColor() { return sp.getInt("dock_color", 0x000000); }
    public void setDockColor(int c) { sp.edit().putInt("dock_color", c & 0xFFFFFF).apply(); }
    public float dockRadius() { return sp.getFloat("dock_radius", 24f); }
    public void setDockRadius(float r) { sp.edit().putFloat("dock_radius", r).apply(); }

    // 右上胶囊外观（单独设置）
    public int pillAlpha() { return sp.getInt("pill_alpha", 92); }
    public void setPillAlpha(int a) { sp.edit().putInt("pill_alpha", a).apply(); }
    public int pillColor() { return sp.getInt("pill_color", 0xFFFFFF); }
    public void setPillColor(int c) { sp.edit().putInt("pill_color", c & 0xFFFFFF).apply(); }
    public float pillRadius() { return sp.getFloat("pill_radius", 24f); }
    public void setPillRadius(float r) { sp.edit().putFloat("pill_radius", r).apply(); }

    // 全局外观（卡片 + 应用栏 + 状态胶囊 + 地图按钮）
    public int uiAlpha() { return sp.getInt("ui_alpha", 92); }

    public void setUiAlpha(int a) { sp.edit().putInt("ui_alpha", a).apply(); }

    public int uiColor() { return sp.getInt("ui_color", 0xFFFFFF); }

    public void setUiColor(int c) { sp.edit().putInt("ui_color", c & 0xFFFFFF).apply(); }

    public float uiRadius() { return sp.getFloat("ui_radius", 24f); }

    public void setUiRadius(float r) { sp.edit().putFloat("ui_radius", r).apply(); }

    public boolean bootAuto() { return sp.getBoolean("boot_auto", true); }

    public void setBootAuto(boolean b) { sp.edit().putBoolean("boot_auto", b).apply(); }

    // 自定义 DPI（默认 500；0 = 跟随系统）
    public int customDpi() { return sp.getInt("custom_dpi", 500); }

    public void setCustomDpi(int dpi) { sp.edit().putInt("custom_dpi", Math.max(0, Math.min(640, dpi))).apply(); }

    // 桌面字体
    public String fontName() { return sp.getString("font_name", "default"); }

    public void setFontName(String n) { sp.edit().putString("font_name", n == null ? "default" : n).apply(); }

    public int fontScale() { return sp.getInt("font_scale", 100); }

    public void setFontScale(int p) { sp.edit().putInt("font_scale", Math.max(80, Math.min(140, p))).apply(); }

    // 开机拉起应用的时间（毫秒）：延迟多久开始、每个之间隔多久
    public int bootDelayMs() { return sp.getInt("boot_delay_ms", 2000); }

    public void setBootDelayMs(int ms) { sp.edit().putInt("boot_delay_ms", Math.max(0, Math.min(60000, ms))).apply(); }

    public int bootGapMs() { return sp.getInt("boot_gap_ms", 1500); }

    public void setBootGapMs(int ms) { sp.edit().putInt("boot_gap_ms", Math.max(300, Math.min(30000, ms))).apply(); }

    // 开机后自动拉起的其他应用（包名列表）
    public List<String> bootApps() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("boot_apps", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i, ""));
        } catch (Exception ignored) { }
        return out;
    }

    public void saveBootApps(List<String> pkgs) {
        JSONArray a = new JSONArray();
        if (pkgs != null) for (String p : pkgs) a.put(p);
        sp.edit().putString("boot_apps", a.toString()).apply();
    }

    // 天气
    public String cityManual() { return sp.getString("city", ""); }

    public void setCityManual(String c) { sp.edit().putString("city", c == null ? "" : c.trim()).apply(); }

    public boolean fahrenheit() { return "F".equals(sp.getString("tunit", "C")); }

    public void setFahrenheit(boolean f) { sp.edit().putString("tunit", f ? "F" : "C").apply(); }

    public String weatherCache() { return sp.getString("wx_cache", ""); }

    public void setWeatherCache(String s) { sp.edit().putString("wx_cache", s).apply(); }
}
