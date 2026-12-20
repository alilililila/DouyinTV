package com.android.douyin.tv.ui.page;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.LoginActivity;
import com.android.douyin.tv.MainActivity;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.DanmakuView;
import com.android.douyin.tv.ui.CreatorPanel;
import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.VideoPage;
import com.android.douyin.tv.ui.widget.CardGrid;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.ProfileHeader;
import com.android.douyin.tv.ui.widget.TvDialog;
import com.android.douyin.tv.util.Async;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 我的：无框轻量化资料头 + 分区标签（作品 / 喜欢 / 收藏 / 历史 / 设置）。 */
public class MePage extends ShellPage {
    private static final String[] TAB_NAMES = {"作品", "喜欢", "收藏", "历史", "设置"};
    private static final int TAB_WORKS = 0, TAB_LIKES = 1, TAB_COLLECTS = 2, TAB_RECENT = 3, TAB_ABOUT = 4;

    private final ShellHost host;
    private final FocusScrollView scroll;
    private final LinearLayout col;
    private final FrameLayout[] tabViews = new FrameLayout[TAB_NAMES.length];
    private final TextView[] tabLabels = new TextView[TAB_NAMES.length];
    private final View[] tabLines = new View[TAB_NAMES.length];
    private final List<Aweme> works = new ArrayList<>();
    private final List<Aweme> likes = new ArrayList<>();
    private final List<Aweme> collects = new ArrayList<>();
    private final List<Aweme> recents = new ArrayList<>();
    private final boolean[] loaded = new boolean[TAB_NAMES.length];
    private final boolean[] loading = new boolean[TAB_NAMES.length];
    private final boolean[] failed = new boolean[TAB_NAMES.length];
    private final long[] nextCursors = new long[3];
    private final boolean[] moreAvailable = new boolean[3];

    private int activeTab = TAB_WORKS;
    private String secUid;
    private long signature = Long.MIN_VALUE;
    private TextView tabSummary;
    private ProfileHeader header;
    private FrameLayout contentHost;
    private CardGrid activeGrid;
    private Ui.IconButton sessionButton;
    private final java.util.Map<String, View> settingRowMap = new java.util.HashMap<>();
    private UserProfile profile;
    private boolean profileLoading;
    private int accountGeneration;
    private long likesLoadedRevision = -1;
    private final long[] loadedAt = new long[3];

    public MePage(Context c, ShellHost host) {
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
        buildPage();
    }

    @Override
    public void preload() {
        onShow();
    }

    @Override
    public void onShow() {
        if (signature() != signature) {
            resetData();
            buildPage();
        }
        refreshRecents();
        if (profile != null && header != null) paintProfile();
        boolean hydrated = hydrateTab(activeTab);
        if (hydrated) renderContent();
        loadProfile();
        pruneUnlikedLikes();
        refreshLikesIfChanged();
        if (profile != null) probeHead(activeTab);
        ensureTabLoaded(activeTab);
    }

    @Override
    public void focusFirst() {
        if (tabViews[activeTab] != null && tabViews[activeTab].isShown()) {
            tabViews[activeTab].requestFocus();
            return;
        }
        View first = firstFocusable(col);
        if (first != null) first.requestFocus();
    }

    @Override
    public boolean onBack() {
        if (scroll.getScrollY() > Ui.dp(getContext(), 20)) {
            scroll.smoothScrollTo(0, 0);
        }
        return false;
    }

    public void openSettingsTab(final String focusKey) {
        selectTab(TAB_ABOUT);
        post(() -> {
            View target = focusKey == null ? null : settingRowMap.get(focusKey);
            if (target != null && target.isShown()) target.requestFocus();
            else if (tabViews[TAB_ABOUT] != null) tabViews[TAB_ABOUT].requestFocus();
        });
    }

    private boolean logged() {
        return App.get().api().loggedIn();
    }

    /**
     * 用来判断"要不要把整页数据作废重建"。
     * 不能只看在不在登录：同一个大号换小号、sessionid 变了但都算已登录，
     * 用 1/0 会让上一个号的喜欢/收藏/作品一直留在界面上。
     * loginSessionVersion() 就是 sessionid 的进程内序号（未登录 = 0），换号必变。
     */
    private long signature() {
        return App.get().api().loginSessionVersion();
    }

    private List<Aweme> listOf(int index) {
        switch (index) {
            case TAB_WORKS: return works;
            case TAB_LIKES: return likes;
            case TAB_COLLECTS: return collects;
            default: return recents;
        }
    }

    private void resetData() {
        accountGeneration++;
        profileLoading = false;
        profile = null;
        secUid = null;
        likesLoadedRevision = -1;
        java.util.Arrays.fill(loadedAt, 0L);
        App.get().store().clearListCache();
        works.clear();
        likes.clear();
        collects.clear();
        recents.clear();
        for (int i = 0; i < TAB_NAMES.length; i++) {
            loaded[i] = false;
            loading[i] = false;
            failed[i] = false;
            if (i < 3) {
                nextCursors[i] = 0;
                moreAvailable[i] = false;
            }
        }
    }

    private void buildPage() {
        col.removeAllViews();
        settingRowMap.clear();
        signature = signature();
        Context c = getContext();
        final boolean logged = logged();

        // 1. 官方风格个人主页头：背景图 + 头像昵称 + 深色圆角资料卡（和创作者侧栏复用同一个控件）
        header = new ProfileHeader(c);
        sessionButton = Ui.iconAction(c, logged ? IconView.LOGOUT : IconView.USER,
                logged ? "退出" : "登录",
                logged ? "退出登录" : "扫码登录", true, false,
                () -> { if (logged()) confirmLogout(); else host.openLogin(); });
        sessionButton.setFocusColor(logged ? 0xFFFF4D4F : 0);
        sessionButton.setId(View.generateViewId());
        sessionButton.setNextFocusLeftId(sessionButton.getId());
        sessionButton.setNextFocusRightId(sessionButton.getId());
        header.addIdRowEnd(sessionButton);
        // 封面顶到屏幕左右两边和顶边，电视端与触摸端一致
        int outEdge = Ui.dp(c, 56);
        int outTop = -Ui.dp(c, 26);
        col.addView(header, Ui.margin(-1, -2, -outEdge, outTop, -outEdge, Ui.dp(c, 18)));
        paintProfile();

        // 2. 分区标签栏：等分铺满整行，拉到屏幕两边
        LinearLayout tabRow = Ui.row(c);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setClipChildren(false);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            if (!logged && i < 3) {
                tabViews[i] = null;
                tabLabels[i] = null;
                tabLines[i] = null;
                continue;
            }
            FrameLayout tab = buildTab(c, i);
            tabViews[i] = tab;
            tabRow.addView(tab, new LinearLayout.LayoutParams(0, Ui.dp(c, 38), 1f));
        }
        // 用负边距把整行顶到屏幕两边，电视端与触摸端一致
        int outTab = -Ui.dp(c, 56);
        // 白线是整行底部那条贯穿细线，和选中格的黄线压在同一基线上；黄线在上层盖住对应那一格
        FrameLayout tabWrap = new FrameLayout(c);
        tabWrap.addView(tabRow, new FrameLayout.LayoutParams(-1, -2));
        View divider = new View(c);
        divider.setBackgroundColor(0x26FFFFFF);
        tabWrap.addView(divider, new FrameLayout.LayoutParams(-1, Ui.dp(c, 1), Gravity.BOTTOM));
        col.addView(tabWrap, Ui.margin(-1, -2, outTab, 0, outTab, Ui.dp(c, 6)));
        tabSummary = Ui.text(c, "", 13, Ui.TEXT_3, false);
        tabSummary.setGravity(Gravity.RIGHT);
        tabSummary.setVisibility(View.GONE);
        col.addView(tabSummary, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 14)));

        if (!logged && activeTab < 3) activeTab = TAB_RECENT;
        paintTabs();

        // 3. 主内容容器
        contentHost = new FrameLayout(c);
        contentHost.setClipChildren(false);
        contentHost.setClipToPadding(false);
        col.addView(contentHost, Ui.lp(-1, -2));

        refreshRecents();
        renderContent();
    }

    private FrameLayout buildTab(Context c, int index) {
        FrameLayout tab = new FrameLayout(c);
        tab.setId(View.generateViewId());
        tab.setFocusable(true);
        tab.setClickable(true);
        tab.setContentDescription(TAB_NAMES[index]);
        tab.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(tab);

        TextView label = Ui.text(c, TAB_NAMES[index], 15, Ui.TEXT_2, false);
        label.setSingleLine(true);
        label.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams lpLabel = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        // 文字整体上抬一点，和下面那条黄线/白线多留出下边距
        lpLabel.bottomMargin = Ui.dp(c, 2);
        tab.addView(label, lpLabel);

        View underline = new View(c);
        // 下横条铺满整格，选中才显（黄色）
        FrameLayout.LayoutParams lpLine = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(c, 2.5f), Gravity.BOTTOM);
        lpLine.bottomMargin = 0;
        tab.addView(underline, lpLine);

        tabLabels[index] = label;
        tabLines[index] = underline;

        tab.setOnFocusChangeListener((v, has) -> {
            if (has && activeTab != index) selectTab(index);
            else paintTabs();
        });
        tab.setOnClickListener(v -> {
            v.requestFocus();
            selectTab(index);
        });
        final int firstVisible = logged() ? 0 : TAB_RECENT;
        tab.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && index == firstVisible) {
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && index == TAB_NAMES.length - 1) {
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP && sessionButton != null) {
                sessionButton.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (activeGrid != null && activeGrid.getChildCount() > 0) {
                    activeGrid.focusFirst();
                    return true;
                }
                View first = firstFocusable(contentHost);
                if (first != null) {
                    first.requestFocus();
                    return true;
                }
            }
            return false;
        });
        return tab;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            View focus = findFocus();
            int key = event.getKeyCode();
            if (key == KeyEvent.KEYCODE_DPAD_UP && focus != null
                    && activeGrid != null && activeGrid.isTopRowFocus(focus)) {
                FrameLayout curTab = tabViews[activeTab];
                if (curTab != null) {
                    curTab.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && focus == sessionButton) {
                FrameLayout curTab = tabViews[activeTab];
                if (curTab != null) {
                    curTab.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && focus == tabViews[activeTab]) {
                if (activeGrid != null && activeGrid.getChildCount() > 0) {
                    activeGrid.focusFirst();
                    return true;
                }
                View first = firstFocusable(contentHost);
                if (first != null) {
                    first.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && focus != null && activeGrid == null
                    && isDescendantOf(contentHost, focus)) {
                View prev = android.view.FocusFinder.getInstance().findNextFocus(contentHost, focus, View.FOCUS_UP);
                if (prev != null && isDescendantOf(contentHost, prev)) {
                    prev.requestFocus(View.FOCUS_UP);
                    return true;
                }
                FrameLayout curTab = tabViews[activeTab];
                if (curTab != null) {
                    curTab.requestFocus();
                    return true;
                }
            }
            if (key == KeyEvent.KEYCODE_DPAD_UP && focus == sessionButton) {
                host.onTabStep(-1);
                return true;
            }
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && focus != null) {
                if (focus == sessionButton
                        || (activeGrid != null && activeGrid.isLeftEdgeFocus(focus))
                        || isDescendantOf(contentHost, focus) && activeGrid == null) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private static boolean isDescendantOf(ViewGroup parent, View child) {
        View cur = child;
        while (cur != null) {
            if (cur == parent) return true;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }

    private void selectTab(int index) {
        if (activeTab == index) return;
        activeTab = index;
        paintTabs();
        if (index == TAB_RECENT) refreshRecents();
        // 作品/喜欢/收藏先显示本地缓存，再探一次服务器首屏；有变化才刷新
        if (index < 3 && logged()) {
            if (index == TAB_LIKES) pruneUnlikedLikes();
            hydrateTab(index);
            probeHead(index);
        }
        if (index < 3 && failed[index]) failed[index] = false;
        ensureTabLoaded(index);
        renderContent();
        fadeInContent();
        if (index == TAB_ABOUT) checkUpdateOnEnter();
    }

    private void checkUpdateOnEnter() {
        final Activity act = (Activity) getContext();
        if (act == null) return;
        com.android.douyin.tv.update.UpdateManager.checkOnOpen(act, () -> {
            View row = settingRowMap.get("update");
            if (row != null && row.getTag() instanceof TextView) {
                ((TextView) row.getTag()).setText(com.android.douyin.tv.update.UpdateManager.statusLabel());
            }
        });
    }

    /** 只淡入内容子项，不对 contentHost 整体做 alpha：贴满屏的网格超出 contentHost 边界，整层透明会把左右边切黑。 */
    private void fadeInContent() {
        if (contentHost == null) return;
        contentHost.setAlpha(1f);
        for (int i = 0; i < contentHost.getChildCount(); i++) {
            View child = contentHost.getChildAt(i);
            child.animate().cancel();
            child.setAlpha(0f);
            child.animate().alpha(1f).setDuration(150).setInterpolator(Ui.ease()).start();
        }
    }

    // ------------------------------------------------------------ 触摸版左右滑动切换分区
    private float swipeDownX, swipeDownY;
    private boolean swipeClaimed;

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (!Ui.hasTouch(getContext())) return super.onInterceptTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipeDownX = e.getX();
                swipeDownY = e.getY();
                swipeClaimed = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (swipeClaimed) return true;
                float dx = e.getX() - swipeDownX;
                float dy = e.getY() - swipeDownY;
                int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                // 明显横着划才接管，竖向留给列表滚动
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    swipeClaimed = true;
                    return true;
                }
                break;
        }
        return super.onInterceptTouchEvent(e);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!swipeClaimed) return super.onTouchEvent(e);
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            float dx = e.getX() - swipeDownX;
            if (Math.abs(dx) > Ui.dp(getContext(), 56)) stepTab(dx < 0 ? 1 : -1);
            swipeClaimed = false;
        } else if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            swipeClaimed = false;
        }
        return true;
    }

    /** 跳到左右相邻的可见分区（未登录时前三项没有视图，直接跳过）。 */
    private void stepTab(int dir) {
        int i = activeTab + dir;
        while (i >= 0 && i < TAB_NAMES.length) {
            if (tabViews[i] != null) {
                selectTab(i);
                return;
            }
            i += dir;
        }
    }

    private void paintTabs() {
        Context c = getContext();
        boolean touch = Ui.hasTouch(c);
        for (int i = 0; i < tabViews.length; i++) {
            FrameLayout tab = tabViews[i];
            if (tab == null) continue;
            boolean focused = tab.hasFocus();
            boolean active = i == activeTab;
            tab.setScaleX(1f);
            tab.setScaleY(1f);
            tab.setBackground(null);
            if (focused && !touch) {
                // 电视版：焦点用文字高亮 + 下横条表达
                tabLabels[i].setTextColor(Ui.TEXT);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                if (tabLines[i] != null) {
                    tabLines[i].setBackgroundColor(Ui.TEXT);
                    tabLines[i].setVisibility(View.VISIBLE);
                }
            } else if (touch) {
                // 触摸版像抖音官方：选中白字 + 红线，未选中灰字无线（整栏那条细白线是分隔线）
                tabLabels[i].setTextColor(active ? Ui.TEXT : Ui.TEXT_3);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(
                        active ? Typeface.BOLD : Typeface.NORMAL));
                if (tabLines[i] != null) {
                    tabLines[i].setBackgroundColor(Ui.VIDEO_ACCENT);
                    tabLines[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
                }
            } else {
                tabLabels[i].setTextColor(active ? Ui.ACCENT_TEXT : Ui.TEXT_3);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(
                        active ? Typeface.BOLD : Typeface.NORMAL));
                if (tabLines[i] != null) {
                    tabLines[i].setBackgroundColor(Ui.ACCENT_TEXT);
                    tabLines[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
                }
            }
            tabLabels[i].setText(TAB_NAMES[i]);
        }
        if (tabSummary != null) {
            // 版本号下面已经有，标签行这里不再重复显示
            if (activeTab == TAB_ABOUT) {
                tabSummary.setVisibility(View.GONE);
            }
        }
    }

    /** 标签栏右侧的统计文字：空串直接隐藏，关于页不再显示版本号。 */
    private void setTabSummary(String text) {
        if (tabSummary == null) return;
        String s = text == null ? "" : text;
        tabSummary.setText(s);
        tabSummary.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }


    private void renderContent() {
        if (contentHost == null) return;
        contentHost.removeAllViews();
        settingRowMap.clear();
        activeGrid = null;
        paintTabs();

        Context c = getContext();
        int tab = activeTab;
        if (tab == TAB_ABOUT) {
            // 版本号在下面的关于条目里已经有了，标签行不再重复
            setTabSummary("");
            renderSettingsAndAbout();
            return;
        }
        if (tab == TAB_RECENT) {
            setTabSummary(recents.isEmpty() ? "" : "共 " + recents.size() + " 条观看记录");
            if (recents.isEmpty()) {
                contentHost.addView(emptyCard("暂无历史", "观看推荐或朋友分享的视频后，会记录在这里。"));
                return;
            }
            showGrid(tab, recents);
            return;
        }

        if (!logged()) {
            setTabSummary("");
            LinearLayout empty = emptyCard("登录后查看「" + TAB_NAMES[tab] + "」",
                    "扫码登录抖音账号即可同步作品、喜欢与收藏。");
            TextView login = Ui.action(c, "扫码登录", IconView.USER, false);
            login.setOnClickListener(v -> host.openLogin());
            empty.addView(login, Ui.margin(Ui.dp(c, 150), Ui.dp(c, 44), 0, 14, 0, 0));
            contentHost.addView(empty);
            return;
        }

        if (!loaded[tab] && !failed[tab]) {
            setTabSummary("");
            if (Ui.hasTouch(c)) {
                // 触摸版不放骨架：用全软件统一的双球加载动画，居中一行
                com.android.douyin.tv.ui.DouyinLoader loader = new com.android.douyin.tv.ui.DouyinLoader(c);
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        Ui.dp(c, 34), Ui.dp(c, 34), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
                lp.topMargin = Ui.dp(c, 44);
                contentHost.addView(loader, lp);
            } else {
                contentHost.addView(Ui.skeletonGrid(c, 7, 2));
            }
            return;
        }

        if (failed[tab] && !loaded[tab]) {
            setTabSummary("加载失败");
            LinearLayout empty = emptyCard("加载失败", "网络波动或账号验证过期，请重试。");
            TextView retry = Ui.action(c, "重试", IconView.REFRESH, false);
            retry.setOnClickListener(v -> {
                failed[tab] = false;
                ensureTabLoaded(tab);
                renderContent();
            });
            empty.addView(retry, Ui.margin(Ui.dp(c, 150), Ui.dp(c, 44), 0, 14, 0, 0));
            contentHost.addView(empty);
            return;
        }

        List<Aweme> data = listOf(tab);
        if (data.isEmpty() && !moreAvailable[tab]) {
            setTabSummary("共 0 个视频");
            String sub = tab == TAB_WORKS ? "在手机抖音发布作品后，会显示在这里。"
                    : tab == TAB_LIKES ? "双击确认键点赞的视频，会同步显示在这里。"
                    : "在抖音里收藏的视频会同步显示在这里。";
            contentHost.addView(emptyCard(TAB_NAMES[tab] + "是空的", sub));
            return;
        }

        setTabSummary(summaryText(tab, data.size()));
        showGrid(tab, data);
    }

    private String summaryText(int tab, int loadedCount) {
        if (tab < 3 && moreAvailable[tab]) return "";
        return "共 " + loadedCount + " 个视频";
    }

    private void showGrid(final int tab, final List<Aweme> data) {
        Context c = getContext();
        LinearLayout box = Ui.column(c);
        box.setClipChildren(false);
        box.setClipToPadding(false);

        CardGrid grid = new CardGrid(c);
        if (Ui.hasTouch(c)) {
            // 触摸版直接复用创作者侧栏那张作品卡（同一张封面 + 点赞角标）
            grid.setCardFactory((item, index, widthDp, heightDp) ->
                    CreatorPanel.buildCard(c, item.cover, item.badge,
                            Ui.dp(c, widthDp), Ui.dp(c, heightDp)));
        }
        grid.setData(gridEntries(tab, data, 0));
        grid.setOnPick(card -> {
            int pos = (Integer) card.payload;
            openItem(tab, data.get(pos), pos, card.view);
        });
        if (tab < 3) {
            grid.setOnNearEnd(() -> loadNextPage(tab));
        }
        activeGrid = grid;
        box.addView(grid, Ui.lp(-1, -2));

        if (tab < 3 && moreAvailable[tab] && !loading[tab] && data.size() <= 18) {
            loadNextPage(tab);
        }
        // 作品网格撑满屏幕，电视端与触摸端一致
        int outGrid = -Ui.dp(c, 56);
        contentHost.addView(box, Ui.margin(-1, -2, outGrid, 0, outGrid, 0));
    }

    private List<CardGrid.Card> gridEntries(int tab, List<Aweme> data, int from) {
        List<CardGrid.Card> entries = new ArrayList<>();
        for (int i = from; i < data.size(); i++) {
            entries.add(CardGrid.videoCard(data.get(i), i, false));
        }
        return entries;
    }

    private void openItem(final int tab, Aweme item, int position) {
        openItem(tab, item, position, null);
    }

    /** src 是被点的卡片：触摸版从它的位置展开到全屏。 */
    private void openItem(final int tab, Aweme item, int position, View src) {
        if (!(getContext() instanceof Activity)) return;
        Activity activity = (Activity) getContext();
        if (activity.isFinishing() || activity.isDestroyed()) return;
        // 我的页只挂在 MainActivity 上，作品一律走页内播放（左上角返回回到这里）。
        if (!(activity instanceof com.android.douyin.tv.MainActivity)) return;
        final List<Aweme> list = new ArrayList<>(listOf(tab));
        if (list.isEmpty()) list.add(item);
        int at = Math.max(0, Math.min(position, list.size() - 1));
        ((com.android.douyin.tv.MainActivity) activity).playInline(list, at, null, src);
    }

    private LinearLayout emptyCard(String title, String sub) {
        Context c = getContext();
        LinearLayout empty = Ui.column(c);
        empty.setBackground(Ui.roundStroke(c, Ui.SURFACE, 18, Ui.SEPARATOR, 1));
        empty.setPadding(Ui.dp(c, 28), Ui.dp(c, 26), Ui.dp(c, 28), Ui.dp(c, 26));
        empty.addView(Ui.bold(c, title, 18, Ui.TEXT));
        TextView s = Ui.text(c, sub, 13, Ui.TEXT_3, false);
        s.setPadding(0, Ui.dp(c, 8), 0, 0);
        empty.addView(s);
        return empty;
    }

    private void ensureTabLoaded(int tab) {
        if (tab >= 3 || !logged() || profileLoading) return;
        if (!loaded[tab] && !loading[tab] && !failed[tab]) {
            load(tab);
        }
    }

    private void renderSettingsAndAbout() {
        LinearLayout list = Ui.column(getContext());
        com.android.douyin.tv.ui.widget.SettingsCard.buildRows(
                (Activity) getContext(), list, settingsHost(), settingRowMap);
        contentHost.addView(list, Ui.lp(-1, -2));
    }

    /** 设置项生效后的回调：转发给框架 host，再补上「我的」页自己要刷新的部分。 */
    private com.android.douyin.tv.ui.widget.SettingsCard.Host settingsHost() {
        return new com.android.douyin.tv.ui.widget.SettingsCard.Host() {
            @Override public void applyQualitySetting() { host.applyQualitySetting(); }
            @Override public void refreshPlaybackSettings() { host.refreshPlaybackSettings(); }
            @Override public void refreshDanmakuSettings() { host.refreshDanmakuSettings(); }
            @Override public void refreshFeedSources() { host.refreshFeedSources(); }
            @Override public void toast(String msg) { host.toast(msg); }
            @Override public void rebuildPage() { buildPage(); post(MePage.this::focusFirst); }
            @Override public void historyCleared() { refreshRecents(); }
        };
    }


    private void load(final int index) {
        if (!logged() || index >= 3 || loading[index]) return;
        loading[index] = true;
        failed[index] = false;
        final int generation = accountGeneration;
        final long revision = App.get().api().likeRevision();
        Async.run(() -> fetchPage(index, 0), new Async.Cb<DouyinApi.AwemePage>() {
            @Override public void done(DouyinApi.AwemePage value, Exception error) {
                if (generation != accountGeneration || !logged()) return;
                loading[index] = false;
                if (value != null) {
                    List<Aweme> target = listOf(index);
                    target.clear();
                    target.addAll(value.items);
                    updateCursor(index, 0, value);
                    loaded[index] = true;
                    loadedAt[index] = System.currentTimeMillis();
                    if (index == TAB_LIKES) likesLoadedRevision = revision;
                    App.get().store().cacheList(tabCacheName(index), target);
                    if (index == TAB_WORKS && !works.isEmpty() && !works.get(0).authorAvatar.isEmpty()
                            && App.get().store().lastAccountAvatar().isEmpty()) {
                        App.get().store().setAccountAvatar(works.get(0).authorAvatar);
                        paintProfile();
                    }
                } else {
                    failed[index] = true;
                }
                if (activeTab == index) renderContent();
                else paintTabs();
            }
        });
    }

    private void loadNextPage(final int index) {
        if (index >= 3 || loading[index] || !moreAvailable[index]) return;
        final long cursor = nextCursors[index];
        final int generation = accountGeneration;
        loading[index] = true;
        if (activeGrid != null) activeGrid.setLoadingMore(true);
        Async.run(() -> fetchPage(index, cursor), (page, error) -> {
            if (generation != accountGeneration) return;
            loading[index] = false;
            if (activeGrid != null) activeGrid.setLoadingMore(false);
            if (page == null) return;
            updateCursor(index, cursor, page);
            List<Aweme> list = listOf(index);
            int start = list.size();
            java.util.HashSet<String> known = new java.util.HashSet<>();
            for (Aweme item : list) known.add(item.id);
            for (Aweme item : page.items) if (known.add(item.id)) list.add(item);
            if (activeTab == index && activeGrid != null) {
                activeGrid.append(gridEntries(index, list, start));
                setTabSummary(summaryText(index, list.size()));
                paintTabs();
            } else {
                paintTabs();
            }
        });
    }

    private void updateCursor(int index, long previous, DouyinApi.AwemePage page) {
        nextCursors[index] = page.nextCursor;
        moreAvailable[index] = page.hasMore && page.nextCursor != previous;
    }

    private DouyinApi.AwemePage fetchPage(int index, long cursor) throws Exception {
        DouyinApi api = App.get().api();
        if (index == TAB_COLLECTS) return api.collectionPage(18, cursor);
        String sec = secUid;
        if (sec == null || sec.isEmpty()) sec = api.selfSecUid();
        if (sec == null || sec.isEmpty()) throw new java.io.IOException("missing sec_uid");
        return index == TAB_LIKES ? api.likedPage(sec, cursor) : api.postPage(sec, cursor);
    }

    /** 最近观看：本地记录。内容没变就别重建网格（省一次全量卡片布局）。 */
    private void refreshRecents() {
        List<Aweme> latest = App.get().store().recent();
        boolean changed = !sameIds(recents, latest);
        recents.clear();
        recents.addAll(latest);
        loaded[TAB_RECENT] = true;
        if (!changed) {
            paintTabs();
            return;
        }
        if (activeTab == TAB_RECENT && contentHost != null) renderContent();
        else paintTabs();
    }

    /** 列表缓存名：和「我的」页前三个分区一一对应。 */
    private static String tabCacheName(int tab) {
        return tab == TAB_WORKS ? "works" : tab == TAB_LIKES ? "likes" : "collects";
    }

    /** 首次进入先把上次首屏缓存铺出来；随后 probeHead 会和服务器比对。 */
    private boolean hydrateTab(int tab) {
        if (tab >= 3 || loaded[tab] || !logged()) return false;
        List<Aweme> cached = App.get().store().cachedList(tabCacheName(tab));
        if (cached.isEmpty()) return false;
        List<Aweme> target = listOf(tab);
        target.clear();
        target.addAll(cached);
        loaded[tab] = true;
        loadedAt[tab] = 0L;
        moreAvailable[tab] = false;
        return true;
    }

    /** 进分区/回页面时的首屏探测间隔：这段时间内直接用缓存，不发请求。 */
    private static final long HEAD_PROBE_MS = 120_000L;
    /** 本地一条都没有时的探测间隔（列表本身是空的，隔太久看不出变化）。 */
    private static final long EMPTY_PROBE_MS = 20_000L;

    /**
     * 缓存列表不会自己变小：本会话里点过"取消赞"的作品要从喜欢列表里拿掉，
     * 否则取消完返回列表，它还在那儿，再点开还是没点赞的状态。
     * 只处理本会话明确取消过的 id，别的（比如在手机上取消）等探测回来再说。
     */
    private void pruneUnlikedLikes() {
        if (likes.isEmpty()) return;
        int before = likes.size();
        for (int i = likes.size() - 1; i >= 0; i--) {
            if (App.get().api().knownUnliked(likes.get(i).id)) likes.remove(i);
        }
        if (likes.size() != before && activeTab == TAB_LIKES) renderContent();
    }

    /**
     * 探一次首屏，和本地缓存比对：服务器开头没变就什么都不动；
     * 有新增、删除或顺序变化时用服务器首屏替换本地开头。
     */
    private void probeHead(final int tab) {
        if (tab >= 3 || !logged() || !loaded[tab] || loading[tab]) return;
        if (secUid == null || secUid.isEmpty() || profileLoading) return;
        long gap = listOf(tab).isEmpty() ? EMPTY_PROBE_MS : HEAD_PROBE_MS;
        if (System.currentTimeMillis() - loadedAt[tab] < gap) return;
        loading[tab] = true;
        final int generation = accountGeneration;
        final long revision = App.get().api().likeRevision();
        Async.run(() -> fetchPage(tab, 0), (page, error) -> {
            if (generation != accountGeneration) return;
            loading[tab] = false;
            loadedAt[tab] = System.currentTimeMillis();
            if (page == null || page.items == null) return;
            if (tab == TAB_LIKES) likesLoadedRevision = revision;
            updateCursor(tab, 0, page);
            List<Aweme> list = listOf(tab);
            boolean changed = syncHead(list, page.items);
            if (changed) {
                App.get().store().cacheList(tabCacheName(tab), list);
            }
            if (activeTab == tab) {
                if (changed) renderContent();
                else if (moreAvailable[tab] && !loading[tab] && list.size() <= 18) loadNextPage(tab);
            } else if (changed) {
                paintTabs();
            }
        });
    }

    /** 本地开头和服务器首屏一致就不动；有变化直接用服务器首屏替换列表。 */
    private static boolean syncHead(List<Aweme> list, List<Aweme> fresh) {
        if (fresh == null || fresh.isEmpty()) return false;
        int n = fresh.size();
        if (list.size() >= n) {
            boolean same = true;
            for (int i = 0; i < n; i++) {
                if (!fresh.get(i).id.equals(list.get(i).id)) { same = false; break; }
            }
            if (same) return false;
        }
        list.clear();
        list.addAll(fresh);
        return true;
    }

    private static boolean sameIds(List<Aweme> a, List<Aweme> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).id.equals(b.get(i).id)) return false;
        }
        return true;
    }

    private void refreshLikesIfChanged() {
        if (!loaded[TAB_LIKES] || likesLoadedRevision == App.get().api().likeRevision()) return;
        // 自己刚点过赞：不整页重拉，只把探测提前，让它自己比对开头要不要更新
        loadedAt[TAB_LIKES] = 0L;
        probeHead(TAB_LIKES);
    }

    private void loadProfile() {
        if (!logged() || profile != null || profileLoading) return;
        profile = App.get().store().cachedProfile("self");
        if (profile != null) {
            secUid = profile.secUid;
            paintProfile();
        }
        profileLoading = true;
        int generation = accountGeneration;
        Async.run(() -> UserProfile.from(App.get().api().selfUser()), (value, error) -> {
            if (generation != accountGeneration || !logged()) return;
            profileLoading = false;
            if (value != null) {
                profile = value;
                secUid = value.secUid;
                if (!value.nickname.isEmpty()) App.get().store().setAccountName(value.nickname);
                if (!value.avatar.isEmpty()) App.get().store().setAccountAvatar(value.avatar);
                App.get().store().cacheProfile("self", value);
                paintProfile();
            }
            if (hydrateTab(activeTab)) renderContent();
            probeHead(activeTab);
            ensureTabLoaded(activeTab);
        });
    }

    private void paintProfile() {
        if (header == null) return;
        String rawName = logged() ? App.get().store().lastAccountName() : "";
        String name = rawName == null ? "" : rawName;
        if (name.isEmpty() && profile != null) name = profile.nickname;
        String avatarUrl = (profile != null && !profile.avatar.isEmpty())
                ? profile.avatar
                : (logged() ? App.get().store().lastAccountAvatar() : "");
        if (avatarUrl.isEmpty() && !works.isEmpty() && !works.get(0).authorAvatar.isEmpty()) {
            avatarUrl = works.get(0).authorAvatar;
        }
        String bio = !logged() ? "扫码登录查看作品、喜欢与收藏"
                : profile == null || profile.signature == null ? "" : profile.signature;
        UserProfile p = logged() ? profile : null;
        header.bind(name.isEmpty() ? (logged() ? "抖音账号" : "未登录") : name,
                avatarUrl,
                p == null ? "" : p.cover,
                p == null ? "" : p.uniqueId,
                p == null ? -1 : p.likes,
                p == null ? -1 : p.following,
                p == null ? -1 : p.followers,
                bio,
                p == null ? "" : p.ip,
                p == null ? "" : p.gender);
    }

    private void confirmLogout() {
        TvDialog.confirm((Activity) getContext(), "退出登录？",
                "退出后将清除本机观看记录，并返回扫码登录页。", "退出",
                () -> {
                    App.get().api().logout();
                    App.get().store().clearRecent();
                    App.get().store().setAccountName("");
                    App.get().store().setAccountAvatar("");
                    resetData();
                    Activity act = (Activity) getContext();
                    act.startActivity(new Intent(act, LoginActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                    act.finish();
                });
    }

    private View firstFocusable(View root) {
        if (root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View v = firstFocusable(g.getChildAt(i));
                if (v != null) return v;
            }
            return null;
        }
        return root.isFocusable() ? root : null;
    }
}
