package com.android.douyin.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.FocusFinder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.FeedView;
import com.android.douyin.tv.ui.IconView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.page.FollowPage;
import com.android.douyin.tv.ui.page.LivePage;
import com.android.douyin.tv.ui.page.MePage;
import com.android.douyin.tv.ui.page.SearchPage;
import com.android.douyin.tv.ui.page.ShellHost;
import com.android.douyin.tv.ui.page.ShellPage;
import com.android.douyin.tv.ui.widget.TvDialog;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Diag;
import com.android.douyin.tv.util.ShareHub;
import com.android.douyin.tv.util.Store;
import com.android.douyin.tv.util.Theme;

import java.util.Collections;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity implements FeedView.Host {
    private static final int REQ_LOGIN = 100;
    public static final int TOP_BAR_H = 56;
    private static final String[] TAB_NAMES = {"直播", "关注", "推荐", "搜索", "我的"};
    private static final int TAB_LIVE = 0, TAB_FOLLOW = 1, TAB_FEED = 2, TAB_SEARCH = 3, TAB_ME = 4;
    /** 视频流 tab：铺满全屏、顶栏透明、右栏可用，焦点也直接给播放器。 */
    private static boolean isStreamTab(int index) {
        return index == TAB_FEED || index == TAB_LIVE;
    }

    private FrameLayout root;
    private FrameLayout pageHost;
    private FrameLayout loadingLayer;
    private TextView loadingText;
    private TextView retryBtn;
    private FeedView feed;
    private FrameLayout dockHost;
    private View dockDivider;
    private LinearLayout dockPillGroup;
    private boolean dockOpen;
    private android.graphics.drawable.GradientDrawable[] tabPillNormal, tabPillOver;
    private boolean streamChromeVisible;
    /** 触摸版双指放大隐藏全部菜单时，顶部菜单也跟着收起。 */
    private boolean touchChromeHidden;
    /** 当前视频页右侧面板是否展开（触摸版展开时顶栏收进左侧画面区）。 */
    private boolean sidePanelOpen;
    /** 关注页创作者侧栏点作品进页内播放时，保留顶部菜单叠在视频上（和点播页一致）。 */
    private boolean inlineKeepDock;
    private final FrameLayout[] tabViews = new FrameLayout[TAB_NAMES.length];
    private final TextView[] tabLabels = new TextView[TAB_NAMES.length];
    private final View[] tabLines = new View[TAB_NAMES.length];
    private final ShellPage[] pages = new ShellPage[TAB_NAMES.length];
    private final View[] contentFocus = new View[TAB_NAMES.length];
    private int selected = TAB_FEED;
    private boolean switchingTab;
    private boolean tabConfirmDown;
    private boolean backDown;
    private boolean otherTabsPreloaded;
    private boolean feedLoading;
    private int feedAccountSession;
    private int feedRequestVersion;
    private int feedNoGrowthRetries;
    private String lastFeedError = "";
    private static int feedHistorySyncedSession;
    private com.android.douyin.tv.ui.InlinePlayer inlinePlayer;
    private com.android.douyin.tv.ui.DouyinLoader loadingSpinner;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable startupDockAutoHide = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (!dockOpen || !isStreamTab(selected)) return;
            dockOpen = false;
            if (selected == TAB_FEED && feed != null) {
                feed.dismissChromeIfOpen(false);
            } else if (selected == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage) {
                ((LivePage) pages[TAB_LIVE]).dismissInfoIfOpen(false);
            }
            streamChromeVisible = false;
            updateDockAppearance(true);
            paintTabs();
            if (selected == TAB_FEED) {
                if (retryBtn != null && retryBtn.isShown()) retryBtn.requestFocus();
                else if (feed != null) feed.requestFocus();
            } else if (pages[TAB_LIVE] != null) {
                pages[TAB_LIVE].requestFocus();
            }
        }
    };

    private void scheduleDockAutoHide() {
        handler.removeCallbacks(startupDockAutoHide);
        if (dockOpen && (isStreamTab(selected))) {
            handler.postDelayed(startupDockAutoHide, 4500L);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Theme.applyWindow(this);
        buildRoot();
        feedAccountSession = App.get().api().loginSessionVersion();
        if (savedInstanceState != null) {
            selectTab(savedInstanceState.getInt("tab", TAB_FEED), true);
        } else if (Ui.hasTouch(this)) {
            // 触摸版：进来不抢顶栏焦点，直接让内容层待命
            dockOpen = false;
            updateDockAppearance(false);
        } else {
            dockOpen = true;
            updateDockAppearance(false);
            focusNavTab(TAB_FEED, false);
        }
        // 手机扫码打开的中转页每 2 秒问一次：账号 + 电视上正在播什么；也能反向遥控
        ShareHub hub = ShareHub.get();
        if (hub != null) {
            hub.setStatusListener(this::lanStatusFields);
            hub.setRemoteListener(this::handleRemote);
            hub.setSendListener(e -> runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) openSharedEntry(e);
            }));
        }
        // 「我的」的预热挂在首屏成功之后（见 loadFeed），这里只负责把推荐流拉起来
        loadFeed();
        showPendingCrash();
        LiveRoom startLive = takeLiveRoom(getIntent());
        if (startLive != null) openLiveRoom(startLive);
    }

    /** 上次闪退的堆栈：存到 cache 里，下次启动用 toast 抖出来一行，方便拍照上报。 */
    private void showPendingCrash() {
        final String pending = App.takePendingCrash();
        if (pending == null || pending.trim().length() == 0) return;
        handler.postDelayed(() -> {
            String text = pending.trim().replace('\n', ' ');
            if (text.length() > 220) text = text.substring(0, 220) + "…";
            toast("上次崩溃：" + text);
        }, 1200L);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("tab", selected);
        super.onSaveInstanceState(state);
    }

    // ---------------------------------------------------------------- layout

    private void buildRoot() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        feed = new FeedView(this);
        feed.setFilterSeenFromStore(true);
        feed.setHost(this);
        feed.setFullscreen(true);
        root.addView(feed, match());

        // 关注流的 FeedView 不在这里建：第一次点「关注」时才 new，避免多一个播放器实例占内存

        pageHost = new FrameLayout(this);
        pageHost.setClipChildren(false);
        pageHost.setBackgroundColor(Ui.BG);
        pageHost.setVisibility(View.GONE);
        root.addView(pageHost, match());

        buildLoadingLayer();
        buildTopDock();
        // 顶栏的可见性由 onCreate 里按设备摆好 dockOpen 之后统一应用，这里不再先铺一遍
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((previous, next) -> {
            if (isUnder(pageHost, next)) contentFocus[selected] = next;
        });

        setContentView(root);
    }

    /**
     * 页内播放：「我的」等页面点作品不再跳独立播放页，直接在这一层盖个播放器，
     * 左上角返回回到原来的页面和位置（不重建 Activity，也就没有横竖屏切换的割裂感）。
     */
    public void playInline(List<Aweme> items, int index) {
        playInline(items, index, null, null);
    }

    /** 同上，pager 非空时（搜索结果这类）快到头会自己补下一页。 */
    public void playInline(List<Aweme> items, int index, com.android.douyin.tv.ui.InlinePlayer.Pager pager) {
        playInline(items, index, pager, null);
    }

    /**
     * 带来源卡片的页内播放：触摸版会从这张卡片的矩形展开到全屏。
     * src 为空（遥控器、外部跳转）时直接出现，不播展开动画。
     */
    public void playInline(List<Aweme> items, int index,
                           com.android.douyin.tv.ui.InlinePlayer.Pager pager, View src) {
        playInlineInternal(items, index, pager, src, false);
    }

    /** 关注页创作者侧栏点作品：保留顶部菜单叠在视频上，和点播页作者作品一致。 */
    public void playInlineFromCreator(List<Aweme> items, int index, View src) {
        playInlineInternal(items, index, null, src, true);
    }

    private void playInlineInternal(List<Aweme> items, int index,
                                    com.android.douyin.tv.ui.InlinePlayer.Pager pager, View src,
                                    boolean keepDock) {
        if (items == null || items.isEmpty()) return;
        ensureInlinePlayer();
        if (!isInlinePlaying()) {
            if (feed != null) feed.stop();
            if (pages[TAB_LIVE] instanceof LivePage) ((LivePage) pages[TAB_LIVE]).stopPlayback();
        }
        inlineKeepDock = keepDock;
        inlinePlayer.setPager(pager);
        inlinePlayer.expandFrom(src);
        inlinePlayer.play(items, index);
        if (dockHost != null) {
            if (keepDock) {
                dockHost.setVisibility(View.VISIBLE);
                updateDockAppearance(false);
                paintTabs();
            } else {
                dockHost.setVisibility(View.GONE);
            }
        }
    }

    /** 手机发来的投屏视频：和「历史」一样走页内播放层，侧栏/返回键都复用同一套逻辑。 */
    public void openSharedEntry(final Store.ShareEntry e) {
        if (e == null || e.awemeId == null || e.awemeId.isEmpty()) return;
        if (!resumed) {
            // 还在扫码页/作者页等其他界面时，先把主界面带回前台再播
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra("shareAwemeId", e.awemeId);
            startActivity(i);
            return;
        }
        openSharedById(e.awemeId);
    }

    /** 作者页等独立页面点直播头像：把主界面带回前台并直接进这个直播间。 */
    public static void openLive(Context c, LiveRoom room) {
        if (c == null) return;
        if (room == null) {
            Toast.makeText(c, "作者暂未开播", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(c, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra("liveRoom", room);
        c.startActivity(i);
    }

    /** 当前界面直接打开直播间；room 为空说明作者未开播。 */
    public void openLiveRoom(LiveRoom room) {
        if (room == null) {
            toast("作者暂未开播");
            return;
        }
        ShellPage p = pageFor(TAB_LIVE);
        if (p instanceof LivePage) ((LivePage) p).openRoom(room);
        selectTab(TAB_LIVE, true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        LiveRoom live = takeLiveRoom(intent);
        if (live != null) {
            openLiveRoom(live);
            return;
        }
        String id = intent == null ? null : intent.getStringExtra("shareAwemeId");
        if (id != null && !id.isEmpty()) openSharedById(id);
    }

    private static LiveRoom takeLiveRoom(Intent intent) {
        if (intent == null) return null;
        Object room = intent.getSerializableExtra("liveRoom");
        intent.removeExtra("liveRoom");
        return room instanceof LiveRoom ? (LiveRoom) room : null;
    }

    private void openSharedById(final String awemeId) {
        if (awemeId == null || awemeId.isEmpty()) return;
        Async.run(() -> {
            Aweme remote = null;
            try {
                remote = App.get().api().detail(awemeId);
            } catch (Exception ignored) {
            }
            if (remote != null && (remote.playable() || remote.images)) return remote;
            for (Aweme recent : App.get().store().recent()) {
                if (awemeId.equals(recent.id) && (recent.playable() || recent.images)) return recent;
            }
            return null;
        }, (a, error) -> {
            if (isFinishing() || isDestroyed()) return;
            if (a == null) {
                toast("视频暂时无法播放");
                return;
            }
            if (a.desc != null && !a.desc.isEmpty()) App.get().store().renameShare(a.id, a.desc);
            playInline(Collections.singletonList(a), 0, null, null);
        });
    }

    public boolean isInlinePlaying() {
        return inlinePlayer != null && inlinePlayer.isPlaying();
    }

    public void closeInlinePlayer() {
        if (!isInlinePlaying()) return;
        inlinePlayer.close();
    }

    private void ensureInlinePlayer() {
        if (inlinePlayer != null) return;
        inlinePlayer = new com.android.douyin.tv.ui.InlinePlayer(this, this);
        inlinePlayer.setListener(() -> {
            inlineKeepDock = false;
            if (selected == TAB_FOLLOW && pages[TAB_FOLLOW] instanceof FollowPage) {
                ((FollowPage) pages[TAB_FOLLOW]).restoreCreatorPanel();
            }
            if (dockHost != null) dockHost.setVisibility(View.VISIBLE);
            updateDockAppearance(false);
            paintTabs();
            if (selected == TAB_FEED && feed != null && !feed.items().isEmpty()) feed.play();
            else if (selected == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage) {
                ((LivePage) pages[TAB_LIVE]).onShow();
            }
            // 不调 pages[selected].onShow()：刚才是同一个页面，数据没变，没必要再拉一次资料
        });
        int insertAt = root.indexOfChild(dockHost);
        if (insertAt >= 0) root.addView(inlinePlayer, insertAt, match());
        else root.addView(inlinePlayer, match());
    }

    private void buildTopDock() {
        dockHost = new FrameLayout(this);
        dockHost.setClipChildren(false);
        root.addView(dockHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, TOP_BAR_H), Gravity.TOP));

        dockPillGroup = Ui.row(this);
        dockPillGroup.setGravity(Gravity.CENTER_VERTICAL);
        dockPillGroup.setClipChildren(false);
        final boolean touchUi = Ui.hasTouch(this);
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int index = i;
            FrameLayout tab = new FrameLayout(this);
            // 触摸版直接用手指点，不需要遥控器焦点，也就不该出现焦点胶囊
            tab.setFocusable(!touchUi);
            tab.setClickable(true);
            tab.setId(View.generateViewId());
            tab.setContentDescription(TAB_NAMES[i]);
            tab.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            com.android.douyin.tv.compat.Compat.noFocusHighlight(tab);
            Ui.padding(tab, 18, 0, 18, 0);

            TextView label = Ui.text(this, TAB_NAMES[i], 14.5f, Ui.TEXT_2, false);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            label.setShadowLayer(Ui.dp(this, 3), 0, Ui.dp(this, 1), 0x66000000);
            FrameLayout.LayoutParams lpLabel = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            tab.addView(label, lpLabel);

            View underline = new View(this);
            FrameLayout.LayoutParams lpLine = new FrameLayout.LayoutParams(
                    Ui.dp(this, 22), Ui.dp(this, 2.5f), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lpLine.bottomMargin = Ui.dp(this, 2);
            tab.addView(underline, lpLine);

            tabViews[i] = tab;
            tabLabels[i] = label;
            tabLines[i] = underline;
            tab.setOnFocusChangeListener((v, has) -> paintTabs());
            tab.setOnClickListener(v -> selectTab(index, true));
            dockPillGroup.addView(tab, Ui.margin(-2, Ui.dp(this, 36),
                    i == 0 ? 0 : Ui.dp(this, 10), 0, 0, 0));
        }
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        dockHost.addView(dockPillGroup, pillLp);

        dockDivider = new View(this);
        dockDivider.setBackgroundColor(Ui.SEPARATOR);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1)), Gravity.BOTTOM);
        dockHost.addView(dockDivider, dlp);

        for (int i = 0; i < tabViews.length; i++) {
            final int index = i;
            View tab = tabViews[i];
            tab.setNextFocusLeftId(tabViews[Math.max(0, i - 1)].getId());
            tab.setNextFocusRightId(tabViews[Math.min(tabViews.length - 1, i + 1)].getId());
            tab.setNextFocusUpId(tab.getId());
            tab.setOnKeyListener((v, key, event) -> {
                if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                        || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (event.getRepeatCount() == 0) tabConfirmDown = true;
                        return true;
                    }
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        boolean fire = tabConfirmDown && !event.isCanceled();
                        tabConfirmDown = false;
                        if (fire) selectTab(index, true);
                        return true;
                    }
                    return true;
                }
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    handler.removeCallbacks(startupDockAutoHide);
                    enterCurrentTab();
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
                    handler.removeCallbacks(startupDockAutoHide);
                    if (index > 0) focusNavTab(index - 1, true);
                    return true;
                }
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    handler.removeCallbacks(startupDockAutoHide);
                    if (index < tabViews.length - 1) focusNavTab(index + 1, true);
                    return true;
                }
                return false;
            });
        }
        dockHost.setVisibility(View.VISIBLE);
    }

    private void focusNavTab(int index, boolean switchContent) {
        if (index < 0 || index >= tabViews.length) return;
        dockOpen = true;
        dockPillGroup.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        FrameLayout tab = tabViews[index];
        if (!tab.requestFocus()) {
            tab.setFocusableInTouchMode(true);
            tab.requestFocus();
            tab.setFocusableInTouchMode(false);
        }
        if (switchContent) {
            selectTab(index, false);
        } else {
            paintTabs();
        }
        scheduleDockAutoHide();
    }

    private void updateDockAppearance() {
        updateDockAppearance(false);
    }

    private void updateDockAppearance(boolean animateVisibility) {
        if (dockHost == null) return;
        boolean streamTab = isStreamTab(selected);
        boolean inlineOverlay = inlineKeepDock && isInlinePlaying();
        // 「我的」页封面铺到屏幕顶端，顶部菜单透明叠在背景图上；页内播放保留菜单时也透明叠在视频上
        boolean clearTop = streamTab || selected == TAB_ME || inlineOverlay;
        applyDockLayout();
        if (root != null && root.getChildCount() > 0 && root.getChildAt(root.getChildCount() - 1) != dockHost) {
            dockHost.bringToFront();
        }
        if (clearTop) {
            // 顶部不再铺黑色渐变，标签文字靠自身投影压住画面
            dockHost.setBackground(null);
            dockPillGroup.setBackground(null);
            dockDivider.setVisibility(View.GONE);
        } else {
            dockHost.setBackgroundColor(Ui.BG);
            dockPillGroup.setBackground(null);
            dockDivider.setVisibility(View.VISIBLE);
        }
        dockPillGroup.setDescendantFocusability(dockOpen
                ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        FrameLayout.LayoutParams pp = (FrameLayout.LayoutParams) pageHost.getLayoutParams();
        int wantTop = (clearTop || selected == TAB_FOLLOW) ? 0 : Ui.dp(this, TOP_BAR_H);
        if (pp.topMargin != wantTop) {
            pp.topMargin = wantTop;
            pageHost.setLayoutParams(pp);
        }
        setStreamFocusBlocked(streamTab && dockOpen);
        updateDockVisibility(animateVisibility);
    }

    private void updateDockVisibility(boolean animate) {
        if (dockHost == null) return;
        boolean streamTab = isStreamTab(selected);
        // 视频流 tab 顶栏默认常驻；触摸版双指放大隐藏菜单时一起收起，单击/切视频后恢复
        final boolean show = !streamTab
                || (Ui.hasTouch(this) ? !touchChromeHidden : (dockOpen || streamChromeVisible));
        dockHost.animate().cancel();
        if (!animate) {
            dockHost.setAlpha(show ? 1f : 0f);
            dockHost.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            return;
        }
        if (show) {
            if (dockHost.getVisibility() != View.VISIBLE) {
                dockHost.setAlpha(0f);
                dockHost.setVisibility(View.VISIBLE);
            }
            dockHost.animate().alpha(1f).setDuration(160).setInterpolator(Ui.ease()).start();
        } else {
            if (dockHost.getVisibility() == View.VISIBLE) {
                dockHost.animate().alpha(0f).setDuration(180).setInterpolator(Ui.ease())
                        .withEndAction(() -> {
                            boolean stillHidden = (isStreamTab(selected))
                                    && !dockOpen && !streamChromeVisible;
                            if (stillHidden) dockHost.setVisibility(View.INVISIBLE);
                        }).start();
            } else {
                dockHost.setAlpha(0f);
                dockHost.setVisibility(View.INVISIBLE);
            }
        }
    }

    /** 触摸版视频流右侧面板展开时，顶栏收进左侧画面区；其他情况（切到我的/搜索等页面、面板收起）恢复全宽居中。 */
    private void applyDockLayout() {
        if (dockHost == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) dockHost.getLayoutParams();
        if (lp == null) return;
        boolean shrink = sidePanelOpen && Ui.hasTouch(this)
                && (isStreamTab(selected) || selected == TAB_FOLLOW);
        int wantW;
        int wantGravity;
        if (shrink) {
            int sw = getResources().getDisplayMetrics().widthPixels;
            wantW = Math.max(0, sw - com.android.douyin.tv.ui.VideoPage.sidePanelWidth(this));
            wantGravity = Gravity.TOP | Gravity.LEFT;
        } else {
            wantW = ViewGroup.LayoutParams.MATCH_PARENT;
            wantGravity = Gravity.TOP;
        }
        if (lp.width != wantW || lp.gravity != wantGravity) {
            lp.width = wantW;
            lp.gravity = wantGravity;
            dockHost.setLayoutParams(lp);
        }
    }

    @Override
    public void onSidePanelChanged(boolean open) {
        sidePanelOpen = open;
        applyDockLayout();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyDockLayout();
    }

    private void setStreamFocusBlocked(boolean blocked) {
        FeedView[] streams = {feed};
        for (FeedView f : streams) {
            if (f == null) continue;
            f.setFocusable(!blocked);
            f.setFocusableInTouchMode(!blocked);
            f.setDescendantFocusability(blocked
                    ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        }
        if (pageHost != null) {
            pageHost.setDescendantFocusability(blocked && selected == TAB_LIVE
                    ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
    }

    private void buildLoadingLayer() {
        loadingLayer = new FrameLayout(this);
        loadingLayer.setBackgroundColor(Ui.BG);
        LinearLayout center = Ui.column(this);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        loadingSpinner = new com.android.douyin.tv.ui.DouyinLoader(this);
        center.addView(loadingSpinner, Ui.lp(Ui.dp(this, 32), Ui.dp(this, 32)));
        loadingText = Ui.text(this, "", 13, Ui.TEXT_3, false);
        loadingText.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 12));
        loadingText.setVisibility(View.GONE);
        center.addView(loadingText, Ui.lp(-2, -2));
        retryBtn = Ui.action(this, "重新加载", IconView.REFRESH, false);
        retryBtn.setVisibility(View.GONE);
        retryBtn.setOnClickListener(v -> loadFeed());
        center.addView(retryBtn, Ui.lp(-2, Ui.dp(this, 44)));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.CENTER;
        loadingLayer.addView(center, cp);
        root.addView(loadingLayer, match());
    }

    private FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- tab state

    private void enterCurrentTab() {
        selectTab(selected, true);
    }

    private void selectTab(int index, boolean enterContent) {
        if (index < 0 || index >= TAB_NAMES.length) return;
        if (switchingTab) return;
        if (index != selected && isInlinePlaying()) {
            if (pages[TAB_FOLLOW] instanceof FollowPage) ((FollowPage) pages[TAB_FOLLOW]).clearCreatorRestore();
            closeInlinePlayer();
        }
        handler.removeCallbacks(startupDockAutoHide);
        switchingTab = true;
        touchChromeHidden = false;
        try {
            boolean changed = index != selected || (index != TAB_FEED && pages[index] == null);
            if (changed) {
                selected = index;
                streamChromeVisible = false;
                if (index == TAB_FEED) showFeed();
                else showPage(index);
                fadeInTabContent(index);
                // 游客可以随便逛：未登录不拦「我的」和「关注」，登录入口在页面里
            }
            dockOpen = !enterContent;
            if (index == TAB_FEED && !feed.items().isEmpty()) {
                feed.showChrome(enterContent);
            } else if (index == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage) {
                ((LivePage) pages[TAB_LIVE]).showInfo(enterContent);
            }
            updateDockAppearance(enterContent);
            paintTabs();
            if (enterContent) {
                if (index == TAB_FEED) {
                    if (retryBtn.isShown()) retryBtn.requestFocus();
                    else feed.requestFocus();
                } else {
                    final ShellPage page = pages[index];
                    if (page != null) page.post(() -> {
                        if (selected != index) return;
                        if (index == TAB_LIVE) {
                            page.focusFirst();
                            return;
                        }
                        View previous = contentFocus[index];
                        if (previous == null || !previous.isShown() || !isUnder(page, previous)
                                || !previous.requestFocus(View.FOCUS_DOWN))
                            page.focusFirst();
                    });
                }
            }
        } catch (Throwable t) {
            Diag.i("tab", "switch failed: " + t);
            toast("切换失败：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ("(" + t.getMessage() + ")")));
        } finally {
            switchingTab = false;
        }
    }

    /** 切 tab 的内容淡入：和页内播放层收起时的淡出同一时长、同一条曲线。 */
    private void fadeInTabContent(int index) {
        View target = index == TAB_FEED ? feed : pageHost;
        if (target == null) return;
        target.animate().cancel();
        target.setAlpha(0f);
        target.animate().alpha(1f).setDuration(150).setInterpolator(Ui.ease()).start();
    }

    private void showFeed() {
        streamChromeVisible = false;
        refreshFeedAccount();
        pageHost.setVisibility(View.GONE);
        for (int i = 0; i < pages.length; i++) {
            if (i != TAB_FEED && pages[i] != null) {
                pages[i].onHide();
                pages[i].setVisibility(View.GONE);
            }
        }
        feed.setVisibility(View.VISIBLE);
        loadingLayer.setVisibility(feed.items().isEmpty() ? View.VISIBLE : View.GONE);
        if (!feed.items().isEmpty()) feed.play();
    }

    /** 当前正在播的流（只有推荐流；关注页是页面型，点视频走页内播放）。 */
    private FeedView curFeed() {
        return feed;
    }

    private void showPage(int index) {
        streamChromeVisible = false;
        feed.stop();
        feed.setVisibility(View.GONE);
        loadingLayer.setVisibility(View.GONE);
        pageHost.setVisibility(View.VISIBLE);
        ShellPage page = pageFor(index);
        for (int i = 0; i < pages.length; i++) {
            if (i != TAB_FEED && pages[i] != null) {
                if (i != index) pages[i].onHide();
                pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
            }
        }
        page.onShow();
    }

    /** 原地重建界面并保持设置页焦点（例如改字号大小），避免 Activity recreate 黑屏闪烁。 */
    public void rebuildInPlace(final String focusKey) {
        if (root == null) {
            recreate();
            return;
        }
        final View oldRoot = root;
        final List<Aweme> savedFeed = new java.util.ArrayList<>(feed.items());
        oldRoot.animate().alpha(0f).setDuration(140).setInterpolator(Ui.ease()).withEndAction(() -> {
            Theme.applyWindow(this);
            for (int i = 0; i < pages.length; i++) {
                if (pages[i] != null) {
                    pages[i].onHide();
                    pages[i].onDestroy();
                }
                pages[i] = null;
                contentFocus[i] = null;
            }
            if (feed != null) feed.destroy();
            selected = TAB_FEED;
            buildRoot();
            if (!savedFeed.isEmpty()) {
                feed.showItems(savedFeed, 0);
                feed.stop();
                loadingLayer.setVisibility(View.GONE);
            }
            root.setAlpha(0f);
            selectTab(TAB_ME, true);
            if (pages[TAB_ME] instanceof MePage && focusKey != null) {
                ((MePage) pages[TAB_ME]).openSettingsTab(focusKey);
            }
            root.animate().alpha(1f).setDuration(200).setInterpolator(Ui.ease()).start();
        }).start();
    }

    private ShellPage pageFor(int index) {
        if (pages[index] != null) return pages[index];
        ShellHost host = shellHost();
        switch (index) {
            case TAB_LIVE: pages[index] = new LivePage(this, host); break;
            case TAB_FOLLOW: pages[index] = new FollowPage(this, host); break;
            case TAB_SEARCH: pages[index] = new SearchPage(this, host); break;
            case TAB_ME: pages[index] = new MePage(this, host); break;
            default: return null;
        }
        pages[index].setVisibility(View.GONE);
        pageHost.addView(pages[index], match());
        return pages[index];
    }

    /**
     * 预热「我的」：只在首屏拉到数据之后才排，且再等 3 秒。
     * 冷启动那一瞬间只该有一个请求（推荐流），同时打三路最容易吃风控；
     * 3 秒后首屏基本已经出画、预载也起跑了，这时候补「我的」不撞车。
     * 真在 3 秒内切过去也不怕，MePage.onShow 自己会加载。
     */
    private void preloadOtherTabs() {
        if (otherTabsPreloaded) return;
        otherTabsPreloaded = true;
        // 只预热「我的」：直播页要拉一次房间列表，切过去再拉就够，启动阶段少一批请求
        handler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                ShellPage p = pageFor(TAB_ME);
                if (p != null) p.preload();
            } catch (Throwable t) {
                toast("预加载失败：" + t);
            }
        }, 3000L);
    }

    private void paintTabs() {
        boolean overVideo = isStreamTab(selected) || (inlineKeepDock && isInlinePlaying());
        int accent = overVideo ? 0xCCFFFFFF : Ui.ACCENT_TEXT;
        int onPill = overVideo ? 0xFF000000 : Ui.ON_FOCUS;
        // 焦点在标签间移动很频繁：每个标签的胶囊背景只建一次（不复用同一实例，避免 setBackground 改回调）
        if (tabPillNormal == null) {
            tabPillNormal = new android.graphics.drawable.GradientDrawable[TAB_NAMES.length];
            tabPillOver = new android.graphics.drawable.GradientDrawable[TAB_NAMES.length];
        }
        boolean clearDock = overVideo || selected == TAB_ME;
        final boolean touchUi = Ui.hasTouch(this);
        for (int i = 0; i < tabViews.length; i++) {
            FrameLayout tab = tabViews[i];
            if (tabPillNormal[i] == null) tabPillNormal[i] = Ui.pill(this, Ui.FOCUS_FILL);
            if (tabPillOver[i] == null) tabPillOver[i] = Ui.pill(this, 0xFFFFFFFF);
            android.graphics.drawable.GradientDrawable pill = overVideo ? tabPillOver[i] : tabPillNormal[i];
            boolean focused = dockOpen && !touchUi && tab.hasFocus();
            boolean active = selected == i;
            tab.setScaleX(1f);
            tab.setScaleY(1f);
            if (focused) {
                tab.setBackground(pill);
                tabLabels[i].setTextColor(onPill);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                tabLabels[i].setShadowLayer(0f, 0f, 0f, 0);
                tabLines[i].setVisibility(View.INVISIBLE);
            } else {
                tab.setBackground(null);
                int fg = active ? accent : (overVideo ? 0x80F5F7F6 : Ui.TEXT_3);
                tabLabels[i].setTextColor(fg);
                tabLabels[i].setTypeface(Typeface.defaultFromStyle(
                        active ? Typeface.BOLD : Typeface.NORMAL));
                if (clearDock) tabLabels[i].setShadowLayer(Ui.dp(this, 3), 0, Ui.dp(this, 1), 0x66000000);
                else tabLabels[i].setShadowLayer(0f, 0f, 0f, 0);
                tabLines[i].setBackgroundColor(accent);
                tabLines[i].setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            }
        }
    }

    // ---------------------------------------------------------------- feed loading

    private final Runnable feedTopUp = this::loadFeed;
    private final Runnable feedWatchdog = new Runnable() {
        @Override public void run() {
            if (!feedLoading) return;
            feedLoading = false;
            Diag.w("feed", "watchdog fired size=" + feed.items().size());
            if (feed.items().isEmpty()) showFeedLoadError();
        }
    };

    private void loadFeed() {
        if (feedLoading || isFinishing() || isDestroyed()) return;
        handler.removeCallbacks(feedTopUp);
        feedLoading = true;
        final int request = ++feedRequestVersion;
        final int session = feedAccountSession;
        final boolean firstPage = feed.items().isEmpty();
        Store store = App.get().store();
        DouyinApi api = App.get().api();
        Set<String> excludeIds = store.seenFeedIds();
        excludeIds.addAll(feed.sessionItemIds());
        Diag.i("feed", "load start signedIn=" + (session != 0) + " first=" + firstPage
                + " size=" + feed.items().size());
        if (firstPage && selected == TAB_FEED) {
            loadingLayer.setVisibility(View.VISIBLE);
            loadingText.setText("");
            loadingText.setVisibility(View.GONE);
            retryBtn.setVisibility(View.GONE);
            loadingSpinner.setVisibility(View.VISIBLE);
        }
        // 兜底：请求挂起超过 35 秒时解除加载态，避免一直转圈。
        handler.removeCallbacks(feedWatchdog);
        handler.postDelayed(feedWatchdog, 35000);
        Async.run(() -> api.feed(10, excludeIds, firstPage, store::nextFeedRefreshIndex), (list, error) -> {
            if (request != feedRequestVersion) return;
            handler.removeCallbacks(feedWatchdog);
            lastFeedError = error == null
                    ? ((list == null || list.isEmpty()) ? "接口返回空数据（未报错，可能被风控）" : "")
                    : error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : (": " + error.getMessage()));
            Diag.i("feed", "load done count=" + (list == null ? -1 : list.size())
                    + " error=" + (error == null ? "none" : error.getClass().getSimpleName()));
            if (isFinishing() || isDestroyed()) return;
            if (session != api.loginSessionVersion()) {
                feedLoading = false;
                refreshFeedAccount();
                loadFeed();
                return;
            }
            int previousSize = feed.items().size();
            feedLoading = true;
            try {
                feed.addItems(list);
            } finally {
                feedLoading = false;
            }
            syncFeedHistory(api, store, session);
            int size = feed.items().size();
            boolean grew = size > previousSize;
            if (grew) feedNoGrowthRetries = 0;
            if (grew && firstPage) {
                Ui.fadeOut(loadingLayer, 220);
                preloadOtherTabs();
                if (selected == TAB_FEED) {
                    if (dockOpen) {
                        feed.showChrome(false);
                        focusNavTab(TAB_FEED, false);
                        handler.removeCallbacks(startupDockAutoHide);
                        handler.postDelayed(startupDockAutoHide, 4500L);
                    } else {
                        if (!isUnder(dockHost, getCurrentFocus())) feed.requestFocus();
                        feed.showChrome(true);
                    }
                }
            } else if (size == 0) {
                showFeedLoadError();
            } else if (firstPage) {
                loadingLayer.setVisibility(View.GONE);
            }
            if (size <= 5 && list != null && !list.isEmpty() && (grew || feedNoGrowthRetries < 2)) {
                if (!grew) feedNoGrowthRetries++;
                // 补量别贴着上一次请求打（连发容易触发风控），隔 1.5 秒再补
                handler.postDelayed(feedTopUp, 1500);
            }
        });
    }

    /** 手机页顶部状态：{账号, 标题, 副标题, 当前 tab, 是否在播}；读的都是现有字段，不发请求。 */
    private String[] lanStatusFields() {
        try {
            String account = App.get().store().lastAccountName();
            FeedView f = selected == TAB_FEED ? feed : null;
            Aweme cur = f == null ? null : f.current();
            String title = "";
            String sub;
            if (cur != null) {
                title = cur.desc == null ? "" : cur.desc.trim();
                if (title.length() > 40) title = title.substring(0, 40) + "…";
                sub = "@" + (cur.authorName == null || cur.authorName.isEmpty() ? "抖音用户" : cur.authorName);
            } else {
                sub = "当前在「" + (selected >= 0 && selected < TAB_NAMES.length ? TAB_NAMES[selected] : "") + "」";
            }
            return new String[]{account == null ? "" : account, title, sub,
                    String.valueOf(selected), cur != null ? "1" : "0"};
        } catch (Throwable e) {
            return new String[]{"", "", "", "-1", "0"};
        }
    }

    /** 手机遥控：HTTP 线程进来，只判键，实际动作一律转主线程（不碰电视版行为）。 */
    private boolean handleRemote(String key) {
        if (key == null || key.isEmpty()) return false;
        final String k = key;
        runOnUiThread(() -> doRemote(k));
        return true;
    }

    private void doRemote(String key) {
        if (key.startsWith("tab") && key.length() > 3) {
            int i = key.charAt(3) - '0';
            if (i >= 0 && i < TAB_NAMES.length) selectTab(i, true);
            return;
        }
        FeedView f = selected == TAB_FEED ? feed : null;
        if ("back".equals(key)) {
            // 投屏二维码页盖在主界面上时，手机按返回应该是关掉它
            if (ShareActivity.closeIfShowing()) return;
            handleBack();
            return;
        }
        if (selected == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage
                && ((LivePage) pages[TAB_LIVE]).handleRemoteAction(key)) {
            return;
        }
        if (f != null) f.remote(key);
    }

    private void showFeedLoadError() {
        String msg = "推荐暂时无法加载";
        if (lastFeedError != null && lastFeedError.length() > 0) {
            // DNS 解析失败是最常见的“打不开”：直接把该查什么写清楚
            msg = msg + "\n" + (lastFeedError.startsWith("UnknownHostException")
                    ? "域名解析失败：电视的网络或 DNS 有问题，换个网络或把 DNS 设成 223.5.5.5 后重试"
                    : lastFeedError);
        }
        loadingText.setText(msg);
        loadingText.setVisibility(View.VISIBLE);
        retryBtn.setVisibility(View.VISIBLE);
        loadingSpinner.setVisibility(View.GONE);
        if (selected == TAB_FEED && !tabViews[TAB_FEED].hasFocus()) retryBtn.requestFocus();
    }

    /** 登录会话内同步一次云端历史 id 到本地已看集合：手机/平板看过的，本机也不再推（跨端去重）。 */
    private static void syncFeedHistory(DouyinApi api, Store store, int session) {
        if (session == 0 || feedHistorySyncedSession == session) return;
        feedHistorySyncedSession = session;
        Async.run(() -> {
            if (api.loginSessionVersion() != session) return null;
            // 4 页 ≈ 120 条：够覆盖跨端近期观看，又不至于一开机连打一长串接口
            Set<String> ids = api.historyIds(4);
            if (api.loginSessionVersion() == session && !ids.isEmpty()) store.markFeedSeen(ids);
            return null;
        }, null);
    }

    // ---------------------------------------------------------------- host

    private ShellHost shellHost() {
        return new ShellHost() {
            @Override public void toast(String msg) { MainActivity.this.toast(msg); }

            @Override public void openLogin() {
                MainActivity.this.openLogin();
            }

            @Override public void openRelay() {
                startActivity(new Intent(MainActivity.this, ShareActivity.class));
            }

            @Override public void openLive(LiveRoom room) {
                openLiveRoom(room);
            }

            @Override public void refreshDanmakuSettings() {
                feed.refreshDanmakuSettings();
                if (pages[TAB_LIVE] instanceof LivePage) {
                    ((LivePage) pages[TAB_LIVE]).refreshDanmakuSettings();
                }
            }

            @Override public void refreshPlaybackSettings() {
                feed.refreshPlaybackSettings();
            }

            @Override public void applyQualitySetting() {
                feed.applyQualitySetting();
            }

            @Override public void refreshFeedSources() {
                MainActivity.this.onRefreshFeedSources();
            }

            @Override public void onTabStep(int dir) {
                MainActivity.this.onTabStep(dir);
            }

            @Override public boolean isFullscreen() {
                return true;
            }

            @Override public void onToggleFullscreen() {
            }

            @Override public void onChromeVisibilityChanged(boolean visible) {
                MainActivity.this.onChromeVisibilityChanged(visible);
            }
            @Override public void onSidePanelChanged(boolean open) {
                MainActivity.this.onSidePanelChanged(open);
            }
        };
    }

    @Override
    public void onOpenProfile(Aweme a) {
        if (a == null || a.authorSecUid == null || a.authorSecUid.isEmpty()) {
            toast("作者信息缺失");
            return;
        }
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra("secUid", a.authorSecUid);
        i.putExtra("name", a.authorName);
        startActivity(i);
    }

    @Override
    public void onShare(Aweme a) {
        if (a == null) return;
        com.android.douyin.tv.ui.widget.ShareDialog.show(this, a);
    }

    @Override
    public void onLoginRequired() {
        toast("点赞需要先扫码登录");
        openLogin();
    }

    @Override
    public void onNearEnd() {
        // 页内播放是独立的一串作品，不要顺手往推荐流里补数据
        if (isInlinePlaying()) return;
        loadFeed();
    }

    @Override
    public void onProgressSave(Aweme a, long positionMs) {
        if (a != null) App.get().store().addRecent(a);
    }

    @Override
    public void onRefreshFeedSources() {
        // 开关一变，流的构成就不同了：清空重拉，别让旧列表里的图文残留
        feed.clearItems();
        feedRequestVersion++;
        loadFeed();
        if (pages[TAB_FOLLOW] instanceof FollowPage) {
            ((FollowPage) pages[TAB_FOLLOW]).onRefreshFeedSources();
        }
    }

    @Override
    public void onTabStep(int dir) {
        if (dir < 0) openNavigation();
    }

    @Override
    public boolean supportsFullscreen() {
        return false;
    }

    @Override
    public boolean isFullscreen() {
        return true;
    }

    @Override
    public void onToggleFullscreen() {
    }

    @Override
    public void onPlaybackError(Aweme a) {
    }

    @Override
    public void onChromeVisibilityChanged(boolean visible) {
        if (Ui.hasTouch(this) && isStreamTab(selected)) {
            if (touchChromeHidden == !visible) return;
            touchChromeHidden = !visible;
            updateDockVisibility(true);
            return;
        }
        if (!visible && dockOpen && (isStreamTab(selected))) {
            View cur = getCurrentFocus();
            if (cur == null || !isUnder(dockHost, cur)) {
                handler.removeCallbacks(startupDockAutoHide);
                dockOpen = false;
                streamChromeVisible = false;
                updateDockAppearance(true);
                paintTabs();
                return;
            }
        }
        if (streamChromeVisible == visible) return;
        streamChromeVisible = visible;
        updateDockVisibility(true);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent ev) {
        return super.dispatchGenericMotionEvent(ev);
    }

    private void openNavigation() {
        dockOpen = true;
        if (selected == TAB_FEED && feed != null && !feed.items().isEmpty()) {
            feed.showChrome(false);
        } else if (selected == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage) {
            ((LivePage) pages[TAB_LIVE]).showInfo(false);
        }
        updateDockAppearance(true);
        focusNavTab(selected, false);
    }

    // ---------------------------------------------------------------- back

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        FeedView active = curFeed();
        if ((key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE
                || key == KeyEvent.KEYCODE_BUTTON_B) && active != null && !active.menuOpen()) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) backDown = true;
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean fire = backDown && !event.isCanceled();
                backDown = false;
                if (fire) handleBack();
                return true;
            }
            return true;
        }
        View focus = getCurrentFocus();
        if (dockOpen && (focus == null || !isUnder(dockHost, focus))) {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_NUMPAD_ENTER || key == KeyEvent.KEYCODE_DPAD_DOWN)) {
                if (event.getRepeatCount() == 0) selectTab(selected, true);
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                focusNavTab(selected, false);
                return true;
            }
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP && focus != null && isUnder(pageHost, focus)
                && selected != TAB_LIVE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (pages[selected] != null && pages[selected].dispatchKeyEvent(event)) return true;
                View next = FocusFinder.getInstance().findNextFocus(pageHost, focus, View.FOCUS_UP);
                if (next != null && isUnder(pageHost, next)) {
                    next.requestFocus(View.FOCUS_UP);
                } else {
                    openNavigation();
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private long lastBackAt = 0L;
    private boolean resumed;

    private void handleBack() {
        // 页内播放层开着：返回先退出侧栏/子列表，最后才关这一层
        if (isInlinePlaying()) {
            inlinePlayer.handleBack();
            lastBackAt = 0L;
            return;
        }
        // 评论面板开着时，返回先关面板（二级回复先退回一级列表）
        FeedView cur = curFeed();
        if (cur != null && cur.hasOpenComments()) {
            cur.backComments();
            lastBackAt = 0L;
            return;
        }
        // 合集 / 作者作品这类子列表，返回先退回上一层列表
        if (cur != null && cur.hasSubList()) {
            cur.popSubList();
            lastBackAt = 0L;
            return;
        }
        View focus = getCurrentFocus();
        boolean inBar = dockOpen || (focus != null && isUnder(dockHost, focus));
        if (!inBar) {
            if (selected != TAB_FEED && pages[selected] != null) {
                if (pages[selected].onBack()) {
                    lastBackAt = 0L;
                    return;
                }
            }
            openNavigation();
            lastBackAt = 0L;
            return;
        }
        // 连按两次返回才退出，避免误触
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastBackAt < 2200L) {
            lastBackAt = 0L;
            finish();
            return;
        }
        lastBackAt = now;
        toast("再按一次返回退出");
    }

    private static boolean isUnder(ViewGroup parent, View child) {
        View v = child;
        while (v != null) {
            if (v == parent) return true;
            if (!(v.getParent() instanceof View)) return false;
            v = (View) v.getParent();
        }
        return false;
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN && resultCode == RESULT_OK && App.get().api().loggedIn()) {
            toast("登录成功");
            refreshFeedAccount();
            if (feed.items().isEmpty()) {
                loadFeed();
            }
            if (selected == TAB_FEED) feed.requestFocus();
            else if (pages[selected] != null) pages[selected].onShow();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        backDown = false;
        if (isFinishing()) return;
        refreshFeedAccount();
        if (isInlinePlaying()) {
            // 页内播放层还在：只把那一路播放恢复起来，别再去刷新底下的页面
            inlinePlayer.resume();
            return;
        }
        if (selected == TAB_FEED) {
            feed.refreshDanmakuSettings();
            if (!feed.items().isEmpty() && loadingLayer.getVisibility() != View.VISIBLE) feed.play();
            if (!dockOpen && !isUnder(dockHost, getCurrentFocus())) feed.requestFocus();
        } else if (pages[selected] != null) {
            pages[selected].onShow();
        }
    }

    private void refreshFeedAccount() {
        int session = App.get().api().loginSessionVersion();
        if (session == feedAccountSession) return;
        feedAccountSession = session;
        feedNoGrowthRetries = 0;
        feed.clearItems();
        loadFeed();
        // 关注页跟账号绑定：换号/退出后下次进入重新拉
        if (pages[TAB_FOLLOW] instanceof FollowPage) {
            ((FollowPage) pages[TAB_FOLLOW]).onRefreshFeedSources();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        backDown = false;
        if (!App.get().store().backgroundPlay()) {
            if (isInlinePlaying()) inlinePlayer.pause();
            if (selected == TAB_FEED && feed != null) feed.stop();
            if (selected == TAB_LIVE && pages[TAB_LIVE] instanceof LivePage) {
                ((LivePage) pages[TAB_LIVE]).stopPlayback();
            }
        }
        if (!isStreamTab(selected) && pages[selected] != null) pages[selected].onHide();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 中转服务是单例，别让它一直攥着这个 Activity
        ShareHub hub = ShareHub.get();
        if (hub != null) {
            hub.setStatusListener(null);
            hub.setRemoteListener(null);
            hub.setSendListener(null);
        }
        handler.removeCallbacksAndMessages(null);
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) {
                pages[i].onDestroy();
                pages[i] = null;
            }
        }
        if (feed != null) feed.destroy();
        if (inlinePlayer != null) {
            inlinePlayer.release();
            inlinePlayer = null;
        }
    }

    private void openLogin() {
        startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN);
    }

    private void toast(String msg) {
        if (root != null) Ui.notice(root, msg);
        else Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
