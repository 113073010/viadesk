package com.viadesk.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 应用抽屉（仿 StradaOS 样式）：整屏面板、左上标题「应用 · Android x (API y)」、
 * 右上「关闭 ✕」胶囊、网格 6 列（竖屏 4 列）图标 + 名字，可上下拖动滚动。
 * 单击打开应用，长按加到 dock。
 */
public class AppDrawer extends View {

    public interface Listener {
        void onLaunch(String pkg);
        void onAddDock(String pkg);
        void onClose();
    }

    private static final int INK = 0xFF14181D;
    private static final int MUTED = 0xFF6F7782;

    private final Listener listener;
    private final List<AppEntry> apps = new ArrayList<AppEntry>();
    private final List<RectF> cells = new ArrayList<RectF>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF closeRect = new RectF();
    private final Path clipPath = new Path();
    private int bgColor = 0xF7F2F3F5;
    private boolean darkBg = false;
    private final RectF topBar = new RectF();

    private float density;
    private int W, H;
    private int cols;
    private float scrollY, maxScroll;
    private float gridTop, cellW, cellH, iconSz;

    private float downX, downY, lastX, lastY;
    private boolean moved, longFired;
    private int pressed = -1;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable longR = new Runnable() {
        public void run() {
            longFired = true;
            if (pressed >= 0 && pressed < apps.size()) listener.onAddDock(apps.get(pressed).pkg);
        }
    };

    public AppDrawer(Context c, List<AppEntry> list, Listener l) {
        super(c);
        listener = l;
        density = c.getResources().getDisplayMetrics().density;
        if (density <= 0) density = 1f;
        apps.addAll(list);
        setFocusable(true);
    }

    /** 缓存刷新后更新列表（图标已经提前在后台解码好，不卡主线程）。 */
    public void setApps(List<AppEntry> list) {
        apps.clear();
        apps.addAll(list);
        layout();
        invalidate();
    }

    /** 背景色跟 Dock 走（DeskActivity 传 view.dockSurfaceColor() / dockSurfaceDark()）。 */
    public void setStyle(int bgColor, boolean darkBg) {
        this.bgColor = bgColor;
        this.darkBg = darkBg;
        invalidate();
    }

    public void setDensity(float d) {
        if (d > 0) { density = d; layout(); invalidate(); }
    }

    private float dp(float v) { return v * density; }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        W = w; H = h;
        layout();
    }

    private void layout() {
        if (W <= 0) return;
        cols = W >= dp(560) ? 6 : W >= dp(420) ? 5 : 4;
        float margin = dp(16);
        cellW = (W - 2 * margin) / cols;
        iconSz = Math.min(dp(56), cellW * 0.62f);
        cellH = iconSz + dp(34);
        gridTop = dp(88);
        closeRect.set(W - dp(18) - dp(86), dp(16), W - dp(18), dp(16) + dp(32));
        cells.clear();
        int rows = (apps.size() + cols - 1) / cols;
        float contentH = rows * cellH;
        maxScroll = Math.max(0, contentH - (H - gridTop - dp(12)));
        if (scrollY > maxScroll) scrollY = maxScroll;
        for (int i = 0; i < apps.size(); i++) {
            int r = i / cols, c = i % cols;
            float left = margin + c * cellW;
            float top = gridTop + r * cellH - scrollY;
            cells.add(new RectF(left, top, left + cellW, top + cellH));
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (W == 0 || H == 0) return;
        float rad = dp(22);
        fill.setColor(bgColor);
        c.drawRoundRect(new RectF(0, 0, W, H), rad, rad, fill);
        int ink = darkBg ? 0xFFFFFFFF : INK;
        int muted = darkBg ? 0xB8FFFFFF : MUTED;
        c.save();
        clipPath.reset();
        clipPath.addRoundRect(new RectF(0, 0, W, H), rad, rad, Path.Direction.CW);
        c.clipPath(clipPath);
        // 标题
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        tp.setTextSize(dp(17));
        tp.setColor(ink);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText("应用  ·  Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                dp(22), dp(40), tp);
        // 关闭胶囊
        fill.setColor(darkBg ? 0x33FFFFFF : 0x22000000);
        c.drawRoundRect(closeRect, closeRect.height() / 2f, closeRect.height() / 2f, fill);
        tp.setTypeface(Typeface.DEFAULT);
        tp.setTextSize(dp(14));
        tp.setColor(ink);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText("关闭 ✕", closeRect.centerX(), closeRect.centerY() + dp(5), tp);
        // 提示
        tp.setTextSize(dp(11));
        tp.setColor(muted);
        tp.setTextAlign(Paint.Align.LEFT);
        c.drawText("长按图标 → 加到 dock", dp(22), dp(66), tp);

        // 网格
        c.save();
        c.clipRect(0f, gridTop - dp(4), W, H);
        for (int i = 0; i < apps.size() && i < cells.size(); i++) {
            RectF r = cells.get(i);
            AppEntry a = apps.get(i);
            if (r.bottom < gridTop - dp(8) || r.top > H + dp(8)) continue;
            float ix = r.centerX() - iconSz / 2f;
            float iy = r.top + dp(2);
            if (a.icon != null) {
                bmp.setColorFilter(null);
                c.drawBitmap(a.icon, null, new RectF(ix, iy, ix + iconSz, iy + iconSz), bmp);
            } else {
                fill.setColor(0xFFD5DAE0);
                c.drawRoundRect(new RectF(ix, iy, ix + iconSz, iy + iconSz), dp(12), dp(12), fill);
            }
            tp.setTypeface(Typeface.DEFAULT);
            tp.setTextSize(dp(12));
            tp.setColor(i == pressed ? 0xFF2BA7A2 : ink);
            tp.setTextAlign(Paint.Align.CENTER);
            CharSequence lab = TextUtils.ellipsize(a.label, tp, cellW - dp(8), TextUtils.TruncateAt.END);
            c.drawText(lab, 0, lab.length(), r.centerX(), iy + iconSz + dp(16), tp);
        }
        c.restore();
        c.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = lastX = x; downY = lastY = y;
                moved = false; longFired = false;
                pressed = -1;
                if (!closeRect.contains(x, y)) {
                    for (int i = 0; i < cells.size(); i++) {
                        if (cells.get(i).contains(x, y)) { pressed = i; break; }
                    }
                    if (pressed >= 0) h.postDelayed(longR, 500);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                float dy = y - lastY;
                if (!moved && Math.hypot(x - downX, y - downY) > dp(8)) {
                    moved = true;
                    h.removeCallbacks(longR);
                    pressed = -1;
                }
                if (moved) {
                    scrollY -= dy;
                    if (scrollY < 0) scrollY = 0;
                    if (scrollY > maxScroll) scrollY = maxScroll;
                    layout();
                    invalidate();
                }
                lastX = x; lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP: {
                h.removeCallbacks(longR);
                if (!longFired && !moved) {
                    if (closeRect.contains(x, y)) { listener.onClose(); return true; }
                    for (int i = 0; i < cells.size(); i++) {
                        if (cells.get(i).contains(x, y)) {
                            listener.onLaunch(apps.get(i).pkg);
                            break;
                        }
                    }
                }
                pressed = -1;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                h.removeCallbacks(longR);
                pressed = -1;
                return true;
            }
        }
        return super.onTouchEvent(e);
    }
}
