package com.viadesk.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

/** 无障碍服务：只用于在安卓 10+ 从后台拉起「开机自启应用」，不读取屏幕内容。 */
public class DeskAccessibilityService extends AccessibilityService {
    private static DeskAccessibilityService inst;

    @Override public void onServiceConnected() { inst = this; }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { }

    @Override public void onDestroy() {
        if (inst == this) inst = null;
        super.onDestroy();
    }

    public static boolean ready() { return inst != null; }

    /** 通过无障碍服务发起启动。返回 true = 已发起。 */
    public static boolean launch(Context ctx, String pkg) {
        DeskAccessibilityService s = inst;
        if (s == null) return false;
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            s.startActivity(i);
            return true;
        } catch (Throwable t) { return false; }
    }

    /** 回到桌面（GLOBAL_ACTION_HOME）。 */
    public static boolean home() {
        DeskAccessibilityService s = inst;
        if (s == null) return false;
        try { return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); }
        catch (Throwable t) { return false; }
    }
}
