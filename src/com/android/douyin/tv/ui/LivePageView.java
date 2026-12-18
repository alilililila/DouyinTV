package com.android.douyin.tv.ui;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.video.VideoSize;
import com.google.android.exoplayer2.ext.okhttp.OkHttpDataSource;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.DefaultRenderersFactory;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy;

import com.android.douyin.tv.App;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.net.LiveDanmakuClient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 单个直播间画面：Media3 ExoPlayer (HLS/FLV) + 遥控器 UI/视频分离控制层。 */
public class LivePageView extends FrameLayout {
    public interface Actions {
        void onPlayPause();
        void onPlaybackSettings();
        void onToggleFullscreen();
        void onExitToNavigation();
        void onLiveUnavailable(LiveRoom room);
        default void onLivePlaying() {}
        default void onProfile() {}
        void onChromeHidden();
        default void onChromeVisibilityChanged(boolean visible) {}
    }

    private static final long INFO_TIMEOUT_MS = 4500L;
    private static final long LONG_LOADING_DELAY_MS = 1500L;
    // 3 秒对电视上的 HLS/FLV 首帧太紧，弱网或换台时会误判失败并跳过；放宽后仍在房间总超时内。
    private static final long FIRST_FRAME_TIMEOUT_MS = 6000L;
    private static final long ROOM_TIMEOUT_MS = 12000L;
    private static final long BUFFER_STALL_TIMEOUT_MS = 8000L;
    /** 暂停超过这个时长，直播画面已落后，续播时重连接最新流而不是接着放旧缓冲。 */
    private static final long LIVE_RESUME_RELOAD_MS = 6000L;

    private final android.widget.ImageView coverView;
    private final TextureView surface;
    /** 用户暂停的时刻：停太久直播已落后，恢复时直接重连最新流。 */
    private long pauseAt;
    private final DouyinLoader spinner;
    private final FrameLayout centerToggle;
    private final IconView centerToggleIcon;
    private final TextView error;
    private boolean infoVisible = false;
    private final DanmakuView danmaku;
    private final LinearLayout info;
    private final TextView nickView;
    private final TextView titleView;
    private final TextView viewersView;
    private final Ui.IconButton settingsButton;
    private final Ui.IconButton fullscreenButton;
    private final Ui.IconButton authorButton;
    private final Ui.IconButton danmakuButton;
    /** 触屏版：右栏按钮 + 控制层常显；电视版保持底部横排 + 自动隐藏。 */
    private final boolean touchUi;
    /** 触屏版双指放大：隐藏所有菜单只剩直播画面，单击或换直播间恢复。 */
    private boolean touchImmersive;
    private final LinearLayout rightRail;
    private boolean danmakuVisible = true;
    private android.media.audiofx.LoudnessEnhancer loudnessEnhancer;
    private int loudnessSessionId;
    private int loudnessGainDb = -1;
    private final List<Ui.IconButton> controlButtons = new ArrayList<>();
    private final View bottomShade;
    private Actions actions;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideInfo = () -> {
        if (LivePageView.this.wantPlay) hideInfoLayer();
    };
    private final Runnable prepareTimeout = new Runnable() {
        @Override public void run() {
            if (released || renderedFirstFrame || !wantPlay || failed) return;
            android.util.Log.w("dytv-live", "First-frame timeout urlIdx=" + urlIndex
                    + " host=" + com.android.douyin.tv.util.Diag.host(currentUrl()));
            retryOrAdvance(prepareGeneration, "first-frame-timeout");
        }
    };
    private final Runnable roomTimeout = new Runnable() {
        @Override public void run() {
            if (released || renderedFirstFrame || !wantPlay || failed) return;
            android.util.Log.w("dytv-live", "Room startup timeout, marking unavailable");
            markLiveUnavailable("当前直播加载超时或已关闭");
        }
    };
    private final Runnable bufferStallTimeout = new Runnable() {
        @Override public void run() {
            if (released || !wantPlay || failed || !renderedFirstFrame) return;
            android.util.Log.w("dytv-live", "Live buffer stall timeout urlIdx=" + urlIndex
                    + " host=" + com.android.douyin.tv.util.Diag.host(currentUrl()));
            retryOrAdvance(prepareGeneration, "buffer-stall");
        }
    };

    private void startRoomTimeout() {
        handler.removeCallbacks(roomTimeout);
        if (!released && wantPlay && !failed && !renderedFirstFrame) {
            handler.postDelayed(roomTimeout, ROOM_TIMEOUT_MS);
        }
    }

    private void cancelTimeouts() {
        handler.removeCallbacks(prepareTimeout);
        handler.removeCallbacks(roomTimeout);
        handler.removeCallbacks(bufferStallTimeout);
    }

    private void markLiveUnavailable(String message) {
        if (failed || released) return;
        failed = true;
        cancelTimeouts();
        releasePlayer();
        hideLoadingSpinner();
        if (wantPlay) showError(message);
        if (room != null && actions != null) {
            final LiveRoom bad = room;
            post(() -> { if (room == bad && actions != null) actions.onLiveUnavailable(bad); });
        }
    }

    private ExoPlayer player;
    private LiveDanmakuClient danmakuClient;
    private final ArrayDeque<String> danmakuQueue = new ArrayDeque<>();
    private final Runnable danmakuPump = new Runnable() {
        @Override public void run() {
            if (released || !wantPlay) return;
            String next = danmakuQueue.pollFirst();
            if (next != null && !danmaku.add(next, false)) {
                danmakuQueue.addFirst(next);
            }
            handler.postDelayed(this, 460);
        }
    };
    private long danmakuGeneration;
    private String danmakuRoomId = "";
    private LiveRoom room;
    private boolean prepared;
    private boolean renderedFirstFrame;
    private boolean wantPlay;
    private boolean fullscreenMode;
    private boolean released;
    private boolean failed;
    private boolean spinnerScheduled;
    private String[] urls = new String[0];
    private int urlIndex;
    private long prepareGeneration;
    /** 同一路流原地重试次数与对应索引：弱网/握手抖动先重试一次再换源，避免直接跳过直播。 */
    private int streamRetries;
    private int retriedIndex = -1;

    private final Runnable delayedSpinner = this::showDelayedSpinner;

    private void showCoverMask() {
        // 直播画面和房间封面不是同一帧，铺封面再淡出会明显闪一下，这里只留黑底等首帧
        coverView.animate().cancel();
        coverView.setVisibility(GONE);
    }

    private void hideCoverMask() {
        coverView.animate().cancel();
        coverView.setVisibility(GONE);
    }

    private void scheduleLoadingSpinner() {
        if (released || !wantPlay || failed || spinnerScheduled || spinner.getVisibility() == VISIBLE) return;
        spinnerScheduled = true;
        handler.postDelayed(delayedSpinner, LONG_LOADING_DELAY_MS);
    }

    private void showDelayedSpinner() {
        spinnerScheduled = false;
        if (released || !wantPlay || failed) return;
        if (!renderedFirstFrame || (player != null && player.getPlaybackState() == Player.STATE_BUFFERING)) {
            spinner.setVisibility(VISIBLE);
        }
    }

    private void hideLoadingSpinner() {
        spinnerScheduled = false;
        handler.removeCallbacks(delayedSpinner);
        spinner.setVisibility(GONE);
    }

    public LivePageView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setClipChildren(true);
        touchUi = Ui.hasTouch(c);

        // 封面层放在 TextureView 下方，TextureView 通过 alpha 0f -> 1f 控制显隐，
        // 避免上层不透明 View 遮挡导致部分设备 HWUI 裁剪 TextureView 黑屏。
        coverView = new android.widget.ImageView(c);
        coverView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        coverView.setBackgroundColor(Color.BLACK);
        coverView.setVisibility(GONE);
        addView(coverView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        surface = new TextureView(c);
        surface.setAlpha(0f);
        addView(surface, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        danmaku = new DanmakuView(c);
        danmaku.setTopInsetPx(Ui.dp(c, 58));
        addView(danmaku, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        spinner = new DouyinLoader(c);
        spinner.setVisibility(GONE);
        LayoutParams sp = new LayoutParams(Ui.dp(c, 42), Ui.dp(c, 42));
        sp.gravity = Gravity.CENTER;
        addView(spinner, sp);

        // 中间播放/暂停圆形按钮（触屏版：图标更大、无底盘，播放中直接不出现）
        centerToggle = new FrameLayout(c);
        centerToggle.setId(View.generateViewId());
        centerToggle.setFocusable(false);
        centerToggle.setClickable(true);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(centerToggle);
        centerToggle.setContentDescription("播放或暂停");
        int ctIconDp = touchUi ? 104 : 28;
        centerToggleIcon = new IconView(c, IconView.PAUSE, ctIconDp);
        centerToggle.addView(centerToggleIcon,
                new LayoutParams(Ui.dp(c, ctIconDp), Ui.dp(c, ctIconDp), Gravity.CENTER));
        centerToggle.setOnClickListener(v -> {
            if (actions != null) actions.onPlayPause();
            resetInfoTimeout();
        });
        centerToggle.setOnFocusChangeListener((v, has) -> {
            paintCenterToggle();
            if (has) resetInfoTimeout();
        });
        paintCenterToggle();
        int ctBoxDp = touchUi ? ctIconDp + 12 : 72;
        addView(centerToggle, new LayoutParams(Ui.dp(c, ctBoxDp), Ui.dp(c, ctBoxDp), Gravity.CENTER));

        error = Ui.text(c, "", 16, Color.WHITE);
        error.setGravity(Gravity.CENTER);
        error.setVisibility(GONE);
        LayoutParams ep = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ep.gravity = Gravity.CENTER;
        addView(error, ep);

        // 底部不再铺黑色渐变，靠文字自身投影
        bottomShade = new View(c);
        addView(bottomShade, new LayoutParams(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM));

        info = Ui.row(c);
        info.setGravity(Gravity.BOTTOM);
        // 触屏版右栏压在右下角，底部信息给它让出位置
        Ui.padding(info, 20, 14, touchUi ? 110 : 24, 16);
        LinearLayout meta = Ui.column(c);
        LinearLayout line = Ui.row(c);
        line.setGravity(Gravity.CENTER_VERTICAL);
        TextView live = Ui.bold(c, "● LIVE", 10, Color.WHITE);
        live.setGravity(Gravity.CENTER);
        live.setBackground(Ui.round(c, Ui.VIDEO_ACCENT, 6));
        live.setPadding(Ui.dp(c, 7), Ui.dp(c, 2), Ui.dp(c, 7), Ui.dp(c, 2));
        line.addView(live);
        nickView = Ui.text(c, "", 14.5f, 0xD9FFFFFF, false);
        nickView.setPadding(Ui.dp(c, 10), 0, 0, 0);
        Ui.shadowText(nickView);
        line.addView(nickView);
        viewersView = Ui.text(c, "", 11f, 0x99FFFFFF, false);
        viewersView.setPadding(Ui.dp(c, 10), 0, 0, 0);
        Ui.shadowMeta(viewersView);
        line.addView(viewersView);
        meta.addView(line);
        // 触屏版标题与点播页同号、最多两行；电视版保持单行小字
        titleView = Ui.text(c, "", touchUi ? 13.5f : 12f, 0xB0FFFFFF, false);
        titleView.setMaxLines(touchUi ? 2 : 1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setPadding(0, Ui.dp(c, 5), Ui.dp(c, 20), 0);
        Ui.shadowText(titleView);
        meta.addView(titleView);
        info.addView(meta, Ui.lp(0, -2, 1f));

        // 触屏版按钮走右侧竖栏（和点播页一致），电视版仍是底部横排
        rightRail = touchUi ? Ui.column(c) : null;
        if (rightRail != null) {
            rightRail.setGravity(Gravity.CENTER_HORIZONTAL);
            rightRail.setClipChildren(false);
            rightRail.setClipToPadding(false);
        }
        LinearLayout buttonHost = touchUi ? rightRail : Ui.row(c);
        buttonHost.setGravity(touchUi ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
        buttonHost.setClipChildren(false);
        // 主播位：圆形头像 + 昵称，点了进主播主页（和点播页右栏的作者位一致）
        authorButton = liveButton(buttonHost, "主播", "主播主页", IconView.USER, () -> {
            if (actions != null) actions.onProfile();
        });
        danmakuButton = touchUi ? liveButton(buttonHost, "弹幕", "显示或隐藏弹幕", IconView.DANMAKU,
                this::toggleDanmakuVisible) : null;
        settingsButton = liveButton(buttonHost, "设置", "播放与弹幕设置", IconView.SETTING, () -> actions.onPlaybackSettings());
        fullscreenButton = liveButton(buttonHost, "重连", "重连当前直播", IconView.REFRESH,
                () -> {
                    reloadStream();
                    if (!touchUi) hideInfoImmediately();
                });
        if (touchUi) {
            LayoutParams railLp = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            railLp.rightMargin = Ui.dp(c, 12);
            railLp.bottomMargin = Ui.dp(c, 22);
            addView(rightRail, railLp);
        } else {
            info.addView(buttonHost, Ui.lp(-2, -2));
        }

        LayoutParams ip = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ip.gravity = Gravity.BOTTOM;
        addView(info, ip);

        // 触屏版菜单常显，电视版进页面先收起
        applyInfoVisibilityNow(touchUi, false);
    }

    /** 触屏版：直播弹幕的显示开关（关闭时按钮变暗表示当前是关的）。 */
    public void toggleDanmaku() {
        toggleDanmakuVisible();
    }

    private void toggleDanmakuVisible() {
        danmakuVisible = !danmakuVisible;
        danmaku.setVisibility(danmakuVisible ? VISIBLE : GONE);
        if (danmakuButton != null) danmakuButton.setAlpha(danmakuVisible ? 1f : 0.45f);
        if (!danmakuVisible) stopDanmaku();
        else if (wantPlay) startDanmaku();
    }

    private void paintCenterToggle() {
        Context c = getContext();
        boolean showPlay = !wantPlay;
        centerToggleIcon.setType(showPlay ? IconView.PLAY : IconView.PAUSE);
        centerToggle.setContentDescription(showPlay ? "播放" : "暂停");
        if (touchUi) {
            // 触屏版：无底盘大图标、半透明，播放中不出现任何中间按钮（和点播页一致）
            centerToggle.setBackground(null);
            centerToggleIcon.setColor(0x80FFFFFF);
            centerToggleIcon.setSoftShadow(0x4D000000, 0f, 1f);
            centerToggle.setVisibility(room != null && !wantPlay && !touchImmersive ? VISIBLE : INVISIBLE);
            return;
        }
        boolean focused = centerToggle.hasFocus();
        centerToggle.setBackground(Ui.pill(c, focused ? 0xCCFFFFFF : 0x4DFFFFFF));
        centerToggleIcon.setColor(focused ? 0xFF000000 : 0xFFFFFFFF);
    }

    private Ui.IconButton liveButton(LinearLayout row, String label, String description,
                                     int icon, Runnable action) {
        Context context = getContext();
        final Ui.IconButton button = Ui.iconAction(context, icon, label, description, true, false, () -> {
            resetInfoTimeout();
            if (actions != null) action.run();
        });
        button.setOnFocusChangeListener((v, hasFocus) -> {
            button.repaint();
            if (hasFocus) resetInfoTimeout();
        });
        controlButtons.add(button);
        // 触屏版右栏竖排：靠上下间距分开；电视版底部横排：靠左右间距
        row.addView(button, touchUi
                ? Ui.margin(-2, -2, 0, Ui.dp(context, 10), 0, 0)
                : Ui.margin(-2, -2, 0, 0, Ui.dp(context, 14), 0));
        return button;
    }

    public void setActions(Actions a) {
        actions = a;
    }

    public void setFullscreen(boolean full) {
        fullscreenMode = true;
    }

    private void setControlsFocusable(boolean focusable) {
        if (centerToggle != null) {
            centerToggle.setFocusable(focusable);
            centerToggle.setFocusableInTouchMode(focusable);
        }
        if (info != null) {
            info.setDescendantFocusability(focusable
                    ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
        }
    }

    /** 需要一起显示/隐藏的层：触屏版菜单常显，中间的播放按钮由 paintCenterToggle 单独决定。 */
    private View[] chromeViews() {
        return touchUi
                ? new View[]{info, bottomShade, rightRail}
                : new View[]{info, bottomShade, centerToggle};
    }

    private void applyInfoVisibilityNow(boolean visible, boolean notifyHost) {
        if (visible) touchImmersive = false;
        infoVisible = visible;
        setControlsFocusable(visible);
        float a = visible ? 1f : 0f;
        int vis = visible ? VISIBLE : INVISIBLE;
        for (View v : chromeViews()) {
            v.animate().cancel();
            v.setAlpha(a);
            v.setVisibility(vis);
        }
        paintCenterToggle();
        if (notifyHost && actions != null) actions.onChromeVisibilityChanged(visible);
    }

    public void hideInfoImmediately() {
        hideInfoImmediately(true);
    }

    public void hideInfoImmediately(boolean restoreFocus) {
        handler.removeCallbacks(hideInfo);
        if (touchUi) {
            // 触屏版菜单常显（和点播页一致），任何路径都不收起
            applyInfoVisibilityNow(true, false);
            return;
        }
        boolean wasVisible = infoVisible;
        boolean hadFocus = hasControlFocus();
        applyInfoVisibilityNow(false, wasVisible);
        if (restoreFocus && hadFocus && actions != null) actions.onChromeHidden();
    }

    public boolean isInfoVisible() {
        return infoVisible;
    }

    public boolean hasControlFocus() {
        if (centerToggle != null && centerToggle.hasFocus()) return true;
        for (Ui.IconButton b : controlButtons) {
            if (b.hasFocus()) return true;
        }
        return false;
    }

    public void applyDanmakuSettings() {
        danmaku.applySettings();
    }

    public void reloadStream() {
        if (room == null) return;
        cancelTimeouts();
        hideLoadingSpinner();
        releasePlayer();
        urls = room.urlList(App.get().store().liveQuality(), App.get().store().liveProtocol() == 1);
        urlIndex = 0;
        failed = false;
        error.setVisibility(GONE);
        if (urls.length > 0 && wantPlay) {
            showCoverMask();
            scheduleLoadingSpinner();
            startRoomTimeout();
            prepare();
        } else if (wantPlay) markLiveUnavailable("当前清晰度暂无可用直播流");
    }

    /** 显示直播间信息层，autoHide=true 时播放中短暂等待后自动隐藏。 */
    public void showInfo() {
        showInfo(true);
    }

    public void showInfo(boolean autoHide) {
        touchImmersive = false;
        boolean opening = !infoVisible;
        handler.removeCallbacks(hideInfo);
        infoVisible = true;
        setControlsFocusable(true);
        paintCenterToggle();
        for (View v : chromeViews()) {
            v.animate().cancel();
            if (opening) v.setAlpha(0f);
            v.setVisibility(VISIBLE);
            v.animate().alpha(1f).setDuration(160).setInterpolator(Ui.ease()).start();
        }
        paintCenterToggle();
        if (actions != null) actions.onChromeVisibilityChanged(true);
        if (autoHide) resetInfoTimeout();
    }

    /** 触屏版双指放大：隐藏所有菜单，只剩直播画面。 */
    public void hideInfoByPinch() {
        if (!touchUi || touchImmersive) return;
        touchImmersive = true;
        handler.removeCallbacks(hideInfo);
        applyInfoVisibilityNow(false, true);
    }

    /** 按确认键唤出控制层，默认聚焦中间的播放/暂停按钮。 */
    public void revealInfo() {
        showInfo();
        focusCenterToggle();
    }

    /** 按右键唤出控制层并聚焦底部按钮栏。 */
    public void revealControls() {
        showInfo();
        settingsButton.requestFocus();
        settingsButton.post(() -> {
            if (infoVisible && !hasControlFocus()) settingsButton.requestFocus();
        });
        resetInfoTimeout();
    }

    private void focusCenterToggle() {
        centerToggle.requestFocus();
        centerToggle.post(() -> {
            if (infoVisible && !hasControlFocus()) centerToggle.requestFocus();
        });
        resetInfoTimeout();
    }

    public void resetInfoTimeout() {
        handler.removeCallbacks(hideInfo);
        if (touchUi) return;
        if (infoVisible && wantPlay) {
            handler.postDelayed(hideInfo, INFO_TIMEOUT_MS);
        }
    }

    private void hideInfoLayer() {
        handler.removeCallbacks(hideInfo);
        if (touchUi) return;
        boolean wasVisible = infoVisible;
        boolean hadFocus = hasControlFocus();
        infoVisible = false;
        setControlsFocusable(false);
        for (final View v : chromeViews()) {
            v.animate().cancel();
            v.animate().alpha(0f).setDuration(180).setInterpolator(Ui.ease())
                    .withEndAction(() -> {
                        if (!infoVisible) v.setVisibility(INVISIBLE);
                    }).start();
        }
        if (wasVisible && actions != null) actions.onChromeVisibilityChanged(false);
        if (hadFocus && actions != null) actions.onChromeHidden();
    }

    public boolean handleInfoKey(KeyEvent event) {
        if (!infoVisible) return false;
        int key = event.getKeyCode();
        int act = event.getAction();
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE
                || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (act == KeyEvent.ACTION_UP && !event.isCanceled()) {
                hideInfoLayer();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (!hasControlFocus()) return false;
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                resetInfoTimeout();
                if (centerToggle.hasFocus()) {
                    if (actions != null) actions.onExitToNavigation();
                } else {
                    focusCenterToggle();
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (!hasControlFocus()) return false;
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                resetInfoTimeout();
                if (centerToggle.hasFocus()) {
                    settingsButton.requestFocus();
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (act == KeyEvent.ACTION_DOWN) {
                resetInfoTimeout();
                if (event.getRepeatCount() == 0) {
                    if (!hasControlFocus()) {
                        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) settingsButton.requestFocus();
                        else hideInfoLayer();
                    } else if (centerToggle.hasFocus()) {
                        if (key == KeyEvent.KEYCODE_DPAD_RIGHT) settingsButton.requestFocus();
                        else hideInfoLayer();
                    } else {
                        moveControlFocus(key);
                    }
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (act == KeyEvent.ACTION_DOWN) {
                resetInfoTimeout();
                return true;
            }
            if (act == KeyEvent.ACTION_UP && !event.isCanceled() && event.getRepeatCount() == 0) {
                resetInfoTimeout();
                if (centerToggle.hasFocus()) {
                    centerToggle.performClick();
                } else {
                    View focused = findFocusedControl();
                    if (focused == null) focusCenterToggle();
                    else focused.performClick();
                }
            }
            return true;
        }
        return false;
    }

    private View findFocusedControl() {
        for (Ui.IconButton b : controlButtons) {
            if (b.hasFocus()) return b;
        }
        return null;
    }

    private void moveControlFocus(int key) {
        List<Ui.IconButton> visible = new ArrayList<>();
        for (Ui.IconButton b : controlButtons) {
            if (b.getVisibility() == VISIBLE) visible.add(b);
        }
        if (visible.isEmpty()) return;
        View focused = findFocusedControl();
        int idx = visible.indexOf(focused);
        if (idx < 0) {
            visible.get(0).requestFocus();
            return;
        }
        int next = key == KeyEvent.KEYCODE_DPAD_LEFT ? idx - 1 : idx + 1;
        if (next >= 0 && next < visible.size()) {
            visible.get(next).requestFocus();
        } else if (key == KeyEvent.KEYCODE_DPAD_LEFT && idx == 0) {
            focusCenterToggle();
        }
    }

    public void setRoom(LiveRoom r, boolean autoplay) {
        cancelTimeouts();
        hideLoadingSpinner();
        releasePlayer();
        stopDanmaku();
        room = r;
        renderedFirstFrame = false;
        failed = false;
        error.setVisibility(GONE);
        coverView.setTag(null);
        coverView.setImageDrawable(null);
        if (r == null) {
            hideCoverMask();
            applyInfoVisibilityNow(touchUi, false);
            return;
        }
        wantPlay = autoplay;
        showCoverMask();
        nickView.setText(r.nick == null || r.nick.isEmpty() ? "抖音直播" : r.nick);
        if (authorButton != null) {
            String name = r.nick == null || r.nick.trim().isEmpty() ? "主播" : r.nick.trim();
            authorButton.setAvatarUrl(r.avatar);
            authorButton.setLabelText("主播");
            authorButton.setContentDescription("主播主页：" + name);
        }
        titleView.setText(r.title == null || r.title.isEmpty() ? "正在直播" : r.title);
        viewersView.setText(r.viewers > 0 ? Ui.count(r.viewers) + " 人看" : "");
        resetSurface();
        urls = r.urlList(App.get().store().liveQuality(), App.get().store().liveProtocol() == 1);
        urlIndex = 0;
        applyDanmakuSettings();
        danmaku.setVisibility(danmakuVisible ? VISIBLE : GONE);
        if (danmakuButton != null) danmakuButton.setAlpha(danmakuVisible ? 1f : 0.45f);
        applyInfoVisibilityNow(touchUi, false);
        if (!autoplay) return;
        scheduleLoadingSpinner();
        if (urls.length > 0) {
            startRoomTimeout();
            prepare();
        } else {
            markLiveUnavailable("当前直播已结束");
        }
    }

    private void resetSurface() {
        surface.setAlpha(0f);
        showCoverMask();
        LayoutParams lp = (LayoutParams) surface.getLayoutParams();
        lp.width = LayoutParams.MATCH_PARENT;
        lp.height = LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    private void prepare() {
        if (released || urlIndex >= urls.length) {
            markLiveUnavailable("当前直播加载失败或已关闭");
            return;
        }
        releasePlayer();
        error.setVisibility(GONE);
        if (wantPlay) scheduleLoadingSpinner();
        final String url = urls[urlIndex];
        if (urlIndex != retriedIndex) { retriedIndex = urlIndex; streamRetries = 0; }
        final long gen = ++prepareGeneration;
        android.util.Log.i("dytv-live", "open idx=" + urlIndex + "/" + urls.length
                + " host=" + com.android.douyin.tv.util.Diag.host(url));

        try {
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(getContext())
                    .setEnableDecoderFallback(true);
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1500, Ui.lowEnd() ? 6000 : 10000, 150, 600)
                    // 直播只按时间算缓冲，老电视上会一路吃到几十 MB，这里补一个字节上限
                    .setTargetBufferBytes((Ui.lowEnd() ? 8 : 16) * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build();
            Map<String, String> headers = new HashMap<>();
            headers.put("Referer", "https://live.douyin.com/");
            String cookies = App.get().api().cookies().header();
            if (!cookies.isEmpty()) headers.put("Cookie", cookies);

            OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(com.android.douyin.tv.net.Http.mediaClient())
                    .setUserAgent(com.android.douyin.tv.net.Http.UA)
                    .setDefaultRequestProperties(headers);
            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build();

            final ExoPlayer exo = new ExoPlayer.Builder(getContext(), renderers)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(httpFactory)
                            .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(0)))
                    .setLoadControl(loadControl)
                    .setAudioAttributes(audioAttributes, true)
                    .build();
            player = exo;
            exo.setVideoTextureView(surface);
            exo.setVolume(1f);
            exo.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int playbackState) {
                    if (player != exo || released) return;
                    if (playbackState == Player.STATE_BUFFERING && wantPlay) {
                        scheduleLoadingSpinner();
                        if (renderedFirstFrame) {
                            handler.removeCallbacks(bufferStallTimeout);
                            handler.postDelayed(bufferStallTimeout, BUFFER_STALL_TIMEOUT_MS);
                        }
                    } else if (playbackState == Player.STATE_READY) {
                        prepared = true;
                        handler.removeCallbacks(bufferStallTimeout);
                        if (renderedFirstFrame) hideLoadingSpinner();
                        fitVideo(exo.getVideoSize());
                        applyAudioGainSettings();
                    } else if (playbackState == Player.STATE_ENDED) {
                        if (!wantPlay) return;
                        advanceStreamAsync(gen);
                    }
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    if (player != exo || released) return;
                    if (isPlaying) {
                        handler.removeCallbacks(bufferStallTimeout);
                        if (renderedFirstFrame) hideLoadingSpinner();
                    }
                }

                @Override public void onAudioSessionIdChanged(int audioSessionId) {
                    if (player != exo || released) return;
                    if (loudnessGainDb < 0) applyAudioGainSettings();
                    else applyAudioGain(audioSessionId);
                }

                @Override public void onVideoSizeChanged(VideoSize videoSize) {
                    if (player == exo && !released && videoSize != null) fitVideo(videoSize);
                }

                @Override public void onRenderedFirstFrame() {
                    if (player != exo || released) return;
                    renderedFirstFrame = true;
                    cancelTimeouts();
                    surface.setAlpha(1f);
                    hideCoverMask();
                    hideLoadingSpinner();
                    if (actions != null) actions.onLivePlaying();
                    if (wantPlay) startDanmaku();
                }

                @Override public void onPlayerError(PlaybackException error) {
                    if (player != exo || !wantPlay || released) return;
                    android.util.Log.w("dytv-live", "error=" + error.getErrorCodeName()
                            + " idx=" + urlIndex + " host=" + com.android.douyin.tv.util.Diag.host(currentUrl()));
                    retryOrAdvance(gen, error.getErrorCodeName());
                }
            });

            exo.setMediaItem(MediaItem.fromUri(url));
            exo.setPlayWhenReady(wantPlay);
            exo.prepare();
            handler.removeCallbacks(prepareTimeout);
            if (wantPlay) handler.postDelayed(prepareTimeout, FIRST_FRAME_TIMEOUT_MS);
        } catch (Throwable e) {
            android.util.Log.w("dytv-live", "prepare-failed " + e.getClass().getSimpleName()
                    + " idx=" + urlIndex + " host=" + com.android.douyin.tv.util.Diag.host(currentUrl()));
            retryOrAdvance(gen, "prepare-failed");
        }
    }

    private String currentUrl() {
        return urlIndex >= 0 && urlIndex < urls.length ? urls[urlIndex] : "";
    }

    /** 单条流失败先原地重试一次，仍失败才换下一条；全部失败才判定直播间不可用。 */
    private void retryOrAdvance(final long gen, final String reason) {
        handler.post(() -> {
            if (released || failed || !wantPlay || gen != prepareGeneration) return;
            if (urlIndex != retriedIndex) { retriedIndex = urlIndex; streamRetries = 0; }
            if (streamRetries < 1 && urlIndex < urls.length) {
                streamRetries++;
                android.util.Log.w("dytv-live", "retry idx=" + urlIndex + " host="
                        + com.android.douyin.tv.util.Diag.host(currentUrl()) + " reason=" + reason);
                handler.postDelayed(() -> {
                    if (released || failed || !wantPlay || gen != prepareGeneration) return;
                    prepare();
                }, 900L);
                return;
            }
            releasePlayer();
            urlIndex++;
            if (urlIndex < urls.length) {
                startRoomTimeout();
                prepare();
            } else {
                markLiveUnavailable("当前直播已中断或关闭");
            }
        });
    }

    private void advanceStreamAsync(final long gen) {
        handler.post(() -> {
            if (released || failed || !wantPlay || gen != prepareGeneration) return;
            releasePlayer();
            urlIndex++;
            prepare();
        });
    }

    private void fitVideo(VideoSize size) {
        if (size == null || size.width <= 0 || size.height <= 0) return;
        final int vw = size.pixelWidthHeightRatio != 1f
                ? Math.max(1, Math.round(size.width * size.pixelWidthHeightRatio))
                : size.width;
        final int vh = size.height;
        int pw = getWidth(), ph = getHeight();
        if (pw <= 0 || ph <= 0) {
            post(() -> fitVideo(size));
            return;
        }
        float scale = Math.min(pw / (float) vw, ph / (float) vh);
        int w = Math.round(vw * scale);
        int h = Math.round(vh * scale);
        LayoutParams lp = (LayoutParams) surface.getLayoutParams();
        if (lp.width == w && lp.height == h) return;
        lp.width = w;
        lp.height = h;
        lp.gravity = Gravity.CENTER;
        surface.setLayoutParams(lp);
    }

    private void showError(String msg) {
        hideLoadingSpinner();
        error.setText(msg);
        error.setVisibility(VISIBLE);
    }

    public boolean isPlaying() {
        if (wantPlay) return true;
        try {
            return player != null && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public void play() {
        if (released) return;
        wantPlay = true;
        paintCenterToggle();
        if (infoVisible) resetInfoTimeout();
        startDanmaku();
        if (failed) {
            if (room != null && actions != null) {
                final LiveRoom bad = room;
                post(() -> { if (room == bad && actions != null) actions.onLiveUnavailable(bad); });
            }
            return;
        }
        if (player == null && urls.length > 0) {
            showCoverMask();
            scheduleLoadingSpinner();
            startRoomTimeout();
            prepare();
            return;
        }
        // 停太久再续播，画面会一直落后直播（FLV 没有追赶机制），直接重连接最新流
        long pausedForMs = pauseAt > 0 ? android.os.SystemClock.elapsedRealtime() - pauseAt : 0L;
        pauseAt = 0L;
        if (player != null && pausedForMs > LIVE_RESUME_RELOAD_MS) {
            releasePlayer();
            showCoverMask();
            scheduleLoadingSpinner();
            startRoomTimeout();
            prepare();
            return;
        }
        if (player != null) {
            player.setVolume(1f);
            player.setPlayWhenReady(true);
            player.play();
            if (!renderedFirstFrame) {
                showCoverMask();
                scheduleLoadingSpinner();
                startRoomTimeout();
            }
        }
    }

    public void pause() {
        pause(false);
    }

    public void pauseSilently() {
        pause(true);
    }

    private void pause(boolean silent) {
        wantPlay = false;
        paintCenterToggle();
        stopDanmaku();
        handler.removeCallbacks(hideInfo);
        handler.removeCallbacks(prepareTimeout);
        hideLoadingSpinner();
        if (silent) {
            // 切页或退后台：解码器和连接都放掉，回来重新起流
            releasePlayer();
            applyInfoVisibilityNow(touchUi, false);
            return;
        }
        // 用户暂停：只停播放，不释放、也不动 surface 的 alpha，
        // 最后一帧就留在 TextureView 上（和点播页同一条路，不额外抓帧）
        pauseAt = android.os.SystemClock.elapsedRealtime();
        if (player != null) {
            try {
                player.setPlayWhenReady(false);
                player.pause();
            } catch (Throwable ignored) {}
        }
        showInfo();
        if (!touchUi && !hasControlFocus()) focusCenterToggle();
    }

    public void flash(String msg) {
        Ui.notice(this, msg);
    }

    private void startDanmaku() {
        if (room == null || room.id == null || room.id.isEmpty()) return;
        if (danmakuClient != null && room.id.equals(danmakuRoomId)) return;
        stopDanmaku();
        danmaku.clear();
        danmakuQueue.clear();
        danmaku.setPaused(false);
        danmakuRoomId = room.id;
        final String startedRoom = room.id;
        final long generation = danmakuGeneration;
        LiveDanmakuClient client = new LiveDanmakuClient(
                room.id, room.webRid, App.get().api().cookies(),
                (nick, content) -> handler.post(() -> {
                    if (released || generation != danmakuGeneration
                            || !startedRoom.equals(danmakuRoomId)) return;
                    String line = nick == null || nick.isEmpty() ? content : nick + "：" + content;
                    if (danmakuQueue.size() >= 60) danmakuQueue.pollFirst();
                    danmakuQueue.addLast(line);
                }));
        danmakuClient = client;
        client.start();
        handler.removeCallbacks(danmakuPump);
        handler.postDelayed(danmakuPump, 200);
    }

    private void stopDanmaku() {
        danmakuGeneration++;
        handler.removeCallbacks(danmakuPump);
        danmakuQueue.clear();
        if (danmakuClient != null) {
            danmakuClient.stop();
            danmakuClient = null;
        }
        danmakuRoomId = "";
    }

    private void releasePlayer() {
        prepareGeneration++;
        handler.removeCallbacks(prepareTimeout);
        prepared = false;
        renderedFirstFrame = false;
        pauseAt = 0L;
        releaseLoudnessEnhancer();
        if (player != null) {
            try { player.clearVideoTextureView(surface); } catch (Throwable ignored) {}
            try { player.stop(); } catch (Throwable ignored) {}
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        if (surface != null) surface.setAlpha(0f);
    }

    public void applyAudioGainSettings() {
        loudnessGainDb = App.get() != null ? App.get().store().liveAudioGainDb() : 0;
        if (player != null) applyAudioGain(player.getAudioSessionId());
    }

    private void applyAudioGain(int sessionId) {
        if (sessionId == 0) return;
        if (loudnessEnhancer != null && loudnessSessionId != sessionId) releaseLoudnessEnhancer();
        if (loudnessGainDb <= 0) {
            releaseLoudnessEnhancer();
            return;
        }
        try {
            if (loudnessEnhancer == null) {
                loudnessEnhancer = new android.media.audiofx.LoudnessEnhancer(sessionId);
                loudnessSessionId = sessionId;
            }
            loudnessEnhancer.setTargetGain(loudnessGainDb * 100);
            loudnessEnhancer.setEnabled(true);
        } catch (Throwable t) {
            releaseLoudnessEnhancer();
        }
    }

    private void releaseLoudnessEnhancer() {
        if (loudnessEnhancer != null) {
            try { loudnessEnhancer.setEnabled(false); } catch (Throwable ignored) {}
            try { loudnessEnhancer.release(); } catch (Throwable ignored) {}
            loudnessEnhancer = null;
        }
        loudnessSessionId = 0;
    }

    public boolean hasRenderedFrame() {
        return renderedFirstFrame && !released;
    }

    public void release() {
        released = true;
        stopDanmaku();
        hideLoadingSpinner();
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
    }
}
