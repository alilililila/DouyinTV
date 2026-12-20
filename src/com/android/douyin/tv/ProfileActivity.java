package com.android.douyin.tv;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.widget.CardGrid;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.RoundFrame;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Images;
import com.android.douyin.tv.util.Theme;

import java.util.ArrayList;
import java.util.List;

/** 作者主页：个人资料头部 + 作品网格。 */
public class ProfileActivity extends Activity {
    private FrameLayout content;
    private FrameLayout root;
    private com.android.douyin.tv.ui.InlinePlayer inlinePlayer;
    private String secUid;
    private String fallbackName;
    private final List<Aweme> posts = new ArrayList<>();
    private CardGrid gridRef;
    private View backRef;
    private long nextCursor;
    private boolean hasMorePosts;
    private boolean loadingMore;
    private boolean backDown;
    private RoundFrame avatarRing;
    private View avatarRef;
    private LiveRoom liveRoom;
    private boolean liveChecked;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!App.get().api().loggedIn()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        Theme.applyWindow(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
        secUid = getIntent().getStringExtra("secUid");
        fallbackName = getIntent().getStringExtra("name");
        if (secUid == null || secUid.isEmpty()) {
            finish();
            return;
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        this.root = root;
        content = new FrameLayout(this);
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        loading();
        load();
    }

    private void checkLive() {
        if (liveChecked || secUid == null || secUid.isEmpty()) return;
        liveChecked = true;
        final String id = secUid;
        Async.run(() -> App.get().api().checkLive(id), (room, error) -> {
            if (isFinishing() || isDestroyed()) return;
            liveRoom = room;
            if (avatarRing != null) {
                avatarRing.setBackgroundColor(room != null ? Ui.VIDEO_ACCENT : 0xFFFFFFFF);
            }
        });
    }

    private void openAuthorLive() {
        MainActivity.openLive(this, liveRoom);
    }

    /**
     * 页内播放层第一次要用时才建：光看主页不点作品就不必背着两套播放页的 View 树。
     */
    private void ensureInlinePlayer() {
        if (inlinePlayer != null || root == null) return;
        inlinePlayer = new com.android.douyin.tv.ui.InlinePlayer(this, inlineHost);
        inlinePlayer.setListener(() -> {
            if (backRef != null) backRef.requestFocus();
        });
        root.addView(inlinePlayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** 页内播放层需要的宿主回调：都是不依赖本页列表的独立动作。 */
    private final com.android.douyin.tv.ui.FeedView.Host inlineHost =
            new com.android.douyin.tv.ui.FeedView.Host() {
        @Override public void onOpenProfile(Aweme a) {
            if (a == null || a.authorSecUid == null || a.authorSecUid.isEmpty()) return;
            Intent i = new Intent(ProfileActivity.this, ProfileActivity.class);
            i.putExtra("secUid", a.authorSecUid);
            i.putExtra("name", a.authorName);
            startActivity(i);
        }

        @Override public void onShare(Aweme a) {
            if (a != null) com.android.douyin.tv.ui.widget.ShareDialog.show(ProfileActivity.this, a);
        }

        @Override public void onLoginRequired() {
            startActivity(new Intent(ProfileActivity.this, LoginActivity.class));
        }

        @Override public void onNearEnd() {
        }

        @Override public void onProgressSave(Aweme a, long positionMs) {
            if (a != null) App.get().store().addRecent(a);
        }

        @Override public void onTabStep(int dir) {
        }

        @Override public boolean supportsFullscreen() { return false; }

        @Override public boolean isFullscreen() { return false; }

        @Override public void onToggleFullscreen() {
        }

        @Override public void onPlaybackError(Aweme a) {
        }
    };

    private boolean isInlinePlaying() {
        return inlinePlayer != null && inlinePlayer.isPlaying();
    }

    private void playInline(int index) {
        playInline(index, null);
    }

    /** src 是被点的卡片：触摸版从它的位置展开到全屏。 */
    private void playInline(int index, View src) {
        if (posts.isEmpty()) return;
        ensureInlinePlayer();
        if (inlinePlayer == null) return;
        inlinePlayer.expandFrom(src);
        inlinePlayer.play(posts, index);
    }

    private void closeInlineOrFinish() {
        if (isInlinePlaying()) inlinePlayer.handleBack();
        else finish();
    }

    private void loading() {
        content.removeAllViews();
        LinearLayout page = Ui.column(this);
        Ui.padding(page, 54, 26, 54, 30);
        page.addView(Ui.pulse(Ui.skeletonBlock(this, 96, 38, 19)), Ui.margin(Ui.dp(this, 96), Ui.dp(this, 38), 0, 0, 0, Ui.dp(this, 18)));
        page.addView(Ui.skeletonProfileHeader(this), Ui.margin(-1, -2, 0, 0, 0, Ui.dp(this, 26)));
        page.addView(Ui.pulse(Ui.skeletonBlock(this, 96, 20, 6)), Ui.margin(Ui.dp(this, 96), Ui.dp(this, 20), 0, 0, 0, Ui.dp(this, 14)));
        page.addView(Ui.skeletonGrid(this, 7, 2));
        content.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** 作者资料和首屏作品走 ProfileCache：和创作者侧栏共用一份，进入本页前刚看过就不再拉。 */
    private void load() {
        com.android.douyin.tv.util.ProfileCache.Entry cached =
                com.android.douyin.tv.util.ProfileCache.get(secUid);
        if (cached != null) {
            applyLoaded(cached.profile, cached.page);
            // 缓存完整就不用动；半份要补缺，但补回来会整页重建、把正在播的视频打断，
            // 所以在播的时候宁可就着缓存看，下次进页面（还没播）再补。
            if (cached.complete() || isInlinePlaying()) return;
        }
        if (com.android.douyin.tv.util.ProfileCache.recentlyMissed(secUid)) {
            // 刚被风控过：别接着打接口
            if (cached == null) applyLoaded(null, null);
            return;
        }
        final UserProfile known = cached == null ? null : cached.profile;
        final com.android.douyin.tv.net.DouyinApi.AwemePage knownPage = cached == null ? null : cached.page;
        Async.run(new Async.Fn<Object[]>() {
            @Override public Object[] run() throws Exception {
                // 两个接口分开兜：资料挂了作品页还能出来，也不至于整页报错；已有的一半直接用缓存
                UserProfile p = known;
                com.android.douyin.tv.net.DouyinApi.AwemePage page = knownPage;
                if (p == null) {
                    try {
                        p = App.get().api().profile(secUid);
                    } catch (Exception ignored) {
                    }
                }
                if (page == null) {
                    try {
                        page = App.get().api().postPage(secUid, 0);
                    } catch (Exception ignored) {
                    }
                }
                return new Object[]{p, page};
            }
        }, new Async.Cb<Object[]>() {
            @Override public void done(Object[] value, Exception error) {
                if (isFinishing()) return;
                UserProfile p = value == null ? null : (UserProfile) value[0];
                com.android.douyin.tv.net.DouyinApi.AwemePage page = value == null ? null
                        : (com.android.douyin.tv.net.DouyinApi.AwemePage) value[1];
                if (value != null) {
                    com.android.douyin.tv.util.ProfileCache.put(secUid, p, page);
                    if (p == null && page == null) {
                        com.android.douyin.tv.util.ProfileCache.markMiss(secUid);
                    }
                }
                applyLoaded(p, page);
            }
        });
    }

    private void applyLoaded(UserProfile p, com.android.douyin.tv.net.DouyinApi.AwemePage page) {
        posts.clear();
        if (page != null) {
            posts.addAll(page.items);
            nextCursor = page.nextCursor;
            hasMorePosts = page.hasMore && page.nextCursor > 0;
        } else {
            hasMorePosts = false;
        }
        if (p == null && posts.isEmpty()) {
            errorPage();
            return;
        }
        render(p);
    }

    private void errorPage() {
        content.removeAllViews();
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER);
        TextView t = Ui.bold(this, "主页加载失败", 24, Ui.TEXT);
        t.setGravity(Gravity.CENTER);
        TextView s = Ui.text(this, "网络波动或作者设置了隐私限制", 14, Ui.TEXT_3, false);
        s.setGravity(Gravity.CENTER);
        s.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 20));
        TextView retry = Ui.action(this, "重试", IconView.REFRESH, false);
        retry.setOnClickListener(v -> { loading(); load(); });
        box.addView(t);
        box.addView(s);
        box.addView(retry, Ui.lpm(Ui.dp(this, 160), Ui.dp(this, 46)));
        content.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        retry.requestFocus();
    }

    private void render(UserProfile p) {
        content.removeAllViews();
        FocusScrollView sv = new FocusScrollView(this);
        sv.setFillViewport(true);
        LinearLayout col = Ui.column(this);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setPadding(Ui.dp(this, 54), Ui.dp(this, 26), Ui.dp(this, 54), Ui.dp(this, 30));
        sv.setClipToPadding(false);
        sv.addView(col, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String nick = p != null && p.nickname != null && !p.nickname.isEmpty()
                ? p.nickname : (fallbackName == null || fallbackName.isEmpty() ? "抖音作者" : fallbackName);
        LinearLayout top = Ui.row(this);
        final TextView back = Ui.action(this, "返回", IconView.BACK, false);
        back.setId(View.generateViewId());
        back.setOnClickListener(v -> closeInlineOrFinish());
        top.addView(back);
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        final boolean[] followed = {App.get().api().isFollowed(secUid,
                p != null && (p.followStatus == 1 || p.followStatus == 2))};
        final TextView followBtn = Ui.action(this, followed[0] ? "已关注" : "关注",
                followed[0] ? IconView.CHECK : IconView.PLUS, !followed[0]);
        followBtn.setId(View.generateViewId());
        back.setNextFocusRightId(followBtn.getId());
        followBtn.setNextFocusLeftId(back.getId());
        followBtn.setOnClickListener(v -> {
            final boolean target = !followed[0];
            followed[0] = target;
            followBtn.setText(target ? "已关注" : "关注");
            Async.run(() -> App.get().api().follow(secUid, null, target), (ok, err) -> {
                if (isFinishing() || isDestroyed()) return;
                if (!Boolean.TRUE.equals(ok)) {
                    followed[0] = !target;
                    followBtn.setText(!target ? "已关注" : "关注");
                    String reason = App.get().api().lastLikeError();
                    Ui.notice(content, reason == null || reason.isEmpty() ? "操作失败" : reason);
                } else {
                    Ui.notice(content, target ? ("已关注 " + nick) : ("已取消关注 " + nick));
                }
            });
        });
        top.addView(followBtn);
        col.addView(top, Ui.margin(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 18));

        LinearLayout header = Ui.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(Ui.roundStroke(this, Ui.BG, 20, Ui.SEPARATOR, 1));
        Ui.padding(header, 26, 20, 26, 20);
        RoundFrame ring = RoundFrame.circle(this);
        ring.setBackgroundColor(liveRoom != null ? Ui.VIDEO_ACCENT : 0xFFFFFFFF);
        ring.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        avatarRing = ring;
        RoundFrame avatarFrame = RoundFrame.circle(this);
        avatarFrame.setBackgroundColor(Ui.PRIMARY);
        FrameLayout.LayoutParams ringLp = new FrameLayout.LayoutParams(-1, -1);
        int stroke = Ui.dp(this, 3);
        ringLp.setMargins(stroke, stroke, stroke, stroke);
        ring.addView(avatarFrame, ringLp);
        String initialText = nick.isEmpty() ? "抖" : nick.substring(0, nick.offsetByCodePoints(0, 1));
        TextView initial = Ui.bold(this, initialText, 28, Ui.ON_ACCENT);
        initial.setGravity(Gravity.CENTER);
        avatarFrame.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        ImageView avatar = new ImageView(this);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatarFrame.addView(avatar, new FrameLayout.LayoutParams(-1, -1));
        String avatarUrl = p != null ? p.avatar : (posts.isEmpty() ? "" : posts.get(0).authorAvatar);
        boolean hasAvatar = avatarUrl != null && !avatarUrl.isEmpty();
        initial.setVisibility(hasAvatar ? View.GONE : View.VISIBLE);
        if (hasAvatar) {
            Images.load(avatarUrl, avatar, Ui.dp(this, 78), 0);
        }
        FrameLayout avatarBox = new FrameLayout(this);
        avatarBox.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        avatarBox.setFocusable(true);
        avatarBox.setClickable(true);
        avatarBox.setOnClickListener(v -> openAuthorLive());
        com.android.douyin.tv.compat.Compat.noFocusHighlight(avatarBox);
        avatarBox.setOnFocusChangeListener((v, has) -> v.animate()
                .scaleX(has ? 1.08f : 1f).scaleY(has ? 1.08f : 1f)
                .setDuration(120).start());
        avatarRef = avatarBox;
        header.addView(avatarBox, Ui.lp(Ui.dp(this, 84), Ui.dp(this, 84)));
        LinearLayout text = Ui.column(this);
        Ui.padding(text, 20, 0, 16, 0);
        TextView name = Ui.ellipsis(this, nick, 23, Ui.TEXT, 1);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        String sig = p != null && p.signature != null && !p.signature.isEmpty()
                ? p.signature : "这个人很神秘，什么都没有留下";
        TextView signature = Ui.ellipsis(this, sig, 13, Ui.TEXT_3, 1);
        signature.setSingleLine(true);
        text.addView(name);
        text.addView(signature, Ui.margin(-1, -2, 0, Ui.dp(this, 6), 0, 0));
        header.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout stats = Ui.row(this);
        stats.setGravity(Gravity.CENTER_VERTICAL);
        long followers = p != null ? p.followers : 0;
        long likes = p != null ? p.likes : 0;
        long count = p != null && p.awemes > 0 ? p.awemes : posts.size();
        addStat(stats, Ui.count(followers), "粉丝");
        addStat(stats, Ui.count(likes), "获赞");
        addStat(stats, Ui.count(count), "作品");
        header.addView(stats, Ui.lp(-2, -2));
        col.addView(header, Ui.margin(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 26));

        final TextView title = Ui.bold(this, "作品 · " + posts.size(), 19, Ui.TEXT);
        col.addView(title, Ui.margin(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 14));

        final CardGrid grid = posts.isEmpty() ? null : new CardGrid(this);
        if (grid != null) {
            grid.setId(View.generateViewId());
            sv.setOnKeyListener((v, code, ev) -> false);
            back.setNextFocusDownId(grid.getId());
        }
        sv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        gridRef = grid;
        backRef = back;

        if (posts.isEmpty()) {
            LinearLayout empty = Ui.column(this);
            empty.setBackground(Ui.round(this, Ui.SURFACE, 16));
            empty.setPadding(Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 22));
            empty.addView(Ui.bold(this, "暂无可播放的作品", 16, Ui.TEXT));
            TextView s = Ui.text(this, "作者可能设置了隐私限制，或还在审核中。", 13, Ui.TEXT_3, false);
            s.setPadding(0, Ui.dp(this, 6), 0, 0);
            empty.addView(s);
            col.addView(empty);
        } else {
            List<CardGrid.Card> cards = new ArrayList<>();
            for (int i = 0; i < posts.size(); i++) {
                cards.add(CardGrid.videoCard(posts.get(i), i, false));
            }
            grid.setData(cards);
            grid.setOnPick(card -> playInline((Integer) card.payload, card.view));
            grid.setOnNearEnd(() -> loadMorePosts(grid, title));
            // 触摸版作品卡片铺满屏幕左右，和「我的」页一致
            col.addView(grid, Ui.hasTouch(this)
                    ? Ui.margin(-1, -2, -Ui.dp(this, 54), 0, -Ui.dp(this, 54), 0)
                    : Ui.lp(-1, -2));
            if (hasMorePosts && posts.size() <= 18) loadMorePosts(grid, title);
        }
        content.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        checkLive();
        if (grid != null) grid.post(grid::focusFirst);
        else back.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        backDown = false;
        if (inlinePlayer != null) inlinePlayer.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (inlinePlayer != null && !App.get().store().backgroundPlay()) inlinePlayer.pause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (inlinePlayer != null) {
            inlinePlayer.release();
            inlinePlayer = null;
        }
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        int key = event.getKeyCode();
        if (key == android.view.KeyEvent.KEYCODE_BACK || key == android.view.KeyEvent.KEYCODE_ESCAPE
                || key == android.view.KeyEvent.KEYCODE_BUTTON_B) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) backDown = true;
                return true;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled();
                backDown = false;
                if (fire) closeInlineOrFinish();
                return true;
            }
            return true;
        }
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            View focus = getCurrentFocus();
            if (key == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                if (focus != null && gridRef != null && gridRef.isTopRowFocus(focus) && avatarRef != null) {
                    avatarRef.requestFocus();
                    return true;
                }
                if (focus == avatarRef && backRef != null) {
                    backRef.requestFocus();
                    return true;
                }
            }
            if (key == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                if (focus == backRef && avatarRef != null) {
                    avatarRef.requestFocus();
                    return true;
                }
                if ((focus == avatarRef || focus == backRef)
                        && gridRef != null && gridRef.getChildCount() > 0) {
                    gridRef.focusFirst();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        closeInlineOrFinish();
    }

    private void loadMorePosts(final CardGrid grid, final TextView title) {
        if (loadingMore || !hasMorePosts || nextCursor <= 0) return;
        loadingMore = true;
        grid.setLoadingMore(true);
        final long at = nextCursor;
        Async.run(() -> App.get().api().postPage(secUid, at), (page, error) -> {
            loadingMore = false;
            grid.setLoadingMore(false);
            if (isFinishing() || page == null) return;
            appendProfilePage(page, at, grid, title);
        });
    }

    private java.util.List<Aweme> appendProfilePage(com.android.douyin.tv.net.DouyinApi.AwemePage page,
                                                    long at, CardGrid grid, TextView title) {
        hasMorePosts = page.hasMore && page.nextCursor != at;
        nextCursor = page.nextCursor;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (Aweme a : posts) seen.add(a.id);
        java.util.List<Aweme> added = new ArrayList<>();
        List<CardGrid.Card> cards = new ArrayList<>();
        for (Aweme a : page.items) {
            if (!seen.add(a.id)) continue;
            int idx = posts.size();
            posts.add(a);
            added.add(a);
            cards.add(CardGrid.videoCard(a, idx, false));
        }
        if (!cards.isEmpty() && grid != null) {
            grid.append(cards);
            if (title != null) title.setText("作品 · " + posts.size() + (hasMorePosts ? "+" : ""));
        }
        return added;
    }

    private void addStat(LinearLayout row, String value, String label) {
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setMinimumWidth(Ui.dp(this, 54));
        TextView v = Ui.bold(this, value, 19, Ui.ACCENT_TEXT);
        v.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = Ui.lp(-2, -2);
        vp.gravity = Gravity.CENTER_HORIZONTAL;
        TextView l = Ui.text(this, label, 12, Ui.TEXT_3, false);
        l.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = Ui.margin(-2, -2, 0, Ui.dp(this, 2), 0, 0);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(v, vp);
        box.addView(l, lp);
        row.addView(box, Ui.margin(-2, -2, Ui.dp(this, 14), 0, Ui.dp(this, 10), 0));
    }
}
