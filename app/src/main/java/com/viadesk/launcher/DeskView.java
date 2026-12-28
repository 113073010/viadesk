package com.viadesk.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 桌面主画面：背景（地图/纯色/图片）+ 左侧 dock（底部是应用抽屉按钮）+ 自由摆放的卡片
 * + 右上状态胶囊（带设置齿轮，点它进设置）+ 地图按钮。
 * 卡片长按可拖动到桌面任意位置，长按不动松开出卡片菜单。
 */
public class DeskView extends View {

    public interface Host {
        void openSettings();
        void openAppPicker();
        void openAppMenu(int slotIndex);
        void openCardMenu(int cardIndex);
        void openAddCard();
        void openApp(String pkg);
        void locate();
        void openDrawer();
        void openCardApp(int cardIndex);
        void onMediaPrev();
        void onMediaPlayPause();
        void onMediaNext();
    }

    private static final int INK = 0xFF14181D;
    private static final int MUTED = 0xFF7A828C;
    private static final int ACCENT = 0xFF2BA7A2;
    private static final int[] SLOT_COLORS = {
            0xFF1AA25B, 0xFFF2A516, 0xFF2F7CF6, 0xFFE0457B,
            0xFF3B82F6, 0xFF0EA5A4, 0xFF8B5CF6, 0xFFEF6C2E};
    /** 未摆过的卡片的默认中心位置（屏幕宽/高比例） */
    private static final int[][] DEFAULT_GRID = {
            {4, 0}, {0, 0}, {6, 0}, {4, 3}, {4, 2}};
    private static final int SCREENS_WIDE = 4; // 一块连续桌面：4 屏宽，不翻页

    private static class Slot {
        String pkg;
        RectF r;
        Slot(String p, RectF rr) { pkg = p; r = rr; }
    }

    private final Host host;
    private Prefs prefs;
    private MapBackdrop map;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();

    private final List<Prefs.Card> cards = new ArrayList<Prefs.Card>();
    private final List<String> dockApps = new ArrayList<String>();
    private final List<Slot> slots = new ArrayList<Slot>();
    private final List<RectF> cardRects = new ArrayList<RectF>(); // 世界坐标（x 可超出屏幕，按页滚动）

    private WeatherClient.Now weather;
    private MediaWatcher.Info media = new MediaWatcher.Info();
    private long mediaAt;
    private List<Lyrics.Line> lyrics;
    private Typeface fontRegular = Typeface.DEFAULT, fontBold = Typeface.DEFAULT_BOLD;
    private float fontScale = 1f;

    private float density;
    private int W, H;
    private boolean landscape;
    private float ck = 1f;
    private float cellW = 1f, cellH = 1f;
    private int gridCols = 1, gridRows = 1, totalCols = 1;
    private float scrollX;
    private boolean drawerOpen;

    private final RectF dockRect = new RectF();
    private final RectF settingsRect = new RectF();
    private final RectF gridRect = new RectF(); // 卡片可用区域（避开 dock 和状态胶囊）
    private final RectF zoomInRect = new RectF(), zoomOutRect = new RectF(), locateRect = new RectF();
    private final RectF drawerRect = new RectF();
    private final RectF musicPrev = new RectF(), musicPlay = new RectF(), musicNext = new RectF();

    private boolean hasSpeed;
    private int batteryPct = -1;
    private boolean wifiOn, btOn;

    private boolean bgDark;

    private final HashMap<String, Bitmap> carModels = new HashMap<String, Bitmap>();
    private String carTintKey = "";
    private Bitmap carTinted;
    private Bitmap bgImage;
    private final Map<String, Bitmap> iconCache = new HashMap<String, Bitmap>();
    private final Map<String, Bitmap> appIcons = new HashMap<String, Bitmap>();

    // touch
    private boolean moved, longFired;
    private float downX, downY, lastX, lastY;
    private int pressedCard = -1, pressedSlot = -1;
    private int dragging = -1;
    private float dragOffX, dragOffY;
    private boolean dragMoved;
    private boolean onMapArea;
    private int editCard = -1;
    private boolean dragArmed;
    private OverScroller scroller;
    private VelocityTracker vt;
    private final RectF editBtnEdit = new RectF(), editBtnDrag = new RectF(), editBtnAdd = new RectF(), editBarRect = new RectF();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable longPressR = new Runnable() {
        public void run() {
            longFired = true;
            if (pressedCard >= 0) { enterEdit(pressedCard); return; }
            if (pressedSlot >= 0) { host.openAppMenu(pressedSlot); return; }
            if (dockRect.contains(downX, downY)) { host.openAppPicker(); return; }
            host.openAddCard(); // 长按空白桌面：添加卡片
        }
    };

    public DeskView(Context c, Host h) {
        super(c);
        host = h;
        scroller = new OverScroller(c);
        density = c.getResources().getDisplayMetrics().density;
        if (density <= 0) density = 1f;
        setFocusable(true);
    }

    public void attach(Prefs p, MapBackdrop m) {
        prefs = p;
        map = m;
        applyFont(p.fontName(), p.fontScale());
        applyDpi(p.customDpi());
        reload();
    }

    /** 自定义 DPI（0 = 跟随系统）：直接改桌面用的 density，再重排。 */
    public void applyDpi(int dpi) {
        float d = dpi > 0 ? dpi / 160f : getResources().getDisplayMetrics().density;
        if (d <= 0) d = 1f;
        density = d;
        if (W > 0 && H > 0) layoutRegions();
        invalidate();
    }

    /** 桌面字体 / 字号缩放（80%..140%）。 */
    public void applyFont(String name, int scalePct) {
        String n = (name == null || name.length() == 0) ? "default" : name;
        if ("default".equals(n)) {
            fontRegular = Typeface.DEFAULT;
            fontBold = Typeface.DEFAULT_BOLD;
        } else {
            try {
                fontRegular = Typeface.create(n, Typeface.NORMAL);
                fontBold = Typeface.create(n, Typeface.BOLD);
            } catch (Throwable t) {
                fontRegular = Typeface.DEFAULT;
                fontBold = Typeface.DEFAULT_BOLD;
            }
        }
        fontScale = Math.max(0.8f, Math.min(1.4f, scalePct / 100f));
        invalidate();
    }

    public void reload() {
        if (prefs == null) return;
        cards.clear();
        cards.addAll(prefs.cards());
        dockApps.clear();
        dockApps.addAll(prefs.dock());
        loadBgImage();
        computeBgDark();
        if (map != null) map.markerRadius = dp(19);
        layoutRegions();
        invalidate();
    }

    // ── 数据入口 ──

    public void setWeather(WeatherClient.Now n) { weather = n; invalidate(); }

    public void setMedia(MediaWatcher.Info i) {
        media = i == null ? new MediaWatcher.Info() : i;
        mediaAt = SystemClock.uptimeMillis();
        invalidate();
    }

    public void setLyrics(List<Lyrics.Line> lines) { lyrics = lines; invalidate(); }

    public boolean hasLyrics() { return lyrics != null && !lyrics.isEmpty(); }

    public void setStatus(int battery, boolean wifi, boolean bt) {
        batteryPct = battery; wifiOn = wifi; btOn = bt;
        invalidate();
    }

    public void onLocation(Location l) {
        if (l == null) return;
        hasSpeed = l.hasSpeed();
        float kmh = hasSpeed ? l.getSpeed() * 3.6f : 0f;
        float br = l.hasBearing() ? l.getBearing() : 0f;
        if (map != null) map.onLocation(l.getLatitude(), l.getLongitude(), br, kmh);
        invalidate();
    }

    // ── 卡片 / dock 操作（Activity 调用） ──

    public int cardCount() { return cards.size(); }

    public Prefs.Card card(int i) { return cards.get(i); }

    /** 新卡片自动放到最近的空格子里；桌面没空位就返回 false。 */
    public boolean addCard(String type) {
        Prefs.Card c = new Prefs.Card(type);
        int sc = Math.max(1, Math.min(spanW(c), totalCols));
        int sr = Math.max(1, Math.min(spanH(c), gridRows));
        int[] f = findFreeCell(-1, sc, sr);
        if (f == null) return false;
        c.gx = f[0]; c.gy = f[1];
        cards.add(c);
        if (prefs != null) prefs.saveCards(cards);
        layoutCards();
        invalidate();
        return true;
    }

    public void setCardType(int i, String type) {
        if (i < 0 || i >= cards.size()) return;
        cards.get(i).type = type;
        if (prefs != null) prefs.saveCards(cards);
        layoutCards();
        invalidate();
    }

    /** 改大小；放大后占的格子跟别的卡片撞了会自动挪到空位，没空位就不改。 */
    public boolean setCardSize(int i, int size) {
        if (i < 0 || i >= cards.size()) return false;
        Prefs.Card c = cards.get(i);
        int old = c.size;
        int ns = Math.max(0, Math.min(4, size));
        if (ns == old) return true;
        c.size = ns;
        int sc = Math.max(1, Math.min(spanW(c), totalCols));
        int sr = Math.max(1, Math.min(spanH(c), gridRows));
        int gx = Math.max(0, Math.min(totalCols - sc, c.gx < 0 ? 0 : c.gx));
        int gy = Math.max(0, Math.min(gridRows - sr, c.gy < 0 ? 0 : c.gy));
        if (overlapsOther(i, gx, gy, sc, sr)) {
            int[] f = findFreeCell(i, sc, sr);
            if (f == null) { c.size = old; return false; }
            gx = f[0]; gy = f[1];
        }
        c.gx = gx; c.gy = gy;
        if (prefs != null) prefs.saveCards(cards);
        layoutCards();
        invalidate();
        return true;
    }

    public void setCardApp(int i, String pkg) {
        if (i < 0 || i >= cards.size()) return;
        cards.get(i).app = pkg == null ? "" : pkg;
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public void setCarModel(int i, String model) {
        if (i < 0 || i >= cards.size()) return;
        cards.get(i).carModel = model == null || model.length() == 0 ? "s311" : model;
        if (prefs != null) prefs.saveCards(cards);
        carBitmapFor(cards.get(i).carModel);
        invalidate();
    }

    public void setCarPaint(int i, int color) {
        if (i < 0 || i >= cards.size()) return;
        cards.get(i).carPaint = color;
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public void removeCard(int i) {
        if (i < 0 || i >= cards.size()) return;
        cards.remove(i);
        if (prefs != null) prefs.saveCards(cards);
        layoutCards();
        invalidate();
    }

    /** 单张卡片外观（只改这张卡片；dock / 胶囊有各自的设置）。 */
    public void setCardStyle(int i, int alpha, int color, float radius) {
        if (i < 0 || i >= cards.size()) return;
        Prefs.Card c = cards.get(i);
        c.alpha = Math.max(0, Math.min(100, alpha));
        c.color = color & 0xFFFFFF;
        c.radius = Math.max(0, Math.min(40, radius));
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public void applyAllAlpha(int a) {
        a = Math.max(0, Math.min(100, a));
        for (Prefs.Card c : cards) c.alpha = a;
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public void applyAllRadius(float r) {
        r = Math.max(0, Math.min(40, r));
        for (Prefs.Card c : cards) c.radius = r;
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public void applyAllColor(int rgb) {
        for (Prefs.Card c : cards) c.color = rgb & 0xFFFFFF;
        if (prefs != null) prefs.saveCards(cards);
        invalidate();
    }

    public int firstAlpha() { return cards.isEmpty() ? 92 : cards.get(0).alpha; }

    public float firstRadius() { return cards.isEmpty() ? 24f : cards.get(0).radius; }

    // dock / 右上胶囊分别单独设置
    public int dockAlpha() { return prefs == null ? 92 : prefs.dockAlpha(); }
    public float dockRadius() { return prefs == null ? 24f : prefs.dockRadius(); }
    public void applyDockAlpha(int a) { if (prefs != null) { prefs.setDockAlpha(a); invalidate(); } }
    public void applyDockRadius(float r) { if (prefs != null) { prefs.setDockRadius(r); invalidate(); } }
    public void applyDockColor(int c) { if (prefs != null) { prefs.setDockColor(c); invalidate(); } }
    public int pillAlpha() { return prefs == null ? 92 : prefs.pillAlpha(); }
    public float pillRadius() { return prefs == null ? 24f : prefs.pillRadius(); }
    public void applyPillAlpha(int a) { if (prefs != null) { prefs.setPillAlpha(a); invalidate(); } }
    public void applyPillRadius(float r) { if (prefs != null) { prefs.setPillRadius(r); invalidate(); } }
    public void applyPillColor(int c) { if (prefs != null) { prefs.setPillColor(c); invalidate(); } }

    public boolean hasDock(String pkg) { return dockApps.contains(pkg); }

    public boolean addDock(String pkg) {
        if (dockApps.contains(pkg)) return false;
        if (dockApps.size() >= dockCapacity()) return false;
        dockApps.add(pkg);
        if (prefs != null) prefs.saveDock(dockApps);
        layoutSlotsAndGear();
        invalidate();
        return true;
    }

    public void removeDock(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= slots.size()) return;
        String pkg = slots.get(slotIndex).pkg;
        dockApps.remove(pkg);
        if (prefs != null) prefs.saveDock(dockApps);
        layoutSlotsAndGear();
        invalidate();
    }

    public String dockSlotPkg(int slotIndex) {
        return (slotIndex >= 0 && slotIndex < slots.size()) ? slots.get(slotIndex).pkg : null;
    }

    public int dockCapacity() {
        if (dockRect.width() <= 0) return 6;
        if (landscape) {
            float startY = dockRect.top + dp(96);
            float maxY = dockRect.bottom - dp(44) - dp(46) - dp(8);
            return Math.max(0, (int) ((maxY - startY) / (dp(42) + dp(10))));
        }
        float startX = dockRect.left + dp(150);
        float maxX = dockRect.right - dp(44) - dp(42) - dp(6);
        return Math.max(0, (int) ((maxX - startX) / (dp(40) + dp(8))));
    }

    // ── 布局 ──

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        W = w; H = h;
        landscape = w >= h;
        if (map != null) map.setViewport(w, h);
        layoutRegions();
    }

    private void layoutRegions() {
        if (W == 0 || H == 0) return;
        landscape = W >= H;
        float pad = dp(10);
        float bs = dp(42), bgap = dp(8);
        float btnsH = 3 * bs + 2 * bgap;

        if (landscape) {
            dockRect.set(pad, dp(12), pad + dp(62), H - dp(12));
            float bx = W - pad - bs;
            float by = H / 2f - btnsH / 2f;
            zoomInRect.set(bx, by, bx + bs, by + bs);
            zoomOutRect.set(bx, by + bs + bgap, bx + bs, by + 2 * bs + bgap);
            locateRect.set(bx, by + 2 * (bs + bgap), bx + bs, by + 3 * bs + 2 * bgap);
        } else {
            dockRect.set(pad, H - pad - dp(64), W - pad, H - pad);
            float bx = W - pad - bs;
            float by = dockRect.top - dp(8) - btnsH;
            zoomInRect.set(bx, by, bx + bs, by + bs);
            zoomOutRect.set(bx, by + bs + bgap, bx + bs, by + 2 * bs + bgap);
            locateRect.set(bx, by + 2 * (bs + bgap), bx + bs, by + 3 * bs + 2 * bgap);
        }

        // 卡片区域：横屏左边避开 dock、竖屏下边避开 dock（不再避让状态胶囊）
        float m = dp(10);
        if (landscape) {
            gridRect.set(dockRect.right + m, m, W - m, H - m);
        } else {
            gridRect.set(m, m, W - m, dockRect.top - m);
        }
        computeGrid();

        ensurePositions();
        resolveOverlaps();
        layoutSlotsAndGear();
        layoutCards();
    }

    private void computeGrid() {
        float gw = gridRect.width(), gh = gridRect.height();
        if (gw <= 0 || gh <= 0) {
            gridCols = 1; gridRows = 1; cellW = 1f; cellH = 1f; totalCols = SCREENS_WIDE;
            return;
        }
        float cell = Math.min(gw, gh) / 4f;   // 基准格 = 卡片区短边 1/4
        if (W >= H) {
            gridRows = 4;
            gridCols = Math.max(3, (int) (gw / cell));
        } else {
            gridCols = 4;
            gridRows = Math.max(3, (int) (gh / cell));
        }
        cellW = gw / (float) gridCols;
        cellH = gh / (float) gridRows;
        totalCols = gridCols * SCREENS_WIDE;
        if (scrollX < 0) scrollX = 0;
        if (scrollX > maxScrollX()) scrollX = maxScrollX();
    }

    /** 最大横向滚动距离 = 最右边卡片到哪就滚到哪（至少一屏宽，右边没卡片就划不过去）。 */
    private float maxScrollX() {
        float right = gridRect.width();
        for (int i = 0; i < cards.size(); i++) {
            Prefs.Card c = cards.get(i);
            int sc = Math.max(1, Math.min(spanW(c), totalCols));
            int gx = Math.max(0, Math.min(totalCols - sc, c.gx < 0 ? 0 : c.gx));
            float edge = (gx + sc) * cellW + dp(5);
            if (edge > right) right = edge;
        }
        return Math.max(0f, right - gridRect.width());
    }

    /** 松手后的惯性滚动（OverScroller，带减速和边界回弹）。 */
    private void flingX(float velocityX) {
        if (scroller == null) return;
        float sx = Math.max(0f, Math.min(maxScrollX(), scrollX));
        scroller.fling(Math.round(sx), 0, Math.round(-velocityX), 0,
                0, Math.round(maxScrollX()), 0, 0);
        postInvalidateOnAnimation();
    }

    private void ensurePositions() {
        boolean changed = false;
        for (int i = 0; i < cards.size(); i++) {
            Prefs.Card c = cards.get(i);
            if (c.gx < 0 || c.gy < 0) {
                int[] d = DEFAULT_GRID[Math.min(i, DEFAULT_GRID.length - 1)];
                int sc = Math.max(1, Math.min(spanW(c), totalCols));
                int sr = Math.max(1, Math.min(spanH(c), gridRows));
                c.gx = Math.max(0, Math.min(totalCols - sc, d[0]));
                c.gy = Math.max(0, Math.min(gridRows - sr, d[1]));
                changed = true;
            }
        }
        if (changed && prefs != null) prefs.saveCards(cards);
    }

    private void layoutSlotsAndGear() {
        slots.clear();
        if (dockRect.width() <= 0) return;
        float cx = dockRect.centerX(), cy = dockRect.centerY();
        if (landscape) {
            float sz = dp(42), gap = dp(10);
            float y = dockRect.top + dp(96);
            float rad = Math.min(Math.min(dp(prefs == null ? 24f : prefs.dockRadius()), dockRect.width() / 2f), dockRect.height() / 2f);
            float dcy = dockRect.bottom - rad;
            drawerRect.set(cx - dp(21), dcy - dp(21), cx + dp(21), dcy + dp(21));
            settingsRect.set(cx - dp(20), drawerRect.top - dp(46), cx + dp(20), drawerRect.top - dp(6));
            float maxY = settingsRect.top - dp(8);
            for (int i = 0; i < dockApps.size(); i++) {
                if (y + sz > maxY) break;
                slots.add(new Slot(dockApps.get(i), new RectF(cx - sz / 2, y, cx + sz / 2, y + sz)));
                y += sz + gap;
            }
        } else {
            float sz = dp(40), gap = dp(8);
            float x = dockRect.left + dp(150);
            float rad2 = Math.min(Math.min(dp(prefs == null ? 24f : prefs.dockRadius()), dockRect.width() / 2f), dockRect.height() / 2f);
            float dcx2 = dockRect.right - rad2;
            drawerRect.set(dcx2 - dp(20), cy - dp(20), dcx2 + dp(20), cy + dp(20));
            settingsRect.set(drawerRect.left - dp(42), cy - dp(20), drawerRect.left - dp(4), cy + dp(20));
            float maxX = settingsRect.left - dp(6);
            for (int i = 0; i < dockApps.size(); i++) {
                if (x + sz > maxX) break;
                slots.add(new Slot(dockApps.get(i), new RectF(x, cy - sz / 2, x + sz, cy + sz / 2)));
                x += sz + gap;
            }
        }
    }

    // ── 网格占位：卡片之间不能叠加 ──

    private int spanW(Prefs.Card c) { return c.size == 0 ? 1 : 2; }
    private int spanH(Prefs.Card c) {
        if (c.size == 1) return 1;
        if (c.size == 2) return 2;
        if (c.size == 3) return 4;
        if (c.size == 4) return 3; // 2×3
        return 1;
    }

    private boolean overlapsOther(int idx, int gx, int gy, int sc, int sr) {
        for (int j = 0; j < cards.size(); j++) {
            if (j == idx) continue;
            Prefs.Card o = cards.get(j);
            int osc = Math.max(1, Math.min(spanW(o), totalCols));
            int osr = Math.max(1, Math.min(spanH(o), gridRows));
            int ogx = Math.max(0, Math.min(totalCols - osc, o.gx < 0 ? 0 : o.gx));
            int ogy = Math.max(0, Math.min(gridRows - osr, o.gy < 0 ? 0 : o.gy));
            if (gx < ogx + osc && gx + sc > ogx && gy < ogy + osr && gy + sr > ogy) return true;
        }
        return false;
    }

    private int[] findFreeCell(int idx, int sc, int sr) {
        for (int gy = 0; gy <= gridRows - sr; gy++) {
            for (int gx = 0; gx <= totalCols - sc; gx++) {
                if (!overlapsOther(idx, gx, gy, sc, sr)) return new int[]{gx, gy};
            }
        }
        return null;
    }

    /** 位置冲突（换分辨率 / 放大卡片后撞了）时，把后面的卡片挪到最近的空格子。 */
    private void resolveOverlaps() {
        boolean changed = false;
        boolean[] occ = new boolean[totalCols * gridRows];
        for (int i = 0; i < cards.size(); i++) {
            Prefs.Card c = cards.get(i);
            int sc = Math.max(1, Math.min(spanW(c), totalCols));
            int sr = Math.max(1, Math.min(spanH(c), gridRows));
            int gx = Math.max(0, Math.min(totalCols - sc, c.gx < 0 ? 0 : c.gx));
            int gy = Math.max(0, Math.min(gridRows - sr, c.gy < 0 ? 0 : c.gy));
            boolean clash = false;
            for (int yy = gy; yy < gy + sr && !clash; yy++)
                for (int xx = gx; xx < gx + sc; xx++) if (occ[yy * totalCols + xx]) { clash = true; break; }
            if (clash) {
                boolean found = false;
                for (int yy = 0; yy <= gridRows - sr && !found; yy++) {
                    for (int xx = 0; xx <= totalCols - sc && !found; xx++) {
                        boolean c2 = false;
                        for (int y2 = yy; y2 < yy + sr && !c2; y2++)
                            for (int x2 = xx; x2 < xx + sc; x2++) if (occ[y2 * totalCols + x2]) { c2 = true; break; }
                        if (!c2) { gx = xx; gy = yy; found = true; }
                    }
                }
            }
            if (gx != c.gx || gy != c.gy) { c.gx = gx; c.gy = gy; changed = true; }
            for (int yy = gy; yy < gy + sr; yy++)
                for (int xx = gx; xx < gx + sc; xx++) occ[yy * totalCols + xx] = true;
        }
        if (changed && prefs != null) prefs.saveCards(cards);
    }

    /** 每张卡片对齐到网格（左上角 gx/gy；尺寸：1×1 / 2×1 / 2×2 / 2×4 格）。世界坐标，x 跨页。 */
    private void layoutCards() {
        cardRects.clear();
        if (W == 0 || H == 0) return;
        float gap = dp(5);
        for (int i = 0; i < cards.size(); i++) {
            Prefs.Card c = cards.get(i);
            int sc = Math.max(1, Math.min(spanW(c), totalCols));
            int sr = Math.max(1, Math.min(spanH(c), gridRows));
            int gx = Math.max(0, Math.min(totalCols - sc, c.gx < 0 ? 0 : c.gx));
            int gy = Math.max(0, Math.min(gridRows - sr, c.gy < 0 ? 0 : c.gy));
            float l = gridRect.left + gx * cellW + gap, t = gridRect.top + gy * cellH + gap;
            float r = gridRect.left + (gx + sc) * cellW - gap, b = gridRect.top + (gy + sr) * cellH - gap;
            if (r - l < dp(40)) r = l + dp(40);
            if (b - t < dp(40)) b = t + dp(40);
            cardRects.add(new RectF(l, t, r, b));
        }
        if (scrollX < 0) scrollX = 0;
        if (scrollX > maxScrollX()) scrollX = maxScrollX();
    }

    private boolean hitCard(int i, float x, float y) {
        return i >= 0 && i < cardRects.size() && hit(cardRects.get(i), x + scrollX, y);
    }

    public int dockSurfaceColor() {
        return prefs == null ? 0xF2FFFFFF : surfaceColor(prefs.dockColor(), prefs.dockAlpha());
    }

    public boolean dockSurfaceDark() {
        return prefs != null && surfaceDark(prefs.dockColor(), prefs.dockAlpha());
    }

    private float naturalW(String type) {
        if ("weather".equals(type)) return dp(320);
        if ("music".equals(type)) return dp(300);
        if ("map".equals(type)) return dp(240);
        if ("speed".equals(type)) return dp(240);
        if ("car".equals(type)) return dp(260);
        return dp(240);
    }

    private float naturalH(String type) {
        if ("weather".equals(type)) return dp(352);
        if ("music".equals(type)) return dp(158);
        if ("map".equals(type)) return dp(200);
        if ("speed".equals(type)) return dp(150);
        if ("car".equals(type)) return dp(200);
        return dp(150);
    }

    public void setDrawerOpen(boolean b) { drawerOpen = b; invalidate(); }

    /** 抽屉弹出的区域（在 dock 之外，整块卡片区）。 */
    public RectF drawerArea() {
        RectF r = new RectF();
        if (landscape) r.set(dockRect.right + dp(10), dockRect.top, W - dp(10), dockRect.bottom);
        else r.set(dp(10), dp(10), W - dp(10), dockRect.top - dp(10));
        return r;
    }

    // ── 工具 ──

    private float dp(float v) { return v * density; }
    private float cd(float v) { return dp(v) * ck; }

    private void text(Canvas c, String s, float x, float y, float size, int color, boolean bold) {
        tp.setTypeface(bold ? fontBold : fontRegular);
        tp.setTextSize(size * fontScale);
        tp.setColor(color);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText(s, x, y, tp);
    }

    private void textRight(Canvas c, String s, float x, float y, float size, int color, boolean bold) {
        tp.setTypeface(bold ? fontBold : fontRegular);
        tp.setTextSize(size * fontScale);
        tp.setColor(color);
        tp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(s, x, y, tp);
    }

    private void textCenter(Canvas c, String s, float x, float y, float size, int color, boolean bold) {
        tp.setTypeface(bold ? fontBold : fontRegular);
        tp.setTextSize(size * fontScale);
        tp.setColor(color);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, tp);
    }

    private String ellipsize(String s, float px, boolean bold, float maxW) {
        tp.setTypeface(bold ? fontBold : fontRegular);
        tp.setTextSize(px * fontScale);
        return TextUtils.ellipsize(s == null ? "" : s, tp, maxW, TextUtils.TruncateAt.END).toString();
    }

    private Bitmap icon(String name) {
        Bitmap b = iconCache.get(name);
        if (b == null) {
            try {
                java.io.InputStream in = getContext().getAssets().open("ic/" + name + ".png");
                b = BitmapFactory.decodeStream(in);
                in.close();
            } catch (Throwable t) { b = null; }
            iconCache.put(name, b);
        }
        return b;
    }

    private void drawIcon(Canvas c, String name, float cx, float cy, float size, int color) {
        Bitmap b = icon(name);
        if (b == null) return;
        bitmapPaint.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        c.drawBitmap(b, null, new RectF(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2), bitmapPaint);
        bitmapPaint.setColorFilter(null);
    }

    private Bitmap appIcon(String pkg) {
        if (appIcons.containsKey(pkg)) return appIcons.get(pkg);
        Bitmap b = null;
        try {
            Drawable d = getContext().getPackageManager().getApplicationIcon(pkg);
            int sz = (int) dp(96);
            Bitmap bm = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            Canvas cc = new Canvas(bm);
            d.setBounds(0, 0, sz, sz);
            d.draw(cc);
            b = bm;
        } catch (Throwable ignored) { }
        appIcons.put(pkg, b);
        return b;
    }

    /** 车模素材：carphotos/<model>.png（10 个内置车模），按 model 缓存。 */
    private Bitmap carBitmapFor(String model) {
        String m = (model == null || model.length() == 0) ? "s311" : model;
        Bitmap b = carModels.get(m);
        if (b != null) return b;
        try {
            java.io.InputStream in = getContext().getAssets().open("carphotos/" + m + ".png");
            b = BitmapFactory.decodeStream(in);
            in.close();
        } catch (Throwable t) { b = null; }
        if (b != null) carModels.put(m, b);
        return b;
    }

    /** 车漆上色：按原图明暗重新着色（暗部保持中性、高光偏白、原色部位保留），单张缓存。 */
    private Bitmap paintedCar(String model, int paint) {
        Bitmap base = carBitmapFor(model);
        if (base == null || paint == 0) return base;
        String key = model + "|" + paint;
        if (key.equals(carTintKey) && carTinted != null) return carTinted;
        try {
            int w = base.getWidth(), h = base.getHeight();
            int[] px = new int[w * h];
            base.getPixels(px, 0, w, 0, 0, w, h);
            float pr = ((paint >> 16) & 0xFF) / 255f;
            float pg = ((paint >> 8) & 0xFF) / 255f;
            float pb = (paint & 0xFF) / 255f;
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                int a = (c >>> 24) & 0xFF;
                if (a == 0) continue;
                float R = ((c >> 16) & 0xFF) / 255f;
                float G = ((c >> 8) & 0xFF) / 255f;
                float B = (c & 0xFF) / 255f;
                float lum = 0.2126f * R + 0.7152f * G + 0.0722f * B;
                float sat = Math.max(R, Math.max(G, B)) - Math.min(R, Math.min(G, B));
                float shade = 0.20f + 0.80f * lum;
                float spec = smooth01(0.72f, 0.97f, lum);
                float rr = pr * shade + (1f - pr) * spec * 0.90f;
                float gg = pg * shade + (1f - pg) * spec * 0.90f;
                float bb = pb * shade + (1f - pb) * spec * 0.90f;
                // 只喷车漆面：暗部（玻璃/轮毂/格栅/阴影）不喷；原图带颜色的部位（座椅/尾灯）保持原样
                float paintW = smooth01(0.50f, 0.68f, lum);
                float keep = smooth01(0.10f, 0.25f, sat);
                float pw = paintW * (1f - keep);
                rr = rr * pw + R * (1f - pw);
                gg = gg * pw + G * (1f - pw);
                bb = bb * pw + B * (1f - pw);
                px[i] = (a << 24) | (to255(rr) << 16) | (to255(gg) << 8) | to255(bb);
            }
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            carTinted = out;
            carTintKey = key;
            return out;
        } catch (Throwable t) { return base; }
    }

    private static float smooth01(float a, float b, float x) {
        if (b <= a) return x >= b ? 1f : 0f;
        float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
        return t * t * (3f - 2f * t);
    }

    private static int to255(float v) {
        int i = Math.round(v * 255f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private void loadBgImage() {
        bgImage = null;
        if (prefs == null || !"image".equals(prefs.bgMode())) return;
        String p = prefs.bgImage();
        if (p == null || p.length() == 0) return;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(p, o);
            int sample = 1;
            while (o.outWidth / sample > 2048 || o.outHeight / sample > 2048) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            bgImage = BitmapFactory.decodeFile(p, o);
        } catch (Throwable ignored) { }
    }

    private void computeBgDark() {
        bgDark = false;
        if (prefs == null) return;
        String mode = prefs.bgMode();
        if ("color".equals(mode)) {
            bgDark = luminance(prefs.bgColor()) < 0.5f;
        } else if ("image".equals(mode) && bgImage != null) {
            try {
                Bitmap s = Bitmap.createScaledBitmap(bgImage, 1, 1, true);
                int p = s.getPixel(0, 0);
                if (s != bgImage) s.recycle();
                bgDark = luminance(p) < 0.5f;
            } catch (Throwable ignored) { }
        }
    }

    private static float luminance(int rgb) {
        float r = ((rgb >> 16) & 0xFF) / 255f;
        float g = ((rgb >> 8) & 0xFF) / 255f;
        float b = (rgb & 0xFF) / 255f;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private boolean surfaceDark(int rgb, int alphaPct) {
        int base = bgDark ? 0x26282D : 0xECEFF1;
        float a = Math.max(0, Math.min(100, alphaPct)) / 100f;
        float r = ((rgb >> 16) & 0xFF) * a + ((base >> 16) & 0xFF) * (1 - a);
        float g = ((rgb >> 8) & 0xFF) * a + ((base >> 8) & 0xFF) * (1 - a);
        float b = (rgb & 0xFF) * a + (base & 0xFF) * (1 - a);
        float l = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f;
        return l < 0.55f;
    }

    private static int surfaceColor(int rgb, int alphaPct) {
        int a = Math.round(255 * Math.max(0, Math.min(100, alphaPct)) / 100f);
        return (a << 24) | (rgb & 0xFFFFFF);
    }

    private static boolean hit(RectF r, float x, float y) {
        return r.width() > 0 && x >= r.left && x <= r.right && y >= r.top && y <= r.bottom;
    }

    // ── 绘制 ──

    @Override protected void onDraw(Canvas c) {
        if (prefs == null || W == 0 || H == 0) return;
        if (scroller != null && !scroller.isFinished() && scroller.computeScrollOffset()) {
            scrollX = scroller.getCurrX();
            postInvalidateOnAnimation();
        }
        String mode = prefs.bgMode();
        if ("image".equals(mode) && bgImage != null) {
            drawCover(c, bgImage);
        } else if ("color".equals(mode)) {
            c.drawColor(prefs.bgColor());
        } else {
            if (map != null) map.draw(c);
            if (map != null && !map.hasCenter()) {
                textCenter(c, "等待 GPS 定位…", W / 2f, H / 2f, dp(15), bgDark ? 0xFFFFFFFF : MUTED, false);
            }
            textRight(c, "© 高德地图", W - dp(12), H - dp(10), dp(10), bgDark ? 0x99FFFFFF : 0x99000000, false);
        }

        musicPrev.setEmpty(); musicPlay.setEmpty(); musicNext.setEmpty();
        if (!drawerOpen) {
            for (int i = 0; i < cards.size() && i < cardRects.size(); i++) {
                RectF wr = cardRects.get(i);
                float left = wr.left - scrollX, right = wr.right - scrollX;
                if (right < 0 || left > W) continue;
                drawCard(c, cards.get(i), new RectF(left, wr.top, right, wr.bottom), i == dragging);
            }
        }

        drawDock(c);
        drawZoomButtons(c);
        drawEditMode(c);
    }

    private void drawCover(Canvas c, Bitmap b) {
        float bw = b.getWidth(), bh = b.getHeight();
        float sc = Math.max(W / bw, H / bh);
        float dw = bw * sc, dh = bh * sc;
        RectF dst = new RectF((W - dw) / 2f, (H - dh) / 2f, (W + dw) / 2f, (H + dh) / 2f);
        bitmapPaint.setColorFilter(null);
        c.drawBitmap(b, null, dst, bitmapPaint);
    }

    private void drawCenterCrop(Canvas c, Bitmap b, RectF area) {
        float bw = b.getWidth(), bh = b.getHeight();
        if (bw <= 0 || bh <= 0) return;
        float sc = Math.max(area.width() / bw, area.height() / bh);
        float dw = bw * sc, dh = bh * sc;
        float left = area.centerX() - dw / 2f, top = area.centerY() - dh / 2f;
        bitmapPaint.setColorFilter(null);
        c.drawBitmap(b, null, new RectF(left, top, left + dw, top + dh), bitmapPaint);
    }

    private void drawCard(Canvas c, Prefs.Card card, RectF r, boolean lifted) {
        float h = r.height();
        float rad = Math.min(Math.min(dp(card.radius), h / 2f), r.width() / 2f);
        fill.setColor(lifted ? 0x33000000 : 0x14000000);
        float so = lifted ? dp(6) : dp(2);
        c.drawRoundRect(new RectF(r.left, r.top + so, r.right, r.bottom + so), rad, rad, fill);
        fill.setColor(surfaceColor(card.color, card.alpha));
        c.drawRoundRect(r, rad, rad, fill);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1));
        stroke.setColor(lifted ? 0x33FFFFFF : 0x14000000);
        c.drawRoundRect(r, rad, rad, stroke);

        boolean dark = surfaceDark(card.color, card.alpha);
        int ink = dark ? 0xFFFFFFFF : INK;
        int muted = dark ? 0xB8FFFFFF : MUTED;
        float nw = naturalW(card.type), nh = naturalH(card.type);
        ck = Math.min(1f, Math.min(r.width() / nw, r.height() / nh));
        if (ck < 0.45f) ck = 0.45f;
        if ("music".equals(card.type)) {
            // 音乐卡片：标题 / 封面 / 歌词 / 控制键都随卡片大小缩放（可放大到 1.4 倍）
            ck = Math.max(0.55f, Math.min(1.4f, Math.min(r.width() / dp(300), r.height() / dp(158))));
        }

        if ("weather".equals(card.type)) drawWeather(c, r, ink, muted);
        else if ("music".equals(card.type)) drawMusic(c, r, ink, muted);
        else if ("map".equals(card.type)) drawMapCard(c, r, card, ink, muted);
        else if ("speed".equals(card.type)) drawSpeed(c, r, ink, muted);
        else if ("car".equals(card.type)) drawCar(c, r, card, muted);
        ck = 1f;
    }

    private void drawWeather(Canvas c, RectF r, int ink, int muted) {
        float p = cd(16);
        WeatherClient.Now w = weather;
        text(c, w != null && w.city.length() > 0 ? w.city : "定位中", r.left + p, r.top + p + cd(16), cd(17), ink, true);
        textRight(c, "Open-Meteo", r.right - p, r.top + p + cd(14), cd(10), muted, false);
        float y0 = r.top + p + cd(28);
        if (w != null && !Double.isNaN(w.temp)) {
            drawIcon(c, WeatherClient.codeIcon(w.code, w.day), r.left + p + cd(30), y0 + cd(30), cd(58), ink);
            tp.setTypeface(fontBold);
            tp.setTextSize(cd(48) * fontScale);
            tp.setColor(ink);
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(Math.round(w.temp) + "°", r.left + p + cd(70), y0 + cd(45), tp);
            text(c, WeatherClient.codeLabel(w.code), r.left + p + cd(74), y0 + cd(68), cd(13), muted, false);
            String det = "最高 " + Math.round(w.hi) + "° · 最低 " + Math.round(w.lo) + "° · 降雨 "
                    + (w.rain >= 0 ? w.rain + "%" : "—");
            text(c, det, r.left + p, y0 + cd(96), cd(12), muted, false);
        } else {
            drawIcon(c, "cloud", r.left + p + cd(30), y0 + cd(30), cd(58), muted);
            text(c, "--°", r.left + p + cd(70), y0 + cd(45), cd(48), muted, true);
            text(c, "等待天气数据…", r.left + p, y0 + cd(96), cd(12), muted, false);
        }
        float hbTop = y0 + cd(106);
        float hbH = cd(62);
        RectF hb = new RectF(r.left + p, hbTop, r.right - p, hbTop + hbH);
        fill.setColor(0x15000000);
        c.drawRoundRect(hb, cd(14), cd(14), fill);
        if (w != null && !w.hours.isEmpty()) {
            int n = Math.min(4, w.hours.size());
            float cw = hb.width() / 4f;
            for (int i = 0; i < n; i++) {
                WeatherClient.Hour hh = w.hours.get(i);
                float cx = hb.left + cw * i + cw / 2f;
                textCenter(c, hh.time, cx, hb.top + cd(16), cd(11), muted, false);
                drawIcon(c, WeatherClient.codeIcon(hh.code, hh.day), cx, hb.top + cd(31), cd(18), ink);
                textCenter(c, Math.round(hh.temp) + "°", cx, hb.top + cd(53), cd(13), ink, false);
            }
        } else {
            textCenter(c, "逐时预报", hb.centerX(), hb.top + cd(36), cd(12), muted, false);
        }
        float dy = hbTop + hbH + cd(8);
        if (w != null) {
            int dn = Math.min(4, w.days.size());
            for (int i = 0; i < dn; i++) {
                WeatherClient.Day d = w.days.get(i);
                String name = i == 0 ? "今天" : WeatherClient.weekdayLabel(d.date);
                text(c, name, r.left + p, dy + cd(18), cd(13), ink, false);
                drawIcon(c, WeatherClient.codeIcon(d.code, true), r.centerX() - cd(10), dy + cd(13), cd(18), ink);
                textRight(c, Math.round(d.hi) + "° / " + Math.round(d.lo) + "°", r.right - p, dy + cd(18), cd(13), ink, false);
                dy += cd(26);
            }
        }
        String sun = w != null && w.sunset.length() > 0 ? "日落 " + w.sunset : "日落 --";
        text(c, sun, r.left + p, r.bottom - cd(14), cd(11), muted, false);
    }

    private void drawMusic(Canvas c, RectF r, int ink, int muted) {
        float p = cd(10);
        float topH = cd(34);
        float artSize = cd(34);
        float artTop = r.top + p + (topH - artSize) / 2f;
        RectF art = new RectF(r.left + p, artTop, r.left + p + artSize, artTop + artSize);
        float ar = artSize * 0.28f;
        fill.setColor(0xFFEDF0F3);
        c.drawRoundRect(art, ar, ar, fill);
        if (media != null && media.has && media.art != null) {
            c.save();
            clip.reset();
            clip.addRoundRect(art, ar, ar, Path.Direction.CW);
            c.clipPath(clip);
            drawCenterCrop(c, media.art, art);
            c.restore();
        } else {
            drawIcon(c, "music_note", art.centerX(), art.centerY(), artSize * 0.6f, muted);
        }
        float right = r.right - p;
        float rowCy = r.top + p + topH / 2f;
        float titleX = art.right + cd(10);
        float titleW = Math.max(cd(30), right - titleX);

        if (media == null || !media.has) {
            text(c, "暂无播放", titleX, rowCy + cd(7), cd(20), muted, true);
            text(c, "在车机上放音乐时显示", titleX, rowCy + cd(26), cd(12), muted, false);
            return;
        }
        text(c, ellipsize(media.title, cd(20), true, titleW), titleX, rowCy + cd(7), cd(20), ink, true);

        // 底部播放控制（再大一点、居中）
        float cs = cd(46);
        float rowCy2 = r.bottom - p - cs / 2f;
        float cx = r.centerX();
        float gap = cd(8);
        musicPrev.set(cx - cs * 1.5f - gap, rowCy2 - cs / 2, cx - cs * 0.5f - gap, rowCy2 + cs / 2);
        drawIcon(c, "skip_previous", musicPrev.centerX(), rowCy2, cd(30), ink);
        musicPlay.set(cx - cs / 2, rowCy2 - cs / 2, cx + cs / 2, rowCy2 + cs / 2);
        drawIcon(c, media.playing ? "pause" : "play_arrow", cx, rowCy2, cd(36), ink);
        musicNext.set(cx + cs * 0.5f + gap, rowCy2 - cs / 2, cx + cs * 1.5f + gap, rowCy2 + cs / 2);
        drawIcon(c, "skip_next", musicNext.centerX(), rowCy2, cd(30), ink);

        // 进度条：搬到控制键上方，左右各缩进 12%（变短，不再贴卡片底边/超出圆角）
        float barY = r.bottom - p - cs - cd(6);
        boolean hasBar = media.duration > 0;
        if (hasBar) {
            float inset = Math.max(p, r.width() * 0.12f);
            float barL = r.left + inset, barR = r.right - inset;
            fill.setColor(0x33000000);
            c.drawRoundRect(new RectF(barL, barY, barR, barY + cd(4)), cd(2), cd(2), fill);
            float frac = Math.max(0f, Math.min(1f, (float) media.position / (float) media.duration));
            fill.setColor(ACCENT);
            c.drawRoundRect(new RectF(barL, barY, barL + (barR - barL) * frac, barY + cd(4)),
                    cd(2), cd(2), fill);
        }

        // 歌词区：歌名行和底部（进度条/控制键）之间；显示多少行由区域高度决定
        float lyTop = r.top + p + topH + cd(2);
        float lyBottom = barY - (hasBar ? cd(6) : cd(2));
        drawLyrics(c, r.left + p, lyTop, right, lyBottom, ink, muted);
    }

    /** 歌词：字体随卡片缩放；行数按歌词区高度算，不写死。 */
    private void drawLyrics(Canvas c, float left, float top, float right, float bottom, int ink, int muted) {
        float h = bottom - top;
        if (h < cd(16)) return;
        if (lyrics == null || lyrics.isEmpty()) {
            String sub = media != null && media.has
                    ? (media.artist.length() > 0 ? media.artist : media.album) : "";
            if (sub.length() > 0) {
                textCenter(c, ellipsize(sub, cd(17), false, right - left), (left + right) / 2f,
                        (top + bottom) / 2f + cd(6), cd(17), muted, false);
            } else {
                textCenter(c, "暂无歌词", (left + right) / 2f, (top + bottom) / 2f + cd(6), cd(15), muted, false);
            }
            return;
        }
        long pos = media != null ? media.position : 0;
        if (media != null && media.playing) pos += SystemClock.uptimeMillis() - mediaAt;
        int li = 0;
        for (int i = 0; i < lyrics.size(); i++) {
            if (lyrics.get(i).t <= pos) li = i; else break;
        }
        float lh = cd(28);
        int visible = Math.max(1, (int) (h / lh));
        int start = li - visible / 2;
        if (start < 0) start = 0;
        if (start > lyrics.size() - visible) start = Math.max(0, lyrics.size() - visible);
        float y0 = top + Math.max(0f, (h - visible * lh) / 2f);
        for (int row = 0; row < visible; row++) {
            int idx = start + row;
            if (idx >= lyrics.size()) break;
            boolean cur = idx == li;
            float fs = cur ? cd(21) : cd(16);
            float y = y0 + row * lh + lh / 2f + fs * 0.34f;
            textCenter(c, ellipsize(lyrics.get(idx).text, fs, cur, right - left),
                    (left + right) / 2f, y, fs, cur ? ACCENT : muted, cur);
        }
    }

    private void drawMapCard(Canvas c, RectF r, Prefs.Card card, int ink, int muted) {
        float in = cd(5);
        RectF mr = new RectF(r.left + in, r.top + in, r.right - in, r.bottom - in);
        float rad = Math.max(2f, Math.min(Math.min(dp(card.radius), mr.width() / 2f), mr.height() / 2f) - in);
        c.save();
        clip.reset();
        clip.addRoundRect(mr, rad, rad, Path.Direction.CW);
        c.clipPath(clip);
        if (map != null && map.hasLocation()) {
            map.drawMini(c, mr, 15);
        } else {
            fill.setColor(0xFFE8ECF0);
            c.drawRect(mr, fill);
            textCenter(c, "等待定位…", mr.centerX(), mr.centerY(), cd(13), muted, false);
        }
        c.restore();
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1));
        stroke.setColor(0x14000000);
        c.drawRoundRect(mr, rad, rad, stroke);
    }

    private void drawSpeed(Canvas c, RectF r, int ink, int muted) {
        float p = cd(16);
        text(c, "速度", r.left + p, r.top + p + cd(13), cd(12), muted, false);
        textRight(c, "GPS", r.right - p, r.top + p + cd(13), cd(11), muted, false);
        String num = map != null && map.hasLocation() && hasSpeed ? String.valueOf(Math.round(map.speedKmh())) : "--";
        tp.setTypeface(fontBold);
        tp.setTextSize(cd(60) * fontScale);
        tp.setColor(ink);
        tp.setTextAlign(Paint.Align.LEFT);
        float base = r.bottom - p - cd(8);
        c.drawText(num, r.left + p, base, tp);
        float nw = tp.measureText(num);
        text(c, "km/h", r.left + p + nw + cd(8), base - cd(2), cd(15), muted, false);
    }

    private void drawCar(Canvas c, RectF r, Prefs.Card card, int muted) {
        // 车模背景直接用卡片本身的颜色（不再画固定的浅色渐变）
        Bitmap bm = paintedCar(card.carModel, card.carPaint);
        if (bm != null && bm.getWidth() > 0 && bm.getHeight() > 0) {
            float maxW = r.width() - cd(16);
            float maxH = r.height() - cd(12);
            float sc = Math.min(maxW / bm.getWidth(), maxH / bm.getHeight());
            float bw = bm.getWidth() * sc, bh = bm.getHeight() * sc;
            float left = r.centerX() - bw / 2f;
            float top = r.centerY() - bh / 2f;
            bitmapPaint.setColorFilter(null);
            c.drawBitmap(bm, null, new RectF(left, top, left + bw, top + bh), bitmapPaint);
        } else {
            textCenter(c, "车模", r.centerX(), r.centerY(), cd(16), muted, false);
        }
    }

    private void drawBattery(Canvas c, float cx, float cy, int pct, int ink) {
        float w = dp(20), h = dp(10);
        RectF b = new RectF(cx - w / 2, cy - h / 2, cx + w / 2 - dp(2), cy + h / 2);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.4f));
        stroke.setColor(ink);
        c.drawRoundRect(b, dp(2), dp(2), stroke);
        fill.setColor(ink);
        c.drawRect(b.right + dp(0.5f), cy - dp(2.5f), b.right + dp(2.5f), cy + dp(2.5f), fill);
        if (pct >= 0) {
            float fw = Math.max(0f, (b.width() - dp(3)) * Math.min(1f, pct / 100f));
            c.drawRoundRect(new RectF(b.left + dp(1.5f), b.top + dp(1.5f),
                    b.left + dp(1.5f) + fw, b.bottom - dp(1.5f)), dp(1), dp(1), fill);
        }
    }

    private void drawDock(Canvas c) {
        int ua = prefs.dockAlpha(), uc = prefs.dockColor();
        float ur = prefs.dockRadius();
        float rad = Math.min(dp(ur), Math.min(dockRect.width(), dockRect.height()) / 2f);
        fill.setColor(surfaceColor(uc, ua));
        c.drawRoundRect(dockRect, rad, rad, fill);
        boolean dk = surfaceDark(uc, ua);
        int ink = dk ? 0xFFFFFFFF : INK;
        int muted = dk ? 0xB8FFFFFF : MUTED;
        Calendar cal = Calendar.getInstance();
        String hm = String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
        String[] wd = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        String dt = wd[cal.get(Calendar.DAY_OF_WEEK) - 1] + " " + cal.get(Calendar.DAY_OF_MONTH);
        if (landscape) {
            float cx = dockRect.centerX();
            textCenter(c, hm, cx, dockRect.top + dp(64), dp(19), ink, true);
            textCenter(c, dt, cx, dockRect.top + dp(82), dp(10), muted, false);
        } else {
            float x = dockRect.left + dp(16);
            text(c, hm, x, dockRect.centerY() - dp(1), dp(18), ink, true);
            text(c, dt, x, dockRect.centerY() + dp(15), dp(10), muted, false);
        }
        for (int i = 0; i < slots.size(); i++) {
            Slot s = slots.get(i);
            float rr = Math.min(s.r.width(), s.r.height()) / 2f;
            fill.setColor(SLOT_COLORS[Math.abs(s.pkg.hashCode()) % SLOT_COLORS.length]);
            c.drawCircle(s.r.centerX(), s.r.centerY(), rr, fill);
            Bitmap ic = appIcon(s.pkg);
            if (ic != null) {
                c.save();
                clip.reset();
                clip.addCircle(s.r.centerX(), s.r.centerY(), rr - dp(1), Path.Direction.CW);
                c.clipPath(clip);
                bitmapPaint.setColorFilter(null);
                c.drawBitmap(ic, null, s.r, bitmapPaint);
                c.restore();
            } else {
                textCenter(c, s.pkg.substring(0, 1).toUpperCase(Locale.US),
                        s.r.centerX(), s.r.centerY() + dp(6), dp(17), Color.WHITE, true);
            }
        }
        drawIcon(c, "apps", drawerRect.centerX(), drawerRect.centerY(), dp(24), ink);
        drawIcon(c, "settings", settingsRect.centerX(), settingsRect.centerY(), dp(22), ink);
        drawDockStatus(c, ink, muted);
    }

    /** dock 顶部的状态：只留 WiFi / 蓝牙（天气和电量已去掉）。 */
    private void drawDockStatus(Canvas c, int ink, int muted) {
        if (landscape) {
            float cx = dockRect.centerX();
            float top = dockRect.top;
            drawIcon(c, wifiOn ? "wifi" : "wifi_off", cx - dp(11), top + dp(24), dp(18), wifiOn ? ink : muted);
            drawIcon(c, btOn ? "bluetooth" : "bluetooth_disabled", cx + dp(11), top + dp(24), dp(16), btOn ? ink : muted);
        } else {
            float cy = dockRect.centerY();
            float x = dockRect.left + dp(96);
            drawIcon(c, wifiOn ? "wifi" : "wifi_off", x + dp(8), cy, dp(18), wifiOn ? ink : muted);
            x += dp(26);
            drawIcon(c, btOn ? "bluetooth" : "bluetooth_disabled", x + dp(8), cy, dp(16), btOn ? ink : muted);
        }
    }

    private void drawZoomButtons(Canvas c) {
        if (!"map".equals(prefs.bgMode())) return;
        boolean dk = surfaceDark(prefs.dockColor(), prefs.dockAlpha());
        int ink = dk ? 0xFFFFFFFF : INK;
        drawRoundButton(c, zoomInRect);
        drawCross(c, zoomInRect.centerX(), zoomInRect.centerY(), true, ink);
        drawRoundButton(c, zoomOutRect);
        drawCross(c, zoomOutRect.centerX(), zoomOutRect.centerY(), false, ink);
        drawRoundButton(c, locateRect);
        drawIcon(c, "my_location", locateRect.centerX(), locateRect.centerY(), dp(22),
                map != null && map.isFollow() ? ACCENT : ink);
    }

    private void drawRoundButton(Canvas c, RectF r) {
        fill.setColor(surfaceColor(prefs.dockColor(), prefs.dockAlpha()));
        c.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, fill);
    }

    private void drawCross(Canvas c, float cx, float cy, boolean plus, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2.2f));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setColor(color);
        float a = dp(8);
        c.drawLine(cx - a, cy, cx + a, cy, stroke);
        if (plus) c.drawLine(cx, cy - a, cx, cy + a, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);
    }

    /** 自绘小齿轮（设置图标），不用资源 PNG。 */
    private void drawGear(Canvas c, float cx, float cy, float r, int color) {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(dp(1.5f), r * 0.30f));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setColor(color);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            float x1 = cx + (float) (Math.cos(a) * r * 0.68);
            float y1 = cy + (float) (Math.sin(a) * r * 0.68);
            float x2 = cx + (float) (Math.cos(a) * r * 1.05);
            float y2 = cy + (float) (Math.sin(a) * r * 1.05);
            c.drawLine(x1, y1, x2, y2, stroke);
        }
        c.drawCircle(cx, cy, r * 0.52f, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);
    }

    // ── 触摸 ──

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (prefs == null) return super.onTouchEvent(e);
        float x = e.getX(), y = e.getY();
        if (vt == null) vt = VelocityTracker.obtain();
        vt.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (scroller != null) scroller.abortAnimation();
                downX = lastX = x; downY = lastY = y;
                moved = false; longFired = false; dragging = -1;
                if (editCard >= 0) {
                    onMapArea = false;
                    if (dragArmed && hitCard(editCard, x, y)) {
                        beginDragFromEdit(editCard);
                    }
                    return true;
                }
                pressedCard = drawerOpen ? -1 : cardIndexAt(x, y);
                if (hit(musicPlay, x, y) || hit(musicPrev, x, y) || hit(musicNext, x, y)) pressedCard = -1;
                pressedSlot = slotIndexAt(x, y);
                boolean onButton = hit(zoomInRect, x, y) || hit(zoomOutRect, x, y) || hit(locateRect, x, y)
                        || hit(drawerRect, x, y) || hit(settingsRect, x, y)
                        || hit(musicPlay, x, y) || hit(musicPrev, x, y) || hit(musicNext, x, y);
                onMapArea = !drawerOpen && !onButton && pressedSlot < 0 && !dockRect.contains(x, y); // 卡片上起手滑也能拖桌面
                if (!onButton) handler.postDelayed(longPressR, 420);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = x - lastX, dy = y - lastY;
                if (dragging >= 0) {
                    dragTo(x, y);
                } else {
                    if (!moved && Math.hypot(x - downX, y - downY) > dp(8)) {
                        moved = true;
                        handler.removeCallbacks(longPressR);
                    }
                    if (moved && onMapArea) {
                        scrollX -= dx;
                        if (scrollX < 0) scrollX = 0;
                        if (scrollX > maxScrollX()) scrollX = maxScrollX();
                        invalidate();
                    }
                }
                lastX = x; lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longPressR);
                float vx = 0f;
                if (vt != null) {
                    try { vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); } catch (Throwable ignored) { }
                    vt.recycle(); vt = null;
                }
                if (editCard >= 0) { handleEditUp(x, y); return true; }
                if (!longFired && !moved) handleClick(x, y);
                else if (moved && onMapArea && Math.abs(vx) > dp(50)) flingX(vx);
                pressedCard = -1; pressedSlot = -1;
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(longPressR);
                if (vt != null) { vt.recycle(); vt = null; }
                dragging = -1;
                pressedCard = -1; pressedSlot = -1;
                return true;
            }
        }
        return super.onTouchEvent(e);
    }

    /** 长按卡片：进入编辑态（出现「编辑 / 拖动 / 添加」条）。 */
    private void enterEdit(int idx) {
        if (idx < 0 || idx >= cards.size()) return;
        editCard = idx;
        dragArmed = false;
        dragging = -1;
        invalidate();
    }

    private void exitEdit() {
        editCard = -1;
        dragArmed = false;
        dragging = -1;
        invalidate();
    }

    private void beginDragFromEdit(int idx) {
        if (idx < 0 || idx >= cardRects.size()) return;
        RectF r = cardRects.get(idx);
        dragOffX = r.centerX() - scrollX - downX;
        dragOffY = r.centerY() - downY;
        dragging = idx;
        dragMoved = false;
    }

    /** 拖动中：吸附到最近格子；跟别的卡片重叠就不动；拖到屏幕边缘会左右自动翻页。 */
    private void dragTo(float x, float y) {
        if (dragging < 0 || dragging >= cards.size()) return;
        Prefs.Card c = cards.get(dragging);
        if (x < dp(36) && scrollX > 0) scrollX = Math.max(0, scrollX - dp(10));
        else if (x > W - dp(36) && scrollX < maxScrollX()) {
            scrollX = Math.min(maxScrollX(), scrollX + dp(10));
        }
        int sc = Math.max(1, Math.min(spanW(c), totalCols));
        int sr = Math.max(1, Math.min(spanH(c), gridRows));
        float w = sc * cellW - 2 * dp(5), h = sr * cellH - 2 * dp(5);
        float cxp = x + scrollX + dragOffX, cyp = y + dragOffY;
        int gx = Math.round((cxp - w / 2f - dp(5) - gridRect.left) / cellW);
        int gy = Math.round((cyp - h / 2f - dp(5)) / cellH);
        gx = Math.max(0, Math.min(totalCols - sc, gx));
        gy = Math.max(0, Math.min(gridRows - sr, gy));
        if ((gx != c.gx || gy != c.gy) && !overlapsOther(dragging, gx, gy, sc, sr)) {
            c.gx = gx; c.gy = gy;
            layoutCards();
            invalidate();
        }
        dragMoved = true;
    }

    private void handleEditUp(float x, float y) {
        if (dragging >= 0) {
            if (dragMoved && prefs != null) prefs.saveCards(cards);
            dragMoved = false;
            exitEdit();
            return;
        }
        if (moved) return;
        if (hit(editBtnEdit, x, y)) {
            int idx = editCard;
            exitEdit();
            host.openCardMenu(idx);
            return;
        }
        if (hit(editBtnDrag, x, y)) { dragArmed = true; invalidate(); return; }
        if (hit(editBtnAdd, x, y)) {
            exitEdit();
            host.openAddCard();
            return;
        }
        if (editCard < cardRects.size() && !hitCard(editCard, x, y)) exitEdit();
    }

    private void drawEditMode(Canvas c) {
        if (editCard < 0 || editCard >= cardRects.size()) return;
        RectF wr = cardRects.get(editCard);
        RectF cr = new RectF(wr.left - scrollX, wr.top, wr.right - scrollX, wr.bottom);
        float rad = Math.min(dp(cards.get(editCard).radius), Math.min(cr.width(), cr.height()) / 2f);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2.5f));
        stroke.setColor(ACCENT);
        c.drawRoundRect(new RectF(cr.left + dp(1), cr.top + dp(1), cr.right - dp(1), cr.bottom - dp(1)),
                Math.max(2f, rad - dp(1)), Math.max(2f, rad - dp(1)), stroke);

        // 编辑条：放在卡片下面（下面放不下就放上面）
        float barH = dp(44);
        float bw = dp(76), gap = dp(6);
        float barW = 3 * bw + 4 * gap;
        float x0 = cr.centerX() - barW / 2f;
        if (x0 < dp(4)) x0 = dp(4);
        if (x0 + barW > W - dp(4)) x0 = W - dp(4) - barW;
        float y0 = cr.bottom + dp(8);
        if (y0 + barH > H - dp(4)) y0 = cr.top - barH - dp(8);
        if (y0 < dp(4)) y0 = dp(4);
        editBarRect.set(x0, y0, x0 + barW, y0 + barH);
        int pa = prefs.dockAlpha(), pc = prefs.dockColor();
        float br = Math.min(dp(prefs.dockRadius()), barH / 2f);
        fill.setColor(surfaceColor(pc, pa));
        c.drawRoundRect(editBarRect, br, br, fill);
        boolean dk = surfaceDark(pc, pa);
        int ink = dk ? 0xFFFFFFFF : INK;
        float bx = x0 + gap, by = y0 + gap / 2f, bh = barH - gap;
        editBtnEdit.set(bx, by, bx + bw, by + bh);
        textCenter(c, "编辑", editBtnEdit.centerX(), editBtnEdit.centerY() + dp(5), dp(14), ink, true);
        bx += bw + gap;
        editBtnDrag.set(bx, by, bx + bw, by + bh);
        textCenter(c, "拖动", editBtnDrag.centerX(), editBtnDrag.centerY() + dp(5), dp(14),
                dragArmed ? ACCENT : ink, true);
        bx += bw + gap;
        editBtnAdd.set(bx, by, bx + bw, by + bh);
        textCenter(c, "添加", editBtnAdd.centerX(), editBtnAdd.centerY() + dp(5), dp(14), ink, true);
    }

    private void handleClick(float x, float y) {
        if ("map".equals(prefs.bgMode())) {
            if (hit(zoomInRect, x, y)) { if (map != null) { map.zoomBy(1); invalidate(); } return; }
            if (hit(zoomOutRect, x, y)) { if (map != null) { map.zoomBy(-1); invalidate(); } return; }
            if (hit(locateRect, x, y)) { host.locate(); return; }
        }
        if (hit(settingsRect, x, y)) { host.openSettings(); return; }
        if (hit(drawerRect, x, y)) { host.openDrawer(); return; }
        if (hit(musicPlay, x, y)) { host.onMediaPlayPause(); return; }
        if (hit(musicPrev, x, y)) { host.onMediaPrev(); return; }
        if (hit(musicNext, x, y)) { host.onMediaNext(); return; }
        if (pressedSlot >= 0 && pressedSlot < slots.size() && hit(slots.get(pressedSlot).r, x, y)) {
            host.openApp(slots.get(pressedSlot).pkg);
            return;
        }
        if (pressedCard >= 0 && pressedCard < cards.size()) {
            Prefs.Card cd0 = cards.get(pressedCard);
            if ("music".equals(cd0.type) || "map".equals(cd0.type)) { host.openCardApp(pressedCard); }
        }
    }

    private int cardIndexAt(float x, float y) {
        float wx = x + scrollX;
        for (int i = cardRects.size() - 1; i >= 0; i--) {
            if (hit(cardRects.get(i), wx, y)) return i;
        }
        return -1;
    }

    private int slotIndexAt(float x, float y) {
        for (int i = 0; i < slots.size(); i++) {
            if (hit(slots.get(i).r, x, y)) return i;
        }
        return -1;
    }
}
