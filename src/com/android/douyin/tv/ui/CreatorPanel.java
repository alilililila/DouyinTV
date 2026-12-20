package com.android.douyin.tv.ui;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.LoadMoreFoot;
import com.android.douyin.tv.ui.widget.ProfileHeader;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Images;
import com.android.douyin.tv.util.ProfileCache;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 右侧创作者侧栏：视频页和关注页共用这一份，避免两套作者资料/作品网格。
 * 宽度固定窄面板，三列封面贴边铺满，滚到底继续拉下一页作品。
 */
public class CreatorPanel extends FrameLayout {
    public interface Listener {
        void onPick(List<Aweme> posts, int index, View src);

        void onOpenChanged(boolean open);

        default void onOpenLive(LiveRoom room) {}
    }

    private static final int PANEL_ANIM_MS = 150;

    private final Listener listener;
    private final LinearLayout body;
    private final List<Aweme> posts = new ArrayList<>();
    private LoadMoreFoot foot;
    private ProfileHeader header;
    private LiveRoom liveRoom;
    private String liveCheckedFor = "";
    private boolean open;
    private String secUid = "";
    private String fallbackName = "";
    private String fallbackAvatar = "";
    private long fallbackFans = -1;
    private long cursor;
    private boolean hasMore;
    private boolean loadingMore;

    public CreatorPanel(Context c, Listener listener) {
        super(c);
        this.listener = listener;
        setVisibility(GONE);
        setBackgroundColor(panelBackground(c));
        FocusScrollView sv = new FocusScrollView(c);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOnNearBottom(this::loadMore);
        body = Ui.column(c);
        Ui.padding(body, 0, 0, 0, 24);
        sv.addView(body, new FrameLayout.LayoutParams(-1, -2));
        addView(sv, new FrameLayout.LayoutParams(-1, -1));
    }

    public static int panelWidth(Context c) {
        return VideoPage.sidePanelWidth(c);
    }

    public static int panelBackground(Context c) {
        return Ui.BG;
    }

    /** 页面挂载创作者侧栏：统一创建、布局和宽度。 */
    public static CreatorPanel attach(FrameLayout host, Listener listener) {
        CreatorPanel p = new CreatorPanel(host.getContext(), listener);
        host.addView(p, new FrameLayout.LayoutParams(
                panelWidth(host.getContext()), -1, Gravity.END));
        return p;
    }

    /** 打开指定创作者；已打开同一个则收起。 */
    public void toggle(String id, String name, String avatar, long fans) {
        if (open && id != null && id.equals(secUid)) close();
        else open(id, name, avatar, fans);
    }

    public boolean isOpen() {
        return open;
    }

    public void open(String id, String name, String avatar, long fans) {
        if (id == null || id.isEmpty()) return;
        boolean wasOpen = open;
        secUid = id;
        fallbackName = name == null ? "" : name;
        fallbackAvatar = avatar == null ? "" : avatar;
        fallbackFans = fans;
        open = true;
        liveRoom = null;
        liveCheckedFor = "";
        android.view.ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            int w = panelWidth(getContext());
            if (flp.width != w || flp.gravity != Gravity.END) {
                flp.width = w;
                flp.gravity = Gravity.END;
                setLayoutParams(flp);
            }
        }
        bringToFront();
        slideIn();
        if (!wasOpen && listener != null) listener.onOpenChanged(true);
        ProfileCache.Entry cached = ProfileCache.get(id);
        if (cached != null && cached.profile != null) {
            render(id, cached.profile, cached.page);
        } else {
            renderLoading();
        }
        if (cached != null && cached.complete()) return;
        ProfileCache.fetch(id, (resolved, p, page) -> {
            if (!open || !resolved.equals(secUid)) return;
            render(resolved, p, page);
        });
    }

    /** 从作品视频返回后直接恢复之前打开的创作者面板，不播动画、不重新加载。 */
    public boolean reopen() {
        if (open || secUid.isEmpty()) return false;
        if (posts.isEmpty()) {
            open(secUid, fallbackName, fallbackAvatar, fallbackFans);
            return true;
        }
        open = true;
        bringToFront();
        animate().cancel();
        setTranslationX(0f);
        setVisibility(VISIBLE);
        if (listener != null) listener.onOpenChanged(true);
        return true;
    }

    public void close() {
        if (!open) return;
        open = false;
        if (foot != null) foot.hide();
        slideOut();
        if (listener != null) listener.onOpenChanged(false);
    }

    public void closeNow() {
        if (!open) return;
        open = false;
        if (foot != null) foot.hide();
        animate().cancel();
        setTranslationX(0f);
        setVisibility(GONE);
        if (listener != null) listener.onOpenChanged(false);
    }

    private void slideIn() {
        animate().cancel();
        if (!Ui.hasTouch(getContext())) {
            setTranslationX(0f);
            setVisibility(VISIBLE);
            return;
        }
        int w = panelWidth(getContext());
        setTranslationX(w);
        setVisibility(VISIBLE);
        animate().translationX(0f).setDuration(PANEL_ANIM_MS)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void slideOut() {
        animate().cancel();
        if (!Ui.hasTouch(getContext())) {
            setTranslationX(0f);
            setVisibility(GONE);
            return;
        }
        int w = panelWidth(getContext());
        animate().translationX(w).setDuration(PANEL_ANIM_MS)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    setVisibility(GONE);
                    setTranslationX(0f);
                }).start();
    }

    private void renderLoading() {
        Context c = getContext();
        body.removeAllViews();
        ProfileHeader header = new ProfileHeader(c);
        bindHeader(header);
        header.setSheetBackgroundColor(panelBackground(c));
        header.bind(fallbackName, fallbackAvatar, "", "", -1, -1, fallbackFans,
                "", "", "");
        body.addView(header, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));
        DouyinLoader bar = new DouyinLoader(c);
        LinearLayout.LayoutParams bp = Ui.lpm(Ui.dp(c, 30), Ui.dp(c, 30));
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        bp.topMargin = Ui.dp(c, 10);
        body.addView(bar, bp);
    }

    private void render(String id, com.android.douyin.tv.model.UserProfile p, DouyinApi.AwemePage page) {
        if (!open || !id.equals(secUid)) return;
        Context c = getContext();
        List<Aweme> list = new ArrayList<>();
        if (page != null && page.items != null) list.addAll(page.items);
        body.removeAllViews();

        Aweme sample = null;
        if (p == null) {
            for (Aweme a : list) {
                if (id.equals(a.authorSecUid)) { sample = a; break; }
            }
        }
        String name = p != null && p.nickname != null && !p.nickname.isEmpty() ? p.nickname
                : (sample != null && !sample.authorName.isEmpty() ? sample.authorName : fallbackName);
        String avatar = p != null && p.avatar != null && !p.avatar.isEmpty() ? p.avatar
                : (sample != null && !sample.authorAvatar.isEmpty() ? sample.authorAvatar : fallbackAvatar);
        long fans = p != null ? p.followers
                : (sample != null ? sample.authorFollowerCount : fallbackFans);
        ProfileHeader header = new ProfileHeader(c);
        bindHeader(header);
        header.bind(name, avatar, p == null ? "" : p.cover, p == null ? "" : p.uniqueId,
                p == null ? -1 : p.likes, p == null ? -1 : p.following,
                p != null ? p.followers : fans, p == null ? "" : p.signature,
                p == null ? "" : p.ip, p == null ? "" : p.gender);
        body.addView(header, Ui.lp(-1, -2));

        posts.clear();
        for (Aweme a : list) {
            if (a != null && a.id != null && !a.id.isEmpty()) posts.add(a);
        }
        cursor = page == null ? 0L : page.nextCursor;
        hasMore = page != null && page.hasMore && page.nextCursor > 0;
        loadingMore = false;

        if (posts.isEmpty()) {
            if (page != null) {
                TextView empty = Ui.text(c, "这个作者暂时没有可播放的作品", 13, Ui.TEXT_3, false);
                body.addView(empty, Ui.margin(-1, -2, Ui.dp(c, 22), Ui.dp(c, 10), Ui.dp(c, 22), 0));
            }
        } else {
            addCards(0);
        }
        checkLive(id);
    }

    private void bindHeader(ProfileHeader h) {
        header = h;
        h.setAvatarLive(liveRoom != null);
        h.setOnAvatarClickListener(v -> {
            if (listener != null) listener.onOpenLive(liveRoom);
        });
    }

    /** 内容渲染完成后再静默判断作者是否开播，不占用资料/作品加载。 */
    private void checkLive(final String id) {
        if (id == null || id.equals(liveCheckedFor)) return;
        liveCheckedFor = id;
        Async.run(() -> {
            try {
                return App.get().api().liveRoomBySecUid(id);
            } catch (Exception e) {
                return null;
            }
        }, (room, error) -> {
            if (!open || !id.equals(secUid)) return;
            liveRoom = room;
            if (header != null) header.setAvatarLive(room != null);
        });
    }

    private void addCards(int from) {
        Context c = getContext();
        int panelW = panelWidth(c);
        int cardW = Math.max(1, panelW / 3);
        int cardH = Math.round(cardW * 4f / 3f);
        int start = from - from % 3;
        if (start < from && body.getChildCount() > 0) {
            body.removeViewAt(body.getChildCount() - 1);
        }
        LinearLayout row = null;
        for (int i = start; i < posts.size(); i++) {
            if (i % 3 == 0) {
                row = Ui.row(c);
                row.setClipChildren(false);
                body.addView(row, Ui.lp(-1, -2));
            }
            final int index = i;
            Aweme aweme = posts.get(i);
            View card = buildCard(c, aweme.poster(),
                    aweme.diggCount > 0 ? Ui.count(aweme.diggCount) : "", cardW, cardH);
            card.setOnClickListener(v -> {
                if (listener != null) listener.onPick(new ArrayList<>(posts), index, v);
                closeNow();
            });
            boolean lastCol = (i % 3 == 2) || i == posts.size() - 1;
            row.addView(card, Ui.lp(lastCol ? 0 : cardW, cardH, lastCol ? 1f : 0f));
            if (i % 3 == 2) row = null;
        }
    }

    private void loadMore() {
        if (!open || loadingMore || !hasMore) return;
        final String id = secUid;
        final long at = cursor;
        loadingMore = true;
        if (foot == null) foot = new LoadMoreFoot(getContext());
        foot.showIn(body);
        Async.run(() -> App.get().api().postPage(id, at), (page, error) -> {
            loadingMore = false;
            if (!open || !id.equals(secUid)) return;
            if (foot != null) foot.hide();
            if (page == null || page.items == null || page.items.isEmpty()) {
                hasMore = false;
                return;
            }
            hasMore = page.hasMore && page.nextCursor > at;
            cursor = page.nextCursor;
            int from = posts.size();
            Set<String> seen = new HashSet<>();
            for (Aweme a : posts) seen.add(a.id);
            for (Aweme a : page.items) {
                if (a != null && a.id != null && seen.add(a.id)) posts.add(a);
            }
            if (posts.size() > from) addCards(from);
        });
    }

    /** 作品卡：只有封面 + 左下角点赞数，创作者侧栏和「我的」页共用这一张。 */
    public static View buildCard(Context c, String cover, String diggText, int wPx, int hPx) {
        FrameLayout box = new FrameLayout(c);
        box.setFocusable(true);
        box.setClickable(true);
        box.setClipChildren(true);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(box);

        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(Ui.SKELETON);
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        if (cover != null && !cover.isEmpty()) Images.load(cover, iv, wPx, 0);

        if (diggText != null && !diggText.isEmpty()) {
            LinearLayout digg = com.android.douyin.tv.ui.widget.PosterCard.buildDiggBadge(c);
            com.android.douyin.tv.ui.widget.PosterCard.setDiggText(digg, diggText);
            FrameLayout.LayoutParams dp = new FrameLayout.LayoutParams(-2, -2,
                    Gravity.BOTTOM | Gravity.LEFT);
            int m = Ui.dp(c, 7);
            dp.leftMargin = m;
            dp.bottomMargin = m;
            box.addView(digg, dp);
        }

        box.setOnFocusChangeListener((v, has) ->
                v.setBackground(has ? Ui.roundStroke(c, 0x00000000, 0, 0xFFFFFFFF, 2) : null));
        return box;
    }
}