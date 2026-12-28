package com.viadesk.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 桌面主 Activity：定位、天气、媒体会话、状态栏、设置对话框。 */
public class DeskActivity extends Activity implements DeskView.Host {

    private static final String[] CARD_TYPES = {"weather", "music", "map", "speed", "car"};
    private static final String[] CARD_NAMES = {"天气", "音乐", "地图", "速度", "车模"};
    private static final int[] COLORS = {0xFFFFFF, 0xEDF0F2, 0x2B2F36, 0x111214, 0x3B82F6, 0x22A06B,
            0x2BA7A2, 0x7B61FF, 0xE0457B, 0xF2A516, 0xE5484D, 0xF5D547};
    private static final String[] COLOR_NAMES = {"白", "浅灰", "深灰", "黑", "蓝", "绿", "青", "紫", "粉", "橙", "红", "黄"};
    private static final int REQ_LOC = 10, REQ_IMG = 11;

    private DeskView view;
    private FrameLayout rootView;
    private AppDrawer drawerView;
    private Prefs prefs;
    private TileStore tiles;
    private MapBackdrop map;
    private MediaWatcher media;
    private LocationManager lm;
    private final Handler h = new Handler(Looper.getMainLooper());

    private long lastWeather;
    private double wxLat, wxLon;
    private boolean wxBusy;
    private Context ct;
    private final List<AppEntry> appCache = new ArrayList<AppEntry>();
    private volatile boolean appCacheLoading;
    private boolean pendingDrawer;
    private String mediaLyricKey = "";
    private LanUploadServer lanServer;
    private View settingsPanel;
    private int inkColor = 0xFF14181D, mutedColor = 0xFF7A828C;

    private final LocationListener locListener = new LocationListener() {
        public void onLocationChanged(Location l) { onLoc(l); }
        public void onStatusChanged(String provider, int status, Bundle extras) { }
        public void onProviderEnabled(String provider) { }
        public void onProviderDisabled(String provider) { }
    };

    private final Runnable ticker = new Runnable() {
        public void run() {
            updateStatus();
            if (media != null) media.refresh();
            if (view != null) view.invalidate();
            h.postDelayed(this, 15000);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setFullscreen();

        int dTheme = Build.VERSION.SDK_INT >= 21 ? android.R.style.Theme_Material_Light_Dialog_Alert : android.R.style.Theme_Holo_Light_Dialog;
        ct = new ContextThemeWrapper(this, dTheme);
        prefs = new Prefs(this);
        tiles = new TileStore(this);
        map = new MapBackdrop(tiles);
        tiles.setListener(new Runnable() {
            public void run() { if (view != null) view.invalidate(); }
        });

        view = new DeskView(this, this);
        rootView = new FrameLayout(this);
        rootView.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootView);
        view.attach(prefs, map);

        media = new MediaWatcher(this, new MediaWatcher.Listener() {
            public void onUpdate(MediaWatcher.Info i) { onMediaUpdate(i); }
        });

        WeatherClient.Now cached = WeatherClient.cached(this);
        if (cached != null) view.setWeather(cached);

        if (hasLocationPermission()) startLocation();
        else requestLocationPermission();

        updateStatus();
        refreshAppCache();
        h.postDelayed(ticker, 800);
        h.postDelayed(lyricTick, 700);
    }

    /** 歌词同步：每 500ms 重绘一次音乐卡片（只在有歌词时）。 */
    private final Runnable lyricTick = new Runnable() {
        public void run() {
            if (view != null && view.hasLyrics()) view.invalidate();
            h.postDelayed(this, 500);
        }
    };

    /** 媒体变化：更新卡片，并按 标题|歌手 拉一次歌词（缓存过就不重复请求）。 */
    private void onMediaUpdate(MediaWatcher.Info i) {
        if (view != null) view.setMedia(i);
        if (i == null || !i.has || i.title.length() == 0) {
            if (mediaLyricKey.length() > 0) {
                mediaLyricKey = "";
                if (view != null) view.setLyrics(null);
            }
            return;
        }
        final String k = Lyrics.key(i.title, i.artist);
        // 1) 当前播放器自己带的歌词（metadata / extras）优先
        if (i.lyrics != null && i.lyrics.trim().length() > 0) {
            String pk = "player:" + k;
            if (!pk.equals(mediaLyricKey)) {
                mediaLyricKey = pk;
                if (view != null) view.setLyrics(Lyrics.parseAny(i.lyrics));
            }
            return;
        }
        // 2) 播放器没给 → 网易云搜歌词（缓存）
        if (k.equals(mediaLyricKey)) return;
        mediaLyricKey = k;
        List<Lyrics.Line> c = Lyrics.cached(i.title, i.artist);
        if (c != null) {
            if (view != null) view.setLyrics(c);
            return;
        }
        Lyrics.fetch(this, i.title, i.artist, new Lyrics.Callback() {
            public void onLyrics(List<Lyrics.Line> lines) {
                if (k.equals(mediaLyricKey) && view != null) view.setLyrics(lines);
            }
        });
    }

    private void setFullscreen() {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override protected void onResume() {
        super.onResume();
        setFullscreen();
        if (media != null) media.refresh();
        updateStatus();
        if (view != null) view.invalidate();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        try { if (lm != null) lm.removeUpdates(locListener); } catch (Throwable ignored) { }
        if (media != null) media.close();
    }

    // ── 权限 & 定位 ──

    private boolean hasLocationPermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocationPermission() {
        if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_LOC) {
            boolean ok = false;
            for (int i = 0; i < res.length; i++) if (res[i] == PackageManager.PERMISSION_GRANTED) ok = true;
            if (ok) startLocation();
        }
    }

    private void startLocation() {
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            Location last = null;
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            }
            if (last == null && lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                last = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            }
            if (last != null) onLoc(last);
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener);
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 0f, locListener);
            }
        } catch (Throwable ignored) { }
    }

    private void onLoc(Location l) {
        if (l == null) return;
        if (view != null) view.onLocation(l);
        long now = System.currentTimeMillis();
        boolean move = Math.abs(l.getLatitude() - wxLat) > 0.05 || Math.abs(l.getLongitude() - wxLon) > 0.05;
        if (lastWeather == 0 || now - lastWeather > 30 * 60 * 1000L || move) {
            wxLat = l.getLatitude();
            wxLon = l.getLongitude();
            lastWeather = now;
            fetchWeather();
        }
    }

    private void fetchWeather() {
        if (wxBusy) return;
        wxBusy = true;
        WeatherClient.fetch(this, wxLat, wxLon, new WeatherClient.Callback() {
            public void onResult(WeatherClient.Now now, String error) {
                wxBusy = false;
                if (now != null && view != null) view.setWeather(now);
            }
        });
    }

    // ── 状态（电量 / WiFi / 蓝牙） ──

    private void updateStatus() {
        int pct = -1;
        try {
            Intent i = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) pct = level * 100 / scale;
            }
        } catch (Throwable ignored) { }
        boolean wifi = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            wifi = ni != null && ni.isConnected() && ni.getType() == ConnectivityManager.TYPE_WIFI;
        } catch (Throwable ignored) { }
        boolean bt = false;
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            bt = ba != null && ba.isEnabled();
        } catch (Throwable ignored) { }
        if (view != null) view.setStatus(pct, wifi, bt);
    }

    // ── DeskView.Host ──

    @Override public void openApp(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) startActivity(i);
        } catch (Throwable ignored) { }
    }

    @Override public void locate() {
        if (!hasLocationPermission()) { requestLocationPermission(); return; }
        if (map != null && map.hasLocation()) map.recenter();
        else startLocation();
        if (view != null) view.invalidate();
    }

    @Override public void onMediaPrev() { if (media != null) media.prev(); }

    @Override public void onMediaPlayPause() { if (media != null) media.toggle(); }

    @Override public void onMediaNext() { if (media != null) media.next(); }

    @Override public void openAddCard() {
        dlg().setTitle("添加卡片").setItems(CARD_NAMES, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (!view.addCard(CARD_TYPES[w])) toast("桌面没空位了，先删掉或缩小卡片");
            }
        }).setNegativeButton("取消", null).show();
    }

    @Override public void openCardMenu(final int index) {
        if (index < 0 || index >= view.cardCount()) return;
        final Prefs.Card card = view.card(index);
        final boolean appCard = "music".equals(card.type) || "map".equals(card.type);
        final boolean carCard = "car".equals(card.type);
        final List<String> items = new ArrayList<String>();
        items.add("切换类型");
        items.add("大小");
        items.add("外观");
        if (appCard) items.add("单击打开的应用");
        if (carCard) { items.add("车模"); items.add("车漆颜色"); }
        items.add("删除卡片");
        dlg().setTitle("卡片：" + cardName(card.type))
                .setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String it = items.get(w);
                        if ("切换类型".equals(it)) switchCardType(index);
                        else if ("大小".equals(it)) chooseCardSize(index);
                        else if ("外观".equals(it)) openCardAppearance(index);
                        else if ("单击打开的应用".equals(it)) chooseCardApp(index);
                        else if ("车模".equals(it)) chooseCarModel(index);
                        else if ("车漆颜色".equals(it)) chooseCarPaint(index);
                        else view.removeCard(index);
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void chooseCardSize(final int index) {
        final String[] names = {"1×1", "2×1（宽×高）", "2×2", "2×3（宽×高）", "2×4"};
        final int[] codes = {0, 1, 2, 4, 3};
        dlg().setTitle("卡片大小").setItems(names, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (!view.setCardSize(index, codes[w])) toast("桌面没空位放这么大的卡片");
            }
        }).setNegativeButton("取消", null).show();
    }

    /** 给音乐 / 地图卡片选「单击后打开的应用」。 */
    private void chooseCardApp(final int index) {
        final List<String[]> apps = loadApps();
        final String[] labels = new String[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i)[0];
        dlg().setTitle("单击打开的应用").setItems(labels, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                view.setCardApp(index, apps.get(w)[1]);
                toast("已设为：" + labels[w]);
            }
        }).setNeutralButton("清除", new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { view.setCardApp(index, ""); }
        }).setNegativeButton("取消", null).show();
    }

    private static final String[] CAR_KEYS = {"c211", "c281", "c281_p", "c589", "cd569",
            "s202", "s203", "s311", "s311_p", "s311mca"};
    private static final String[] CAR_LABELS = {
            "C211 · 轿车", "C281 · 轿车", "C281 P · 轿车·插混", "C589 · 轿车", "CD569 · SUV",
            "S202 · SUV", "S203 · SUV", "S311 · SUV", "S311 P · SUV·插混", "S311MCA · SUV"};
    private static final String[] PAINT_LABELS = {
            "原色", "珍珠白", "曜石黑", "钛银", "枪灰", "天际蓝", "赤焰红", "松石绿", "流沙金", "暮光紫", "樱花粉", "活力橙"};
    private static final int[] PAINT_COLORS = {
            0, 0xE8E8E8, 0x15171A, 0xB9BEC6, 0x4A4F57, 0x1E5AA8, 0xB32025, 0x1F7A5A, 0xC8A048, 0x6A3FA0, 0xE38BA6, 0xF08A24};

    private void chooseCarModel(final int index) {
        dlg().setTitle("车模").setItems(CAR_LABELS, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                view.setCarModel(index, CAR_KEYS[w]);
                toast("已换成：" + CAR_LABELS[w]);
            }
        }).setNegativeButton("取消", null).show();
    }

    private void chooseCarPaint(final int index) {
        dlg().setTitle("车漆颜色").setItems(PAINT_LABELS, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                view.setCarPaint(index, PAINT_COLORS[w]);
                toast("车漆：" + PAINT_LABELS[w]);
            }
        }).setNegativeButton("取消", null).show();
    }

    @Override public void openCardApp(final int index) {
        if (index < 0 || index >= view.cardCount()) return;
        Prefs.Card c = view.card(index);
        if (c.app != null && c.app.length() > 0 && launchPkg(c.app)) return;
        chooseCardApp(index);
    }

    private boolean launchPkg(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) { startActivity(i); return true; }
        } catch (Throwable ignored) { }
        return false;
    }

    private String cardName(String type) {
        for (int i = 0; i < CARD_TYPES.length; i++) if (CARD_TYPES[i].equals(type)) return CARD_NAMES[i];
        return type;
    }

    private void switchCardType(final int index) {
        dlg().setTitle("切换类型").setItems(CARD_NAMES, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { view.setCardType(index, CARD_TYPES[w]); }
        }).setNegativeButton("取消", null).show();
    }

    private void openCardAppearance(final int index) {
        final Prefs.Card c = view.card(index);
        final int[] sel = {c.alpha, c.color, Math.round(c.radius)};

        LinearLayout box = vbox();
        final TextView la = label("透明度 " + sel[0] + "%");
        box.addView(la);
        SeekBar sa = new SeekBar(ct);
        sa.setMax(100);
        sa.setProgress(sel[0]);
        sa.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                la.setText("透明度 " + p + "%");
                if (fromUser) { sel[0] = p; view.setCardStyle(index, sel[0], sel[1], sel[2]); }
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sa);

        final TextView lr = label("圆角 " + sel[2] + "dp");
        box.addView(lr);
        SeekBar sr = new SeekBar(ct);
        sr.setMax(40);
        sr.setProgress(sel[2]);
        sr.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                lr.setText("圆角 " + p + "dp");
                if (fromUser) { sel[2] = p; view.setCardStyle(index, sel[0], sel[1], sel[2]); }
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sr);

        box.addView(label("颜色"));
        box.addView(colorRow(new View.OnClickListener() {
            public void onClick(View v) {
                sel[1] = (Integer) v.getTag();
                view.setCardStyle(index, sel[0], sel[1], sel[2]);
            }
        }));

        ScrollView sv = new ScrollView(ct);
        sv.addView(box);
        dlg().setTitle("外观").setView(sv).setPositiveButton("完成", null).show();
    }

    private View colorRow(final View.OnClickListener click) {
        LinearLayout row = new LinearLayout(ct);
        row.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView hv = new HorizontalScrollView(ct);
        hv.setHorizontalScrollBarEnabled(false);
        for (int i = 0; i < COLORS.length; i++) {
            Button b = new Button(ct);
            b.setText(COLOR_NAMES[i]);
            b.setTag(COLORS[i]);
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(0, 0, 0, 0);
            b.setOnClickListener(click);
            row.addView(b, new LinearLayout.LayoutParams(dp(52), dp(40)));
        }
        hv.addView(row);
        return hv;
    }

    /** 后台缓存应用列表 + 图标，抽屉打开时直接用，避免点一下卡一下。 */
    private void refreshAppCache() {
        if (appCacheLoading) return;
        appCacheLoading = true;
        new Thread(new Runnable() {
            public void run() {
                List<AppEntry> list = new ArrayList<AppEntry>();
                try {
                    Intent it = new Intent(Intent.ACTION_MAIN);
                    it.addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> ris = getPackageManager().queryIntentActivities(it, 0);
                    List<String> seen = new ArrayList<String>();
                    int sz = (int) (64 * effDensity());
                    if (sz < 48) sz = 48;
                    for (int i = 0; i < ris.size(); i++) {
                        ResolveInfo ri = ris.get(i);
                        String pkg = ri.activityInfo.packageName;
                        if (getPackageName().equals(pkg) || seen.contains(pkg)) continue;
                        seen.add(pkg);
                        AppEntry e = new AppEntry();
                        e.pkg = pkg;
                        e.label = String.valueOf(ri.loadLabel(getPackageManager()));
                        try {
                            Drawable d = getPackageManager().getApplicationIcon(pkg);
                            Bitmap bm = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
                            Canvas cc = new Canvas(bm);
                            d.setBounds(0, 0, sz, sz);
                            d.draw(cc);
                            e.icon = bm;
                        } catch (Throwable ignored) { }
                        list.add(e);
                    }
                    Collections.sort(list, new Comparator<AppEntry>() {
                        public int compare(AppEntry a, AppEntry b) { return a.label.compareToIgnoreCase(b.label); }
                    });
                } catch (Throwable ignored) { }
                final List<AppEntry> fl = list;
                h.post(new Runnable() {
                    public void run() {
                        appCacheLoading = false;
                        appCache.clear();
                        appCache.addAll(fl);
                        if (drawerView != null) drawerView.setApps(fl);
                        if (pendingDrawer && !appCache.isEmpty()) { pendingDrawer = false; openDrawer(); }
                    }
                });
            }
        }).start();
    }

    private List<String[]> loadApps() {
        final List<String[]> apps = new ArrayList<String[]>();
        if (!appCache.isEmpty()) {
            for (int i = 0; i < appCache.size(); i++) {
                AppEntry e = appCache.get(i);
                apps.add(new String[]{e.label, e.pkg});
            }
            return apps;
        }
        try {
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(it, 0);
            List<String> seen = new ArrayList<String>();
            for (int i = 0; i < ris.size(); i++) {
                ResolveInfo ri = ris.get(i);
                String pkg = ri.activityInfo.packageName;
                if (getPackageName().equals(pkg) || seen.contains(pkg)) continue;
                seen.add(pkg);
                String label = String.valueOf(ri.loadLabel(getPackageManager()));
                apps.add(new String[]{label, pkg});
            }
        } catch (Throwable ignored) { }
        Collections.sort(apps, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); }
        });
        return apps;
    }

    @Override public void openAppPicker() {
        final List<String[]> apps = loadApps();
        final String[] labels = new String[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i)[0];
        dlg().setTitle("添加应用到 dock（长按 dock 可再添加）").setItems(labels, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                boolean ok = view.addDock(apps.get(w)[1]);
                if (!ok) toast("dock 已满或已存在");
            }
        }).setNegativeButton("取消", null).show();
    }

    /** 桌面抽屉：所有应用；单击打开，长按加到 dock。 */
    @Override public void openDrawer() {
        if (settingsPanel != null) closeSettings();
        if (drawerView != null) { closeDrawer(); return; } // 再点一次抽屉键：收起
        if (appCache.isEmpty()) {
            pendingDrawer = true;
            refreshAppCache();
            toast("应用加载中…");
            return;
        }
        drawerView = new AppDrawer(this, appCache, new AppDrawer.Listener() {
            public void onLaunch(String pkg) {
                closeDrawer();
                openApp(pkg);
            }
            public void onAddDock(String pkg) {
                boolean ok = view.addDock(pkg);
                toast(ok ? "已添加到 dock" : "dock 已满或已存在");
            }
            public void onClose() { closeDrawer(); }
        });
        RectF area = view.drawerArea();
        int w = Math.max(1, Math.round(area.width()));
        int h = Math.max(1, Math.round(area.height()));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = Math.round(area.left);
        lp.topMargin = Math.round(area.top);
        drawerView.setStyle(view.dockSurfaceColor(), view.dockSurfaceDark());
        drawerView.setDensity(effDensity());
        rootView.addView(drawerView, lp);
        drawerView.bringToFront();
        view.setDrawerOpen(true);
        drawerView.setAlpha(0f);
        drawerView.animate().alpha(1f).setDuration(160).start();
    }

    private void closeDrawer() {
        if (drawerView != null) {
            rootView.removeView(drawerView);
            drawerView = null;
        }
        if (view != null) view.setDrawerOpen(false);
    }

    @Override public void openAppMenu(final int slot) {
        final String pkg = view.dockSlotPkg(slot);
        if (pkg == null) return;
        String label = pkg;
        try {
            label = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)));
        } catch (Throwable ignored) { }
        dlg().setTitle(label).setItems(new String[]{"打开", "从 dock 移除"}, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                if (w == 0) openApp(pkg);
                else view.removeDock(slot);
            }
        }).setNegativeButton("取消", null).show();
    }

    @Override public void openSettings() {
        if (settingsPanel != null) { closeSettings(); return; }
        if (drawerView != null) closeDrawer();

        boolean dark = view.dockSurfaceDark();
        inkColor = dark ? 0xFFFFFFFF : 0xFF14181D;
        mutedColor = dark ? 0xB8FFFFFF : 0xFF7A828C;

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(view.dockSurfaceColor());
        bg.setCornerRadius(dpFloat(view.dockRadius()));
        panel.setBackground(bg);
        panel.setPadding(dp(16), dp(8), dp(16), dp(8));

        // 顶栏：标题 + 关闭
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ct);
        title.setText("设置");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(inkColor);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = new TextView(ct);
        close.setText("关闭 ✕");
        close.setTextSize(14);
        close.setTextColor(inkColor);
        close.setPadding(dp(12), dp(8), dp(12), dp(8));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeSettings(); }
        });
        head.addView(close);
        panel.addView(head);

        LinearLayout box = vbox();

        // ── 外观 ──
        box.addView(label("外观 · 背景"));
        LinearLayout row = new LinearLayout(ct);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button bMap = btn("地图", new View.OnClickListener() {
            public void onClick(View v) { prefs.setBgMode("map"); view.reload(); }
        });
        Button bColor = btn("纯色", new View.OnClickListener() {
            public void onClick(View v) { pickBgColor(); }
        });
        Button bImg = btn("图片", new View.OnClickListener() {
            public void onClick(View v) { pickImage(); }
        });
        row.addView(bMap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(bColor, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(bImg, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row);
        box.addView(btn("手机扫码上传壁纸（局域网）", new View.OnClickListener() {
            public void onClick(View v) { showLanUpload(); }
        }));

        box.addView(label("外观 · 全部卡片"));
        box.addView(note("只作用在卡片上；应用栏在下面单独设置"));
        final TextView la = label("透明度 " + view.firstAlpha() + "%");
        box.addView(la);
        SeekBar sa = new SeekBar(ct);
        sa.setMax(100);
        sa.setProgress(view.firstAlpha());
        sa.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                la.setText("透明度 " + p + "%");
                if (fromUser) view.applyAllAlpha(p);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sa);

        final TextView lr = label("圆角 " + Math.round(view.firstRadius()) + "dp");
        box.addView(lr);
        SeekBar sr = new SeekBar(ct);
        sr.setMax(40);
        sr.setProgress(Math.round(view.firstRadius()));
        sr.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                lr.setText("圆角 " + p + "dp");
                if (fromUser) view.applyAllRadius(p);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sr);

        box.addView(label("颜色（全部卡片）"));
        box.addView(colorRow(new View.OnClickListener() {
            public void onClick(View v) { view.applyAllColor((Integer) v.getTag()); }
        }));

        addUiStyleSection(box, "外观 · 应用栏（Dock）", 1);

        box.addView(label("外观 · 桌面字体"));
        box.addView(btn("字体：" + fontLabel(prefs.fontName()), new View.OnClickListener() {
            public void onClick(View v) { chooseFont(); }
        }));
        final TextView lf = label("字号 " + prefs.fontScale() + "%");
        box.addView(lf);
        SeekBar sf = new SeekBar(ct);
        sf.setMax(60);
        sf.setProgress(Math.max(0, Math.min(60, prefs.fontScale() - 80)));
        sf.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                lf.setText("字号 " + (80 + p) + "%");
                if (fromUser) {
                    prefs.setFontScale(80 + p);
                    view.applyFont(prefs.fontName(), prefs.fontScale());
                }
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sf);

        box.addView(label("外观 · 自定义 DPI"));
        box.addView(note("0 = 跟随系统（当前系统 " + systemDpi() + " dpi）；不为 0 时整个桌面按这个 DPI 重排。"));
        final EditText dpiIn = new EditText(ct);
        dpiIn.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        dpiIn.setSingleLine(true);
        dpiIn.setText(String.valueOf(prefs.customDpi() > 0 ? prefs.customDpi() : systemDpi()));
        box.addView(dpiIn);
        box.addView(btn("应用 DPI", new View.OnClickListener() {
            public void onClick(View v) {
                int n = 0;
                try { n = Integer.parseInt(dpiIn.getText().toString().trim()); } catch (Throwable t) { }
                if (n < 0) n = 0;
                if (n > 640) n = 640;
                if (n > 0 && n < 80) n = 80;
                prefs.setCustomDpi(n);
                applyDpi();
                toast(n == 0 ? "已恢复跟随系统 DPI" : "自定义 DPI：" + n);
            }
        }));
        box.addView(btn("恢复跟随系统（0）", new View.OnClickListener() {
            public void onClick(View v) {
                prefs.setCustomDpi(0);
                applyDpi();
                toast("已恢复跟随系统 DPI");
            }
        }));

        // ── 天气与位置 ──
        box.addView(label("天气与位置"));
        final EditText city = new EditText(ct);
        city.setHint("城市（留空 = 自动）");
        city.setText(prefs.cityManual());
        city.setSingleLine(true);
        box.addView(city);
        Button saveCity = btn("保存城市并刷新", new View.OnClickListener() {
            public void onClick(View v) {
                prefs.setCityManual(city.getText().toString());
                lastWeather = 0;
                if (wxLat == 0 && wxLon == 0) toast("等待定位后再刷新");
                else fetchWeather();
            }
        });
        box.addView(saveCity);
        Button unit = btn("温度单位：" + (prefs.fahrenheit() ? "℉" : "℃"), new View.OnClickListener() {
            public void onClick(View v) {
                prefs.setFahrenheit(!prefs.fahrenheit());
                lastWeather = 0;
                if (wxLat != 0 || wxLon != 0) fetchWeather();
                toast("已切换为 " + (prefs.fahrenheit() ? "℉" : "℃"));
            }
        });
        box.addView(unit);
        box.addView(btn(hasLocationPermission() ? "定位权限：已授权" : "定位权限：点击授权", new View.OnClickListener() {
            public void onClick(View v) { requestLocationPermission(); }
        }));

        // ── 音乐 ──
        box.addView(label("音乐"));
        box.addView(btn(media != null && media.hasAccess() ? "通知使用权：已开启（点此修改）" : "开启通知使用权（读取当前播放）",
                new View.OnClickListener() {
                    public void onClick(View v) {
                        try {
                            startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
                        } catch (Throwable t) {
                            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Throwable ignored) { }
                        }
                    }
                }));
        box.addView(note("开启后音乐卡片才能读到车机上其他 App 正在播放的内容。"));

        // ── 桌面与启动 ──
        box.addView(label("桌面与启动"));
        box.addView(btn("设为默认桌面（打开系统主屏幕设置）", new View.OnClickListener() {
            public void onClick(View v) {
                try { startActivity(new Intent("android.settings.HOME_SETTINGS")); }
                catch (Throwable t) {
                    try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Throwable ignored) { }
                }
            }
        }));
        box.addView(btn("开机自动启动：" + (prefs.bootAuto() ? "已开" : "已关"), new View.OnClickListener() {
            public void onClick(View v) {
                prefs.setBootAuto(!prefs.bootAuto());
                toast("开机自动启动：" + (prefs.bootAuto() ? "已开" : "已关"));
            }
        }));
        if (Build.VERSION.SDK_INT >= 23) {
            box.addView(btn("允许显示在其他应用上层（Android 10+ 开机自启需要）", new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        startActivity(new Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION",
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable t) { toast("打不开该设置"); }
                }
            }));
        }
        box.addView(btn("开机自启其他应用：" + prefs.bootApps().size() + " 个", new View.OnClickListener() {
            public void onClick(View v) { chooseBootApps(); }
        }));
        box.addView(note("开机桌面起来后按下面的时间延迟、按顺序拉起这些应用，拉起完自动回到桌面。"));
        final TextView lbd = label("启动延迟 " + (prefs.bootDelayMs() / 1000f) + " 秒");
        box.addView(lbd);
        SeekBar sbd = new SeekBar(ct);
        sbd.setMax(10);
        sbd.setProgress(Math.max(0, Math.min(10, prefs.bootDelayMs() / 1000)));
        sbd.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                lbd.setText("启动延迟 " + p + " 秒");
                if (fromUser) prefs.setBootDelayMs(p * 1000);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sbd);
        final TextView lbg = label("每个间隔 " + (prefs.bootGapMs() / 1000f) + " 秒");
        box.addView(lbg);
        SeekBar sbg = new SeekBar(ct);
        sbg.setMax(10);
        sbg.setProgress(Math.max(1, Math.min(10, Math.round(prefs.bootGapMs() / 500f))));
        sbg.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int ms = Math.max(1, p) * 500;
                lbg.setText("每个间隔 " + (ms / 1000f) + " 秒");
                if (fromUser) prefs.setBootGapMs(ms);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sbg);
        box.addView(btn(accessEnabled() ? "无障碍权限：已开启（点此修改）" : "无障碍权限：未开启（点此去开启）", new View.OnClickListener() {
            public void onClick(View v) { openAccessibilitySettings(); }
        }));
        box.addView(note("开启后开机拉起其他 App 时用无障碍服务发起启动（安卓 10+ 更稳）；这个服务不读屏幕内容。"));

        // ── 关于 ──
        box.addView(label("关于"));
        String ver = "0.1.0";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        box.addView(note("岁岁长安 Desk " + ver + "\n基于 StradaOS 的开源实现（GPL-3.0）\n地图瓦片 © 高德地图 · 天气 Open-Meteo\n图标 Material Symbols（Apache 2.0）"));

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        panel.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        RectF area = view.drawerArea();
        int w = Math.max(dp(160), Math.round(area.width()));
        int h = Math.max(dp(160), Math.round(area.height()));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.leftMargin = Math.round(area.left);
        lp.topMargin = Math.round(area.top);
        rootView.addView(panel, lp);
        panel.bringToFront();
        panel.setAlpha(0f);
        panel.animate().alpha(1f).setDuration(160).start();
        settingsPanel = panel;
        if (drawerView == null) view.setDrawerOpen(true);
    }

    private void closeSettings() {
        if (settingsPanel != null) {
            rootView.removeView(settingsPanel);
            settingsPanel = null;
        }
        if (drawerView == null && view != null) view.setDrawerOpen(false);
    }

    private float dpFloat(float v) { return v * effDensity(); }

    /** 当前生效的 density：自定义 DPI 优先（dpi/160），否则系统。 */
    private float effDensity() {
        int c = prefs != null ? prefs.customDpi() : 0;
        if (c > 0) return c / 160f;
        float d = getResources().getDisplayMetrics().density;
        return d > 0 ? d : 1f;
    }

    private int systemDpi() {
        return Math.round(getResources().getDisplayMetrics().density * 160f);
    }

    private void applyDpi() {
        if (view != null) view.applyDpi(prefs.customDpi());
        if (drawerView != null) drawerView.setDensity(effDensity());
        // 设置面板里的 dp 也要按新 DPI 重建
        if (settingsPanel != null) { closeSettings(); openSettings(); }
    }

    private void pickBgColor() {
        dlg().setTitle("背景颜色").setItems(COLOR_NAMES, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                prefs.setBgColor(0xFF000000 | COLORS[w]);
                prefs.setBgMode("color");
                view.reload();
            }
        }).setNegativeButton("取消", null).show();
    }

    private void pickImage() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(i, "选择背景图片"), REQ_IMG);
        } catch (Throwable t) { toast("没有可用的图片选择器"); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_IMG && res == RESULT_OK && data != null && data.getData() != null) {
            InputStream in = null;
            OutputStream out = null;
            try {
                Uri uri = data.getData();
                in = getContentResolver().openInputStream(uri);
                File f = new File(getFilesDir(), "bg.jpg");
                out = new FileOutputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close(); out = null;
                in.close(); in = null;
                prefs.setBgImage(f.getAbsolutePath());
                prefs.setBgMode("image");
                view.reload();
            } catch (Throwable t) {
                toast("图片读取失败");
            } finally {
                try { if (in != null) in.close(); } catch (Throwable ignored) { }
                try { if (out != null) out.close(); } catch (Throwable ignored) { }
            }
        }
    }

    // ── 对话框小工具 ──

    /** dock / 右上胶囊的独立外观设置。which: 1 = dock, 2 = 胶囊 */
    private void addUiStyleSection(LinearLayout box, final String title, final int which) {
        box.addView(label(title));
        final int curA = which == 1 ? view.dockAlpha() : view.pillAlpha();
        final float curR = which == 1 ? view.dockRadius() : view.pillRadius();
        final TextView la = label("透明度 " + curA + "%");
        box.addView(la);
        SeekBar sa = new SeekBar(ct);
        sa.setMax(100);
        sa.setProgress(curA);
        sa.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                la.setText("透明度 " + p + "%");
                if (!fromUser) return;
                if (which == 1) view.applyDockAlpha(p); else view.applyPillAlpha(p);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sa);
        final TextView lr = label("圆角 " + Math.round(curR) + "dp");
        box.addView(lr);
        SeekBar sr = new SeekBar(ct);
        sr.setMax(40);
        sr.setProgress(Math.round(curR));
        sr.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                lr.setText("圆角 " + p + "dp");
                if (!fromUser) return;
                if (which == 1) view.applyDockRadius(p); else view.applyPillRadius(p);
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(sr);
        box.addView(label("颜色"));
        box.addView(colorRow(new View.OnClickListener() {
            public void onClick(View v) {
                int c = (Integer) v.getTag();
                if (which == 1) view.applyDockColor(c); else view.applyPillColor(c);
            }
        }));
    }

    private static final String[] FONT_KEYS = {"default", "sans-serif-light", "sans-serif-medium",
            "sans-serif-condensed", "serif", "monospace"};
    private static final String[] FONT_LABELS = {"系统默认", "细体", "中黑", "窄体", "衬线", "等宽"};

    private String fontLabel(String key) {
        for (int i = 0; i < FONT_KEYS.length; i++) if (FONT_KEYS[i].equals(key)) return FONT_LABELS[i];
        return "系统默认";
    }

    private void chooseFont() {
        dlg().setTitle("桌面字体").setItems(FONT_LABELS, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                prefs.setFontName(FONT_KEYS[w]);
                view.applyFont(FONT_KEYS[w], prefs.fontScale());
                toast("字体：" + FONT_LABELS[w]);
            }
        }).setNegativeButton("取消", null).show();
    }

    /** 选开机后自动拉起的其他应用（多选）。 */
    private void chooseBootApps() {
        final List<String[]> apps = loadApps();
        if (apps.isEmpty()) { toast("还没加载到应用"); return; }
        final List<String> cur = prefs.bootApps();
        final String[] labels = new String[apps.size()];
        final boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) {
            labels[i] = apps.get(i)[0];
            checked[i] = cur.contains(apps.get(i)[1]);
        }
        dlg().setTitle("开机自启应用").setMultiChoiceItems(labels, checked,
                new DialogInterface.OnMultiChoiceClickListener() {
                    public void onClick(DialogInterface d, int w, boolean isChecked) { checked[w] = isChecked; }
                }).setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        List<String> out = new ArrayList<String>();
                        for (int i = 0; i < apps.size(); i++) if (checked[i]) out.add(apps.get(i)[1]);
                        prefs.saveBootApps(out);
                        toast("开机自启应用：" + out.size() + " 个");
                    }
                }).setNegativeButton("取消", null).show();
    }

    /** 无障碍服务是否已在系统设置里开启。 */
    private boolean accessEnabled() {
        try {
            String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null) return false;
            String full = getPackageName() + "/" + DeskAccessibilityService.class.getName();
            String shortName = getPackageName() + "/.DeskAccessibilityService";
            return s.contains(full) || s.contains(shortName);
        } catch (Throwable t) { return false; }
    }

    private void openAccessibilitySettings() {
        try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        catch (Throwable t) { toast("打不开无障碍设置"); }
    }

    /** 局域网 IP（优先 wlan/eth）。 */
    private String lanIp() {
        try {
            java.util.Enumeration<java.net.NetworkInterface> nis = java.net.NetworkInterface.getNetworkInterfaces();
            String fallback = null;
            while (nis != null && nis.hasMoreElements()) {
                java.net.NetworkInterface ni = nis.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                java.util.Enumeration<java.net.InetAddress> as = ni.getInetAddresses();
                while (as.hasMoreElements()) {
                    java.net.InetAddress a = as.nextElement();
                    if (a.isLoopbackAddress() || !(a instanceof java.net.Inet4Address)) continue;
                    String h = a.getHostAddress();
                    String name = ni.getName();
                    if (name != null && (name.startsWith("wlan") || name.startsWith("eth"))) return h;
                    if (fallback == null) fallback = h;
                }
            }
            return fallback;
        } catch (Throwable t) { return null; }
    }

    /** 把 URL 画成二维码位图。 */
    private Bitmap makeQr(String text) {
        try {
            io.nayuki.qrcodegen.QrCode qr = io.nayuki.qrcodegen.QrCode.encodeText(text, io.nayuki.qrcodegen.QrCode.Ecc.MEDIUM);
            int n = qr.size;
            int scale = Math.max(4, 480 / Math.max(1, n));
            int pad = scale * 4;
            int side = n * scale + pad * 2;
            int[] px = new int[side * side];
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    int gx = (x - pad) / scale, gy = (y - pad) / scale;
                    boolean dark = gx >= 0 && gy >= 0 && gx < n && gy < n && qr.getModule(gx, gy);
                    px[y * side + x] = dark ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            Bitmap b = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            b.setPixels(px, 0, side, 0, 0, side, side);
            return b;
        } catch (Throwable t) { return null; }
    }

    /** 手机扫码上传：起局域网 HTTP 服务 + 显示二维码。 */
    private void showLanUpload() {
        if (lanServer == null) lanServer = new LanUploadServer(this);
        boolean ok = lanServer.start(new LanUploadServer.Listener() {
            public void onUpload(final String name, File file) {
                runOnUiThread(new Runnable() {
                    public void run() { toast("收到图片：" + name); }
                });
            }
        });
        if (!ok) { toast("端口被占用，启动失败"); return; }
        String ip = lanIp();
        if (ip == null) { toast("没连上局域网（WiFi）"); lanServer.stop(); return; }
        final String url = "http://" + ip + ":" + lanServer.port() + "/";

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(10));

        ImageView qr = new ImageView(this);
        qr.setImageBitmap(makeQr(url));
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(dp(240), dp(240));
        qp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(qr, qp);

        TextView tu = new TextView(ct);
        tu.setText(url);
        tu.setTextSize(17);
        tu.setTextColor(0xFF14181D);
        tu.setGravity(Gravity.CENTER);
        tu.setPadding(0, dp(8), 0, dp(4));
        box.addView(tu);

        TextView tn = new TextView(ct);
        tn.setText("手机连同一个 WiFi，扫码打开页面选图上传；传完后点下面「已上传的图片」设为壁纸。");
        tn.setTextSize(12);
        tn.setTextColor(0xFF7A828C);
        tn.setPadding(0, 0, 0, dp(8));
        box.addView(tn);

        box.addView(btn("已上传的图片…", new View.OnClickListener() {
            public void onClick(View v) { pickUploadedImage(); }
        }));

        dlg().setTitle("手机扫码上传壁纸").setView(box)
                .setNegativeButton("关闭", null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    public void onDismiss(DialogInterface d) {
                        if (lanServer != null) lanServer.stop();
                    }
                }).show();
    }

    private void pickUploadedImage() {
        if (lanServer == null) return;
        File dir = lanServer.uploadDir();
        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) { toast("还没上传图片"); return; }
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                long x = a.lastModified(), y = b.lastModified();
                return x == y ? 0 : (x < y ? 1 : -1);
            }
        });
        final File[] files = fs;
        String[] labels = new String[files.length];
        for (int i = 0; i < files.length; i++) labels[i] = files[i].getName();
        dlg().setTitle("已上传的图片").setItems(labels, new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) {
                try {
                    prefs.setBgImage(files[w].getAbsolutePath());
                    prefs.setBgMode("image");
                    view.reload();
                    toast("已设为背景");
                } catch (Throwable t) { toast("设置失败"); }
            }
        }).setNegativeButton("取消", null).show();
    }

    private AlertDialog.Builder dlg() {
        int theme;
        if (Build.VERSION.SDK_INT >= 21) theme = android.R.style.Theme_Material_Light_Dialog_Alert;
        else theme = android.R.style.Theme_Holo_Light_Dialog;
        return new AlertDialog.Builder(this, theme);
    }

    @Override public void onBackPressed() {
        if (settingsPanel != null) closeSettings();
        else if (drawerView != null) closeDrawer();
    }


    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(ct);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(6), dp(20), dp(10));
        return l;
    }

    private TextView label(String s) {
        TextView t = new TextView(ct);
        t.setText(s);
        t.setTextSize(14);
        t.setTextColor(inkColor);
        t.setPadding(0, dp(10), 0, dp(4));
        return t;
    }

    private TextView note(String s) {
        TextView t = new TextView(ct);
        t.setText(s);
        t.setTextSize(12);
        t.setTextColor(mutedColor);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private Button btn(String s, View.OnClickListener l) {
        Button b = new Button(ct);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * effDensity());
    }

    private void toast(String s) {
        try { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }
}
