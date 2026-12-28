package com.viadesk.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 高德（AMap）栅格瓦片下载与缓存。
 * 瓦片坐标是 GCJ-02 的 Web Mercator XYZ；URL 是公开的 appmaptile 接口（无需 key）。
 */
public class TileStore {
    private static final String[] HOSTS = {"webrd01", "webrd02", "webrd03", "webrd04"};
    private static final String PATH = "appmaptile?lang=zh_cn&size=1&scale=1&style=8";
    private static final int MAX_MEM = 56; // tiles

    private final File dir;
    private final LruCache<String, Bitmap> mem;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Set<String> pending = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> recentFail = Collections.synchronizedSet(new HashSet<String>());
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile Runnable listener;

    public TileStore(Context c) {
        dir = new File(c.getCacheDir(), "tiles");
        dir.mkdirs();
        mem = new LruCache<String, Bitmap>(MAX_MEM) {
            @Override protected int sizeOf(String k, Bitmap v) { return 1; }
        };
    }

    /** 瓦片就绪时在主线程回调（用于 invalidate）。 */
    public void setListener(Runnable r) { listener = r; }

    private static String key(int z, int x, int y) { return z + "/" + x + "/" + y; }

    public Bitmap get(int z, int x, int y) {
        String k = key(z, x, y);
        Bitmap b = mem.get(k);
        if (b != null) return b;
        File f = new File(dir, z + "_" + x + "_" + y + ".png");
        if (f.exists() && f.length() > 0) {
            try {
                b = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (b != null) { mem.put(k, b); return b; }
            } catch (Throwable ignored) { }
        }
        if (!recentFail.contains(k)) request(k, z, x, y);
        return null;
    }

    private void request(final String k, final int z, final int x, final int y) {
        if (!pending.add(k)) return;
        pool.execute(new Runnable() {
            public void run() {
                Bitmap b = null;
                try { b = download(z, x, y); } catch (Throwable ignored) { }
                pending.remove(k);
                if (b != null) {
                    mem.put(k, b);
                    try {
                        File f = new File(dir, z + "_" + x + "_" + y + ".png");
                        FileOutputStream out = new FileOutputStream(f);
                        b.compress(Bitmap.CompressFormat.PNG, 100, out);
                        out.close();
                    } catch (Throwable ignored) { }
                    Runnable r = listener;
                    if (r != null) ui.post(r);
                } else {
                    recentFail.add(k);
                    ui.postDelayed(new Runnable() { public void run() { recentFail.remove(k); } }, 6000);
                }
            }
        });
    }

    private Bitmap download(int z, int x, int y) {
        String q = PATH + "&x=" + x + "&y=" + y + "&z=" + z;
        for (int attempt = 0; attempt < 2; attempt++) {
            String scheme = attempt == 0 ? "https://" : "http://";
            for (int i = 0; i < HOSTS.length; i++) {
                HttpURLConnection c = null;
                try {
                    URL u = new URL(scheme + HOSTS[i] + ".is.autonavi.com/" + q);
                    c = (HttpURLConnection) u.openConnection();
                    c.setConnectTimeout(attempt == 0 ? 6000 : 4000);
                    c.setReadTimeout(attempt == 0 ? 6000 : 4000);
                    c.setRequestProperty("User-Agent", "ViaDesk/0.1");
                    if (c.getResponseCode() == 200) {
                        InputStream in = c.getInputStream();
                        Bitmap b = BitmapFactory.decodeStream(in);
                        in.close();
                        if (b != null) return b;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }
        return null;
    }
}
