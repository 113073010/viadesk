package com.viadesk.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * 高德瓦片地图（主背景 + 小卡片共用）。
 * 定位是 WGS84，高德瓦片是 GCJ-02，显示前做一次偏移换算。
 */
public class MapBackdrop {
    public static final int MIN_Z = 3, MAX_Z = 18;

    private final TileStore tiles;
    private final Paint tilePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bg = new Paint();
    private final Paint markerBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerInk = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();

    private int w, h;
    private int zoom = 16;
    private double centerLat = Double.NaN, centerLon = Double.NaN; // GCJ-02
    private boolean follow = true;

    private boolean hasLoc;
    private double locLat, locLon;   // WGS84
    private double gLat, gLon;       // GCJ-02
    private float bearing;
    private float speedKmh;

    /** 定位圆点半径（px），由 DeskView 按密度设置。 */
    public float markerRadius = 22f;

    public MapBackdrop(TileStore tiles) {
        this.tiles = tiles;
        bg.setColor(0xFFE8ECF0);
        markerBg.setColor(0xFF2FA8A3);
        markerRing.setColor(Color.WHITE);
        markerInk.setStyle(Paint.Style.FILL);
        markerInk.setColor(Color.WHITE);
    }

    public void setViewport(int w, int h) { this.w = w; this.h = h; }
    public int zoom() { return zoom; }
    public boolean isFollow() { return follow; }
    public boolean hasLocation() { return hasLoc; }
    public double gcjLat() { return gLat; }
    public double gcjLon() { return gLon; }
    public float speedKmh() { return speedKmh; }
    public float bearing() { return bearing; }

    public boolean hasCenter() { return !Double.isNaN(centerLat); }

    public void onLocation(double latWgs, double lonWgs, float bearing, float speedKmh) {
        this.locLat = latWgs; this.locLon = lonWgs;
        double[] g = wgs84ToGcj02(latWgs, lonWgs);
        this.gLat = g[0]; this.gLon = g[1];
        this.bearing = bearing; this.speedKmh = speedKmh;
        this.hasLoc = true;
        if (follow || Double.isNaN(centerLat)) { centerLat = gLat; centerLon = gLon; }
    }

    public void recenter() {
        if (hasLoc) { centerLat = gLat; centerLon = gLon; follow = true; }
    }

    public void zoomBy(int dz) {
        int z = zoom + dz;
        if (z < MIN_Z) z = MIN_Z;
        if (z > MAX_Z) z = MAX_Z;
        zoom = z;
    }

    public void panBy(float dx, float dy) {
        if (Double.isNaN(centerLat)) return;
        double[] p = latLonToPx(centerLat, centerLon, zoom);
        double[] ll = pxToLatLon(p[0] - dx, p[1] - dy, zoom);
        centerLat = ll[0]; centerLon = ll[1];
        follow = false;
    }

    public void setCenter(double lat, double lon, int z) {
        centerLat = lat; centerLon = lon;
        zoom = Math.max(MIN_Z, Math.min(MAX_Z, z));
        follow = false;
    }

    public void draw(Canvas c) {
        if (w <= 0 || h <= 0) return;
        if (Double.isNaN(centerLat)) { c.drawColor(0xFFE8ECF0); return; }
        drawAt(c, 0f, 0f, w, h, centerLat, centerLon, zoom, true);
    }

    /** 地图小卡片用：以当前位置为中心画一块圆角（外部已裁剪）。 */
    public void drawMini(Canvas c, RectF r, int z) {
        if (!hasLoc) return;
        drawAt(c, r.left, r.top, (int) r.width(), (int) r.height(), gLat, gLon, z, true);
    }

    private void drawAt(Canvas c, float ox, float oy, int vw, int vh, double lat, double lon, int z, boolean marker) {
        double[] ctr = latLonToPx(lat, lon, z);
        double cx = ctr[0], cy = ctr[1];
        int n = 1 << z;
        int tx0 = (int) Math.floor((cx - vw / 2.0) / 256.0);
        int tx1 = (int) Math.floor((cx + vw / 2.0) / 256.0);
        int ty0 = (int) Math.floor((cy - vh / 2.0) / 256.0);
        int ty1 = (int) Math.floor((cy + vh / 2.0) / 256.0);
        for (int ty = ty0; ty <= ty1; ty++) {
            for (int tx = tx0; tx <= tx1; tx++) {
                if (tx < 0 || tx >= n || ty < 0 || ty >= n) continue;
                Bitmap b = tiles.get(z, tx, ty);
                if (b == null) continue;
                float sx = (float) (ox + tx * 256 - cx + vw / 2.0);
                float sy = (float) (oy + ty * 256 - cy + vh / 2.0);
                c.drawBitmap(b, sx, sy, tilePaint);
            }
        }
        if (marker && hasLoc) {
            double[] p = latLonToPx(gLat, gLon, z);
            float mx = (float) (ox + (p[0] - cx) + vw / 2.0);
            float my = (float) (oy + (p[1] - cy) + vh / 2.0);
            float rr = markerRadius;
            if (mx > ox - rr * 2 && mx < ox + vw + rr * 2 && my > oy - rr * 2 && my < oy + vh + rr * 2) {
                c.drawCircle(mx, my, rr + 3f, markerRing);
                c.drawCircle(mx, my, rr, markerBg);
                c.save();
                c.rotate(bearing, mx, my);
                float a = rr * 0.58f;
                arrow.reset();
                arrow.moveTo(mx, my - a);
                arrow.lineTo(mx + a * 0.72f, my + a * 0.85f);
                arrow.lineTo(mx, my + a * 0.36f);
                arrow.lineTo(mx - a * 0.72f, my + a * 0.85f);
                arrow.close();
                c.drawPath(arrow, markerInk);
                c.restore();
            }
        }
    }

    // ── 投影：Web Mercator（瓦片坐标系） ──

    public static double[] latLonToPx(double lat, double lon, int z) {
        double n = (double) (1 << z) * 256.0;
        double x = (lon + 180.0) / 360.0 * n;
        double s = Math.sin(Math.toRadians(lat));
        if (s > 0.999999) s = 0.999999;
        if (s < -0.999999) s = -0.999999;
        double y = (0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)) * n;
        return new double[]{x, y};
    }

    public static double[] pxToLatLon(double x, double y, int z) {
        double n = (double) (1 << z) * 256.0;
        double lon = x / n * 360.0 - 180.0;
        double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y / n))));
        return new double[]{lat, lon};
    }

    // ── WGS84 → GCJ-02（国测局坐标） ──

    public static double[] wgs84ToGcj02(double lat, double lon) {
        if (outOfChina(lat, lon)) return new double[]{lat, lon};
        double dLat = transformLat(lon - 105.0, lat - 35.0);
        double dLon = transformLon(lon - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * Math.PI;
        double magic = Math.sin(radLat);
        magic = 1 - 0.00669342162296594323 * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((6378245.0 * (1 - 0.00669342162296594323)) / (magic * sqrtMagic) * Math.PI);
        dLon = (dLon * 180.0) / (6378245.0 / sqrtMagic * Math.cos(radLat) * Math.PI);
        return new double[]{lat + dLat, lon + dLon};
    }

    private static boolean outOfChina(double lat, double lon) {
        return lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLon(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
        return ret;
    }
}
