package com.android.douyin.tv.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.util.Async;

/** 关注按钮：作者页和创作者侧栏共用同一套标签样式、异步请求与失败回滚。 */
public final class FollowButton {
    private FollowButton() {}

    public static TextView create(final FrameLayout noticeHost, final String secUid,
                                  boolean initialFollowed, final String nick) {
        final boolean[] followed = {initialFollowed};
        final TextView btn = Ui.action(noticeHost.getContext(),
                followed[0] ? "已关注" : "关注",
                followed[0] ? IconView.CHECK : IconView.PLUS, !followed[0]);
        btn.setOnClickListener(v -> {
            final boolean target = !followed[0];
            followed[0] = target;
            btn.setText(target ? "已关注" : "关注");
            Async.run(() -> App.get().api().follow(secUid, null, target), (ok, err) -> {
                if (!alive(noticeHost)) return;
                if (!Boolean.TRUE.equals(ok)) {
                    followed[0] = !target;
                    btn.setText(!target ? "已关注" : "关注");
                    String reason = App.get().api().lastLikeError();
                    Ui.notice(noticeHost, reason == null || reason.isEmpty() ? "操作失败" : reason);
                } else {
                    Ui.notice(noticeHost, target ? ("已关注 " + nick) : ("已取消关注 " + nick));
                }
            });
        });
        return btn;
    }

    private static boolean alive(View host) {
        if (host.getWindowToken() == null) return false;
        Context c = host.getContext();
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            if (a.isFinishing()) return false;
            if (Build.VERSION.SDK_INT >= 17 && a.isDestroyed()) return false;
        }
        return true;
    }
}