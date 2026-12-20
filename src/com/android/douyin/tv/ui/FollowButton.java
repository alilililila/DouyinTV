package com.android.douyin.tv.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.util.Async;

/** 关注按钮：作者页用动作按钮样式，创作者侧栏用 IP 标签样式；请求与状态回滚共用。 */
public final class FollowButton {
    private FollowButton() {}

    public static TextView create(final FrameLayout noticeHost, final String secUid,
                                  boolean initialFollowed, final String nick) {
        final TextView btn = Ui.action(noticeHost.getContext(), "", -1, !initialFollowed);
        bind(btn, noticeHost, secUid, initialFollowed, nick, false);
        return btn;
    }

    /** 和 ProfileHeader 里 IP/性别标签同款的小圆角标签按钮。 */
    public static TextView createTag(final FrameLayout noticeHost, final String secUid,
                                     boolean initialFollowed, final String nick) {
        final Context c = noticeHost.getContext();
        final TextView btn = Ui.text(c, "", 11.5f, 0xB3FFFFFF, false);
        btn.setSingleLine(true);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3));
        btn.setBackground(Ui.round(c, 0x1AFFFFFF, 5));
        btn.setOnFocusChangeListener((v, has) ->
                v.setBackground(Ui.round(c, has ? 0x33FFFFFF : 0x1AFFFFFF, 5)));
        bind(btn, noticeHost, secUid, initialFollowed, nick, true);
        return btn;
    }

    private static void bind(final TextView btn, final FrameLayout noticeHost, final String secUid,
                             boolean initialFollowed, final String nick, final boolean tag) {
        final boolean[] followed = {initialFollowed};
        updateLabel(btn, followed[0], tag);
        btn.setOnClickListener(v -> {
            final boolean target = !followed[0];
            followed[0] = target;
            updateLabel(btn, target, tag);
            Async.run(() -> App.get().api().follow(secUid, null, target), (ok, err) -> {
                if (!alive(noticeHost)) return;
                if (!Boolean.TRUE.equals(ok)) {
                    followed[0] = !target;
                    updateLabel(btn, !target, tag);
                    String reason = App.get().api().lastLikeError();
                    Ui.notice(noticeHost, reason == null || reason.isEmpty() ? "操作失败" : reason);
                } else {
                    Ui.notice(noticeHost, target ? ("已关注 " + nick) : ("已取消关注 " + nick));
                }
            });
        });
    }

    /** 未关注：加号 + 关注；已关注：只显示已关注。 */
    private static void updateLabel(TextView btn, boolean followed, boolean tag) {
        btn.setText(followed ? "已关注" : "关注");
        if (followed) {
            btn.setCompoundDrawables(null, null, null, null);
            btn.setCompoundDrawablePadding(0);
        } else if (tag) {
            Ui.icon(btn, IconView.PLUS, 0xB3FFFFFF, 12);
            btn.setCompoundDrawablePadding(Ui.dp(btn.getContext(), 3));
        } else {
            Ui.icon(btn, IconView.PLUS, btn.getCurrentTextColor(), 18);
        }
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