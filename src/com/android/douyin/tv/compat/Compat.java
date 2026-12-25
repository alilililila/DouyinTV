package com.android.douyin.tv.compat;

import android.os.Build;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import java.lang.reflect.Method;

/**
 * UI 小工具：本分支最低 Android 6.0（API 23），21+ 的接口直接调用；
 * 焦点高亮开关是 API 26 才有的，编译按 23 走，只给这一个方法留反射（查一次、存起来）。
 * 空值一律放过，调用点不必自己判空。
 */
public final class Compat {
    private static final Method FOCUS_HIGHLIGHT = focusHighlightMethod();

    private Compat() {}

    private static Method focusHighlightMethod() {
        if (Build.VERSION.SDK_INT < 26) return null;
        try {
            return View.class.getMethod("setDefaultFocusHighlightEnabled", boolean.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void noFocusHighlight(View v) {
        if (v == null || FOCUS_HIGHLIGHT == null) return;
        try {
            FOCUS_HIGHLIGHT.invoke(v, Boolean.FALSE);
        } catch (Throwable ignored) { }
    }

    public static void translationZ(View v, float z) {
        if (v != null) v.setTranslationZ(z);
    }

    public static void elevation(View v, float e) {
        if (v != null) v.setElevation(e);
    }

    public static void fontFeature(TextView tv, String feature) {
        if (tv != null) tv.setFontFeatureSettings(feature);
    }

    public static void transparentBars(Window w) {
        if (w == null) return;
        w.setStatusBarColor(0x00000000);
        w.setNavigationBarColor(0x00000000);
    }
}