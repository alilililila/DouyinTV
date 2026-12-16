package com.android.douyin.tv.ui.widget;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.LinearLayout;

import com.android.douyin.tv.ui.DouyinLoader;
import com.android.douyin.tv.ui.Ui;

/** 列表「加载更多」小标：滚到底拉下一页时挂在列表末尾，新内容一回来就摘掉，各列表共用。 */
public final class LoadMoreFoot extends LinearLayout {
    public LoadMoreFoot(Context c) {
        super(c);
        setGravity(Gravity.CENTER);
        setFocusable(false);
        setClickable(false);
        Ui.padding(this, 0, 14, 0, 14);
        addView(new DouyinLoader(c), new LinearLayout.LayoutParams(Ui.dp(c, 26), Ui.dp(c, 26)));
    }

    /** 挂到 parent 末尾（还挂在别处就先摘下来）。 */
    public void showIn(LinearLayout parent) {
        if (parent == null) return;
        detach();
        parent.addView(this, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    public void hide() {
        detach();
    }

    private void detach() {
        ViewParent p = getParent();
        if (p instanceof ViewGroup) ((ViewGroup) p).removeView(this);
    }
}