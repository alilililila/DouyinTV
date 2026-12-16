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
import android.widget.LinearLayout;
import android.widget.TextView;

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

    static TextView closeButton(Activity a) {
        TextView btn = Ui.bold(a, "关闭", 15, Ui.TEXT);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setClickable(true);
        Ui.padding(btn, 22, 10, 22, 10);
        Runnable paint = () -> {
            boolean focused = btn.isFocused();
            btn.setBackground(focused
                    ? Ui.round(a, Ui.ACCENT, 12)
                    : Ui.roundStroke(a, Ui.SURFACE_2, 12, Ui.SEPARATOR, 1));
            btn.setTextColor(focused ? Ui.ON_ACCENT : Ui.TEXT);
        };
        paint.run();
        btn.setOnFocusChangeListener((v, hasFocus) -> paint.run());
        return btn;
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
        if (onDismiss != null) dialog.setOnDismissListener(d -> onDismiss.run());
        return dialog;
    }
}