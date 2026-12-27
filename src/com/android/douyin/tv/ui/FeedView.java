package com.android.douyin.tv.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.TopBack;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.VideoCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 全屏推荐流。长按左右方向键快退或快进，短按左右移动焦点，上下切换视频。
 * 单击 OK 播放/暂停，双击 OK 点赞，长按 OK 打开操作面板。鼠标点击全部可用。
 */
public class FeedView extends FrameLayout {
    public interface Host {
        void onOpenProfile(Aweme a);
        void onShare(Aweme a);
        void onLoginRequired();
        void onNearEnd();
        void onProgressSave(Aweme a, long positionMs);
        void onTabStep(int dir);
        boolean supportsFullscreen();
        boolean isFullscreen();
        void onToggleFullscreen();
        void onPlaybackError(Aweme a);
        default void onChromeVisibilityChanged(boolean visible) {}
        /** 设置卡片里改了「播放流显示图文」：宿主把已拉的列表作废重拉。 */
        default void onRefreshFeedSources() {}
        /** 触屏版右侧面板（评论/创作者）开合：宿主把顶部菜单也收进左侧。 */
        default void onSidePanelChanged(boolean open) {}
    }

    private final List<Aweme> items = new ArrayList<>();
    private final Set<String> sessionIds = new HashSet<>();
    private boolean dedupWithStore;
    private boolean preloadEnabled = true;
    private String lastWatchedId;
    private boolean lastWatchedFinished;
    private final VideoPage[] pages = new VideoPage[2];
    private final int[] slotIndex = {-1, -1};
    private final Set<String> pendingLikes = new HashSet<>();
    private android.animation.ValueAnimator slideAnimator;
    private int switchToken;
    private int curSlot = 0;
    private int index = -1;
    private boolean transitioning;
    private boolean playbackEnabled = true;
    private int waitingForNext = -1;
    private Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingPreload;

    private boolean longMenuOpened;
    private long lastTapAt;
    private float downX, downY;
    private boolean tapCandidate;

    /** 快到头时的续页请求：页内播放层（搜索这类可分页的列表）用它，其余走 Host。 */
    public interface NearEndListener {
        void onNearEnd();
    }

    private NearEndListener nearEndListener;

    public void setNearEndListener(NearEndListener l) {
        nearEndListener = l;
    }

    private void notifyNearEnd() {
        if (nearEndListener != null) nearEndListener.onNearEnd();
        else if (host != null) host.onNearEnd();
    }

    private FrameLayout menu;
    private Aweme menuAweme;
    private boolean resumeAfterPanel;

    /** 子列表（合集/作者作品）返回栈：进入下一层时把当前列表与位置压进去。 */
    private final List<List<Aweme>> subLists = new ArrayList<>();
    private final List<Boolean> subReopenCreator = new ArrayList<>();
    private final List<Integer> subIndexes = new ArrayList<>();
    private final List<String> subTitles = new ArrayList<>();
    private FrameLayout subBackButton;
    private TextView subTitleView;
    /** 控制层当前是否可见：左上角返回跟着它走。 */
    private boolean subChromeVisible;

    private static final long LONG_PRESS_SEEK_MS = 400L;
    /**
     * 等当前视频真正出帧并稳定后再预载，避免起播阶段抢解码器/带宽。
     * 低端机（老盒子）起播那几秒 CPU 和网络都很紧，再往后压一点。
     */
    private static long preloadDelayMs() {
        return Ui.lowEnd() ? 1800L : 900L;
    }

    /**
     * 当前视频缓冲余量低于这个毫秒数就先不做下一条的预载，避免起播抢带宽。
     * 低端机上余量要求更厚：它那一路下载慢，垫 1MB 就能把正在播的那条拖到缓冲。
     */
    private static long preloadHeadroomMs() {
        return Ui.lowEnd() ? 3000L : 2000L;
    }

    /** 低于这个余量连最小一份都不垫了，先保当前这条。 */
    private static final long PRELOAD_MIN_SAFE_MS = 1200L;

    private int arrowDir;
    private boolean arrowTracking;
    private boolean arrowLongPressed;
    private boolean arrowHeld;
    private TextView seekHud;
    private TextView speedHud;
    private int consecutiveErrors;
    private Runnable pendingErrorSkip;
    private final Runnable longPressSeek = this::beginLongSeek;
    private final Runnable dismissSeek = this::hideSeekHud;
    private final Runnable seekTick = new Runnable() {
        @Override public void run() {
            if (arrowHeld) {
                stepSeek();
                handler.postDelayed(this, 380);
            }
        }
    };

    private final Runnable togglePlayPause = new Runnable() {
        @Override public void run() {
            if (overlayOpen()) return;
            VideoPage p = pages[curSlot];
            if (p == null) return;
            if (p.wantsPlayback() && waitingForNext < 0) {
                p.pause();
            } else {
                p.play();
            }
        }
    };

    private final Runnable tapToggle = new Runnable() {
        @Override public void run() {
            if (overlayOpen()) return;
            VideoPage p = pages[curSlot];
            if (p == null) return;
            // 触摸屏单击 = 暂停/继续（同时把控制层带出来），双击才是点赞
            p.togglePlayPauseAndReveal();
        }
    };

    public FeedView(Context c) {
        super(c);
        subChromeVisible = Ui.hasTouch(c);
        setClipChildren(true);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(Color.BLACK);
        for (int i = 0; i < 2; i++) {
            pages[i] = new VideoPage(c);
            pages[i].setVisibility(GONE);
            // 新建页面就按当前设置把控制层状态摆好（播放条常驻/不显示在这里生效）
            pages[i].applyChromeSettings();
            final VideoPage page = pages[i];
            page.setActions(new VideoPage.Actions() {
                @Override public void onLike() { toggleInteraction(false); }
                @Override public void onCollect() { toggleInteraction(true); }
                @Override public void onShare() { shareCurrent(); }
                @Override public void onControls() { openMenu(); }
                @Override public void onPlaybackSettings() {
                    if (current() == null || overlayOpen()) return;
                    openSettingsCard();
                }
                @Override public void onDanmakuSettings() {
                    if (current() == null || overlayOpen()) return;
                    PlayerOverlays.openDanmakuSettings((android.app.Activity) getContext(),
                            null, FeedView.this::refreshDanmakuSettings, FeedView.this::requestFocus);
                }
                @Override public void onSeek(int seconds) {
                    page.seekBy(seconds * 1000L);
                    page.showChrome();
                }
                @Override public void onPlayPause() { togglePlayPause.run(); }
                @Override public void onRotate() {
                    VideoPage cur = pages[curSlot];
                    if (cur == null) return;
                    int deg = cur.rotateNext();
                    cur.showChrome();
                    flash(deg == 0 ? "画面已恢复默认方向" : "画面已旋转 " + deg + "°");
                }
                @Override public void onProfile() {
                    Aweme a = current();
                    if (a != null && host != null) host.onOpenProfile(a);
                }
                @Override public void onToggleFullscreen() {
                    if (host != null) host.onToggleFullscreen();
                }
                @Override public void onExitToNavigation() {
                    if (host != null) host.onTabStep(-1);
                }
                @Override public void onPlaybackError(Aweme a) {
                    handlePlaybackError(a);
                }
                @Override public void onVideoPlaying() {
                    if (pages[curSlot] != page || !playbackEnabled) return;
                    Aweme cur = current();
                    if (cur != null) App.get().store().markFeedSeen(cur.id);
                    consecutiveErrors = 0;
                    cancelErrorSkip();
                    schedulePreloadAround(index);
                }
                @Override public void onChromeHidden() {
                    if (!overlayOpen()) requestFocus();
                }
                @Override public void onChromeVisibilityChanged(boolean visible) {
                    setSubListChromeVisible(visible);
                    if (host != null) host.onChromeVisibilityChanged(visible);
                }
                @Override public void onSidePanelChanged(boolean open) {
                    if (host != null) host.onSidePanelChanged(open);
                }
                @Override public void onCreatorPostPicked(java.util.List<Aweme> posts, int index, android.view.View src) {
                    if (posts == null || posts.isEmpty()) return;
                    Aweme a = current();
                    String title = a == null || a.authorName == null ? "" : a.authorName.trim();
                    pushSubList(posts, index, title.isEmpty() ? "作品" : title + "的作品", src, true);
                }
                @Override public void onMixEpisodePicked(java.util.List<Aweme> episodes, int index, String mixName, android.view.View src) {
                    pushSubList(episodes, index, mixName == null || mixName.trim().isEmpty() ? "合集" : mixName.trim(), src);
                }
            });
            page.setOnEnded(() -> {
                if (pages[curSlot] != page || !playbackEnabled) return;
                waitingForNext = index;
                if (!advanceWhenReady()) notifyNearEnd();
            });
            addView(pages[i], new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        pages[0].setVisibility(VISIBLE);

        setOnTouchListener(new OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                return handleTouch(e);
            }
        });
    }

    private void cancelPendingPreload() {
        if (pendingPreload != null) {
            handler.removeCallbacks(pendingPreload);
            pendingPreload = null;
        }
    }

    private void schedulePreloadAround(final int at) {
        cancelPendingPreload();
        if (!preloadEnabled || at < 0 || items.isEmpty() || !playbackEnabled) return;
        pendingPreload = () -> {
            pendingPreload = null;
            if (!isAttachedToWindow() || !playbackEnabled || transitioning || index != at) return;
            VideoPage cur = pages[curSlot];
            if (cur == null || !cur.hasRenderedFrame()) return;
            preloadAround(at);
        };
        handler.postDelayed(pendingPreload, preloadDelayMs());
    }

    private void preloadAround(int at) {
        if (!preloadEnabled || at < 0 || items.isEmpty() || !playbackEnabled) return;
        VideoPage cur = pages[curSlot];
        if (cur == null || !cur.hasRenderedFrame()) return;
        // 门限只有一道：当前这条自己都要见底了，封面和片段一律先不取
        long ahead = cur.bufferedAheadMs();
        if (ahead < PRELOAD_MIN_SAFE_MS) {
            schedulePreloadAround(at);
            return;
        }
        // 预取下一条的原始封面（切集垫底图），避免切过去才临时下载
        if (at + 1 < items.size()) {
            Aweme a = items.get(at + 1);
            String poster = a == null ? null
                    : (a.originCover != null && !a.originCover.isEmpty() ? a.originCover : a.cover);
            if (poster != null && !poster.isEmpty()) com.android.douyin.tv.util.Images.preload(poster, 1280);
        }
        if (!App.get().store().preload() || at + 1 >= items.size()) return;
        Aweme next = items.get(at + 1);
        if (next.images && !next.imageUrls.isEmpty()) {
            // 图文不占播放带宽，只预取第一张图，切过去不用等
            com.android.douyin.tv.util.Images.preload(next.imageUrls.get(0), 1600);
            return;
        }
        if (ahead < preloadHeadroomMs()) {
            // 缓冲不算厚：只给下一条垫最小一份（低端 512KB / 正常 1MB）。
            // 以前这里是直接不垫，结果切过去从零开始拉，看着比现在更慢。
            VideoCache.preloadUpcomingBrief(getContext(), next);
            return;
        }
        // 下一条按 3MB 足量垫，再下一条只垫 1MB（连滑两下时也不至于空等）；
        // standby 解码器已经在替下一条缓冲时就不再对它发一路同源请求。
        if (VideoPage.canUseStandbyDecoder()) {
            VideoCache.preloadUpcoming(getContext(), null,
                    at + 2 < items.size() ? items.get(at + 2) : null);
        } else {
            VideoCache.preloadUpcoming(getContext(), next,
                    at + 2 < items.size() ? items.get(at + 2) : null);
        }
    }

    public void setHost(Host h) {
        host = h;
        boolean canFull = h != null && h.supportsFullscreen();
        boolean full = canFull && h.isFullscreen();
        for (VideoPage p : pages) {
            p.setFullscreenSupported(canFull);
            p.setFullscreen(full);
        }
    }

    public void setFullscreen(boolean full) {
        for (VideoPage p : pages) p.setFullscreen(full);
        if (full && pages[curSlot] != null) pages[curSlot].hideChromeImmediately(false);
    }

    public List<Aweme> items() {
        return items;
    }

    public void setFilterSeenFromStore(boolean enabled) {
        dedupWithStore = enabled;
    }

    /**
     * 关掉预载：关注流按需拉，不替用户提前吃带宽。
     * 只是不发预载请求，当前这条该缓冲的还是照常缓冲。
     */
    public Set<String> sessionItemIds() {
        return new HashSet<>(sessionIds);
    }

    public Aweme current() {
        return index >= 0 && index < items.size() ? items.get(index) : null;
    }

    public boolean menuOpen() {
        return menu != null;
    }

    public boolean dismissChromeIfOpen() {
        return dismissChromeIfOpen(true);
    }

    public boolean dismissChromeIfOpen(boolean restoreFocus) {
        if (menu != null) {
            closeMenu(true);
            return true;
        }
        // 触摸版控制层常显、也不会真正隐藏，这里不能再吞掉返回键
        if (Ui.hasTouch(getContext())) return false;
        VideoPage curPage = pages[curSlot];
        if (curPage != null && curPage.isChromeVisible()) {
            curPage.hideChromeImmediately(restoreFocus);
            if (restoreFocus) requestFocus();
            return true;
        }
        return false;
    }

    public void showChrome(boolean autoHide) {
        VideoPage curPage = pages[curSlot];
        if (curPage != null && current() != null) {
            curPage.showChrome(autoHide);
        }
    }

    private boolean overlayOpen() {
        return menu != null;
    }

    // ------------------------------------------------------------ keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (overlayOpen()) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
                    || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    closeMenu(true);
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        VideoPage curPage = pages[curSlot];
        int key = event.getKeyCode();
        // 评论面板打开时，按键全部交给面板内部处理，只接管返回键
        if (curPage != null && curPage.isCommentsOpen()) {
            if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    curPage.closeComments();
                }
                return true;
            }
            if (curPage.handleCommentKey(event)) return true;
            return super.dispatchKeyEvent(event);
        }
        if (curPage != null && curPage.isMixOpen()) {
            if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) curPage.closeMixPanel();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return handleHorizontalKey(event, curPage, key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
        }
        if (curPage != null && curPage.isChromeVisible()) {
            cancelPendingControls();
            if (curPage.handleChromeKey(event)) return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (event.getRepeatCount() == 0) {
                        if (index <= 0 && host != null) host.onTabStep(-1);
                        else navigate(index - 1, -1);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (event.getRepeatCount() == 0) navigate(index + 1, 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (event.getRepeatCount() >= 1 && !longMenuOpened) {
                        longMenuOpened = true;
                        openMenu();
                    }
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    if (event.getRepeatCount() == 0 && curPage != null) {
                        curPage.revealControls();
                    }
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    togglePlayPause.run();
                    return true;
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                    || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (!event.isCanceled() && !longMenuOpened && curPage != null) {
                    // 短按确认键：弹控制层 + 立刻暂停/继续，一次按键两步都到位。
                    curPage.togglePlayPauseAndReveal();
                }
                longMenuOpened = false;
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** 当前视频的评论面板是否打开（Activity 返回键要用）。 */
    public boolean hasOpenComments() {
        VideoPage cur = pages[curSlot];
        return cur != null && (cur.isCommentsOpen() || cur.isCreatorOpen() || cur.isMixOpen());
    }

    /** 按返回键关右侧面板：创作者 / 合集 / 评论直接关掉。 */
    public boolean backComments() {
        VideoPage cur = pages[curSlot];
        if (cur == null) return false;
        if (cur.isCreatorOpen()) {
            cur.closeCreatorPanel();
            return false;
        }
        if (cur.isMixOpen()) {
            cur.closeMixPanel();
            return false;
        }
        if (!cur.isCommentsOpen()) return false;
        cur.closeComments();
        return false;
    }

    private boolean handleHorizontalKey(KeyEvent event, VideoPage curPage, int dir) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                stopSeeking();
                arrowDir = dir;
                arrowTracking = true;
                arrowLongPressed = false;
                if (current() != null && !transitioning) {
                    handler.postDelayed(longPressSeek, LONG_PRESS_SEEK_MS);
                }
            } else if (arrowTracking && arrowDir == dir && !arrowLongPressed) {
                beginLongSeek();
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (arrowTracking && arrowDir == dir) {
                boolean wasLong = arrowLongPressed;
                stopSeeking();
                if (wasLong) {
                    handler.postDelayed(dismissSeek, 700);
                    if (curPage != null && curPage.isChromeVisible()) curPage.resetChromeTimeout();
                } else if (!event.isCanceled() && curPage != null) {
                    if (curPage.isImagePost()) {
                        // 图文：左右键逐张切换，到头就停住（不切下一条，避免手误刷走）
                        curPage.imageStep(dir);
                        return true;
                    }
                    if (!curPage.isChromeVisible()) {
                        // 控制层收着的时候左右键直接快退/快进 5 秒，不再只是唤出右栏
                        long target = curPage.nudgeSeek(dir);
                        if (target >= 0) showSeekHud(dir, target);
                    } else if (curPage.isCenterToggleFocused()) {
                        if (dir > 0) curPage.focusRightRail();
                        else curPage.hideChrome();
                    } else if (curPage.isRightRailFocused()) {
                        if (dir < 0) curPage.focusCenterToggle();
                        else curPage.resetChromeTimeout();
                    } else {
                        if (dir > 0) curPage.focusRightRail();
                        else curPage.hideChrome();
                    }
                }
            }
            return true;
        }
        return false;
    }

    private void beginLongSeek() {
        if (!arrowTracking || arrowLongPressed || current() == null || transitioning) return;
        handler.removeCallbacks(longPressSeek);
        arrowLongPressed = true;
        arrowHeld = true;
        stepSeek();
        handler.postDelayed(seekTick, 380);
    }

    private void stopSeeking() {
        handler.removeCallbacks(longPressSeek);
        handler.removeCallbacks(seekTick);
        handler.removeCallbacks(dismissSeek);
        arrowTracking = false;
        arrowLongPressed = false;
        arrowHeld = false;
    }

    private void stepSeek() {
        VideoPage p = pages[curSlot];
        if (p == null) return;
        long target = p.seekBy(arrowDir * 5000L);
        if (target < 0) return;
        showSeekHud(arrowDir, target);
    }

    // ------------------------------------------------------------ touch

    /** 触摸手势：横滑拖进度、单击暂停、长按倍速、竖滑跟手切换。遥控器路径完全不受影响。 */
    private static final int TOUCH_IDLE = 0, TOUCH_SEEK = 1, TOUCH_VERT = 2, TOUCH_PINCH = 3;
    private int touchMode = TOUCH_IDLE;
    private float touchDownX, touchDownY;
    private long seekBasePos, seekSpan, lastSeekAt, seekDownAt;
    private boolean longSpeedOn, swallowTouch;
    private float pinchStartDist;
    private boolean pinchHidChrome;

    private final Runnable longSpeedTask = new Runnable() {
        @Override public void run() {
            VideoPage p = pages[curSlot];
            if (p == null || touchMode != TOUCH_IDLE || transitioning) return;
            if (p.isImagePost()) return;   // 图文没有播放速度，长按不弹倍速
            if (!p.isPlaying()) return;
            longSpeedOn = true;
            p.setTempSpeed(2f);
            showSpeedHud("2× 倍速播放中");
        }
    };

    /** 第二根手指落下：把进行中的单击/长按/滑动/拖动全部收掉，切到双指手势。 */
    private void beginPinch(MotionEvent e, VideoPage page) {
        handler.removeCallbacks(longSpeedTask);
        if (longSpeedOn && page != null) page.setTempSpeed(0f);
        longSpeedOn = false;
        hideSpeedHud();
        if (touchMode == TOUCH_VERT && page != null) {
            page.animate().translationY(0f).setDuration(120).start();
        } else if (touchMode == TOUCH_SEEK && page != null) {
            if (page.isImagePost()) page.imageDragEnd(0f);
            hideSeekHudDelayed();
        }
        touchMode = TOUCH_PINCH;
        pinchHidChrome = false;
        pinchStartDist = pinchDistance(e);
    }

    private static float pinchDistance(MotionEvent e) {
        return Ui.pinchDistance(e);
    }

    private boolean handleTouch(MotionEvent e) {
        if (overlayOpen()) return false;
        final VideoPage page = pages[curSlot];
        // 右侧面板（评论/创作者）打开时，点面板以外的地方直接收起面板
        if (page != null && page.isCreatorOpen()) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                    && !page.creatorPanelContains(e.getX(), e.getY())) {
                page.closeCreatorPanel();
                swallowTouch = true;
                touchMode = TOUCH_IDLE;
                return true;
            }
            return false;
        }
        if (page != null && page.isCommentsOpen()) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                    && !page.commentPanelContains(e.getX(), e.getY())) {
                page.closeComments();
                // 这一下的后续 MOVE/UP 全部吞掉，否则会被当成横滑/单击，把视频拖回开头
                swallowTouch = true;
                touchMode = TOUCH_IDLE;
                return true;
            }
            return false;
        }
        if (page != null && page.isMixOpen()) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                    && !page.mixPanelContains(e.getX(), e.getY())) {
                page.closeMixPanel();
                swallowTouch = true;
                touchMode = TOUCH_IDLE;
                return true;
            }
            return false;
        }
        if (swallowTouch) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) swallowTouch = false;
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() >= 2) beginPinch(e, page);
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                return true;
            case MotionEvent.ACTION_DOWN:
                swallowTouch = false;
                touchDownX = e.getX();
                touchDownY = e.getY();
                touchMode = TOUCH_IDLE;
                longSpeedOn = false;
                lastSeekAt = 0;
                if (page != null) page.imageDragBegin();
                if (!hasFocus()) requestFocus();
                // 长按 300ms 才倍速，避免轻点误触
                handler.removeCallbacks(longSpeedTask);
                handler.postDelayed(longSpeedTask, 300);
                return true;
            case MotionEvent.ACTION_MOVE: {
                // 双指手势：放大（两指张开）→ 隐藏所有菜单，只剩视频画面
                if (touchMode == TOUCH_PINCH || e.getPointerCount() >= 2) {
                    if (touchMode != TOUCH_PINCH) beginPinch(e, page);
                    float d = pinchDistance(e);
                    if (!pinchHidChrome && pinchStartDist > 0 && d > pinchStartDist * 1.25f) {
                        pinchHidChrome = true;
                        if (page != null) page.hideChromeByPinch();
                    }
                    return true;
                }
                // 长按倍速期间手指怎么动都不算手势：不能拖进度，也不能上下切换
                if (longSpeedOn) return true;
                float dx = e.getX() - touchDownX;
                float dy = e.getY() - touchDownY;
                float slop = Ui.dp(this, 14);
                if (touchMode == TOUCH_IDLE) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        // 左右拖进度条不打断长按倍速，只是取消还没触发的长按任务
                        handler.removeCallbacks(longSpeedTask);
                        touchMode = TOUCH_SEEK;
                        if (page != null) {
                            seekSpan = page.duration();
                            seekBasePos = page.position();
                            seekDownAt = android.os.SystemClock.uptimeMillis();
                            // 拖动期间不暂停：画面照常播，只有进度条显示落点，松手才真跳
                        }
                    } else if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                        cancelTempSpeed();
                        touchMode = TOUCH_VERT;
                    }
                }
                if (touchMode == TOUCH_SEEK && page != null && page.isImagePost()) {
                    // 图文：整张图左右跟手平移，松手才决定停在哪一张
                    page.imageDrag(dx);
                } else if (touchMode == TOUCH_SEEK && page != null && seekSpan > 0) {
                    // 拖动全程约 0.85 个屏宽对应整段视频；落点要把这段播放前进的时间算进去，
                    // 否则手指按住不动时松手会往回跳
                    long played = page.isPlaying() ? android.os.SystemClock.uptimeMillis() - seekDownAt : 0L;
                    long target = (long) (seekBasePos + played + dx / Math.max(1f, getWidth() * 0.85f) * seekSpan);
                    target = Math.max(0, Math.min(seekSpan, target));
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastSeekAt > 70) {
                        lastSeekAt = now;
                        // 只更新进度条落点，不动播放器：拖动中画面继续播，松手才跳
                        page.previewSeek(target);
                        showSeekHud(dx < 0 ? -1 : 1, target);
                    }
                } else if (touchMode == TOUCH_VERT && page != null) {
                    // 画面只跟手一小段（0.45 位移），滑一点点就有反馈，但不至于整块飞出去
                    page.setTranslationY(dy * 0.45f);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longSpeedTask);
                if (touchMode == TOUCH_PINCH) {
                    touchMode = TOUCH_IDLE;
                    return true;
                }
                float dx = e.getX() - touchDownX;
                float dy = e.getY() - touchDownY;
                float slop = Ui.dp(this, 14);
                if (longSpeedOn) {
                    longSpeedOn = false;
                    if (page != null) page.setTempSpeed(0f);
                    hideSpeedHud();
                    // 长按倍速松手：只恢复原速，不再当成单击
                    touchMode = TOUCH_IDLE;
                    return true;
                }
                if (touchMode == TOUCH_SEEK) {
                    if (page != null && page.isImagePost()) {
                        // 图文：松手决定停在哪一张
                        page.imageDragEnd(dx);
                        touchMode = TOUCH_IDLE;
                        return true;
                    }
                    if (page != null && seekSpan > 0) {
                        long played = page.isPlaying() ? android.os.SystemClock.uptimeMillis() - seekDownAt : 0L;
                        long target = (long) (seekBasePos + played + dx / Math.max(1f, getWidth() * 0.85f) * seekSpan);
                        target = Math.max(0, Math.min(seekSpan, target));
                        // 拖动中没暂停过，松手只做这一次真跳，播放状态保持原样
                        page.touchSeekTo(target);
                    }
                    hideSeekHudDelayed();
                    touchMode = TOUCH_IDLE;
                    return true;
                }
                if (touchMode == TOUCH_VERT) {
                    float h = getHeight() > 0 ? getHeight() : Ui.dp(this, 720);
                    if (page != null) {
                        // 阈值收到屏高 9%（约 60dp）：上下切换轻滑即可，不必整屏拖
                        if (Math.abs(dy) > h * 0.09f) {
                            int dir = dy < 0 ? 1 : -1;
                            page.setTranslationY(0f);
                            navigate(index + dir, dir);
                        } else {
                            page.animate().translationY(0f).setDuration(150).start();
                        }
                    }
                    touchMode = TOUCH_IDLE;
                    return true;
                }
                if (Math.abs(dx) < slop && Math.abs(dy) < slop) handleTap();
                touchMode = TOUCH_IDLE;
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(longSpeedTask);
                if (longSpeedOn && page != null) page.setTempSpeed(0f);
                longSpeedOn = false;
                hideSpeedHud();
                if (touchMode == TOUCH_VERT && page != null) {
                    page.animate().translationY(0f).setDuration(150).start();
                }
                if (touchMode == TOUCH_SEEK && page != null) {
                    if (page.isImagePost()) page.imageDragEnd(0f);
                    hideSeekHudDelayed();
                }
                touchMode = TOUCH_IDLE;
                return true;
            }
        }
        return false;
    }

    private void hideSeekHudDelayed() {
        handler.removeCallbacks(hideSeekHudTask);
        // 和进度条一起收（VideoPage 那边是 1.8 秒）
        handler.postDelayed(hideSeekHudTask, 1800);
    }

    private final Runnable hideSeekHudTask = new Runnable() {
        @Override public void run() { hideSeekHud(); }
    };

    @Override public boolean dispatchHoverEvent(MotionEvent event) {
        return super.dispatchHoverEvent(event);
    }

    private void handleTap() {
        // 单击 = 暂停/继续，双击 = 点赞；长按才是倍速（见 longSpeedTask）
        long now = System.currentTimeMillis();
        if (now - lastTapAt < 300 && lastTapAt > 0) {
            lastTapAt = 0;
            removeCallbacks(tapToggle);
            toggleLike();
        } else {
            lastTapAt = now;
            postDelayed(tapToggle, 260);
        }
    }

    // ------------------------------------------------------------ navigation

    private void navigate(int target, int dir) {
        if (transitioning || items.isEmpty()) return;
        if (target < 0) {
            flash("已经是第一个视频");
            return;
        }
        if (target >= items.size()) {
            notifyNearEnd();
            flash("正在加载更多推荐…");
            return;
        }
        consecutiveErrors = 0;
        cancelErrorSkip();
        transitionTo(target, dir);
    }

    private void cancelSlideTransition() {
        if (slideAnimator != null) {
            slideAnimator.cancel();
            slideAnimator = null;
        }
        for (VideoPage p : pages) p.setTranslationY(0f);
    }

    private void transitionTo(int target, int dir) {
        final boolean ended = waitingForNext == index;
        waitingForNext = -1;
        transitioning = true;
        cancelPendingPreload();
        cancelPendingControls();
        cancelSlideTransition();
        final int token = ++switchToken;
        final int oldSlot = curSlot;
        final int newSlot = 1 - curSlot;
        final VideoPage oldPage = pages[oldSlot];
        final Aweme old = current();
        if (old != null) {
            long pos = oldPage.position();
            if (pos >= 2000L || oldPage.hasRenderedFrame()) {
                saveWatched(old, pos);
                reportWatchAsync(old, pos, ended || reachedEnd(old, oldPage, pos));
            }
        }
        oldPage.animate().withEndAction(null).cancel();
        oldPage.hideChromeImmediately(false);
        oldPage.pauseSilently();

        final VideoPage targetPage = pages[newSlot];
        targetPage.animate().withEndAction(null).cancel();
        boolean prewarmed = slotIndex[newSlot] == target;
        // Release the previous hardware decoder BEFORE starting the next video whenever
        // standby dual-decoder mode is off; otherwise single-slot TV decoders (e.g. MTK OMX)
        // fail with ENOMEM and fall back to laggy/buggy software decoding.
        if (!VideoPage.canUseStandbyDecoder()) {
            oldPage.releasePlayer();
            if (!prewarmed) oldPage.setVisibility(GONE);
        }
        if (!prewarmed) {
            targetPage.releasePlayer();
            targetPage.setAweme(items.get(target), false);
            slotIndex[newSlot] = target;
        }
        index = target;
        curSlot = newSlot;

        // 立刻开播目标视频（若已预热首帧则 0ms 无感起播）
        targetPage.play();
        // 电视端新视频控制层默认收起，同步通知宿主把顶部菜单一起收起，避免只藏了右侧和底部
        if (!Ui.hasTouch(getContext()) && !targetPage.isChromeVisible() && host != null) {
            host.onChromeVisibilityChanged(false);
        }

        final float h = getHeight() > 0 ? getHeight() : Ui.dp(this, 720);
        final float offset = dir == 0 ? 0f : (dir > 0 ? h : -h);
        targetPage.setTranslationY(offset);
        targetPage.setAlpha(1f);
        targetPage.setVisibility(VISIBLE);
        bringChildToFront(targetPage);
        if (menu != null) bringChildToFront(menu);

        if (dir == 0 || !isShown()) {
            oldPage.releasePlayer();
            oldPage.setVisibility(GONE);
            oldPage.setTranslationY(0f);
            slotIndex[oldSlot] = -1;
            targetPage.setTranslationY(0f);
            transitioning = false;
            schedulePreloadAround(index);
            if (items.size() - 1 - index <= 5) notifyNearEnd();
            return;
        }

        final boolean animateOld = oldPage.getVisibility() == VISIBLE;
        android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(200);
        anim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f));
        anim.addUpdateListener(a -> {
            float f = (Float) a.getAnimatedValue();
            float inY = offset * (1f - f);
            targetPage.setTranslationY(inY);
            if (animateOld) oldPage.setTranslationY(inY - offset);
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (slideAnimator == animation) slideAnimator = null;
                targetPage.setTranslationY(0f);
                oldPage.releasePlayer();
                oldPage.setVisibility(GONE);
                oldPage.setTranslationY(0f);
                slotIndex[oldSlot] = -1;
                transitioning = false;
                if (token == switchToken && App.get().store().preload() && index + 1 < items.size()) {
                    schedulePreloadAround(index);
                }
            }
            @Override public void onAnimationCancel(android.animation.Animator animation) {
                if (slideAnimator == animation) slideAnimator = null;
                transitioning = false;
            }
        });
        slideAnimator = anim;
        anim.start();
        if (items.size() - 1 - index <= 5) notifyNearEnd();
    }

    public void addItems(List<Aweme> more) {
        if (more == null || more.isEmpty()) return;
        int previousSize = items.size();
        Set<String> seen = dedupWithStore ? App.get().store().seenFeedIds() : Collections.emptySet();
        List<Aweme> fallback = new ArrayList<>();
        for (Aweme a : more) {
            if (a == null || a.id == null || a.id.isEmpty() || sessionIds.contains(a.id)) continue;
            if (seen.contains(a.id)) {
                if (items.isEmpty()) fallback.add(a);
            } else {
                items.add(a);
                sessionIds.add(a.id);
            }
        }
        if (items.isEmpty()) {
            for (Aweme a : fallback) if (sessionIds.add(a.id)) items.add(a);
        }
        if (items.size() == previousSize) return;
        if (index < 0 && !items.isEmpty()) showAt(0);
        else if (!advanceWhenReady() && index >= 0 && App.get().store().preload()
                && index + 1 < items.size()) {
            schedulePreloadAround(index);
        }
        if (index >= 0 && items.size() - 1 - index <= 5) notifyNearEnd();
    }

    public void showItems(List<Aweme> initial, int start) {
        clearItems();
        playbackEnabled = true;
        consecutiveErrors = 0;
        cancelErrorSkip();
        if (initial == null || initial.isEmpty()) return;
        for (Aweme a : initial) {
            if (a != null && a.id != null) {
                items.add(a);
                sessionIds.add(a.id);
            }
        }
        if (!items.isEmpty()) showAt(Math.max(0, Math.min(start, items.size() - 1)));
    }

    // ------------------------------------------------------------ 子列表（合集 / 作者作品）

    public boolean hasSubList() {
        return !subLists.isEmpty();
    }

    /**
     * 进入一层子列表（合集集数、作者作品）：先把当前列表和位置压栈，
     * 左上角出现返回按钮，点返回（或返回键）回到原来的列表和位置。
     */
    public void pushSubList(List<Aweme> list, int start, String title) {
        pushSubList(list, start, title, null);
    }

    public void pushSubList(List<Aweme> list, int start, String title, View src) {
        pushSubList(list, start, title, src, false);
    }

    private void pushSubList(List<Aweme> list, int start, String title, View src, boolean restoreCreator) {
        if (list == null || list.isEmpty()) return;
        // 先在换列表之前把卡片位置取下来：换完之后旧页会隐藏，取不到坐标
        float[] rect = src == null ? null : rectOf(src);
        if (!items.isEmpty()) {
            subLists.add(new ArrayList<>(items));
            subIndexes.add(index);
            subTitles.add(title == null ? "" : title);
            subReopenCreator.add(restoreCreator);
        }
        showItems(list, start);
        updateSubListBar();
        expandFromRect(rect);
    }

    /** 触摸版才需要：被点卡片相对本控件的位置和缩放比，其它版本返回 null。 */
    private float[] rectOf(View src) {
        if (!Ui.hasTouch(getContext())) return null;
        return Ui.cardTransform(src, getParent() instanceof View ? (View) getParent() : null);
    }

    /**
     * 触摸版：点右侧面板里的卡片后，整页从那张卡片放大到全屏。
     * 只做变换不做重排，动画期间不影响解码。
     */
    private void expandFromRect(float[] rect) {
        if (rect == null) {
            resetExpand();
            return;
        }
        resetExpand();
        setPivotX(0f);
        setPivotY(0f);
        setScaleX(rect[2]);
        setScaleY(rect[3]);
        setTranslationX(rect[0]);
        setTranslationY(rect[1]);
        setAlpha(0.4f);
        animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(150)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
    }

    /** 整页变换复位（没有展开动画时用，保证不残留缩放）。 */
    private void resetExpand() {
        animate().cancel();
        setScaleX(1f);
        setScaleY(1f);
        setTranslationX(0f);
        setTranslationY(0f);
        setAlpha(1f);
    }

    public boolean popSubList() {
        if (subLists.isEmpty()) return false;
        List<Aweme> prev = subLists.remove(subLists.size() - 1);
        int idx = subIndexes.remove(subIndexes.size() - 1);
        subTitles.remove(subTitles.size() - 1);
        boolean restoreCreator = subReopenCreator.remove(subReopenCreator.size() - 1);
        showItems(prev, Math.max(0, idx));
        if (restoreCreator && pages[curSlot] != null) pages[curSlot].restoreCreatorPanel();
        updateSubListBar();
        fadeIn();
        return true;
    }

    /** 触摸版：换列表（侧栏点开/返回）不硬切，整页 150ms 淡入，只动 alpha 不重排。 */
    private void fadeIn() {
        if (!Ui.hasTouch(getContext())) return;
        resetExpand();
        setAlpha(0f);
        animate().alpha(1f).setDuration(150).start();
    }

    private void updateSubListBar() {
        if (subLists.isEmpty()) {
            if (subBackButton != null) subBackButton.setVisibility(GONE);
            if (subTitleView != null) subTitleView.setVisibility(GONE);
            return;
        }
        ensureSubListBar();
        // 显隐跟控制层走：触摸版控制层常显，所以这里也就常显（不再按设备类型直接藏掉）
        boolean show = subChromeVisible;
        subBackButton.setVisibility(show ? VISIBLE : INVISIBLE);
        subBackButton.bringToFront();
        String title = subTitles.get(subTitles.size() - 1);
        subTitleView.setText(title == null ? "" : title);
        subTitleView.setVisibility(show && title != null && !title.isEmpty() ? VISIBLE : INVISIBLE);
        subTitleView.bringToFront();
    }

    /** 控制层显隐同步到左上角返回（触摸版控制层常显，遥控版随菜单）。 */
    private void setSubListChromeVisible(boolean visible) {
        subChromeVisible = visible;
        if (subLists.isEmpty()) return;
        if (subBackButton != null) subBackButton.setVisibility(visible ? VISIBLE : INVISIBLE);
        if (subTitleView != null && !subTitleView.getText().toString().isEmpty()) {
            subTitleView.setVisibility(visible ? VISIBLE : INVISIBLE);
        }
    }

    /** 子列表的返回按钮：左上角一个小圆钮，点一下回到上一层列表。样式与页内播放层共用 TopBack。 */
    private void ensureSubListBar() {
        if (subBackButton != null) return;
        Context c = getContext();
        subBackButton = TopBack.create(c, this::popSubList);
        addView(subBackButton, TopBack.place(c, 16, 64));

        subTitleView = Ui.text(c, "", 13f, 0xF0FFFFFF, false);
        subTitleView.setSingleLine(true);
        subTitleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.shadowText(subTitleView);
        LayoutParams tlp = new LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        tlp.leftMargin = Ui.dp(c, 66);
        tlp.topMargin = Ui.dp(c, 74);
        addView(subTitleView, tlp);
    }

    public void clearItems() {
        stop();
        cancelSlideTransition();
        cancelErrorSkip();
        waitingForNext = -1;
        for (VideoPage page : pages) {
            page.animate().withEndAction(null).cancel();
            page.releasePlayer();
            page.setVisibility(GONE);
        }
        items.clear();
        sessionIds.clear();
        lastWatchedId = null;
        lastWatchedFinished = false;
        slotIndex[0] = slotIndex[1] = -1;
        index = -1;
        curSlot = 0;
        transitioning = false;
    }

    private boolean advanceWhenReady() {
        if (waitingForNext < 0 || waitingForNext != index || transitioning || overlayOpen()
                || !playbackEnabled || !App.get().store().autoNext()
                || index + 1 >= items.size()) return false;
        transitionTo(index + 1, 1);
        return true;
    }

    public void showAt(int i) {
        if (items.isEmpty()) return;
        i = Math.max(0, Math.min(items.size() - 1, i));
        index = i;
        waitingForNext = -1;
        transitioning = false;
        curSlot = 0;
        slotIndex[0] = i;
        slotIndex[1] = -1;
        pages[1].releasePlayer();
        pages[1].setVisibility(GONE);
        pages[1].setTranslationY(0);
        pages[1].setAlpha(1f);

        pages[0].releasePlayer();
        pages[0].setVisibility(VISIBLE);
        bringChildToFront(pages[0]);
        pages[0].setTranslationY(0);
        pages[0].setAlpha(1f);
        pages[0].setAweme(items.get(i), playbackEnabled);
        schedulePreloadAround(i);
    }

    /**
     * 把另一页清干净。双解码器预热默认关着，所以另一页不需要预装任何东西——
     * 以前这里会给它 setAweme()，白让另一页也去发详情/评论请求，切过去还要再解一遍码。
     */
    private void clearStandby(int slot) {
        VideoPage p = pages[slot];
        slotIndex[slot] = -1;
        p.setVisibility(GONE);
        p.releasePlayer();
    }

    // ------------------------------------------------------------ like

    private void toggleLike() {
        toggleInteraction(false);
    }

    /**
     * 点赞 / 收藏同一套：先乐观更新按钮，异步提交，失败回滚并提示。
     * 共用 pendingLikes（键前缀 l:/c: 区分，互不阻塞）和同一份错误文案字段。
     */
    private void toggleInteraction(final boolean collect) {
        final Aweme a = current();
        if (a == null) return;
        if (!App.get().api().loggedIn()) {
            if (host != null) host.onLoginRequired();
            return;
        }
        final String key = (collect ? "c:" : "l:") + a.id;
        if (!pendingLikes.add(key)) return;
        final boolean target = collect ? a.userCollected != 1 : a.userDigged != 1;
        final long oldCount = collect ? a.collectCount : a.diggCount;
        final long newCount = Math.max(0, oldCount + (target ? 1 : -1));
        if (!collect && target) heartBurst();
        if (collect) {
            a.userCollected = target ? 1 : 0;
            a.collectCount = newCount;
            pages[curSlot].setCollect(a.collectCount, target);
        } else {
            a.userDigged = target ? 1 : 0;
            a.diggCount = newCount;
            pages[curSlot].setDigg(a.diggCount, target);
        }
        Async.run(() -> collect ? App.get().api().collect(a.id, target)
                : App.get().api().like(a.id, target), (ok, error) -> {
            pendingLikes.remove(key);
            final String verb = collect ? "收藏" : "点赞";
            if (!Boolean.TRUE.equals(ok)) {
                if (collect) {
                    a.userCollected = target ? 0 : 1;
                    a.collectCount = oldCount;
                } else {
                    a.userDigged = target ? 0 : 1;
                    a.diggCount = oldCount;
                }
                if (isAttachedToWindow() && current() == a) {
                    if (collect) pages[curSlot].setCollect(a.collectCount, a.userCollected == 1);
                    else pages[curSlot].setDigg(a.diggCount, a.userDigged == 1);
                    String reason = App.get().api().lastLikeError();
                    if (App.get().api().lastLikeAuthError()) {
                        flash(reason.isEmpty() ? "登录状态已失效，请重新扫码登录" : reason);
                    } else if (!reason.isEmpty()) {
                        flash((target ? verb + "失败：" : "取消" + verb + "失败：") + reason);
                    } else {
                        flash(target ? verb + "失败，请稍后重试" : "取消" + verb + "失败，请稍后重试");
                    }
                }
            } else if (isAttachedToWindow() && current() == a) {
                if (pages[curSlot].isChromeVisible()) pages[curSlot].resetChromeTimeout();
                flash(target ? "已" + verb : "已取消" + verb);
            }
        });
    }

    private void heartBurst() {
        com.android.douyin.tv.ui.widget.LikeBurstView.playIn(this);
    }

    private void cancelErrorSkip() {
        if (pendingErrorSkip != null) {
            handler.removeCallbacks(pendingErrorSkip);
            pendingErrorSkip = null;
        }
    }

    private void handlePlaybackError(final Aweme a) {
        if (a == null) return;
        if (host != null) host.onPlaybackError(a);
        final int errIdx = items.indexOf(a);
        if (errIdx < 0) return;
        if (errIdx != index) {
            items.remove(errIdx);
            if (errIdx < index) index--;
            slotIndex[curSlot] = index;
            if (items.size() - 1 - Math.max(0, index) <= 4) notifyNearEnd();
            return;
        }
        if (consecutiveErrors >= 2 || items.size() <= 1) {
            flash("当前视频暂时无法播放，请按 ↑ ↓ 切换视频");
            if (items.size() <= 1) notifyNearEnd();
            return;
        }
        consecutiveErrors++;
        flash("该视频无法播放，即将跳过");
        cancelErrorSkip();
        pendingErrorSkip = () -> {
            pendingErrorSkip = null;
            if (!isAttachedToWindow()) return;
            int idx = items.indexOf(a);
            if (idx < 0 || idx != index) return;
            items.remove(idx);
            slotIndex[0] = slotIndex[1] = -1;
            if (!items.isEmpty()) {
                showAt(Math.min(idx, items.size() - 1));
            } else {
                index = -1;
                notifyNearEnd();
            }
            if (items.size() - 1 - Math.max(0, index) <= 4) notifyNearEnd();
        };
        handler.postDelayed(pendingErrorSkip, 450);
    }

    public void flash(String msg) {
        Ui.notice(this, msg);
    }

    private void showSeekHud(int dir, long pos) {
        boolean fresh = seekHud == null || seekHud.getVisibility() != VISIBLE;
        if (seekHud == null) {
            seekHud = Ui.bold(getContext(), "", 15, 0xFFFFFFFF);
            seekHud.setGravity(Gravity.CENTER);
            seekHud.setBackground(Ui.round(getContext(), 0xEB1C1C1F, 24));
            seekHud.setPadding(Ui.dp(getContext(), 22), Ui.dp(getContext(), 11),
                    Ui.dp(getContext(), 22), Ui.dp(getContext(), 11));
            LayoutParams p = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            p.bottomMargin = Ui.dp(getContext(), 64);
            addView(seekHud, p);
        }
        seekHud.setText((dir < 0 ? "« 快退" : "快进 »") + "   " + VideoPage.fmt(pos));
        seekHud.setVisibility(VISIBLE);
        if (fresh) {
            // 视频页会被提到最上层，HUD 必须重新提到它前面；拖动中反复提层只会白做布局
            bringChildToFront(seekHud);
            if (menu != null) bringChildToFront(menu);
        }
        // 不管是遥控器按左右还是手指滑动，都统一在 1.4 秒后收掉，否则文字会一直挂在画面上
        hideSeekHudDelayed();
    }

    private void hideSeekHud() {
        if (seekHud != null) seekHud.setVisibility(GONE);
    }

    /** 倍速提示放在屏幕上部，手指按住时不会挡在指头下面。 */
    private void showSpeedHud(String msg) {
        if (speedHud == null) {
            speedHud = Ui.bold(getContext(), "", 16, 0xFFFFFFFF);
            speedHud.setGravity(Gravity.CENTER);
            speedHud.setBackground(Ui.round(getContext(), 0xEB1C1C1F, 24));
            speedHud.setPadding(Ui.dp(getContext(), 24), Ui.dp(getContext(), 12),
                    Ui.dp(getContext(), 24), Ui.dp(getContext(), 12));
            LayoutParams p = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            p.topMargin = Ui.dp(getContext(), 86);
            addView(speedHud, p);
        }
        speedHud.setText(msg);
        speedHud.setVisibility(VISIBLE);
        // 视频页面会被 bringChildToFront 提到最上层，提示要重新提到它前面才能看见
        bringChildToFront(speedHud);
    }

    private void hideSpeedHud() {
        if (speedHud != null) speedHud.setVisibility(GONE);
    }

    /** 手势一变成拖动/上下切，立刻撤掉按下倍速，避免一直 2× 播放。 */
    private void cancelTempSpeed() {
        handler.removeCallbacks(longSpeedTask);
        if (longSpeedOn) {
            longSpeedOn = false;
            VideoPage p = pages[curSlot];
            if (p != null) p.setTempSpeed(0f);
        }
        hideSpeedHud();
    }

    // ------------------------------------------------------------ menu

    private void openMenu() {
        final Aweme a = current();
        if (a == null || overlayOpen()) return;
        menuAweme = a;
        resumeAfterPanel = pages[curSlot].wantsPlayback();
        pages[curSlot].pause();

        menu = new FrameLayout(getContext());
        menu.setBackgroundColor(0x99000000);
        menu.setClickable(true);
        menu.setOnClickListener(v -> closeMenu(true));

        LinearLayout panel = Ui.column(getContext());
        panel.setBackground(Ui.roundStroke(getContext(), Ui.SURFACE, 20, Ui.SEPARATOR, 1));
        Ui.padding(panel, 26, 22, 26, 20);
        panel.setClickable(true);

        LinearLayout titleRow = Ui.row(getContext());
        TextView title = Ui.bold(getContext(), "视频操作", 21, Ui.TEXT);
        titleRow.addView(title);
        panel.addView(titleRow);

        String text = a.desc == null || a.desc.isEmpty() ? "抖音视频" : a.desc;
        TextView sub = Ui.ellipsis(getContext(), text, 12, Ui.TEXT_3, 1);
        sub.setPadding(0, Ui.dp(getContext(), 6), 0, Ui.dp(getContext(), 18));
        panel.addView(sub);

        boolean liked = a.userDigged == 1;
        String[] entries = new String[]{"作者主页", "分享给好友", liked ? "取消点赞" : "点赞",
                "播放设置", "弹幕设置", "从头播放"};
        int[] icons = new int[]{IconView.USER, IconView.SHARE, IconView.HEART,
                IconView.SETTING, IconView.DANMAKU, IconView.REFRESH};

        LinearLayout row = null;
        List<TextView> options = new ArrayList<>();
        for (int i = 0; i < entries.length; i++) {
            final int which = i;
            if (i % 3 == 0) {
                row = Ui.row(getContext());
                row.setClipChildren(false);
                panel.addView(row, Ui.margin(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, i == 0 ? 0 : 10, 0, 0));
            }
            final TextView b = menuOption(entries[i], icons[i], i == 2 && liked);
            b.setOnClickListener(v -> activateMenu(which));
            options.add(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(getContext(), 52), 1f);
            lp.leftMargin = i % 3 == 0 ? 0 : Ui.dp(getContext(), 10);
            row.addView(b, lp);
        }

        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                Math.min(Ui.dp(getContext(), 760), getResources().getDisplayMetrics().widthPixels - Ui.dp(getContext(), 120)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        pp.bottomMargin = Ui.dp(getContext(), 48);
        menu.addView(panel, pp);
        addView(menu, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        Ui.enter(panel, 0, 24, 200);
        options.get(0).requestFocus();
        seekHudVisibility(false);
    }

    private TextView menuOption(String label, int iconType, boolean marked) {
        final TextView b = Ui.action(getContext(), label, iconType, false);
        b.setOnFocusChangeListener(null);
        final Runnable paint = new Runnable() {
            @Override public void run() {
                Ui.tile(b, b.hasFocus(), marked, 14);
            }
        };
        b.setOnFocusChangeListener((v, has) -> paint.run());
        paint.run();
        return b;
    }

    private void activateMenu(int which) {
        Aweme a = menuAweme;
        switch (which) {
            case 0:
                closeMenu(false);
                if (a != null && host != null) host.onOpenProfile(a);
                break;
            case 1:
                closeMenu(true);
                shareCurrent();
                break;
            case 2:
                closeMenu(true);
                toggleLike();
                break;
            case 3:
                closeMenu(false);
                openSettingsCard();
                break;
            case 4:
                closeMenu(true);
                PlayerOverlays.openDanmakuSettings((android.app.Activity) getContext(),
                        null, this::refreshDanmakuSettings, this::requestFocus);
                break;
            case 5:
                closeMenu(false);
                waitingForNext = -1;
                VideoPage page = pages[curSlot];
                if (page.seekBy(-page.position()) < 0) page.setAweme(a, true);
                else page.play();
                break;
            default:
                closeMenu(true);
        }
    }

    /** 右下角三点「设置」：弹出和分享卡片同样式的设置卡片，全部设置项都在里面（和「我的-设置」共用一套）。 */
    private void openSettingsCard() {
        if (!(getContext() instanceof android.app.Activity)) return;
        com.android.douyin.tv.ui.widget.SettingsCard.show((android.app.Activity) getContext(),
                new com.android.douyin.tv.ui.widget.SettingsCard.Host() {
                    @Override public void applyQualitySetting() { FeedView.this.applyQualitySetting(); }
                    @Override public String currentQuality() {
                        VideoPage p = pages[curSlot];
                        return p == null ? "" : p.currentQualityLabel();
                    }
                    @Override public void refreshPlaybackSettings() { FeedView.this.refreshPlaybackSettings(); }
                    @Override public void refreshDanmakuSettings() { FeedView.this.refreshDanmakuSettings(); }
                    @Override public void refreshFeedSources() {
                        if (host != null) host.onRefreshFeedSources();
                    }
                    @Override public void toast(String msg) { flash(msg); }
                }, FeedView.this::requestFocus);
    }

    private void closeMenu(boolean resume) {
        if (menu == null) return;
        removeView(menu);
        menu = null;
        longMenuOpened = false;
        seekHudVisibility(true);
        requestFocus();
        if (resume && resumeAfterPanel && !advanceWhenReady()) pages[curSlot].play();
    }


    private void seekHudVisibility(boolean visible) {
        if (seekHud != null && !visible) seekHud.setVisibility(GONE);
    }

    // ------------------------------------------------------------ share

    private void shareCurrent() {
        Aweme a = current();
        if (a == null || overlayOpen()) return;
        if (menu != null) closeMenu(false);
        if (host != null) host.onShare(a);
    }

    // ------------------------------------------------------------ lifecycle

    private void saveWatched(Aweme a, long pos) {
        App.get().store().markFeedSeen(a.id);
        if (host != null) host.onProgressSave(a, pos);
        else App.get().store().addRecent(a);
    }

    private boolean reachedEnd(Aweme a, VideoPage page, long pos) {
        long duration = page.duration();
        if (duration <= 0) duration = a.durationMs;
        return duration > 0 && pos >= duration;
    }

    private void reportWatchAsync(Aweme a, long posMs, boolean finished) {
        boolean sameVideo = a.id.equals(lastWatchedId);
        String prevId = sameVideo ? null : lastWatchedId;
        boolean prevSeen = prevId != null && lastWatchedFinished;
        lastWatchedId = a.id;
        lastWatchedFinished = finished || (sameVideo && lastWatchedFinished);

        DouyinApi api = App.get().api();
        int session = api.loginSessionVersion();
        if (session == 0) return;
        // 设置里可关：关掉后本机不再往抖音上报，本地已看记录与去重照旧
        if (!App.get().store().syncWatchHistory()) return;
        Async.run(() -> {
            if (api.loginSessionVersion() == session) api.reportWatch(a, posMs, prevId, prevSeen);
            return null;
        }, null);
    }

    /** 手机遥控：播放相关的键在这里处理（返回是否消费）。只读现有状态，不改电视版行为。 */
    public boolean remote(String key) {
        if (key == null) return false;
        VideoPage cur = pages[curSlot];
        if ("up".equals(key) || "down".equals(key)) {
            if (items.isEmpty()) return false;
            showAt(index + ("up".equals(key) ? -1 : 1));
            return true;
        }
        if ("left".equals(key) || "right".equals(key)) {
            if (cur == null) return false;
            cur.seekBy("left".equals(key) ? -10000L : 10000L);
            return true;
        }
        if ("ok".equals(key) || "playpause".equals(key)) {
            togglePlayPause.run();
            return true;
        }
        if ("like".equals(key)) {
            toggleInteraction(false);
            return true;
        }
        if ("collect".equals(key)) {
            toggleInteraction(true);
            return true;
        }
        if ("comments".equals(key)) {
            if (cur != null) cur.openComments();
            return true;
        }
        return false;
    }

    public void stop() {
        boolean wasEnabled = playbackEnabled;
        playbackEnabled = false;
        cancelPendingPreload();
        cancelPendingControls();
        cancelSlideTransition();
        VideoCache.cancelPreload();
        Aweme a = current();
        VideoPage page = pages[curSlot];
        if (wasEnabled && a != null && page != null) {
            long pos = page.position();
            if (pos >= 2000L || page.hasRenderedFrame()) saveWatched(a, pos);
            if (pos >= 2000L) reportWatchAsync(a, pos, waitingForNext == index || reachedEnd(a, page, pos));
        }
        if (page != null) page.saveAndReleasePlayer();
        int standbySlot = 1 - curSlot;
        pages[standbySlot].setStandby(true);
        pages[standbySlot].setVisibility(GONE);
        pages[standbySlot].setTranslationY(0f);
        slotIndex[standbySlot] = -1;
    }

    public void play() {
        playbackEnabled = true;
        if (advanceWhenReady()) return;
        if (waitingForNext == index && index >= 0 && App.get().store().autoNext()) {
            notifyNearEnd();
        } else if (index >= 0 && index < items.size()) {
            pages[curSlot].play();
        }
        if (App.get().store().preload() && index >= 0 && index + 1 < items.size()) {
            // 起播和预载走同一个门限：缓冲够厚才垫，冷启动第一条也一样，不再单独抢跑
            schedulePreloadAround(index);
        } else {
            clearStandby(1 - curSlot);
        }
    }

    public void pause() {
        if (index >= 0 && index < items.size()) pages[curSlot].pause();
    }

    public void refreshDanmakuSettings() {
        for (VideoPage p : pages) p.refreshDanmakuSettings();
    }

    public void refreshCurrentMeta(Aweme updated) {
        if (updated == null) return;
        Aweme cur = current();
        if (cur != null && cur.id.equals(updated.id) && pages[curSlot] != null) {
            cur.userDigged = updated.userDigged;
            cur.diggCount = updated.diggCount;
            cur.commentCount = updated.commentCount;
            cur.shareCount = updated.shareCount;
            cur.userCollected = updated.userCollected;
            cur.collectCount = updated.collectCount;
            pages[curSlot].setDigg(cur.diggCount, cur.userDigged == 1);
            pages[curSlot].setCollect(cur.collectCount, cur.userCollected == 1);
        }
    }

    public void refreshPlaybackSettings() {
        for (VideoPage p : pages) {
            p.applySpeedSetting();
            p.applyRepeatSetting();
            p.applyChromeSettings();
        }
    }

    /** 只有默认清晰度变了才走这里：让两个页面按新档重选流，别和倍速/连播混在一起。 */
    public void applyQualitySetting() {
        for (VideoPage p : pages) p.reloadForQuality();
    }

    public void destroy() {
        cancelPendingPreload();
        cancelPendingControls();
        cancelSlideTransition();
        VideoCache.cancelPreload();
        handler.removeCallbacksAndMessages(null);
        for (VideoPage p : pages) p.animate().withEndAction(null).cancel();
        for (VideoPage p : pages) p.releaseAll();
    }

    private void cancelPendingControls() {
        stopSeeking();
        hideSeekHud();
        removeCallbacks(tapToggle);
        lastTapAt = 0;
    }
}
