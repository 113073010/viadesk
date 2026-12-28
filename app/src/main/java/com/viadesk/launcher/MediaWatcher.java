package com.viadesk.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaDescription;
import android.media.MediaMetadataRetriever;
import android.media.RemoteController;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.io.InputStream;
import java.util.List;

/** 读取「车机当前正在播放的音乐」（媒体会话），并提供上一首/播放暂停/下一首控制。 */
public class MediaWatcher {

    public static class Info {
        public boolean has;
        public String title = "", artist = "", album = "";
        public Bitmap art;
        public boolean playing;
        public long position, duration;
        public String lyrics; // 播放器自己塞在 metadata/extras 里的歌词（有就优先用）
    }

    public interface Listener { void onUpdate(Info info); }

    private final Context ctx;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Listener listener;
    private Info cur = new Info();

    // Android 5.0+
    private MediaSessionManager msm;
    private ComponentName comp;
    private MediaController ctrl;
    private MediaController.Callback cb;
    // Android 4.x
    private RemoteController rc;
    private AudioManager am;
    private int legacyState = 0; // 0 未知 / 3 播放中（RemoteController 公开 SDK 没给常量）
    private long legacyPos = -1;

    public MediaWatcher(Context c, Listener l) {
        ctx = c.getApplicationContext();
        listener = l;
        if (Build.VERSION.SDK_INT >= 21) {
            msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            comp = new ComponentName(ctx, MediaAccessService.class);
        } else {
            initLegacy();
        }
    }

    public void setListener(Listener l) { listener = l; }

    /** 「通知使用权」是否已开（没开就什么都读不到）。 */
    public boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                msm.getActiveSessions(comp);
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
        return rc != null;
    }

    public void refresh() {
        if (Build.VERSION.SDK_INT >= 21) refreshModern();
    }

    public void toggle() {
        if (Build.VERSION.SDK_INT >= 21) {
            if (ctrl == null) return;
            PlaybackState st = ctrl.getPlaybackState();
            boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
            if (playing) ctrl.getTransportControls().pause();
            else ctrl.getTransportControls().play();
            h.postDelayed(new Runnable() { public void run() { refresh(); } }, 500);
        } else {
            legacyKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        }
    }

    public void next() {
        if (Build.VERSION.SDK_INT >= 21) {
            if (ctrl != null) ctrl.getTransportControls().skipToNext();
            h.postDelayed(new Runnable() { public void run() { refresh(); } }, 500);
        } else {
            legacyKey(KeyEvent.KEYCODE_MEDIA_NEXT);
        }
    }

    public void prev() {
        if (Build.VERSION.SDK_INT >= 21) {
            if (ctrl != null) ctrl.getTransportControls().skipToPrevious();
            h.postDelayed(new Runnable() { public void run() { refresh(); } }, 500);
        } else {
            legacyKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }
    }

    public void close() {
        try {
            if (ctrl != null && cb != null) ctrl.unregisterCallback(cb);
        } catch (Throwable ignored) { }
    }

    private void refreshModern() {
        List<MediaController> list;
        try {
            list = msm.getActiveSessions(comp);
        } catch (Throwable t) {
            return;
        }
        MediaController best = null;
        boolean bestPlaying = false;
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                MediaController c = list.get(i);
                if (c == null) continue;
                MediaMetadata md = c.getMetadata();
                if (md == null) continue;
                String title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
                if (title == null || title.length() == 0) title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                if (title == null || title.length() == 0) continue;
                PlaybackState st = c.getPlaybackState();
                boolean playing = st != null && st.getState() == PlaybackState.STATE_PLAYING;
                if (best == null || (playing && !bestPlaying)) { best = c; bestPlaying = playing; }
            }
        }
        if (best != ctrl) {
            try {
                if (ctrl != null && cb != null) ctrl.unregisterCallback(cb);
            } catch (Throwable ignored) { }
            ctrl = best;
            if (ctrl != null) {
                if (cb == null) {
                    cb = new MediaController.Callback() {
                        @Override public void onMetadataChanged(MediaMetadata md) { refresh(); }
                        @Override public void onPlaybackStateChanged(PlaybackState st) { refresh(); }
                        @Override public void onSessionDestroyed() { refresh(); }
                    };
                }
                try { ctrl.registerCallback(cb, h); } catch (Throwable ignored) { }
            }
        }
        if (best == null) { publish(new Info()); return; }

        Info in = new Info();
        in.has = true;
        MediaMetadata md = best.getMetadata();
        if (md != null) {
            in.title = str(md.getString(MediaMetadata.METADATA_KEY_TITLE));
            if (in.title.length() == 0) in.title = str(md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
            in.artist = str(md.getString(MediaMetadata.METADATA_KEY_ARTIST));
            if (in.artist.length() == 0) in.artist = str(md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
            in.album = str(md.getString(MediaMetadata.METADATA_KEY_ALBUM));
            in.duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            Bitmap art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = loadUri(md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI));
            in.art = art;
            in.lyrics = extractLyrics(md);
        }
        PlaybackState st = best.getPlaybackState();
        if (st != null) {
            in.playing = st.getState() == PlaybackState.STATE_PLAYING;
            long pos = st.getPosition();
            if (in.playing && st.getPlaybackSpeed() > 0f) {
                long dt = SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime();
                if (dt > 0) pos += (long) (dt * st.getPlaybackSpeed());
            }
            in.position = pos;
        }
        publish(in);
    }

    private void publish(Info in) {
        if (same(cur, in)) return;
        cur = in;
        final Info fin = in;
        final Listener l = listener;
        if (l != null) h.post(new Runnable() { public void run() { l.onUpdate(fin); } });
    }

    private static boolean same(Info a, Info b) {
        return a.has == b.has && a.playing == b.playing && a.art == b.art
                && eq(a.title, b.title) && eq(a.artist, b.artist) && eq(a.album, b.album)
                && eq(a.lyrics, b.lyrics)
                && a.duration == b.duration && Math.abs(a.position - b.position) < 1200;
    }

    /** 系统 MediaSession 没有标准歌词字段：扫描 metadata 的 key 和 description.extras 里带 lyric/lrc 的条目。 */
    private static String extractLyrics(MediaMetadata md) {
        if (md == null) return null;
        try {
            for (String k : md.keySet()) {
                if (!isLyricKey(k)) continue;
                CharSequence t = md.getText(k);
                if (t != null && t.length() > 0) return t.toString();
                String s = md.getString(k);
                if (s != null && s.length() > 0) return s;
            }
        } catch (Throwable ignored) { }
        try {
            MediaDescription d = md.getDescription();
            Bundle ex = d == null ? null : d.getExtras();
            if (ex != null) {
                for (String k : ex.keySet()) {
                    if (!isLyricKey(k)) continue;
                    Object v = ex.get(k);
                    if (v instanceof String && ((String) v).length() > 0) return (String) v;
                    if (v instanceof CharSequence && v.toString().length() > 0) return v.toString();
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static boolean isLyricKey(String k) {
        if (k == null) return false;
        String l = k.toLowerCase();
        return l.contains("lyric") || l.contains("lrc");
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String str(String s) { return s == null ? "" : s; }

    private Bitmap loadUri(String uri) {
        if (uri == null || uri.length() == 0) return null;
        InputStream in = null;
        try {
            in = ctx.getContentResolver().openInputStream(Uri.parse(uri));
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    // ── Android 4.x：RemoteController ──

    @SuppressWarnings("deprecation")
    private void initLegacy() {
        try {
            am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            rc = new RemoteController(ctx, new RemoteController.OnClientUpdateListener() {
                public void onClientChange(boolean clearing) {
                    if (clearing) publish(new Info());
                }
                public void onClientPlaybackStateUpdate(int state) {
                    legacyState = state;
                    legacyPos = -1;
                }
                public void onClientPlaybackStateUpdate(int state, long stateChangeTimeMs, long currentPosMs, float speed) {
                    legacyState = state;
                    legacyPos = currentPosMs;
                }
                public void onClientTransportControlUpdate(int transportControlFlags) { }
                public void onClientMetadataUpdate(RemoteController.MetadataEditor ed) {
                    Info in = new Info();
                    in.has = true;
                    in.title = str(ed.getString(MediaMetadataRetriever.METADATA_KEY_TITLE, null));
                    in.artist = str(ed.getString(MediaMetadataRetriever.METADATA_KEY_ARTIST, null));
                    if (in.artist.length() == 0) in.artist = str(ed.getString(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST, null));
                    in.album = str(ed.getString(MediaMetadataRetriever.METADATA_KEY_ALBUM, null));
                    in.duration = ed.getLong(MediaMetadataRetriever.METADATA_KEY_DURATION, -1);
                    in.playing = legacyState == 3;
                    in.position = legacyPos;
                    try { in.art = ed.getBitmap(100, null); } catch (Throwable ignored) { } // 100 = MediaMetadataEditor.BITMAP_KEY_ARTWORK
                    publish(in);
                }
            });
            am.registerRemoteController(rc);
        } catch (Throwable t) {
            rc = null;
        }
    }

    @SuppressWarnings("deprecation")
    private void legacyKey(int keyCode) {
        try {
            if (rc != null) {
                rc.sendMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
                rc.sendMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
            }
        } catch (Throwable ignored) { }
    }
}
