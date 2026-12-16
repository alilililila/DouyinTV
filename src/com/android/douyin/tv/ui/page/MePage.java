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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.LoginActivity;
import com.android.douyin.tv.MainActivity;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.DanmakuView;
import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.VideoPage;
import com.android.douyin.tv.ui.widget.CardGrid;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.RoundFrame;
import com.android.douyin.tv.ui.widget.TvDialog;
import com.android.douyin.tv.update.UpdateManager;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Images;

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
    private ImageView accountAvatar;
    private TextView nameInitial, accountName, accountBio, tabSummary;
    private LinearLayout accountStats;
    private FrameLayout contentHost;
    private CardGrid activeGrid;
    private Ui.IconButton sessionButton;
    private TextView updateValueView;
    private final java.util.Map<String, View> settingRowMap = new java.util.HashMap<>();
    private UserProfile profile;
    private boolean profileLoading;
    private int accountGeneration;
    private long likesLoadedRevision = -1;
    private long likesLoadedAt;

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
        if (profile != null && accountAvatar != null
                && (accountAvatar.getDrawable() == null || accountAvatar.getAlpha() < 1f)) {
            paintProfile();
        }
        loadProfile();
        pruneUnlikedLikes();
        refreshLikesIfChanged();
        ensureTabLoaded(activeTab);
        syncUpdateState();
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
        likesLoadedAt = 0L;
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
        updateValueView = null;
        signature = signature();
        Context c = getContext();
        final boolean logged = logged();

        // 1. 顶部无框轻量化个人资料区（直接融入深色背景，不用卡片壳）
        LinearLayout header = Ui.row(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        Ui.padding(header, 4, 8, 4, 8);

        RoundFrame portrait = RoundFrame.circle(c);
        // 4.4 的硬件层对 clipPath 支持不完整，头像这种小图强制走软件层，圆角才一定生效
        portrait.setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null);
        portrait.setBackgroundColor(Ui.PRIMARY);
        nameInitial = Ui.bold(c, "", 28, Ui.ON_ACCENT);
        nameInitial.setGravity(Gravity.CENTER);
        portrait.addView(nameInitial, new FrameLayout.LayoutParams(-1, -1));
        accountAvatar = new ImageView(c);
        accountAvatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        portrait.addView(accountAvatar, new FrameLayout.LayoutParams(-1, -1));
        header.addView(portrait, Ui.lp(Ui.dp(c, 72), Ui.dp(c, 72)));

        LinearLayout info = Ui.column(c);
        Ui.padding(info, 20, 0, 16, 0);
        accountName = Ui.ellipsis(c, "", 24, Ui.TEXT, 1);
        accountName.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        info.addView(accountName);
        accountBio = Ui.ellipsis(c, "", 13, Ui.TEXT_3, 1);
        accountBio.setSingleLine(true);
        info.addView(accountBio, Ui.margin(-1, -2, 0, Ui.dp(c, 6), 0, 0));
        header.addView(info, Ui.lp(0, -2, 1f));

        accountStats = Ui.row(c);
        accountStats.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(accountStats, Ui.margin(-2, -2, 0, 0, Ui.dp(c, 16), 0));

        sessionButton = Ui.iconAction(c, logged ? IconView.LOGOUT : IconView.USER,
                logged ? "退出" : "登录",
                logged ? "退出登录" : "扫码登录", false, false,
                () -> { if (logged()) confirmLogout(); else host.openLogin(); });
        sessionButton.setFocusColor(logged ? 0xFFFF4D4F : 0);
        sessionButton.setId(View.generateViewId());
        sessionButton.setNextFocusLeftId(sessionButton.getId());
        sessionButton.setNextFocusRightId(sessionButton.getId());
        header.addView(sessionButton, Ui.lp(-2, -2));
        col.addView(header, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 22)));
        paintProfile();

        // 2. 分区标签栏：等分铺满整行（触摸版拉到屏幕两边，不留左右空）
        boolean touchTabs = Ui.hasTouch(c);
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
        // 触摸版用负边距把整行顶到屏幕两边；电视版保留左右留白
        int outTab = touchTabs ? -Ui.dp(c, 56) : 0;
        // 白线是整行底部那条贯穿细线，和选中格的黄线压在同一基线上；黄线在上层盖住对应那一格
        FrameLayout tabWrap = new FrameLayout(c);
        tabWrap.addView(tabRow, new FrameLayout.LayoutParams(-1, -2));
        if (touchTabs) {
            View divider = new View(c);
            divider.setBackgroundColor(0x26FFFFFF);
            tabWrap.addView(divider, new FrameLayout.LayoutParams(-1, Ui.dp(c, 1), Gravity.BOTTOM));
        }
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

        UpdateManager.setListener(this::syncUpdateState);
        syncUpdateState();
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
        // 喜欢走缓存：列表先用现成的，隔一阵才探一次第一页，只有服务器开头真多了新作品才动
        if (index == TAB_LIKES && logged()) {
            pruneUnlikedLikes();
            probeLikesHead();
        }
        if (index < 3 && failed[index]) failed[index] = false;
        ensureTabLoaded(index);
        renderContent();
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
                // 触摸版像抖音官方：选中白字 + 黄线，未选中灰字无线（整栏那条细白线是分隔线）
                tabLabels[i].setTextColor(active ? Ui.TEXT : Ui.TEXT_3);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(
                        active ? Typeface.BOLD : Typeface.NORMAL));
                if (tabLines[i] != null) {
                    tabLines[i].setBackgroundColor(Ui.GOLD);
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

    private void syncUpdateState() {
        if (updateValueView != null) {
            updateValueView.setText(UpdateManager.statusLabel());
        }
    }

    private void renderContent() {
        if (contentHost == null) return;
        contentHost.removeAllViews();
        settingRowMap.clear();
        updateValueView = null;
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
        // 触摸版作品网格撑满屏幕；电视版保留左右留白
        int outGrid = Ui.hasTouch(c) ? -Ui.dp(c, 56) : 0;
        contentHost.addView(box, Ui.margin(-1, -2, outGrid, 0, outGrid, 0));
        Ui.enter(box, 0, 10, 180);
    }

    private List<CardGrid.Card> gridEntries(int tab, List<Aweme> data, int from) {
        List<CardGrid.Card> entries = new ArrayList<>();
        for (int i = from; i < data.size(); i++) {
            Aweme item = data.get(i);
            // 卡片左下角统一显示点赞数，不再显示时长
            String badge = item.diggCount > 0 ? Ui.count(item.diggCount) : "";
            CardGrid.Card entry = new CardGrid.Card(item.id, item.poster(), item.desc, badge);
            entry.payload = i;
            entry.subtitle = "";
            entries.add(entry);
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
        updateValueView = com.android.douyin.tv.ui.widget.SettingsCard.buildRows(
                (Activity) getContext(), list, settingsHost(), settingRowMap);
        contentHost.addView(list, Ui.lp(-1, -2));
        Ui.enter(list, 0, 10, 180);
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
                    if (index == TAB_LIKES) {
                        likesLoadedRevision = revision;
                        likesLoadedAt = System.currentTimeMillis();
                    }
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

    /** 喜欢列表的探测间隔：这段时间内进 tab 直接用缓存，一个请求都不发。 */
    private static final long LIKES_PROBE_MS = 120_000L;
    /** 本地一条都没有时的探测间隔（页面本身就是空的，隔太久看不出变化）。 */
    private static final long LIKES_EMPTY_PROBE_MS = 20_000L;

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
     * 探一次喜欢的第一页，和本地开头比对：
     * 服务器第一条就在本地 → 没有新增，界面完全不动；多了新的才插进列表头。
     */
    private void probeLikesHead() {
        // 注意别加 likes.isEmpty() 的早退：本地一条都没有（刚注册、或者上次进来时是空的）
        // 正是最该去服务器探一次的时候，早退会让喜欢页永远停在空列表。
        if (!loaded[TAB_LIKES] || loading[TAB_LIKES]) return;
        // 空列表时把探测间隔缩短：这时候"服务器有没有新增"就是全部内容，等两分钟太久
        long gap = likes.isEmpty() ? LIKES_EMPTY_PROBE_MS : LIKES_PROBE_MS;
        if (System.currentTimeMillis() - likesLoadedAt < gap) return;
        loading[TAB_LIKES] = true;
        final int generation = accountGeneration;
        final long revision = App.get().api().likeRevision();
        Async.run(() -> fetchPage(TAB_LIKES, 0), (page, error) -> {
            if (generation != accountGeneration) return;
            loading[TAB_LIKES] = false;
            likesLoadedAt = System.currentTimeMillis();
            if (page == null || page.items == null) return;
            likesLoadedRevision = revision;
            if (mergeHead(likes, page.items) == 0) return;
            if (activeTab == TAB_LIKES) renderContent();
            else paintTabs();
        });
    }

    /** 把 fresh 里排在本地第一条之前的作品插到最前，返回新增条数（0 = 没新增）。 */
    private static int mergeHead(List<Aweme> list, List<Aweme> fresh) {
        if (fresh == null || fresh.isEmpty()) return 0;
        java.util.HashSet<String> known = new java.util.HashSet<>();
        for (Aweme a : list) known.add(a.id);
        List<Aweme> add = new ArrayList<>();
        for (Aweme a : fresh) {
            if (known.contains(a.id)) break;   // 撞到已有作品就停：后面都是本地的旧数据
            add.add(a);
        }
        if (add.isEmpty()) return 0;
        list.addAll(0, add);
        return add.size();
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
        // 自己刚点过赞：不整页重拉，只把探测提前，让它自己比对开头要不要插新作品
        likesLoadedAt = 0L;
        probeLikesHead();
    }

    private void loadProfile() {
        if (!logged() || profile != null || profileLoading) return;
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
                paintProfile();
            }
            ensureTabLoaded(activeTab);
        });
    }

    private void paintProfile() {
        Context c = getContext();
        String rawName = logged() ? App.get().store().lastAccountName() : "";
        String name = rawName == null ? "" : rawName;
        accountName.setText(name.isEmpty() ? (logged() ? "抖音账号" : "未登录") : name);
        nameInitial.setText(name.isEmpty() ? "抖" : name.substring(0, name.offsetByCodePoints(0, 1)));
        String bio = !logged() ? "扫码登录查看作品、喜欢与收藏"
                : profile == null || profile.signature == null || profile.signature.isEmpty()
                ? "记录美好生活" : profile.signature;
        accountBio.setText(bio);
        String avatarUrl = (profile != null && !profile.avatar.isEmpty())
                ? profile.avatar
                : (logged() ? App.get().store().lastAccountAvatar() : "");
        if (avatarUrl.isEmpty() && !works.isEmpty() && !works.get(0).authorAvatar.isEmpty()) {
            avatarUrl = works.get(0).authorAvatar;
        }
        if (!avatarUrl.isEmpty()) {
            Images.load(avatarUrl, accountAvatar, Ui.dp(c, 74), 0);
        }
        accountStats.removeAllViews();
        if (profile == null) {
            if (logged()) {
                for (int i = 0; i < 3; i++) {
                    LinearLayout sk = Ui.column(c);
                    sk.setGravity(Gravity.CENTER_HORIZONTAL);
                    sk.addView(Ui.skeletonBlock(c, 34, 18, 6));
                    sk.addView(Ui.skeletonBlock(c, 28, 10, 5), Ui.margin(Ui.dp(c, 28), Ui.dp(c, 10), 0, Ui.dp(c, 6), 0, 0));
                    accountStats.addView(Ui.pulse(sk), Ui.margin(-2, -2, Ui.dp(c, 14), 0, Ui.dp(c, 10), 0));
                }
            }
            return;
        }
        addStat("关注", profile.following);
        addStat("粉丝", profile.followers);
        addStat("获赞", profile.likes);
    }

    private void addStat(String label, long count) {
        Context c = getContext();
        LinearLayout stat = Ui.column(c);
        stat.setGravity(Gravity.CENTER_HORIZONTAL);
        stat.setMinimumWidth(Ui.dp(c, 54));
        TextView num = Ui.bold(c, Ui.count(count), 19, Ui.ACCENT_TEXT);
        num.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = Ui.lp(-2, -2);
        np.gravity = Gravity.CENTER_HORIZONTAL;
        TextView lab = Ui.text(c, label, 12, Ui.TEXT_3, false);
        lab.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = Ui.margin(-2, -2, 0, Ui.dp(c, 2), 0, 0);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        stat.addView(num, np);
        stat.addView(lab, lp);
        accountStats.addView(stat, Ui.margin(-2, -2, Ui.dp(c, 14), 0, Ui.dp(c, 10), 0));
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
