package com.android.douyin.tv.ui.widget;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.util.Images;

/**
 * 官方风格的个人主页头部：全宽背景图 + 底部渐变、左侧带白边的圆头像、
 * 右侧昵称/抖音号，下面是深色圆角卡片（获赞/关注/粉丝 + 简介 + IP/性别标签）。
 * 「我的」页和视频页创作者侧栏共用同一套排布，改一处两边同步。
 */
public class ProfileHeader extends LinearLayout {
    private static final int AVATAR_DP = 88;
    private static final int COVER_H_DP = 200;
    /** 资料卡往上压进封面这么多，圆角后面露出背景图才看得出来。 */
    private static final int CARD_OVERLAP_DP = 24;

    private final FrameLayout coverBox;
    private final ImageView coverView;
    private final FrameLayout avatarBox;
    private final RoundFrame avatarRing;
    private final ImageView avatarView;
    private final TextView initialView;
    private final TextView nameView;
    private final TextView idView;
    private final TextView bioView;
    private final TextView[] statNums = new TextView[3];
    private final LinearLayout tagRow;
    private final LinearLayout idRow;
    private final RoundFrame sheet;
    private View tagEnd;

    public ProfileHeader(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);

        coverBox = new FrameLayout(c);
        // 没拿到背景图时也有一块深灰底，头像和昵称不至于悬空
        coverBox.setBackgroundColor(0xFF23262B);
        int coverH = Ui.dp(c, COVER_H_DP);
        coverView = new ImageView(c);
        coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverBox.addView(coverView, new FrameLayout.LayoutParams(-1, coverH));
        View scrim = new View(c);
        // 只在底部压一点淡黑，保证白字看得清，又不遮住背景图
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x80000000, 0x26000000, 0x00000000}));
        coverBox.addView(scrim, new FrameLayout.LayoutParams(-1, coverH));

        idRow = Ui.row(c);
        idRow.setGravity(Gravity.CENTER_VERTICAL);
        Ui.padding(idRow, 18, 0, 18, 12 + CARD_OVERLAP_DP);

        int av = Ui.dp(c, AVATAR_DP);
        avatarBox = new FrameLayout(c);
        avatarRing = RoundFrame.circle(c);
        avatarRing.setBackgroundColor(0xFFFFFFFF);
        // 4.4 的硬件层对 clipPath 支持不完整，圆形裁切强制走软件层
        avatarRing.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        RoundFrame inner = RoundFrame.circle(c);
        inner.setBackgroundColor(0xFF2A2A2E);
        inner.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        FrameLayout.LayoutParams innerLp = new FrameLayout.LayoutParams(-1, -1);
        int stroke = Ui.dp(c, 3);
        innerLp.setMargins(stroke, stroke, stroke, stroke);
        avatarRing.addView(inner, innerLp);
        initialView = Ui.bold(c, "抖", 30, 0xFFFFFFFF);
        initialView.setGravity(Gravity.CENTER);
        inner.addView(initialView, new FrameLayout.LayoutParams(-1, -1));
        avatarView = new ImageView(c);
        avatarView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        inner.addView(avatarView, new FrameLayout.LayoutParams(-1, -1));
        avatarBox.addView(avatarRing, new FrameLayout.LayoutParams(-1, -1));
        idRow.addView(avatarBox, new LinearLayout.LayoutParams(av, av));

        LinearLayout info = Ui.column(c);
        info.setPadding(Ui.dp(c, 12), 0, 0, Ui.dp(c, 4));
        nameView = Ui.ellipsis(c, "", 20, 0xFFFFFFFF, 1);
        nameView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        Ui.shadowText(nameView);
        info.addView(nameView);
        idView = Ui.text(c, "", 12, 0xB3FFFFFF, false);
        Ui.shadowText(idView);
        idView.setSingleLine(true);
        idView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(idView, Ui.margin(-1, -2, 0, Ui.dp(c, 4), 0, 0));
        idRow.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));
        coverBox.addView(idRow, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        addView(coverBox, new LayoutParams(-1, -2));

        sheet = new RoundFrame(c, 12f);
        sheet.setBackgroundColor(Ui.BG);
        LinearLayout body = Ui.column(c);
        Ui.padding(body, 18, 18, 18, 14);

        // 统计行：数字大号粗体 + 灰色小标签，顺序和官方一致（获赞 / 关注 / 粉丝）
        LinearLayout statsRow = Ui.row(c);
        statsRow.setGravity(Gravity.CENTER_VERTICAL);
        String[] labels = {"获赞", "关注", "粉丝"};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout pair = Ui.row(c);
            pair.setGravity(Gravity.CENTER_VERTICAL);
            TextView num = Ui.bold(c, "—", 17, 0xFFFFFFFF);
            statNums[i] = num;
            pair.addView(num);
            TextView lab = Ui.text(c, labels[i], 12.5f, 0x8CFFFFFF, false);
            pair.addView(lab, Ui.margin(-2, -2, Ui.dp(c, 4), 0, 0, 0));
            statsRow.addView(pair, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 18), 0));
        }
        body.addView(statsRow);

        bioView = Ui.text(c, "", 13f, 0xE6FFFFFF, false);
        bioView.setLineSpacing(Ui.dp(c, 3.5f), 1f);
        bioView.setMaxLines(3);
        bioView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        body.addView(bioView, Ui.margin(-1, -2, 0, Ui.dp(c, 10), 0, 0));

        tagRow = Ui.row(c);
        tagRow.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(tagRow, Ui.margin(-1, -2, 0, Ui.dp(c, 10), 0, 0));
        sheet.addView(body, new LayoutParams(-1, -2));
        LayoutParams sheetLp = new LayoutParams(-1, -2);
        sheetLp.topMargin = -Ui.dp(c, CARD_OVERLAP_DP);
        addView(sheet, sheetLp);
    }

    /** 作者正在直播时头像外圈变红，点击头像进直播间。 */
    public void setAvatarLive(boolean live) {
        avatarRing.setBackgroundColor(live ? Ui.VIDEO_ACCENT : 0xFFFFFFFF);
    }

    public void setOnAvatarClickListener(OnClickListener l) {
        avatarBox.setOnClickListener(l);
        avatarBox.setClickable(l != null);
    }

    /** 放在 IP/性别标签行末尾的控件（例如关注按钮）；bind 时保留。 */
    public void setTagEnd(View v) {
        if (tagEnd != null && tagEnd.getParent() instanceof ViewGroup) {
            ((ViewGroup) tagEnd.getParent()).removeView(tagEnd);
        }
        tagEnd = v;
        if (tagEnd == null) return;
        if (tagEnd.getParent() instanceof ViewGroup) {
            ((ViewGroup) tagEnd.getParent()).removeView(tagEnd);
        }
        LinearLayout.LayoutParams lp = Ui.margin(-2, -2, 0, 0, 0, 0);
        tagRow.addView(tagEnd, lp);
        tagRow.setVisibility(VISIBLE);
    }

    /** 放在昵称/抖音号两行右侧的按钮（「我的」页的登录/退出），和文字同一行对齐。 */
    public void addIdRowEnd(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = Ui.dp(getContext(), 8);
        idRow.addView(v, lp);
    }

    /**
     * 绑定资料。三围数字传负数表示还没拉到（显示占位横线），
     * 头像/背景图传空就保留占位底，不会闪白。
     */
    public void bind(String name, String avatar, String cover, String uniqueId,
                     long likes, long following, long followers,
                     String signature, String ip, String gender) {
        Context c = getContext();
        String n = name == null ? "" : name;
        nameView.setText(n.isEmpty() ? "抖音用户" : n);
        initialView.setText(n.isEmpty() ? "抖"
                : n.substring(0, n.offsetByCodePoints(0, 1)));
        boolean hasAvatar = avatar != null && !avatar.isEmpty();
        // 有头像地址时不再露出首字占位，避免图片淡入/刷新时闪一下字母
        initialView.setVisibility(hasAvatar ? GONE : VISIBLE);
        String id = uniqueId == null ? "" : uniqueId;
        idView.setText(id.isEmpty() ? "" : "抖音号：" + id);
        idView.setVisibility(id.isEmpty() ? GONE : VISIBLE);
        if (hasAvatar) {
            avatarView.setVisibility(VISIBLE);
            Images.load(avatar, avatarView, Ui.dp(c, AVATAR_DP * 2), 0);
        } else {
            avatarView.setVisibility(GONE);
        }
        if (cover != null && !cover.isEmpty()) {
            Images.load(cover, coverView, Ui.dp(c, 420), 0);
        } else {
            coverView.setTag(null);
            coverView.setImageDrawable(null);
        }
        statNums[0].setText(likes < 0 ? "—" : Ui.count(likes));
        statNums[1].setText(following < 0 ? "—" : Ui.count(following));
        statNums[2].setText(followers < 0 ? "—" : Ui.count(followers));
        String bio = signature == null ? "" : signature.trim();
        bioView.setText(bio);
        bioView.setVisibility(bio.isEmpty() ? GONE : VISIBLE);
        tagRow.removeAllViews();
        addTag(c, ip, "IP：");
        addTag(c, gender, "");
        if (tagEnd != null) {
            tagRow.addView(tagEnd, Ui.margin(-2, -2, 0, 0, 0, 0));
        }
        tagRow.setVisibility(tagRow.getChildCount() == 0 ? GONE : VISIBLE);
    }

    private void addTag(Context c, String text, String prefix) {
        if (text == null || text.isEmpty()) return;
        TextView tv = Ui.text(c, prefix + text, 11.5f, 0xB3FFFFFF, false);
        tv.setBackground(Ui.round(c, 0x1AFFFFFF, 5));
        tv.setPadding(Ui.dp(c, 7), Ui.dp(c, 3), Ui.dp(c, 7), Ui.dp(c, 3));
        tv.setSingleLine(true);
        tagRow.addView(tv, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 8), 0));
    }
}