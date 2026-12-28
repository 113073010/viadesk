package com.viadesk.launcher;

import android.graphics.Bitmap;

/** 应用抽屉的一条：名字、包名、图标（后台预先解码好的 Bitmap）。 */
public class AppEntry {
    public String label, pkg;
    public Bitmap icon;
}
