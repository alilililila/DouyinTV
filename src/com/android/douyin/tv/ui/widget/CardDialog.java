package com.android.douyin.tv.ui.widget;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.Ui;

/** 播放页弹出的圆角卡片：分享、设置共用同一套面板底色、圆角、描边、遮罩和关闭按钮。 */
final class CardDialog {
    private CardDialog() {}

    /** 圆角卡片面板：SURFACE 底、20dp 圆角、1dp 描边；方向由调用方定。 */
    static LinearLayout panel(Activity a) {
        LinearLayout panel = new LinearLayout(a);
        Ui.padding(panel, 30, 26, 30, 26);
        panel.setBackground(Ui.roundStroke(a, Ui.SURFACE, 20, Ui.SEPARATOR, 1));
        return panel;
    }

    /** 关闭按钮：和评论侧栏同一个 X 图标圆钮，遥控焦点有高亮。 */
    static FrameLayout closeIconButton(Activity a) {
        final FrameLayout box = new FrameLayout(a);
        box.setClickable(true);
        box.setFocusable(true);
        box.setContentDescription("关闭");
        com.android.douyin.tv.compat.Compat.noFocusHighlight(box);
        final IconView icon = new IconView(a, IconView.CLOSE, 18);
        icon.setFocusable(false);
        box.addView(icon, new FrameLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18), Gravity.CENTER));
        final Runnable paint = () -> {
            boolean focused = box.hasFocus();
            box.setBackground(focused ? Ui.round(a, Ui.ACCENT, 17) : null);
            icon.setColor(focused ? Ui.ON_ACCENT : 0xFFE6E6E6);
        };
        paint.run();
        box.setOnFocusChangeListener((v, hasFocus) -> paint.run());
        return box;
    }

    /** 透明窗口 + 遮罩的卡片对话框，关掉时按外部传进来的回调恢复焦点。 */
    static Dialog create(Activity a, View panel, int widthPx, int heightPx, final Runnable onDismiss) {
        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        Ui.closeOnBack(dialog);
        dialog.setContentView(panel, new ViewGroup.LayoutParams(widthPx, heightPx));
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(widthPx, heightPx);
            window.setDimAmount(0.72f);
        }
        dialog.setOnKeyListener((d, code, event) -> {
            if (event.getAction() == KeyEvent.ACTION_UP && code == KeyEvent.KEYCODE_BACK) {
                d.dismiss();
                return true;
            }
            return false;
        });
        final FrameLayout noticeLayer = (FrameLayout) dialog.findViewById(android.R.id.content);
        if (noticeLayer != null) Ui.setNoticeOverlay(noticeLayer);
        dialog.setOnDismissListener(d -> {
            Ui.clearNoticeOverlay(noticeLayer);
            if (onDismiss != null) onDismiss.run();
        });
        return dialog;
    }
}