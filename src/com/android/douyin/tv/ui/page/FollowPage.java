package com.android.douyin.tv.ui.page;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.MainActivity;
import com.android.douyin.tv.ProfileActivity;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.Friend;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.CreatorPanel;
import com.android.douyin.tv.ui.DouyinLoader;
import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.InlinePlayer;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.VideoPage;
import com.android.douyin.tv.ui.widget.CardGrid;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.RoundFrame;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Images;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 关注页：正在直播 / 已关注博主横向栏 + 关注视频网格（参考上游 FollowPage，尽量少代码）。 */
public class FollowPage extends ShellPage {
    private final ShellHost host;
    private final FocusScrollView scroll;
    private final LinearLayout col;
    private final List<LiveRoom> liveRooms = new ArrayList<>();
    private final Map<String, LiveRoom> liveBySecUid = new HashMap<>();
    private final List<Friend> authors = new ArrayList<>();
    private final List<Aweme> videos = new ArrayList<>();
    private final Set<String> seenVideoIds = new HashSet<>();
    private LinearLayout liveRow, authorsRow;
    private TextView liveHint, authorsHint, feedHint, loginBtn;
    private HorizontalScrollView liveScroll, authorsScroll;
    private CardGrid videoGrid;
    private DouyinLoader pageLoader;
    private int session = Integer.MIN_VALUE;
    private int generation;
    private boolean loadedOnce;
    private boolean showingLogin;
    private boolean showingContent;
    // 触摸版创作者侧栏：复用视频页的 CreatorPanel，左边页面和顶栏一起收缩
    private CreatorPanel creatorPanel;
    private ValueAnimator layoutAnim;

    public FollowPage(Context c, ShellHost host) {
        super(c);
        this.host = host;
        setBackgroundColor(Ui.BG);
        scroll = new FocusScrollView(c);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        col = Ui.column(c);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        Ui.padding(col, 56, 26, 56, 48);
        scroll.addView(col, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(-1, -1));
    }

    @Override
    public void onShow() {
        DouyinApi api = App.get().api();
        int sess = api.loginSessionVersion();
        if (!api.loggedIn()) {
            loadedOnce = false;
            if (showingLogin && session == sess) return;
            session = sess;
            showingLogin = true;
            showingContent = false;
            buildLogin();
            return;
        }
        if (showingContent && loadedOnce && session == sess) return;
        session = sess;
        showingLogin = false;
        showingContent = true;
        buildContent();
        loadAll();
    }

    /** 推荐流来源设置变了：下次进入重新拉。 */
    public void onRefreshFeedSources() {
        loadedOnce = false;
        showingContent = false;
        if (isShown()) onShow();
    }

    @Override
    public void onHide() {
        if (creatorPanel != null && creatorPanel.isOpen()) creatorPanel.closeNow();
    }

    @Override
    public boolean onBack() {
        if (creatorPanel != null && creatorPanel.isOpen()) {
            creatorPanel.close();
            return true;
        }
        return false;
    }

    @Override
    public void focusFirst() {
        if (showingLogin && loginBtn != null) {
            loginBtn.requestFocus();
            return;
        }
        View first = firstFocusable(col);
        if (first != null) first.requestFocus();
        else requestFocus();
    }

    private View firstFocusable(ViewGroup vg) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View ch = vg.getChildAt(i);
            if (ch.getVisibility() != VISIBLE) continue;
            if (ch.isFocusable()) return ch;
            if (ch instanceof ViewGroup) {
                View found = firstFocusable((ViewGroup) ch);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void buildLogin() {
        Context c = getContext();
        col.removeAllViews();
        liveRow = authorsRow = null;
        liveScroll = authorsScroll = null;
        videoGrid = null;
        pageLoader = null;
        Context ctx = c;
        LinearLayout card = Ui.column(c);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Ui.roundStroke(ctx, Ui.SURFACE, 20, Ui.SEPARATOR, 1));
        Ui.padding(card, 36, 36, 36, 36);
        card.addView(Ui.bold(ctx, "登录后查看关注直播与动态", 20, Ui.TEXT));
        TextView sub = Ui.text(ctx, "扫码登录抖音账号即可同步关注的开播主播与最新视频。", 13.5f, Ui.TEXT_3, false);
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, Ui.margin(-2, -2, 0, Ui.dp(ctx, 8), 0, Ui.dp(ctx, 22)));
        loginBtn = Ui.action(ctx, "扫码登录", IconView.USER, true);
        loginBtn.setOnClickListener(v -> host.openLogin());
        card.addView(loginBtn, Ui.lp(-2, -2));
        col.addView(card, Ui.margin(-1, -2, Ui.dp(ctx, 60), Ui.dp(ctx, 40), Ui.dp(ctx, 60), 0));
    }

    private void buildContent() {
        Context c = getContext();
        col.removeAllViews();

        // 1. 正在直播
        LinearLayout lh = Ui.row(c);
        lh.setGravity(Gravity.CENTER_VERTICAL);
        lh.addView(Ui.bold(c, "正在直播", 17, Ui.TEXT));
        liveHint = Ui.text(c, "", 12.5f, Ui.TEXT_3, false);
        lh.addView(liveHint, Ui.lp(0, -2, 1f));
        TextView refresh = Ui.action(c, "刷新", IconView.REFRESH, false);
        refresh.setOnClickListener(v -> loadAll());
        lh.addView(refresh);
        col.addView(lh, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        liveScroll = hScroll(c);
        liveRow = Ui.row(c);
        liveRow.setClipChildren(false);
        liveRow.setClipToPadding(false);
        liveScroll.addView(liveRow, new FrameLayout.LayoutParams(-2, -2));
        col.addView(liveScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 20)));
        liveScroll.setVisibility(GONE);

        // 2. 已关注博主
        LinearLayout ah = Ui.row(c);
        ah.setGravity(Gravity.CENTER_VERTICAL);
        ah.addView(Ui.bold(c, "已关注博主", 17, Ui.TEXT));
        authorsHint = Ui.text(c, "", 12.5f, Ui.TEXT_3, false);
        ah.addView(authorsHint, Ui.margin(-2, -2, Ui.dp(c, 10), 0, 0, 0));
        col.addView(ah, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 10)));

        authorsScroll = hScroll(c);
        authorsRow = Ui.row(c);
        authorsRow.setClipChildren(false);
        authorsRow.setClipToPadding(false);
        authorsScroll.addView(authorsRow, new FrameLayout.LayoutParams(-2, -2));
        col.addView(authorsScroll, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 22)));
        authorsScroll.setVisibility(GONE);

        // 3. 关注视频
        LinearLayout fh = Ui.row(c);
        fh.setGravity(Gravity.CENTER_VERTICAL);
        fh.addView(Ui.bold(c, "关注视频", 17, Ui.TEXT));
        feedHint = Ui.text(c, "", 12.5f, Ui.TEXT_3, false);
        fh.addView(feedHint, Ui.margin(-2, -2, Ui.dp(c, 10), 0, 0, 0));
        col.addView(fh, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 12)));

        videoGrid = new CardGrid(c);
        videoGrid.setOnPick(card -> {
            if (!(card.payload instanceof Integer)) return;
            int idx = (Integer) card.payload;
            if (idx < 0 || idx >= videos.size()) return;
            if (getContext() instanceof MainActivity) {
                MainActivity m = (MainActivity) getContext();
                m.playInline(new ArrayList<>(videos), idx, new FollowPager(), card.view);
            }
        });
        // 触摸版和「我的」页一样撑满左右屏幕；电视版保持卡片留白
        int outGrid = Ui.hasTouch(c) ? -Ui.dp(c, 56) : 0;
        col.addView(videoGrid, Ui.margin(-1, -2, outGrid, 0, outGrid, 0));

        pageLoader = new DouyinLoader(c);
        LinearLayout.LayoutParams llp = Ui.lpm(Ui.dp(c, 34), Ui.dp(c, 34));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        llp.topMargin = Ui.dp(c, 32);
        col.addView(pageLoader, llp);
    }

    private HorizontalScrollView hScroll(Context c) {
        HorizontalScrollView sv = new HorizontalScrollView(c);
        sv.setFocusable(false);
        sv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        sv.setHorizontalScrollBarEnabled(false);
        sv.setClipChildren(false);
        sv.setClipToPadding(false);
        return sv;
    }

    private void loadAll() {
        final DouyinApi api = App.get().api();
        if (!api.loggedIn()) return;
        final int gen = ++generation;
        final int sess = session;
        loadedOnce = true;
        if (pageLoader != null) pageLoader.setVisibility(VISIBLE);
        Async.run(() -> {
            List<LiveRoom> lives = new ArrayList<>();
            List<Friend> people = new ArrayList<>();
            List<Aweme> posts = new ArrayList<>();
            try { lives.addAll(api.followingLive(20)); } catch (Exception ignored) {}
            try {
                DouyinApi.FollowingPage p = api.followingPage(0L);
                if (p != null) people.addAll(p.authors);
            } catch (Exception ignored) {}
            try { posts.addAll(api.followFeed(20)); } catch (Exception ignored) {}
            return new LoadResult(lives, people, posts);
        }, (res, err) -> {
            if (gen != generation || sess != App.get().api().loginSessionVersion()) return;
            if (!showingContent || videoGrid == null) return;
            renderLive(res == null ? null : res.lives);
            renderAuthors(res == null ? null : res.authors);
            renderVideos(res == null ? null : res.videos);
            if (pageLoader != null) pageLoader.setVisibility(GONE);
        });
    }

    private static final class LoadResult {
        final List<LiveRoom> lives;
        final List<Friend> authors;
        final List<Aweme> videos;

        LoadResult(List<LiveRoom> lives, List<Friend> authors, List<Aweme> videos) {
            this.lives = lives;
            this.authors = authors;
            this.videos = videos;
        }
    }

    private void renderLive(List<LiveRoom> list) {
        Context c = getContext();
        liveRooms.clear();
        liveBySecUid.clear();
        liveRow.removeAllViews();
        if (list != null) {
            for (LiveRoom r : list) {
                if (r == null || r.id == null || r.id.isEmpty()) continue;
                liveRooms.add(r);
                if (r.ownerSecUid != null && !r.ownerSecUid.isEmpty()) liveBySecUid.put(r.ownerSecUid, r);
            }
        }
        liveHint.setText(liveRooms.isEmpty() ? "当前暂无关注主播开播" : (liveRooms.size() + " 位主播正在直播"));
        liveScroll.setVisibility(liveRooms.isEmpty() ? GONE : VISIBLE);
        for (LiveRoom room : liveRooms) {
            LinearLayout card = buildLiveCard(c, room);
            card.setOnClickListener(v -> host.openLive(room));
            liveRow.addView(card, Ui.margin(Ui.dp(c, 220), -2, 0, 0, Ui.dp(c, 12), 0));
        }
        updateAuthorLiveBadges();
    }

    private LinearLayout buildLiveCard(Context c, final LiveRoom room) {
        LinearLayout box = Ui.row(c);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setFocusable(true);
        box.setClickable(true);
        box.setClipChildren(false);
        Ui.padding(box, 12, 10, 12, 10);
        box.setBackground(Ui.roundStroke(c, Ui.SURFACE, 14, Ui.SEPARATOR, 1));

        RoundFrame av = RoundFrame.circle(c);
        av.setBackgroundColor(Ui.VIDEO_ACCENT);
        av.setPadding(Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2));
        ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        RoundFrame inner = RoundFrame.circle(c);
        inner.addView(img, new FrameLayout.LayoutParams(-1, -1));
        av.addView(inner, new FrameLayout.LayoutParams(-1, -1));
        String avatar = room.avatar == null || room.avatar.isEmpty() ? room.cover : room.avatar;
        if (avatar != null && !avatar.isEmpty()) Images.load(avatar, img, Ui.dp(c, 44), 0);
        box.addView(av, Ui.lp(Ui.dp(c, 44), Ui.dp(c, 44)));

        LinearLayout meta = Ui.column(c);
        Ui.padding(meta, 10, 0, 0, 0);
        LinearLayout top = Ui.row(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge = Ui.bold(c, "LIVE", 10, Color.WHITE);
        Ui.padding(badge, 5, 1, 5, 1);
        badge.setBackground(Ui.pill(c, Ui.VIDEO_ACCENT));
        top.addView(badge, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 6), 0));
        TextView nick = Ui.ellipsis(c, room.nick.isEmpty() ? "直播中" : room.nick, 14f, Ui.TEXT, 1);
        nick.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        top.addView(nick, Ui.lp(0, -2, 1f));
        meta.addView(top);
        String subText = room.title == null || room.title.isEmpty()
                ? (room.viewers > 0 ? Ui.count(room.viewers) + " 在线" : "点击进入直播间")
                : room.title;
        TextView sub = Ui.ellipsis(c, subText, 12f, Ui.TEXT_3, 1);
        meta.addView(sub, Ui.margin(-1, -2, 0, Ui.dp(c, 3), 0, 0));
        box.addView(meta, Ui.lp(0, -2, 1f));

        box.setOnFocusChangeListener((v, has) -> {
            box.setBackground(Ui.roundStroke(c,
                    has ? 0x26FFFFFF : Ui.SURFACE, 14,
                    has ? 0x00FFFFFF : Ui.SEPARATOR, has ? 0 : 1));
            box.animate().scaleX(has ? 1.03f : 1f).scaleY(has ? 1.03f : 1f).setDuration(120).start();
        });
        return box;
    }

    private LiveRoom findLive(Friend f) {
        if (f == null) return null;
        return f.secUid != null && !f.secUid.isEmpty() ? liveBySecUid.get(f.secUid) : null;
    }

    private void renderAuthors(List<Friend> list) {
        Context c = getContext();
        authors.clear();
        authorsRow.removeAllViews();
        if (list != null) {
            for (Friend f : list) {
                if (f != null && f.secUid != null && !f.secUid.isEmpty()) authors.add(f);
            }
        }
        authorsHint.setText(authors.isEmpty() ? "暂时没有关注博主" : (authors.size() + " 位"));
        authorsScroll.setVisibility(authors.isEmpty() ? GONE : VISIBLE);
        for (Friend f : authors) {
            final Friend person = f;
            LinearLayout chip = buildAuthorChip(c, person, findLive(person));
            chip.setOnClickListener(v -> openAuthor(person));
            authorsRow.addView(chip, Ui.margin(Ui.dp(c, 96), -2, 0, 0, Ui.dp(c, 8), 0));
        }
    }

    /** 触摸版侧栏展开作者；电视版继续整页打开作者主页。 */
    private void openAuthor(Friend f) {
        if (!Ui.hasTouch(getContext())) {
            try {
                Intent i = new Intent(getContext(), ProfileActivity.class);
                i.putExtra("secUid", f.secUid);
                i.putExtra("name", f.name);
                getContext().startActivity(i);
            } catch (Throwable ignored) {}
            return;
        }
        if (creatorPanel != null && creatorPanel.isOpen() && f.secUid.equals(creatorPanel.secUid())) {
            creatorPanel.close();
            return;
        }
        openCreatorPanel(f);
    }

    private LinearLayout buildAuthorChip(Context c, Friend f, LiveRoom live) {
        LinearLayout box = Ui.column(c);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setFocusable(true);
        box.setClickable(true);
        box.setClipChildren(false);
        Ui.padding(box, 8, 8, 8, 8);
        box.setBackground(Ui.round(c, 0x00000000, 12));

        RoundFrame av = RoundFrame.circle(c);
        av.setBackgroundColor(live != null ? Ui.VIDEO_ACCENT : Ui.SURFACE);
        av.setPadding(Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2));
        RoundFrame inner = RoundFrame.circle(c);
        inner.setBackgroundColor(0xFF232326);
        ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        inner.addView(img, new FrameLayout.LayoutParams(-1, -1));
        av.addView(inner, new FrameLayout.LayoutParams(-1, -1));
        if (f.avatar != null && !f.avatar.isEmpty()) Images.load(f.avatar, img, Ui.dp(c, 54), 0);
        box.addView(av, Ui.lp(Ui.dp(c, 56), Ui.dp(c, 56)));

        TextView nick = Ui.ellipsis(c, f.name == null || f.name.isEmpty() ? "抖音用户" : f.name,
                12.5f, Ui.TEXT, 1);
        nick.setGravity(Gravity.CENTER);
        box.addView(nick, Ui.margin(Ui.dp(c, 80), -2, 0, Ui.dp(c, 5), 0, 0));
        TextView tag = Ui.text(c, live != null ? "直播中" : " ", 10.5f,
                live != null ? Ui.VIDEO_ACCENT : Ui.TEXT_3, true);
        tag.setGravity(Gravity.CENTER);
        box.addView(tag, Ui.lp(-2, -2));

        box.setOnFocusChangeListener((v, has) -> {
            box.setBackground(Ui.round(c, has ? 0x1FFFFFFF : 0x00000000, 12));
            av.setRing(has, 0xFFFFFFFF, 1f);
        });
        return box;
    }

    private void updateAuthorLiveBadges() {
        if (authorsRow == null || authors.isEmpty()) return;
        for (int i = 0; i < authorsRow.getChildCount() && i < authors.size(); i++) {
            View child = authorsRow.getChildAt(i);
            Friend f = authors.get(i);
            boolean live = findLive(f) != null;
            if (child instanceof LinearLayout) {
                LinearLayout box = (LinearLayout) child;
                if (box.getChildCount() > 2) {
                    View av = box.getChildAt(0);
                    if (av instanceof RoundFrame) ((RoundFrame) av).setBackgroundColor(live ? Ui.VIDEO_ACCENT : Ui.SURFACE);
                    View tag = box.getChildAt(2);
                    if (tag instanceof TextView) {
                        TextView tv = (TextView) tag;
                        tv.setText(live ? "直播中" : " ");
                        tv.setTextColor(live ? Ui.VIDEO_ACCENT : Ui.TEXT_3);
                    }
                }
            }
        }
    }

    private void renderVideos(List<Aweme> list) {
        videos.clear();
        seenVideoIds.clear();
        if (list != null) {
            for (Aweme a : list) {
                if (a != null && a.id != null && !a.id.isEmpty() && seenVideoIds.add(a.id)) videos.add(a);
            }
        }
        feedHint.setText(videos.isEmpty() ? "暂时没有关注视频动态" : ("已加载 " + videos.size() + " 条动态"));
        List<CardGrid.Card> cards = new ArrayList<>();
        for (int i = 0; i < videos.size(); i++) {
            Aweme a = videos.get(i);
            String badge = a.diggCount > 0 ? Ui.count(a.diggCount) : "";
            CardGrid.Card card = new CardGrid.Card(a.id, a.poster(), a.desc == null ? "" : a.desc, badge);
            card.subtitle = a.authorName == null || a.authorName.isEmpty() ? "" : ("@" + a.authorName);
            card.payload = i;
            cards.add(card);
        }
        videoGrid.setData(cards);
    }

    // ------------------------------------------------------------ 创作者侧栏（触摸版）

    /** 直接复用视频页的创作者侧栏，点作品走主界面的页内播放层。 */
    private void ensureCreatorPanel() {
        if (creatorPanel != null) return;
        Context c = getContext();
        creatorPanel = new CreatorPanel(c, new CreatorPanel.Listener() {
            @Override public void onPick(List<Aweme> posts, int index, View src) {
                if (!(getContext() instanceof MainActivity)) return;
                ((MainActivity) getContext()).playInline(posts, index, null, src);
            }

            @Override public void onOpenChanged(boolean open) {
                animateLeftWidth(open);
                host.onSidePanelChanged(open);
            }
        });
        addView(creatorPanel, new FrameLayout.LayoutParams(
                CreatorPanel.panelWidth(c), -1, Gravity.END));
    }

    private void openCreatorPanel(Friend f) {
        ensureCreatorPanel();
        creatorPanel.open(f.secUid, f.name, f.avatar, -1);
    }

    private void animateLeftWidth(final boolean open) {
        Context c = getContext();
        final int sw = getResources().getDisplayMetrics().widthPixels;
        final int panelW = CreatorPanel.panelWidth(c);
        final int to = open ? Math.max(Ui.dp(c, 160), sw - panelW) : sw;
        if (layoutAnim != null) {
            layoutAnim.cancel();
            layoutAnim = null;
        }
        final int from = scroll.getWidth() > 0 ? scroll.getWidth() : sw;
        if (from == to) {
            setScrollWidth(open ? to : ViewGroup.LayoutParams.MATCH_PARENT);
            return;
        }
        ValueAnimator an = ValueAnimator.ofInt(from, to);
        an.setDuration(150);
        an.setInterpolator(new DecelerateInterpolator());
        an.addUpdateListener(a -> setScrollWidth((Integer) a.getAnimatedValue()));
        an.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (layoutAnim != a) return;
                layoutAnim = null;
                setScrollWidth(open ? to : ViewGroup.LayoutParams.MATCH_PARENT);
            }
        });
        layoutAnim = an;
        an.start();
    }

    private void setScrollWidth(int width) {
        ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (lp != null && lp.width != width) {
            lp.width = width;
            scroll.setLayoutParams(lp);
        }
    }
    /** 关注视频翻页：接口没有游标，用已见 id 去重，一次拿不到新内容就停。 */
    private final class FollowPager implements InlinePlayer.Pager {
        private boolean more = true;

        @Override public boolean hasMore() {
            return more;
        }

        @Override public List<Aweme> loadMore() throws Exception {
            List<Aweme> fresh = App.get().api().followFeed(30);
            List<Aweme> out = new ArrayList<>();
            if (fresh != null) {
                for (Aweme a : fresh) {
                    if (a != null && a.id != null && !a.id.isEmpty() && seenVideoIds.add(a.id)) out.add(a);
                }
            }
            more = !out.isEmpty();
            return out;
        }
    }
}