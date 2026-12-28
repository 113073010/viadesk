package com.viadesk.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.util.List;

/** 开机自动启动桌面（可用设置里的「开机自动启动」关闭）+ 拉起设置里的「开机自启应用」。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        final Context ctx = context.getApplicationContext();
        Prefs p = new Prefs(context);
        if (p.bootAuto()) {
            try {
                Intent i = new Intent(context, DeskActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(i);
            } catch (Throwable ignored) { }
        }
        final List<String> apps = p.bootApps();
        if (apps.isEmpty()) return;
        final Handler h = new Handler(Looper.getMainLooper());
        long delay = 6000;
        for (int i = 0; i < apps.size(); i++) {
            final String pkg = apps.get(i);
            h.postDelayed(new Runnable() {
                public void run() { launch(ctx, pkg); }
            }, delay);
            delay += p.bootGapMs();
        }
        h.postDelayed(new Runnable() {
            public void run() {
                if (DeskAccessibilityService.home()) return;
                try {
                    Intent home = new Intent(Intent.ACTION_MAIN);
                    home.addCategory(Intent.CATEGORY_HOME);
                    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(home);
                } catch (Throwable ignored) { }
            }
        }, delay + 600);
    }

    private static void launch(Context ctx, String pkg) {
        // 优先用无障碍服务发起（安卓 10+ 后台启动 Activity 限制更少）
        if (DeskAccessibilityService.launch(ctx, pkg)) return;
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) { }
    }
}
