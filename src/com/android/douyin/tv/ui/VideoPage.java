package com.android.douyin.tv.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.media.MediaCodecInfo;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;

import com.android.douyin.tv.App;
import com.android.douyin.tv.MainActivity;
import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.ui.widget.FocusScrollView;
import com.android.douyin.tv.ui.widget.LoadMoreFoot;
import com.android.douyin.tv.ui.widget.ProfileHeader;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Diag;
import com.android.douyin.tv.util.PlayProbe;
import com.android.douyin.tv.util.PlayRoute;
import com.android.douyin.tv.util.VideoCache;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 全屏视频页：Media3 ExoPlayer（4K 走 SurfaceView，其余 TextureView 无感切集预热 + SimpleCache）+ 自动隐藏控制层。 */
public class VideoPage extends FrameLayout {
    public interface Listener {
        void onProgress(VideoPage page, long positionMs, long durationMs);
    }

    public interface Actions {
        void onLike();
        void onCollect();
        void onShare();
        void onProfile();
        void onControls();
        void onPlaybackSettings();
        void onDanmakuSettings();
        void onSeek(int seconds);
        void onPlayPause();
        void onRotate();
        void onToggleFullscreen();
        void onExitToNavigation();
        void onPlaybackError(Aweme a);
        void onVideoPlaying();
        void onChromeHidden();
        void onChromeVisibilityChanged(boolean visible);

        /** 右侧面板（评论/创作者）开合：宿主据此把顶栏收进左侧。 */
        default void onSidePanelChanged(boolean open) {}

        /** 创作者面板里点了某个作品：把该作者的作品列表从这一条开始播。src 是被点的卡片。 */
        default void onCreatorPostPicked(java.util.List<Aweme> posts, int index, View src) {}

        /** 合集面板里点了某一集：把合集列表从这一集开始播（宿主负责显示返回按钮）。 */
        default void onMixEpisodePicked(java.util.List<Aweme> episodes, int index, String mixName, View src) {}
    }

    private static final long CHROME_TIMEOUT_MS = 4500L;
    private static final long LONG_LOADING_DELAY_MS = 1500L;
    /** 起播无进展检查间隔；有数据增长则继续等，最长 STARTUP_MAX_WAIT_MS。 */
    private static final long STARTUP_WATCHDOG_MS = 15000L;
    private static final long STARTUP_MAX_WAIT_MS = 45000L;
    /** 已起播后重新缓冲：缓冲位置持续不增长才换源。 */
    private static final long REBUFFER_WATCHDOG_MS = 15000L;
    /** READY 但迟迟不出首帧（解码器/TextureView 异常）的兜底。低端机放宽，别误判成坏源。 */
    private static long firstFrameWatchdogMs() {
        return Ui.lowEnd() ? 18000L : 10000L;
    }
    /** 首帧之后推迟多久再开滚动弹幕，避开起播时解码器/音频轨爬坡那一段。 */
    private static final long DANMAKU_START_DELAY_MS = 1200L;
    private static final long BUFFER_PROGRESS_BYTES = 128L * 1024L;

    /** 双解码器预热自适应开关：若老电视仅支持单路硬解导致后台预热失败，自动降级为仅磁盘缓存预载。 */
    private static boolean standbyDecoderAllowed = true;
    private static int standbyDecoderErrors = 0;

    /** 双播放器预热会抢硬解：默认只在设置项显式开启时才用，低端机一律不用。 */
    public static boolean canUseStandbyDecoder() {
        if (!standbyDecoderAllowed || Ui.lowEnd()) return false;
        try {
            return App.get() != null && App.get().store().standbyPreload();
        } catch (Throwable t) {
            return false;
        }
    }

    public Aweme item;
    private final android.widget.ImageView coverView;
    /** 4K 片源走它：独立硬件层，4K 帧不用再经 GPU 纹理合成，大屏上不掉帧。 */
    private final SurfaceView surfaceView;
    private final TextureView textureView;
    /** 图文的动图（实况图）图层：第一次真的遇到动图才创建，没开图文/没动图的用户零开销。 */
    private LivePhotoView livePhoto;
    private final DouyinLoader spinner;
    private final FrameLayout centerToggle;
    private final IconView centerToggleIcon;
    private final TextView author;
    private final TextView desc;
    private final Ui.IconButton diggLabel;
    private final Ui.IconButton authorLabel;
    private final Ui.IconButton shareLabel;
    private final Ui.IconButton commentLabel;
    private final Ui.IconButton collectLabel;
    private FrameLayout commentPanel;
    private LinearLayout commentListBox;
    private TextView commentTitle;
    private TextView commentCountText;
    private DouyinLoader commentSpinner;
    private FocusScrollView commentScroll;
    private boolean commentsOpen;
    private int commentGeneration;
    /** 评论分页：游标 + 是否还有更多 + 正在拉（滚到底才发请求，不预取）。 */
    private long commentCursor;
    private boolean commentHasMore;
    private boolean commentLoadingMore;
    private String commentLoadedId = "";
    /** 触屏版：右侧创作者面板（和评论面板同一位置，二选一）。 */
    private CreatorPanel creatorPanel;
    /** 触屏版：右侧合集面板（集数列表），与评论/创作者同一位置。 */
    private FrameLayout mixPanel;
    private LinearLayout mixBody;
    private boolean mixOpen;
    private boolean mixFocusPending;
    private String mixLoadedId = "";
    private String mixPlayingName = "";
    private final List<Aweme> mixItems = new ArrayList<>();
    private long mixCursor;
    private boolean mixHasMore;
    private boolean mixLoadingMore;
    /** 可翻页面板的「加载更多」小标，各留一只复用。 */
    private LoadMoreFoot commentFoot, mixFoot;
    private String mixSuffix = "";
    private Ui.IconButton mixButton;
    /** 一级评论 + 每条下面内联展开的回复（和抖音一样在评论行下方展开）。 */
    private final List<com.android.douyin.tv.model.CommentItem> rootComments = new ArrayList<>();
    private final List<CommentThread> commentThreads = new ArrayList<>();
    /** 当前能获得焦点的评论行：一级评论行 + 已展开的回复行/收起按钮（遥控上下键按它走）。 */
    private final List<View> commentFocus = new ArrayList<>();
    private int activeRow = 0;

    /** 一条一级评论及其下方内联回复区的状态。 */
    private static final class CommentThread {
        final com.android.douyin.tv.model.CommentItem root;
        final View row;
        /** 评论行下面的「展开 N 条回复」那一行：展开后整行隐藏。 */
        final View expandRow;
        final LinearLayout repliesCol;
        final List<com.android.douyin.tv.model.CommentItem> replies = new ArrayList<>();
        final List<View> replyViews = new ArrayList<>();
        boolean expanded, loading, hasMore;
        /** 当前显示前几条回复（每次「展开更多」只多显示 5 条）。 */
        int shown;
        long cursor;

        CommentThread(com.android.douyin.tv.model.CommentItem root, View row, View expandRow,
                      LinearLayout repliesCol) {
            this.root = root;
            this.row = row;
            this.expandRow = expandRow;
            this.repliesCol = repliesCol;
        }
    }
    private final LinearLayout rightRail;
    private final List<View> controlButtons = new ArrayList<>();

    private int rotationDegrees = 0;
    private int videoW = 0, videoH = 0;
    /** 触屏版打开评论面板时的画面可用宽度（-1 = 全宽）。 */
    private int mediaClipWidth = -1;
    /** 触屏版右侧面板占屏幕宽度的比例（评论、创作者共用）。 */
    public static final float COMMENT_PANEL_RATIO = 0.34f;
    /** 画面让位与面板滑入用同一时长，两个动画才像一套。 */
    private static final int PANEL_ANIM_MS = 150;
    private ValueAnimator layoutAnim;
    private final TextView time;
    private TextView errorTitle;
    private TextView errorHint;
    private final View bottomGrad;
    private final LinearLayout bottomText;

    private final SeekLine seek;
    private final View errorBox;
    private final DanmakuView danmaku;
    /** 真弹幕时间轴：按 offsetMs 挂在播放进度上，不再是"评论一条条定时滚"。 */
    private final List<com.android.douyin.tv.model.DanmakuItem> danmakuTimeline = new ArrayList<>();
    private int danmakuPos;
    private long danmakuLastPos = -1L;
    private long danmakuGeneration;

    private ExoPlayer player;
    private List<String> urls = new ArrayList<>();
    private int urlIndex = 0;
    private boolean prepared;
    /** 触摸屏长按临时倍速（0 = 用设置里的倍速）。 */
    private float tempSpeed;
    private boolean renderedFirstFrame;
    /** 图文作品的当前图片序号（视频作品恒为 0）。 */
    private int imageIndex;
    /** 图文背景音乐：只在图文作品里存在，视频一律不用。 */
    private android.media.MediaPlayer imageMusic;
    /** 这条图文的背景音乐重建过几次（失败重试用，换作品清零）。 */
    private int musicRetry;
    private boolean failed;
    private boolean wantPlay;
    private boolean userPaused;
    private boolean standbyMode;
    private boolean detailRefreshed;
    private long itemGeneration;
    /** 播放地址预探测的代次：快速滑动时用来丢弃过期结果。 */
    private int probeGeneration;
    /** 预探测进行中：此时先不开播，避免 play() 抢跑后又按探测结果重建一次。 */
    private boolean probePending;
    private long restorePosition;
    private boolean released;
    private long attemptStarted;
    private long lastBufferedPosition;
    private long rebufferStartPosition;
    /** 本条视频已经「自动降档」过一次，避免反复重载。 */
    private boolean auto4kDowngraded;
    /** 本条视频起播后的重缓冲次数：4K 连断两次就认为这台机器扛不住 4K。 */
    private int playbackRebuffers;
    private long lastTickSec = -1;
    private boolean tickerRunning;
    private boolean chromeVisible = false;
    /** 触屏版双指放大后的沉浸态：所有菜单隐藏，只剩视频画面。 */
    private boolean touchImmersive;
    private boolean spinnerScheduled;
    public boolean liked;

    private Listener listener;
    private Actions actions;
    private Runnable ended;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideChromeTask = () -> {
        if (chromeVisible && !userPaused && wantPlay) hideChrome();
    };
    private final Runnable delayedSpinner = this::showDelayedSpinner;

    private void showCoverMask() {
        coverView.animate().cancel();
        coverView.setAlpha(1f);
        coverView.setVisibility(VISIBLE);
    }

    private void hideCoverMask() {
        coverView.animate().cancel();
        // 没有封面底图时也走淡出：先留一层黑，等真首帧到了再退，
        // 避免"直接撤掉封面"把上一段视频的残留帧露出来。
        // 淡出期间是整屏 RGBA 混合，老 GPU 吃不住，110ms 足够遮住切换又少画几帧。
        coverView.animate().alpha(0f).setDuration(110)
                .withEndAction(() -> coverView.setVisibility(GONE)).start();
    }

    private void scheduleLoadingSpinner() {
        if (released || standbyMode || !wantPlay || failed
                || spinnerScheduled || spinner.getVisibility() == VISIBLE) return;
        spinnerScheduled = true;
        handler.postDelayed(delayedSpinner, LONG_LOADING_DELAY_MS);
    }

    private void showDelayedSpinner() {
        spinnerScheduled = false;
        if (released || standbyMode || !wantPlay || failed) return;
        if (!renderedFirstFrame || (player != null && player.getPlaybackState() == Player.STATE_BUFFERING)) {
            spinner.setVisibility(VISIBLE);
        }
    }

    private void hideLoadingSpinner() {
        spinnerScheduled = false;
        handler.removeCallbacks(delayedSpinner);
        spinner.setVisibility(GONE);
    }

    private final Runnable startupTimeout = () -> {
        if (player == null || released || standbyMode || !wantPlay || failed) return;
        if (prepared) return; // READY 后交给首帧 watchdog
        long now = SystemClock.elapsedRealtime();
        long buffered = safeBufferedPosition(player);
        boolean progressing = buffered >= lastBufferedPosition + BUFFER_PROGRESS_BYTES;
        if (progressing && now - attemptStarted < STARTUP_MAX_WAIT_MS) {
            lastBufferedPosition = buffered;
            scheduleStartupWatchdog(STARTUP_WATCHDOG_MS);
            return;
        }
        Diag.w("player", "startup-watchdog buffered=" + buffered
                + " idx=" + urlIndex + " elapsed=" + (now - attemptStarted));
        tryNextUrl();
    };
    private final Runnable bufferTimeout = () -> {
        if (player == null || !wantPlay || released || standbyMode || failed) return;
        if (player.getPlaybackState() != Player.STATE_BUFFERING) return;
        long buffered = safeBufferedPosition(player);
        if (buffered >= rebufferStartPosition + BUFFER_PROGRESS_BYTES) {
            rebufferStartPosition = buffered;
            scheduleRebufferWatchdog();
            return;
        }
        Diag.w("player", "rebuffer-watchdog buffered=" + buffered + " idx=" + urlIndex);
        restorePosition = position();
        tryNextUrl();
    };
    private final Runnable firstFrameTimeout = () -> {
        if (player == null || released || standbyMode || !wantPlay || renderedFirstFrame || failed) return;
        int state = player.getPlaybackState();
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return;
        Diag.w("player", "first-frame-watchdog state=" + state
                + " prepared=" + prepared + " idx=" + urlIndex);
        if (prepared) restorePosition = Math.max(restorePosition, position());
        tryNextUrl();
    };

    private void scheduleStartupWatchdog(long delayMs) {
        handler.removeCallbacks(startupTimeout);
        handler.postDelayed(startupTimeout, delayMs);
    }

    private void scheduleRebufferWatchdog() {
        handler.removeCallbacks(bufferTimeout);
        handler.postDelayed(bufferTimeout, REBUFFER_WATCHDOG_MS);
    }

    private void scheduleFirstFrameWatchdog() {
        handler.removeCallbacks(firstFrameTimeout);
        if (released || standbyMode || !wantPlay || renderedFirstFrame || failed) return;
        handler.postDelayed(firstFrameTimeout, firstFrameWatchdogMs());
    }

    private static long safeBufferedPosition(ExoPlayer p) {
        try {
            long v = p.getBufferedPosition();
            return v == C.TIME_UNSET || v < 0 ? 0 : v;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean isSoftwareDecoder(String decoderName) {
        if (decoderName == null) return false;

        String n = decoderName.toLowerCase(Locale.US);
        return n.startsWith("c2.android.") || n.contains(".sw.") || n.contains("software");
    }

    private static boolean isDecoderError(PlaybackException error) {
        if (error == null) return false;
        int code = error.errorCode;
        return code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || code == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                || code == PlaybackException.ERROR_CODE_DECODING_FAILED;
    }

    public static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 2.5f, 3f};
    public static final String[] SPEED_LABELS = {"1.0x", "1.25x", "1.5x", "2.0x", "2.5x", "3.0x"};
    public static final int[] ROTATIONS = {0, 90, 180, 270};
    public static final String[] ROTATION_LABELS = {"默认 (0°)", "顺时针 90°", "翻转 180°", "逆时针 270°"};

    public static String rotationLabel(int deg) {
        int norm = ((deg % 360) + 360) % 360;
        for (int i = 0; i < ROTATIONS.length; i++) {
            if (ROTATIONS[i] == norm) return ROTATION_LABELS[i];
        }
        return ROTATION_LABELS[0];
    }

    public static int speedIndex() {
        int v = App.get().store().speedIndex();
        return Math.max(0, Math.min(SPEEDS.length - 1, v));
    }

    public static String speedLabel() {
        return SPEED_LABELS[speedIndex()];
    }

    /** 播放条三种显示方式的文案，索引与 Store.seekMode 一致。 */
    public static String seekModeLabel(int mode) {
        if (mode == 1) return "常驻";
        if (mode == 2) return "不显示";
        return "跟随菜单";
    }

    public VideoPage(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        setClipChildren(false);

        // 两层渲染面：4K 走 SurfaceView（硬件层直出），其余仍走 TextureView（预热后切页不闪）。
        // SurfaceView 默认在窗口之下，封面/弹幕/菜单这些窗口内的图层照样盖在它上面。
        surfaceView = new SurfaceView(c);
        surfaceView.setVisibility(GONE);
        addView(surfaceView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // TextureView 是视图层级内的图层，不会像 SurfaceView 那样另开独立硬件层；
        // 标成不透明可以让合成器省掉一次混合，老电视的 GPU 更省力。
        textureView = new TextureView(c);
        try { textureView.setOpaque(true); } catch (Throwable ignored) {}
        textureView.setVisibility(VISIBLE);
        addView(textureView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // 封面层放在 TextureView 之上：
        // 1) TextureView 始终 VISIBLE + alpha=1，保证后台预热也能正常分配 SurfaceTexture 并渲染首帧；
        // 2) 首帧就绪前由不透明黑底+当前视频封面遮住旧帧，既不黑屏也不闪旧画面；
        // 3) 预热完成触发 onRenderedFirstFrame() 后立刻隐藏封面，切入时 0ms 直出真画面、不闪封面。
        coverView = new android.widget.ImageView(c);
        coverView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        coverView.setBackgroundColor(Color.BLACK);
        coverView.setVisibility(VISIBLE);
        addView(coverView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // 不再铺底部黑色渐变：文字靠自身轻微的投影保持可读
        bottomGrad = new View(c);
        addView(bottomGrad, new LayoutParams(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM));

        danmaku = new DanmakuView(c);
        danmaku.setTopInsetPx(Ui.dp(c, 55));
        addView(danmaku, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        spinner = new DouyinLoader(c);
        LayoutParams sp = new LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36));
        sp.gravity = Gravity.CENTER;
        spinner.setVisibility(GONE);
        addView(spinner, sp);

        // 中间播放按钮：触屏版只在暂停时露出一个大的播放图标，播放中不出现任何按钮
        final boolean touchUi = Ui.hasTouch(c);
        centerToggle = new FrameLayout(c);
        centerToggle.setId(View.generateViewId());
        centerToggle.setFocusable(false);
        centerToggle.setClickable(true);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(centerToggle);
        centerToggle.setContentDescription("播放或暂停");
        int ctIconDp = touchUi ? 104 : 32;
        centerToggleIcon = new IconView(c, IconView.PAUSE, ctIconDp);
        if (touchUi) {
            // 和右侧栏图标同一档投影，再整只降成半透明（压在视频上不抢画面）
            centerToggleIcon.setSoftShadow(0x4D000000, 0f, 1f);
        }
        centerToggle.addView(centerToggleIcon,
                new LayoutParams(Ui.dp(c, ctIconDp), Ui.dp(c, ctIconDp), Gravity.CENTER));
        centerToggle.setOnClickListener(v -> {
            if (actions != null) actions.onPlayPause();
            resetChromeTimeout();
        });
        centerToggle.setOnFocusChangeListener((v, has) -> {
            paintCenterToggle();
            if (has) resetChromeTimeout();
        });
        paintCenterToggle();
        int ctBoxDp = touchUi ? ctIconDp + 12 : 72;
        addView(centerToggle, new LayoutParams(Ui.dp(c, ctBoxDp), Ui.dp(c, ctBoxDp), Gravity.CENTER));

        errorBox = buildError();
        LayoutParams ep = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ep.gravity = Gravity.CENTER;
        errorBox.setVisibility(GONE);
        addView(errorBox, ep);

        // 底部文字块：三行左对齐、同一宽度（屏宽 40%）
        bottomText = Ui.column(c);
        bottomText.setClipChildren(false);
        Ui.padding(bottomText, 20, 14, 8, 16);
        int screenWidth = c.getResources().getDisplayMetrics().widthPixels;
        // 文字可用宽度：屏宽 40%（不含左右内边距）
        int textBlockW = Math.max(Ui.dp(c, 180), Math.round(screenWidth * 0.40f)) + Ui.dp(c, 28);

        // 第一行：创作者名（只有文字，不带头像），比标题大一号
        author = Ui.text(c, "", 15f, 0xF2FFFFFF, true);
        author.setSingleLine(true);
        author.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.shadowText(author);
        bottomText.addView(author, Ui.lp(-1, -2));

        // 第二行：标题，最多两行
        desc = Ui.text(c, "", 13f, 0xCCFFFFFF, false);
        desc.setMaxLines(2);
        desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // 主标题阴影比副文字重一档，压在亮画面上也不糊
        desc.setShadowLayer(Ui.dp(c, 3), 0, Ui.dp(c, 1), 0x80000000);
        desc.setIncludeFontPadding(false);
        bottomText.addView(desc, Ui.margin(-1, -2, 0, Ui.dp(c, 8), 0, 0));

        // 第三行：播放时间（合集信息接在时间后面，不另占一行）
        time = Ui.text(c, "00:00 / 00:00", 11f, 0xA6FFFFFF, false);
        com.android.douyin.tv.compat.Compat.fontFeature(time, "tnum");
        time.setSingleLine(true);
        time.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.shadowMeta(time);
        bottomText.addView(time, Ui.margin(-1, -2, 0, Ui.dp(c, 8), 0, 0));
        addView(bottomText, new LayoutParams(textBlockW, -2, Gravity.BOTTOM | Gravity.START));

        rightRail = Ui.column(c);
        rightRail.setGravity(Gravity.CENTER_HORIZONTAL);
        rightRail.setClipChildren(false);
        rightRail.setClipToPadding(false);
        // 右栏三个按钮只显示数字（抖音手机版的观感），数字取自作品统计，见 setAweme
        authorLabel = actionButton(rightRail, "作者", "作者主页", IconView.USER, false, () -> {
            // 触屏版在右侧滑出创作者面板，视频继续播；电视版仍整页打开
            if (Ui.hasTouch(getContext())) openCreatorPanel();
            else actions.onProfile();
        });
        diggLabel = actionButton(rightRail, "0", "点赞", IconView.HEART, true, () -> actions.onLike());
        commentLabel = actionButton(rightRail, "0", "评论", IconView.COMMENT, false, () -> toggleComments());
        collectLabel = actionButton(rightRail, "0", "收藏", IconView.STAR, true, () -> actions.onCollect());
        collectLabel.setActiveColor(Ui.COLLECT_GOLD);
        shareLabel = actionButton(rightRail, "0", "扫码分享", IconView.SHARE, false, () -> actions.onShare());
        // 合集入口：只有当前视频属于合集时出现，点开是集数列表；排在旋转按钮上面
        mixButton = actionButton(rightRail, "", "剧集列表", IconView.COLLECT, false, this::toggleMixPanel);
        mixButton.setVisibility(GONE);
        Ui.IconButton rotateBtn = actionButton(rightRail, "", "画面旋转", IconView.REFRESH, false, () -> actions.onRotate());
        Ui.IconButton settingBtn = actionButton(rightRail, "", "播放与弹幕设置", IconView.SETTING, false, () -> actions.onPlaybackSettings());
        LayoutParams railLp = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        railLp.rightMargin = Ui.dp(c, 12);
        railLp.bottomMargin = Ui.dp(c, 22);
        addView(rightRail, railLp);

        seek = new SeekLine(c);
        seek.setEdgeToEdge(true);
        addView(seek, new LayoutParams(-1, Ui.dp(c, 3), Gravity.BOTTOM));
        // 评论面板按需创建（见 ensureCommentPanel）：大多数视频不会打开评论
        // 触屏版一进来就把菜单展开，并且一直显示
        applyChromeVisibilityNow(Ui.hasTouch(c), false);
    }

    // ------------------------------------------------------------ 评论面板

    private void ensureCommentPanel() {
        if (commentPanel == null) buildCommentPanel(getContext());
    }

    private void buildCommentPanel(Context c) {
        commentPanel = new FrameLayout(c);
        commentPanel.setVisibility(GONE);

        boolean touchUi = Ui.hasTouch(c);
        LinearLayout box = Ui.column(c);
        // 触屏版贴边铺满，用直角，且不要透明（视频透过面板会花）
        box.setBackground(Ui.round(c, touchUi ? 0xFF161719 : 0xF2161719, touchUi ? 0 : 20));
        Ui.padding(box, touchUi ? 16 : 26, touchUi ? (panelCoversScreen() ? 66 : 10) : 22,
                touchUi ? 16 : 26, touchUi ? 8 : 18);

        // 顶部一条：左边是大标题，右边一个关闭
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        commentTitle = Ui.bold(c, "评论", 19, Ui.TEXT);
        commentTitle.setSingleLine(true);
        commentTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(commentTitle, Ui.lp(0, -2, 1f));
        commentSpinner = new DouyinLoader(c);
        commentSpinner.setVisibility(GONE);
        head.addView(commentSpinner, Ui.lp(Ui.dp(c, 16), Ui.dp(c, 16)));
        if (touchUi) {
            FrameLayout closeBox = new FrameLayout(c);
            closeBox.setClickable(true);
            closeBox.setFocusable(false);
            closeBox.setContentDescription("关闭评论");
            IconView closeIcon = new IconView(c, IconView.CLOSE, 18);
            closeIcon.setColor(0xFFE6E6E6);
            closeIcon.setFocusable(false);
            closeBox.addView(closeIcon, new FrameLayout.LayoutParams(
                    Ui.dp(c, 18), Ui.dp(c, 18), Gravity.CENTER));
            closeBox.setOnClickListener(v -> closeComments());
            LinearLayout.LayoutParams cp = Ui.lpm(Ui.dp(c, 34), Ui.dp(c, 34));
            cp.leftMargin = Ui.dp(c, 6);
            head.addView(closeBox, cp);
        }
        box.addView(head, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 6)));

        // 居中评论数（大屏抖音就这一行小字，不占地方）
        commentCountText = Ui.text(c, "", 12f, 0x8AFFFFFF, false);
        commentCountText.setGravity(Gravity.CENTER);
        box.addView(commentCountText, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 4)));

        commentScroll = new FocusScrollView(c);
        commentScroll.setVerticalScrollBarEnabled(false);
        commentScroll.setClipToPadding(false);
        // 滚到接近底部继续拉下一页评论（和列表页、侧栏共用同一个机制）
        commentScroll.setOnNearBottom(this::loadMoreComments);
        commentListBox = Ui.column(c);
        commentListBox.setClipChildren(false);
        commentScroll.addView(commentListBox, new FrameLayout.LayoutParams(-1, -2));
        box.addView(commentScroll, Ui.lp(-1, 0, 1f));

        if (touchUi) {
            // 底部固定的输入条：视觉上和抖音一致，点它先去右侧（暂未开放输入）
            LinearLayout bar = Ui.row(c);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setBackground(Ui.round(c, 0xFF2B2B2F, 22));
            Ui.padding(bar, 16, 0, 12, 0);
            TextView ph = Ui.text(c, "发条评论，和大家一起讨论", 13f, 0x8AFFFFFF, false);
            ph.setSingleLine(true);
            bar.addView(ph, Ui.lp(0, -2, 1f));
            LinearLayout.LayoutParams bp = Ui.lpm(-1, Ui.dp(c, 42));
            bp.topMargin = Ui.dp(c, 8);
            box.addView(bar, bp);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                sidePanelWidth(), -1, Gravity.END);
        // 触屏版：卡片贴满右侧全高，不留四周白边
        int m = touchUi ? 0 : Ui.dp(c, 14);
        lp.topMargin = m;
        lp.bottomMargin = m;
        lp.rightMargin = m;
        commentPanel.addView(box, new FrameLayout.LayoutParams(-1, -1));
        addView(commentPanel, lp);
    }

    public boolean isCommentsOpen() {
        return commentsOpen;
    }

    /** 触摸点是否落在评论面板里（用于点击别处收起面板）。 */
    public boolean commentPanelContains(float fx, float fy) {
        if (commentPanel == null || commentPanel.getVisibility() != VISIBLE) return false;
        float x = commentPanel.getLeft() + getX();
        float y = commentPanel.getTop() + getY() + getTranslationY();
        return fx >= x && fx <= x + commentPanel.getWidth()
                && fy >= y && fy <= y + commentPanel.getHeight();
    }

    private void toggleComments() {
        if (commentsOpen) closeComments();
        else openComments();
    }

    public void openComments() {
        if (commentsOpen) return;
        if (isCreatorOpen()) closeCreatorPanel();
        if (mixOpen) closeMixPanel();
        ensureCommentPanel();
        applyCommentLayout(true);
        commentsOpen = true;
        hideChrome();
        slidePanel(commentPanel, true);
        if (actions != null) actions.onSidePanelChanged(true);
        if (item != null && !item.id.equals(commentLoadedId)) {
            commentLoadedId = item.id;
            commentListBox.removeAllViews();
            rootComments.clear();
            commentThreads.clear();
            commentFocus.clear();
            commentCursor = 0;
            commentHasMore = true;
            commentLoadingMore = false;
            commentSpinner.setVisibility(VISIBLE);
            paintCommentHead();
            loadComments(item, ++commentGeneration);
        } else if (!commentFocus.isEmpty()) {
            focusCommentRow(activeRow);
        }
    }

    public void closeComments() {
        if (!commentsOpen) return;
        commentsOpen = false;
        commentGeneration++;
        if (commentFoot != null) commentFoot.hide();
        slidePanel(commentPanel, false);
        applyCommentLayout(isCreatorOpen());
        if (actions != null) actions.onSidePanelChanged(isCreatorOpen());
        if (!requestFocus()) {
            android.view.ViewParent p = getParent();
            if (p instanceof View) ((View) p).requestFocus();
        }
    }

    // ------------------------------------------------------------ 创作者面板（触屏版）

    public boolean isCreatorOpen() {
        return creatorPanel != null && creatorPanel.isOpen();
    }

    public boolean creatorPanelContains(float fx, float fy) {
        if (creatorPanel == null || creatorPanel.getVisibility() != VISIBLE) return false;
        float x = creatorPanel.getLeft() + getX();
        float y = creatorPanel.getTop() + getY() + getTranslationY();
        return fx >= x && fx <= x + creatorPanel.getWidth()
                && fy >= y && fy <= y + creatorPanel.getHeight();
    }

    public boolean mixPanelContains(float fx, float fy) {
        if (mixPanel == null || mixPanel.getVisibility() != VISIBLE) return false;
        float x = mixPanel.getLeft() + getX();
        float y = mixPanel.getTop() + getY() + getTranslationY();
        return fx >= x && fx <= x + mixPanel.getWidth()
                && fy >= y && fy <= y + mixPanel.getHeight();
    }

    /** 右侧面板（评论 / 合集 / 创作者）统一宽度：触屏窄屏直接撑满全屏；否则最宽 380dp，窄屏按比例收。 */
    private int sidePanelWidth() {
        return sidePanelWidth(getContext());
    }

    public static int sidePanelWidth(Context c) {
        int sw = c.getResources().getDisplayMetrics().widthPixels;
        if (Ui.hasTouch(c) && sw < Ui.dp(c, 1000)) return sw;
        return Math.min(Ui.dp(c, 380), Math.round(sw * COMMENT_PANEL_RATIO));
    }

    /** 触摸小屏的侧栏铺满全屏，顶部要给全局菜单栏让出 56dp。 */
    private boolean panelCoversScreen() {
        Context c = getContext();
        int sw = c.getResources().getDisplayMetrics().widthPixels;
        return Ui.hasTouch(c) && sidePanelWidth() >= sw;
    }

    /** 横竖屏切换（onSizeChanged 宽度变了）时刷新侧栏宽度和顶部让位。 */
    private void refreshSidePanelGeometry() {
        Context c = getContext();
        int w = sidePanelWidth();
        boolean touch = Ui.hasTouch(c);
        for (View panel : new View[]{commentPanel, mixPanel, creatorPanel}) {
            if (panel == null) continue;
            ViewGroup.LayoutParams lp = panel.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams && lp.width != w) {
                lp.width = w;
                panel.setLayoutParams(lp);
            }
        }
        if (commentPanel != null && touch && commentPanel.getChildCount() > 0) {
            Ui.padding(commentPanel.getChildAt(0), 16, panelCoversScreen() ? 66 : 10, 16, 8);
        }
        if (mixBody != null && touch) {
            Ui.padding(mixBody, 0, panelCoversScreen() ? 56 : 0, 0, 24);
        }
    }

    private void ensureCreatorPanel() {
        if (creatorPanel != null) return;
        creatorPanel = new CreatorPanel(getContext(), new CreatorPanel.Listener() {
            @Override public void onPick(List<Aweme> posts, int index, View src) {
                if (actions != null) actions.onCreatorPostPicked(posts, index, src);
            }

            @Override public void onOpenChanged(boolean open) {
                if (open) {
                    applyCommentLayout(true, !instantPanelLayout);
                    if (actions != null) actions.onSidePanelChanged(true);
                    return;
                }
                applyCommentLayout(commentsOpen);
                if (actions != null) actions.onSidePanelChanged(commentsOpen);
                if (!requestFocus()) {
                    android.view.ViewParent p = getParent();
                    if (p instanceof View) ((View) p).requestFocus();
                }
            }

            @Override public void onOpenLive(LiveRoom room) {
                if (getContext() instanceof MainActivity) {
                    ((MainActivity) getContext()).openLiveRoom(room);
                }
            }
        });
        addView(creatorPanel, new FrameLayout.LayoutParams(
                CreatorPanel.panelWidth(getContext()), -1, Gravity.END));
    }

    private void openCreatorPanel() {
        if (isCreatorOpen()) return;
        Aweme a = item;
        String secUid = a == null || a.authorSecUid == null ? "" : a.authorSecUid.trim();
        if (secUid.isEmpty()) {
            if (actions != null) actions.onProfile();
            return;
        }
        if (commentsOpen) closeComments();
        if (mixOpen) closeMixPanel();
        ensureCreatorPanel();
        creatorPanel.open(secUid, a == null ? "" : a.authorName,
                a == null ? "" : a.authorAvatar,
                a != null && a.authorFollowerCount > 0 ? a.authorFollowerCount : -1);
    }

    public void closeCreatorPanel() {
        if (creatorPanel != null) creatorPanel.close();
    }

    /** 从创作者作品返回后恢复侧栏。 */
    public void restoreCreatorPanel() {
        if (isCreatorOpen()) return;
        instantPanelLayout = true;
        boolean restored = creatorPanel != null && creatorPanel.reopen();
        instantPanelLayout = false;
        if (!restored) openCreatorPanel();
    }

    /** 点了面板里的作品，要立刻进全屏：面板不播滑出动画，画面当场复位。 */
    private void closeCreatorPanelNow() {
        if (creatorPanel != null) creatorPanel.closeNow();
    }

    /** 面板当场收起：不播滑出动画，位置/画面一并复位。 */
    private void hidePanelNow(View panel) {
        if (panel == null) return;
        panel.animate().cancel();
        panel.setTranslationX(0f);
        panel.setVisibility(GONE);
    }
    // ------------------------------------------------------------ 合集面板

    private void ensureMixPanel() {
        if (mixPanel != null) return;
        Context c = getContext();
        mixPanel = new FrameLayout(c);
        mixPanel.setVisibility(GONE);
        mixPanel.setFocusable(true);
        mixPanel.setFocusableInTouchMode(false);
        // 触屏版侧栏不透明贴边；电视端和评论栏一样做成圆角浮动卡片
        boolean touchUi = Ui.hasTouch(c);
        if (touchUi) mixPanel.setBackgroundColor(0xFF161719);
        else mixPanel.setBackground(Ui.round(c, 0xF2161719, 20));
        FocusScrollView sv = new FocusScrollView(c);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        // 合集动辄几十集：滚到接近底部继续拉下一页
        sv.setOnNearBottom(this::loadMoreMix);
        mixBody = Ui.column(c);
        Ui.padding(mixBody, 0, panelCoversScreen() ? 56 : 0, 0, 24);
        sv.addView(mixBody, new FrameLayout.LayoutParams(-1, -2));
        mixPanel.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        // 合集面板宽度和评论/创作者面板一致；电视端四周留白和评论卡片一致
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(sidePanelWidth(), -1, Gravity.END);
        if (!touchUi) {
            int m = Ui.dp(c, 14);
            mlp.topMargin = m;
            mlp.bottomMargin = m;
            mlp.rightMargin = m;
        }
        addView(mixPanel, mlp);
    }

    private void toggleMixPanel() {
        if (mixOpen) closeMixPanel();
        else openMixPanel();
    }

    public boolean isMixOpen() {
        return mixOpen;
    }

    public void openMixPanel() {
        Aweme a = item;
        if (a == null || a.mixId == null || a.mixId.isEmpty() || mixOpen) return;
        if (commentsOpen) closeComments();
        if (isCreatorOpen()) closeCreatorPanel();
        ensureMixPanel();
        mixOpen = true;
        mixFocusPending = !Ui.hasTouch(getContext());
        mixPlayingName = a.mixName == null ? "" : a.mixName.trim();
        applyCommentLayout(true);
        mixPanel.bringToFront();
        slidePanel(mixPanel, true);
        // 电视端先把焦点收进合集面板，加载完成后再落到当前集
        if (mixFocusPending) mixPanel.requestFocus();
        if (actions != null) actions.onSidePanelChanged(true);
        if (!a.mixId.equals(mixLoadedId) || mixItems.isEmpty()) {
            mixLoadedId = a.mixId;
            renderMixLoading();
            loadMix(a.mixId);
        } else {
            renderMixList();
        }
    }

    public void closeMixPanel() {
        if (!mixOpen) return;
        mixOpen = false;
        mixFocusPending = false;
        if (mixFoot != null) mixFoot.hide();
        slidePanel(mixPanel, false);
        applyCommentLayout(commentsOpen);
        if (actions != null) actions.onSidePanelChanged(commentsOpen);
        if (!requestFocus()) {
            android.view.ViewParent p = getParent();
            if (p instanceof View) ((View) p).requestFocus();
        }
    }

    /** 点了面板里的某一集，要立刻进全屏：面板不播滑出动画，画面当场复位。 */
    private void closeMixPanelNow() {
        if (!mixOpen) return;
        mixOpen = false;
        mixFocusPending = false;
        if (mixFoot != null) mixFoot.hide();
        hidePanelNow(mixPanel);
        resetMediaLayout();
        if (actions != null) actions.onSidePanelChanged(commentsOpen);
        if (!requestFocus()) {
            android.view.ViewParent p = getParent();
            if (p instanceof View) ((View) p).requestFocus();
        }
    }

    private void renderMixLoading() {
        if (mixBody == null) return;
        Context c = getContext();
        mixBody.removeAllViews();
        mixBody.addView(mixHeader(c, ""), Ui.margin(-1, -2, Ui.dp(c, 22), Ui.dp(c, 18), Ui.dp(c, 22), 0));
        DouyinLoader bar = new DouyinLoader(c);
        LinearLayout.LayoutParams bp = Ui.lpm(Ui.dp(c, 30), Ui.dp(c, 30));
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        bp.topMargin = Ui.dp(c, 12);
        mixBody.addView(bar, bp);
    }

    /** 合集列表缓 3 分钟、最多留 3 个：一个月集动辄几十集，留多了纯占内存。 */
    private static final java.util.Map<String, com.android.douyin.tv.net.DouyinApi.AwemePage> MIX_CACHE =
            new java.util.HashMap<>();
    private static final java.util.Map<String, Long> MIX_CACHE_AT = new java.util.HashMap<>();
    private static final long MIX_CACHE_TTL_MS = 180000L;

    private void loadMix(final String mixId) {
        com.android.douyin.tv.net.DouyinApi.AwemePage cached = null;
        synchronized (MIX_CACHE) {
            Long at = MIX_CACHE_AT.get(mixId);
            if (at != null && System.currentTimeMillis() - at < MIX_CACHE_TTL_MS) cached = MIX_CACHE.get(mixId);
        }
        if (cached != null) {
            mixItems.clear();
            mixItems.addAll(cached.items);
            mixCursor = cached.nextCursor;
            mixHasMore = cached.hasMore && cached.nextCursor > 0;
            mixLoadingMore = false;
            renderMixList();
            return;
        }
        Async.run(() -> App.get().api().mixPage(mixId, 0), (page, error) -> {
            if (!mixOpen || !mixId.equals(mixLoadedId)) return;
            mixItems.clear();
            if (page != null && !page.items.isEmpty()) {
                mixItems.addAll(page.items);
                synchronized (MIX_CACHE) {
                    if (MIX_CACHE.size() >= 3 && !MIX_CACHE.containsKey(mixId)) {
                        MIX_CACHE.clear();
                        MIX_CACHE_AT.clear();
                    }
                    MIX_CACHE.put(mixId, page);
                    MIX_CACHE_AT.put(mixId, System.currentTimeMillis());
                }
            }
            mixCursor = page == null ? 0L : page.nextCursor;
            mixHasMore = page != null && page.hasMore && page.nextCursor > 0;
            mixLoadingMore = false;
            renderMixList();
        });
    }

    /** 合集面板滚到底：按 cursor 继续拉，集数列表整体重排（本来就要按集数重新编号）。 */
    private void loadMoreMix() {
        if (!mixOpen || mixLoadingMore || !mixHasMore) return;
        final String mixId = mixLoadedId;
        final long cursor = mixCursor;
        mixLoadingMore = true;
        if (mixFoot == null) mixFoot = new LoadMoreFoot(getContext());
        mixFoot.showIn(mixBody);
        Async.run(() -> App.get().api().mixPage(mixId, cursor), (page, error) -> {
            mixLoadingMore = false;
            if (!mixOpen || !mixId.equals(mixLoadedId)) return;
            if (mixFoot != null) mixFoot.hide();
            if (page == null || page.items.isEmpty()) {
                mixHasMore = false;
                return;
            }
            mixHasMore = page.hasMore && page.nextCursor > cursor;
            mixCursor = page.nextCursor;
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Aweme a : mixItems) seen.add(a.id);
            for (Aweme a : page.items) {
                if (a != null && seen.add(a.id)) mixItems.add(a);
            }
            renderMixList();
        });
    }

    private void renderMixList() {
        if (mixBody == null) return;
        Context c = getContext();
        mixBody.removeAllViews();
        final String curId = item == null ? "" : item.id;
        mixBody.addView(mixHeader(c, mixItems.isEmpty() ? "" : "共 " + mixItems.size() + " 集"),
                Ui.margin(-1, -2, Ui.dp(c, 22), Ui.dp(c, 18), Ui.dp(c, 22), Ui.dp(c, 6)));
        if (mixItems.isEmpty()) {
            TextView empty = Ui.text(c, "这个合集暂时没有可播放的视频", 13, Ui.TEXT_3, false);
            empty.setPadding(0, Ui.dp(c, 16), 0, 0);
            mixBody.addView(empty, Ui.margin(-1, -2, Ui.dp(c, 22), 0, Ui.dp(c, 22), 0));
            mixFocusPending = false;
            return;
        }
        final List<Aweme> list = mixItems;
        View firstRow = null, currentRow = null;
        for (int i = 0; i < list.size(); i++) {
            Aweme ep = list.get(i);
            final int idx = i;
            boolean playing = ep != null && curId.equals(ep.id);
            LinearLayout row = Ui.row(c);
            row.setFocusable(true);
            row.setClickable(true);
            row.setClipChildren(false);
            com.android.douyin.tv.compat.Compat.noFocusHighlight(row);
            Ui.padding(row, 22, 8, 18, 8);
            row.setBackground(Ui.round(c, playing ? 0x1AFFFFFF : 0x00000000, 10));

            // 第一行只在集数，标题从第二行开始，整体最多三行
            String title = ep == null || ep.desc == null ? "" : ep.desc.trim();
            String line = title.isEmpty() ? "第" + (i + 1) + "集" : "第" + (i + 1) + "集\n" + title;
            TextView tv = Ui.text(c, line, 13f, playing ? 0xFFFFFFFF : 0xD9FFFFFF, false);
            tv.setMaxLines(3);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);

            // 最左边是这一集的封面小图：比例直接由卡片常量 CARD_W:CARD_H 算出来，和视频卡片完全一致
            int coverW = Ui.dp(c, 56);
            int coverH = Math.round(coverW * (float) Ui.CARD_H / Ui.CARD_W);
            // 外面再套一层"固定像素、裁掉溢出"的容器：图片再怎么大也只在这个框里，不会压到右边的文字
            FrameLayout thumb = new FrameLayout(c);
            thumb.setClipChildren(true);
            thumb.setClipToPadding(true);
            thumb.setBackgroundColor(0xFF232326);
            ImageView cover = new ImageView(c);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setAdjustViewBounds(false);
            thumb.addView(cover, new FrameLayout.LayoutParams(coverW, coverH));
            // 和「我的」页同一张封面
            String coverUrl = ep == null ? "" : ep.poster();
            if (coverUrl == null) coverUrl = "";
            if (!coverUrl.isEmpty()) com.android.douyin.tv.util.Images.load(coverUrl, cover, coverW, 0);
            LinearLayout.LayoutParams clp = Ui.lp(coverW, coverH);
            clp.rightMargin = Ui.dp(c, 10);
            row.addView(thumb, clp);
            row.addView(tv, Ui.lp(0, -2, 1f));
            // 行的最小高度按封面算，避免封面比文字高时把行撑破
            row.setMinimumHeight(coverH + Ui.dp(c, 16));

            row.setOnFocusChangeListener((v, has) ->
                    v.setBackground(Ui.round(c, has ? 0x14FFFFFF : (playing ? 0x1AFFFFFF : 0x00000000), 10)));
            row.setOnClickListener(v -> {
                if (actions != null) actions.onMixEpisodePicked(list, idx, mixPlayingName, v);
                closeMixPanelNow();
            });
            mixBody.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 2)));
            if (firstRow == null) firstRow = row;
            if (playing) currentRow = row;
        }
        if (mixFocusPending) {
            mixFocusPending = false;
            final View target = currentRow != null ? currentRow : firstRow;
            if (target != null) {
                target.post(() -> {
                    if (mixOpen && !target.hasFocus()) target.requestFocus();
                });
            }
        }
    }

    private View mixHeader(Context c, String subtitle) {
        LinearLayout col = Ui.column(c);
        TextView title = Ui.bold(c, mixPlayingName.isEmpty() ? "合集" : mixPlayingName, 17, Ui.TEXT);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(title, Ui.lp(-1, -2));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(c, subtitle, 12f, 0x8AFFFFFF, false);
            sub.setPadding(0, Ui.dp(c, 4), 0, 0);
            col.addView(sub, Ui.lp(-1, -2));
        }
        return col;
    }

    private static float density(Context c) {
        float d = c.getResources().getDisplayMetrics().density;
        return d <= 0f ? 1f : d;
    }

    /** 评论首屏缓 60 秒、最多 6 条视频：只为了反复开关同一个面板不重复请求，不做大池子。 */
    private static final java.util.Map<String, com.android.douyin.tv.net.DouyinApi.CommentPage> COMMENT_CACHE =
            new java.util.HashMap<>();
    private static final java.util.Map<String, Long> COMMENT_CACHE_AT = new java.util.HashMap<>();
    private static final long COMMENT_CACHE_TTL_MS = 60000L;

    private void loadComments(final Aweme a, final int gen) {
        com.android.douyin.tv.net.DouyinApi.CommentPage cached = null;
        synchronized (COMMENT_CACHE) {
            Long at = COMMENT_CACHE_AT.get(a.id);
            if (at != null && System.currentTimeMillis() - at < COMMENT_CACHE_TTL_MS) {
                cached = COMMENT_CACHE.get(a.id);
            }
        }
        if (cached != null) {
            commentSpinner.setVisibility(GONE);
            applyCommentPage(cached);
            return;
        }
        Async.run(() -> App.get().api().commentList(a.id, a.authorUid, a.authorSecUid, 30, 0), (page, err) -> {
            if (gen != commentGeneration || !commentsOpen) return;
            commentSpinner.setVisibility(GONE);
            if (page != null && !page.items.isEmpty()) {
                synchronized (COMMENT_CACHE) {
                    if (COMMENT_CACHE.size() >= 6 && !COMMENT_CACHE.containsKey(a.id)) {
                        COMMENT_CACHE.clear();
                        COMMENT_CACHE_AT.clear();
                    }
                    COMMENT_CACHE.put(a.id, page);
                    COMMENT_CACHE_AT.put(a.id, System.currentTimeMillis());
                }
            }
            applyCommentPage(page);
        });
    }

    /** 首屏（缓存或网络）：整块替换；翻页走 loadMoreComments，只追加。 */
    private void applyCommentPage(com.android.douyin.tv.net.DouyinApi.CommentPage page) {
        rootComments.clear();
        if (page != null) {
            commentCursor = page.cursor;
            commentHasMore = page.hasMore;
            rootComments.addAll(page.items);
        } else {
            commentHasMore = false;
        }
        renderCommentList();
    }

    /** 评论滚到底：只在用户真滚到底时拉下一页（FocusScrollView 的 onNearBottom 是现成机制）。 */
    private void loadMoreComments() {
        if (!commentsOpen || commentLoadingMore || !commentHasMore) return;
        final Aweme a = item;
        if (a == null) return;
        final int gen = commentGeneration;
        final long cursor = commentCursor;
        commentLoadingMore = true;
        if (commentFoot == null) commentFoot = new LoadMoreFoot(getContext());
        commentFoot.showIn(commentListBox);
        Async.run(() -> App.get().api().commentList(a.id, a.authorUid, a.authorSecUid, 30, cursor), (page, err) -> {
            commentLoadingMore = false;
            if (gen != commentGeneration || !commentsOpen) return;
            if (commentFoot != null) commentFoot.hide();
            if (page == null || page.items.isEmpty()) {
                commentHasMore = false;
                return;
            }
            commentCursor = page.cursor;
            commentHasMore = page.hasMore;
            for (int i = 0; i < page.items.size(); i++) {
                com.android.douyin.tv.model.CommentItem ci = page.items.get(i);
                rootComments.add(ci);
                addThread(ci);
            }
        });
    }

    private void renderCommentList() {
        commentListBox.removeAllViews();
        commentThreads.clear();
        commentFocus.clear();
        if (rootComments.isEmpty()) {
            TextView empty = Ui.text(getContext(), "这条视频还没有评论", 14, Ui.TEXT_3, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, Ui.dp(getContext(), 24), 0, 0);
            commentListBox.addView(empty, Ui.lp(-1, -2));
            return;
        }
        for (int i = 0; i < rootComments.size(); i++) addThread(rootComments.get(i));
        focusCommentRow(0);
    }

    /** 加一条一级评论：评论行 + 下方默认收起的回复区（点评论行在下方展开，和抖音一致）。 */
    private void addThread(final com.android.douyin.tv.model.CommentItem ci) {
        Context c = getContext();
        LinearLayout box = Ui.column(c);
        box.setClipChildren(false);
        LinearLayout repliesCol = Ui.column(c);
        repliesCol.setVisibility(GONE);
        TextView hint = Ui.text(c, "", 12f, 0x99FFFFFF, false);
        View row = commentRow(ci, false, hint);
        View expandRow = hint.getParent() instanceof View ? (View) hint.getParent() : null;
        final CommentThread t = new CommentThread(ci, row, expandRow, repliesCol);
        // 一级接口自带的前几条回复先垫着，不够再拉二级接口
        t.replies.addAll(ci.preview);
        t.shown = Math.min(5, t.replies.size());
        t.hasMore = ci.replies > t.replies.size();
        commentThreads.add(t);
        commentFocus.add(row);
        row.setOnClickListener(v -> {
            if (t.root.replies > 0 || !t.replies.isEmpty()) toggleThread(t);
        });
        box.addView(row, Ui.lp(-1, -2));
        box.addView(repliesCol, Ui.lp(-1, -2));
        commentListBox.addView(box, Ui.lp(-1, -2));
        // 一级接口随附的预览回复直接展开显示，不用再点一次
        if (!t.replies.isEmpty()) expandThread(t);
    }

    private void toggleThread(CommentThread t) {
        if (t.expanded) collapseThread(t);
        else expandThread(t);
    }

    private void expandThread(final CommentThread t) {
        t.expanded = true;
        if (t.expandRow != null) t.expandRow.setVisibility(GONE);
        t.repliesCol.setVisibility(VISIBLE);
        if (t.replies.isEmpty() && t.hasMore && !t.loading) {
            loadThreadReplies(t, true);
            return;
        }
        paintThreadReplies(t);
        rebuildCommentFocus();
    }

    private void collapseThread(CommentThread t) {
        boolean hadFocus = t.repliesCol.hasFocus();
        t.expanded = false;
        t.repliesCol.setVisibility(GONE);
        if (t.expandRow != null) t.expandRow.setVisibility(VISIBLE);
        rebuildCommentFocus();
        if (hadFocus) t.row.requestFocus();
    }

    /** 回复区：回复列表直接排在评论下方（不再画左侧竖线），底部是「展开更多 ⌄ / 收起回复 ⌄」。 */
    private void paintThreadReplies(final CommentThread t) {
        Context c = getContext();
        t.repliesCol.removeAllViews();
        t.replyViews.clear();
        LinearLayout col = Ui.column(c);
        if (t.loading) {
            // 和评论首屏、创作者栏同一款加载标，居中显示；不写「正在加载回复」文字
            LinearLayout loadRow = Ui.row(c);
            loadRow.setGravity(Gravity.CENTER_HORIZONTAL);
            loadRow.setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 8));
            loadRow.addView(new DouyinLoader(c), Ui.lpm(Ui.dp(c, 18), Ui.dp(c, 18)));
            t.repliesCol.addView(loadRow, Ui.lp(-1, -2));
        }
        int count = Math.min(t.shown, t.replies.size());
        for (int i = 0; i < count; i++) {
            View rr = commentRow(t.replies.get(i), true, null);
            t.replyViews.add(rr);
            col.addView(rr, Ui.lp(-1, -2));
        }
        LinearLayout foot = Ui.row(c);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        // 还有没显示完的（已拉到的或服务器还有下一页）才显示「展开更多」
        if (!t.loading && (t.hasMore || t.shown < t.replies.size())) {
            View moreBtn = replyAction(c, "展开更多", false, v -> expandMoreReplies(t));
            foot.addView(moreBtn);
            t.replyViews.add(moreBtn);
        }
        View collapse = replyAction(c, "收起回复", true, v -> collapseThread(t));
        LinearLayout.LayoutParams clp = Ui.lpm(-2, -2);
        if (foot.getChildCount() > 0) clp.leftMargin = Ui.dp(c, 18);
        foot.addView(collapse, clp);
        t.replyViews.add(collapse);
        // 和上面评论行里的「展开 N 条回复」左对齐（评论行 10 + 头像 36 + 间距 10）
        LinearLayout.LayoutParams flp = Ui.lp(-1, -2);
        flp.leftMargin = Ui.dp(c, 28);
        col.addView(foot, flp);
        LinearLayout.LayoutParams cp = Ui.lp(-1, -2);
        cp.leftMargin = Ui.dp(c, 28);
        t.repliesCol.addView(col, cp);
    }

    /** 回复区底部的小按钮：文字 + 小箭头（收起用上折号，展开更多用下折号）。 */
    private View replyAction(Context c, String label, boolean up, View.OnClickListener click) {
        LinearLayout box = Ui.row(c);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setFocusable(true);
        box.setClickable(true);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(box);
        box.setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 8));
        box.addView(Ui.text(c, label, 12f, 0x99FFFFFF, false));
        IconView arrow = new IconView(c, IconView.CHEVRON_RIGHT, 10);
        arrow.setRotation(up ? -90f : 90f);
        arrow.setColor(0xCCFFFFFF);
        LinearLayout.LayoutParams alp = Ui.lpm(Ui.dp(c, 10), Ui.dp(c, 10));
        alp.leftMargin = Ui.dp(c, 3);
        box.addView(arrow, alp);
        box.setOnClickListener(click);
        return box;
    }

    /** 点「展开更多」：先用已经拉到的，没存货再按游标拉下一页 5 条。 */
    private void expandMoreReplies(final CommentThread t) {
        if (t.loading) return;
        if (t.shown < t.replies.size()) {
            t.shown = Math.min(t.replies.size(), t.shown + 5);
            paintThreadReplies(t);
            rebuildCommentFocus();
            return;
        }
        if (t.hasMore) loadThreadReplies(t, false);
    }

    /** 拉二级回复一页（5 条）：先合并去重，再只多放出 5 条；风控返回空就停住。 */
    private void loadThreadReplies(final CommentThread t, final boolean firstPage) {
        final Aweme a = item;
        if (a == null || t.loading || t.root.id == null || t.root.id.isEmpty()) return;
        if (firstPage) t.cursor = 0;
        final long cursor = t.cursor;
        t.loading = true;
        paintThreadReplies(t);
        rebuildCommentFocus();
        Async.run(() -> App.get().api().commentReplies(a.id, t.root.id, a.authorUid, a.authorSecUid, 5, cursor),
                (page, err) -> {
                    t.loading = false;
                    if (page != null && !page.items.isEmpty()) {
                        java.util.Set<String> seen = new java.util.HashSet<>();
                        for (int i = 0; i < t.replies.size(); i++) {
                            if (!t.replies.get(i).id.isEmpty()) seen.add(t.replies.get(i).id);
                        }
                        int added = 0;
                        for (int i = 0; i < page.items.size(); i++) {
                            com.android.douyin.tv.model.CommentItem r = page.items.get(i);
                            if (r.id.isEmpty() || seen.add(r.id)) {
                                t.replies.add(r);
                                added++;
                            }
                        }
                        t.cursor = page.cursor;
                        t.hasMore = page.hasMore;
                        if (t.root.replies > 0 && t.replies.size() >= t.root.replies) t.hasMore = false;
                        // 接口没理会游标反复给同一页时，别让用户一直点空请求
                        if (added == 0 && cursor > 0) t.hasMore = false;
                        t.shown = Math.min(t.replies.size(), t.shown + 5);
                    } else {
                        t.hasMore = false;
                    }
                    // 面板关掉再打开也要把「正在加载」换成结果，所以不检查 commentsOpen/gen
                    if (!t.expanded) return;
                    paintThreadReplies(t);
                    rebuildCommentFocus();
                });
    }

    /** 焦点列表跟着展开/收起重建，并尽量停在原来那一行上。 */
    private void rebuildCommentFocus() {
        View focused = commentListBox.findFocus();
        commentFocus.clear();
        for (int i = 0; i < commentThreads.size(); i++) {
            CommentThread t = commentThreads.get(i);
            commentFocus.add(t.row);
            if (t.expanded) commentFocus.addAll(t.replyViews);
        }
        int idx = focused == null ? -1 : commentFocus.indexOf(focused);
        if (idx >= 0) activeRow = idx;
        activeRow = Math.max(0, Math.min(commentFocus.size() - 1, activeRow));
    }

    private void focusCommentRow(int index) {
        if (commentFocus.isEmpty()) return;
        activeRow = Math.max(0, Math.min(commentFocus.size() - 1, index));
        final View row = commentFocus.get(activeRow);
        row.post(() -> row.requestFocus());
    }

    /** 面板内遥控器上下移动焦点、确认键展开/收起回复。 */
    public boolean handleCommentKey(KeyEvent event) {
        if (!commentsOpen) return false;
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                focusCommentRow(activeRow + (key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1));
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) return true;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                if (activeRow >= 0 && activeRow < commentFocus.size()) {
                    commentFocus.get(activeRow).performClick();
                }
            }
            return true;
        }
        return false;
    }

    /** 面板顶部：评论标题 + 居中的评论条数。 */
    private void paintCommentHead() {
        if (commentTitle != null) {
            commentTitle.setText("评论");
            commentTitle.setTextColor(0xFFFFFFFF);
        }
        if (commentCountText != null) {
            commentCountText.setVisibility(VISIBLE);
            commentCountText.setText(Ui.count(item == null ? 0 : item.commentCount) + " 条评论");
        }
    }

    /** 评论正文里被 @ 的人：和官方一样标蓝。 */
    private static final int MENTION_BLUE = 0xFF55A8FF;
    private static final java.util.regex.Pattern MENTION_PATTERN =
            java.util.regex.Pattern.compile("@[^\\s@：:，,。.!！?？]+");

    /** 评论/回复小标签：作者徽章（和上游一致的 9.5sp 圆角小徽章）。 */
    private static TextView tagBadge(Context c, String text, int bgColor, int fgColor) {
        TextView tv = Ui.text(c, text, 9.5f, fgColor, true);
        tv.setBackground(Ui.round(c, bgColor, 4));
        tv.setPadding(Ui.dp(c, 5), Ui.dp(c, 1.5f), Ui.dp(c, 5), Ui.dp(c, 1.5f));
        tv.setSingleLine(true);
        return tv;
    }

    /**
     * 一条评论行。isReply 为二级回复（头像小一号）；hint 不为空时带一行「展开 N 条回复」（展开后整行隐藏）。
     */
    private View commentRow(com.android.douyin.tv.model.CommentItem ci, boolean isReply, TextView hint) {
        final Context c = getContext();
        LinearLayout row = Ui.row(c);
        // 头像贴行首（顶部对齐），不随正文长短竖直居中
        row.setGravity(Gravity.TOP);
        row.setFocusable(true);
        row.setClickable(true);
        row.setClipChildren(false);
        com.android.douyin.tv.compat.Compat.noFocusHighlight(row);
        Ui.padding(row, 10, isReply ? 6 : 12, 10, isReply ? 6 : 12);
        row.setBackground(Ui.round(c, 0x00000000, 10));
        final android.graphics.drawable.GradientDrawable rowBg =
                (android.graphics.drawable.GradientDrawable) row.getBackground();

        android.widget.FrameLayout avatarBox = new android.widget.FrameLayout(c);
        int avatarPx = Ui.dp(c, isReply ? 26 : 36);
        if (ci.avatar != null && !ci.avatar.isEmpty()) {
            com.android.douyin.tv.ui.widget.RoundFrame ring = com.android.douyin.tv.ui.widget.RoundFrame.circle(c);
            ring.setBackgroundColor(Ui.SURFACE_2);
            android.widget.ImageView iv = new android.widget.ImageView(c);
            iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            ring.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            com.android.douyin.tv.util.Images.load(ci.avatar, iv, avatarPx, 0);
            avatarBox.addView(ring, new FrameLayout.LayoutParams(avatarPx, avatarPx));
        } else {
            avatarBox.setBackground(Ui.round(c, Ui.SURFACE_2, avatarPx / 2));
        }
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(avatarPx, avatarPx);
        ap.rightMargin = Ui.dp(c, 10);
        ap.topMargin = Ui.dp(c, 2);
        row.addView(avatarBox, ap);

        LinearLayout text = Ui.column(c);
        // 昵称行：昵称 + 「作者」标签
        LinearLayout nameRow = Ui.row(c);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView nickView = Ui.text(c, ci.nick == null || ci.nick.isEmpty() ? "抖音用户" : ci.nick,
                isReply ? 11.5f : 12f, 0x8AFFFFFF, false);
        nickView.setSingleLine(true);
        nickView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nickView.setMaxWidth(Ui.dp(c, isReply ? 150 : 185));
        nameRow.addView(nickView, Ui.lpm(-2, -2));
        if (ci.isAuthor) {
            LinearLayout.LayoutParams tp = Ui.lpm(-2, -2);
            tp.leftMargin = Ui.dp(c, 6);
            nameRow.addView(tagBadge(c, "作者", Ui.VIDEO_ACCENT, 0xFFFFFFFF), tp);
        }
        if (ci.pinned && !isReply) {
            LinearLayout.LayoutParams tp = Ui.lpm(-2, -2);
            tp.leftMargin = Ui.dp(c, 6);
            nameRow.addView(tagBadge(c, "置顶", 0x24F6F4EF, 0xFFF6F4EF), tp);
        }
        text.addView(nameRow);

        String bodyText = ci.text == null ? "" : ci.text;
        boolean hasImages = ci.images != null && !ci.images.isEmpty();
        // 纯图片评论接口给的是占位文字，图已经画出来了就不再显示「[图片]」
        if (hasImages && "[图片]".equals(bodyText)) bodyText = "";
        if (isReply && ci.replyToUserName != null && !ci.replyToUserName.isEmpty()) {
            bodyText = "回复 @" + ci.replyToUserName + "：" + bodyText;
        }
        if (!bodyText.isEmpty()) {
            // 抖音评论本来就有字数限制，正文不再截 5 行
            TextView body = Ui.text(c, bodyText, isReply ? 13f : 13.5f, 0xE6FFFFFF, false);
            if (bodyText.indexOf('@') >= 0) {
                android.text.SpannableString colored = new android.text.SpannableString(bodyText);
                java.util.regex.Matcher m = MENTION_PATTERN.matcher(colored);
                while (m.find()) {
                    colored.setSpan(new android.text.style.ForegroundColorSpan(MENTION_BLUE),
                            m.start(), m.end(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                body.setText(colored);
            }
            body.setLineSpacing(Ui.dp(c, 2), 1f);
            body.setPadding(0, Ui.dp(c, 5), 0, 0);
            text.addView(body);
        }
        if (hasImages) {
            // 评论配图：每行两张，尺寸按侧栏宽度算，最多 9 张
            LinearLayout imgWrap = Ui.column(c);
            imgWrap.setPadding(0, Ui.dp(c, 6), 0, 0);
            int gap = Ui.dp(c, 5);
            int avail = sidePanelWidth(getContext()) - Ui.dp(c, 28) - Ui.dp(c, 20) - Ui.dp(c, 36) - Ui.dp(c, 10);
            int sz = Math.max(Ui.dp(c, 100), (avail - gap) / 2);
            LinearLayout imgRow = null;
            for (int i = 0; i < ci.images.size(); i++) {
                if (i % 2 == 0) {
                    imgRow = Ui.row(c);
                    imgWrap.addView(imgRow);
                }
                ImageView iv = new ImageView(c);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Ui.SURFACE_2);
                final String imgUrl = ci.images.get(i);
                iv.setContentDescription("评论图片");
                iv.setOnClickListener(v -> showCommentImage(imgUrl));
                com.android.douyin.tv.util.Images.load(imgUrl, iv, sz, 0);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(sz, sz);
                if (i % 2 != 0) ip.leftMargin = gap;
                if (i >= 2) ip.topMargin = gap;
                imgRow.addView(iv, ip);
            }
            text.addView(imgWrap);
        }

        // 底部一行：时间 · 地区，右边是点赞数
        LinearLayout metaRow = Ui.row(c);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        StringBuilder meta = new StringBuilder();
        String when = commentTime(ci.createTime);
        if (!when.isEmpty()) meta.append(when);
        if (ci.ipLabel != null && !ci.ipLabel.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(ci.ipLabel);
        }
        if (meta.length() > 0 || ci.digg > 0) {
            TextView metaView = Ui.text(c, meta.toString(), 12f, 0x77FFFFFF, false);
            metaView.setSingleLine(true);
            metaView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            metaView.setPadding(0, Ui.dp(c, 6), 0, 0);
            metaRow.addView(metaView, Ui.lpm(-2, -2));
        }
        metaRow.addView(new View(c), Ui.lp(0, 1, 1f));
        if (ci.digg > 0) {
            // 和播放页右栏同一个心形（同样实心），只是小一号
            LinearLayout likeBox = Ui.row(c);
            likeBox.setGravity(Gravity.CENTER_VERTICAL);
            IconView heart = new IconView(c, IconView.HEART, 14);
            heart.setFilled(true);
            heart.setColor(0xFFFFFFFF);
            likeBox.addView(heart, Ui.lpm(Ui.dp(c, 14), Ui.dp(c, 14)));
            TextView like = Ui.text(c, Ui.count(ci.digg), 12f, 0x99FFFFFF, false);
            LinearLayout.LayoutParams ltp = Ui.lpm(-2, -2);
            ltp.leftMargin = Ui.dp(c, 4);
            likeBox.addView(like, ltp);
            LinearLayout.LayoutParams lbp = Ui.lpm(-2, -2);
            lbp.topMargin = Ui.dp(c, 6);
            lbp.leftMargin = Ui.dp(c, 8);
            metaRow.addView(likeBox, lbp);
        }
        text.addView(metaRow, Ui.lp(-1, -2));

        if (hint != null && ci.replies > 0) {
            // 展开行：文字 + 官方样式的实心小箭头，不用细字符 ⌄（在高 DPI 上几乎看不清）
            LinearLayout expandRow = Ui.row(c);
            expandRow.setGravity(Gravity.CENTER_VERTICAL);
            expandRow.setPadding(0, Ui.dp(c, 6), 0, 0);
            hint.setText("展开 " + Ui.count(ci.replies) + " 条回复");
            expandRow.addView(hint, Ui.lpm(-2, -2));
            IconView arrow = new IconView(c, IconView.CHEVRON_RIGHT, 10);
            arrow.setRotation(90f);
            arrow.setColor(0xCCFFFFFF);
            LinearLayout.LayoutParams alp = Ui.lpm(Ui.dp(c, 10), Ui.dp(c, 10));
            alp.leftMargin = Ui.dp(c, 3);
            expandRow.addView(arrow, alp);
            text.addView(expandRow, Ui.lp(-1, -2));
        }
        row.addView(text, Ui.lp(0, -2, 1f));

        row.setOnFocusChangeListener((v, has) -> rowBg.setColor(has ? 0x14FFFFFF : 0x00000000));
        return row;
    }

    private static final int REQ_SAVE_IMAGE = 9013;
    private static boolean savingImage;

    /** 点评论配图：全屏黑底看大图，点画面或按返回键关闭；长按保存到相册。 */
    private void showCommentImage(String url) {
        if (url == null || url.isEmpty()) return;
        Context ctx = getContext();
        if (!(ctx instanceof android.app.Activity)) return;
        android.app.Activity act = (android.app.Activity) ctx;
        if (act.isFinishing()) return;
        final android.app.Dialog dialog = new android.app.Dialog(
                act, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout root = new FrameLayout(act);
        root.setBackgroundColor(0xFF000000);
        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
        com.android.douyin.tv.util.Images.load(url, iv, Math.max(dm.widthPixels, dm.heightPixels), 0);
        iv.setOnClickListener(v -> dialog.dismiss());
        iv.setOnLongClickListener(v -> {
            saveCommentImage(act, url);
            return true;
        });
        root.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        root.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(root);
        Ui.closeOnBack(dialog);
        dialog.show();
        android.view.Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT);
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF000000));
        }
    }

    private static void saveCommentImage(final android.app.Activity act, final String url) {
        if (url == null || url.isEmpty()) return;
        if (savingImage) {
            toast(act, "正在保存…");
            return;
        }
        // API 23~28 写公共相册需要动态申请存储权限；29+ 走 MediaStore 不需要。
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28 && !hasStoragePermission(act)) {
            try {
                android.app.Activity.class.getMethod("requestPermissions", String[].class, int.class)
                        .invoke(act, new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                                REQ_SAVE_IMAGE);
                toast(act, "授权后再长按一次图片保存");
            } catch (Throwable t) {
                toast(act, "无法申请存储权限");
            }
            return;
        }
        saveCommentImageNow(act, url);
    }

    private static boolean hasStoragePermission(android.app.Activity act) {
        try {
            Object r = android.app.Activity.class.getMethod("checkSelfPermission", String.class)
                    .invoke(act, android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return r instanceof Integer
                    && (Integer) r == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 下载原图后写入系统相册（API28- 直接写 Pictures/DouyinTV，29+ 走 MediaStore）。 */
    private static void saveCommentImageNow(final Context context, final String url) {
        if (savingImage) return;
        final Context app = context.getApplicationContext();
        final String lower = url.toLowerCase(Locale.US);
        String path = lower;
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        String ext = path.endsWith(".png") ? "png"
                : path.endsWith(".webp") ? "webp"
                : path.endsWith(".gif") ? "gif" : "jpg";
        final String mime = ext.equals("png") ? "image/png"
                : ext.equals("webp") ? "image/webp"
                : ext.equals("gif") ? "image/gif" : "image/jpeg";
        final String name = "douyin_" + new java.text.SimpleDateFormat(
                "yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date()) + "." + ext;
        savingImage = true;
        toast(app, "正在保存…");
        Async.run(() -> {
            com.android.douyin.tv.net.Http.Resp resp = com.android.douyin.tv.net.Http.request(
                    "GET", url, com.android.douyin.tv.net.Http.map("Referer", "https://www.douyin.com/"),
                    (byte[]) null, null, true, true);
            if (resp == null || resp.status >= 400 || resp.bytes == null || resp.bytes.length == 0) {
                throw new java.io.IOException("image download failed");
            }
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentResolver cr = app.getContentResolver();
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put("_display_name", name);
                cv.put("mime_type", mime);
                cv.put("relative_path", android.os.Environment.DIRECTORY_PICTURES + "/DouyinTV");
                cv.put("is_pending", 1);
                android.net.Uri uri = cr.insert(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new java.io.IOException("insert failed");
                java.io.OutputStream os = cr.openOutputStream(uri);
                if (os == null) {
                    cr.delete(uri, null, null);
                    throw new java.io.IOException("open output failed");
                }
                try {
                    os.write(resp.bytes);
                } finally {
                    try { os.close(); } catch (Throwable ignored) { }
                }
                android.content.ContentValues done = new android.content.ContentValues();
                done.put("is_pending", 0);
                cr.update(uri, done, null, null);
            } else {
                java.io.File dir = new java.io.File(
                        android.os.Environment.getExternalStoragePublicDirectory(
                                android.os.Environment.DIRECTORY_PICTURES), "DouyinTV");
                if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("mkdir failed");
                java.io.File out = new java.io.File(dir, name);
                java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                try {
                    fos.write(resp.bytes);
                } finally {
                    try { fos.close(); } catch (Throwable ignored) { }
                }
                android.media.MediaScannerConnection.scanFile(app,
                        new String[]{out.getAbsolutePath()}, new String[]{mime}, null);
            }
            return Boolean.TRUE;
        }, (ok, err) -> {
            savingImage = false;
            if (err != null) {
                Diag.i("comment", "save image failed: " + err);
                toast(app, "保存失败");
            } else {
                toast(app, "已保存到相册");
            }
        });
    }

    private static void toast(Context c, String msg) {
        try {
            android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) { }
    }

    /** 评论时间：今年内只显示月-日，和抖音大屏一致；兼容服务端给毫秒的情况。 */
    private static String commentTime(long seconds) {
        if (seconds <= 0) return "";
        if (seconds > 100000000000L) seconds /= 1000L;
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar t = java.util.Calendar.getInstance();
        t.setTimeInMillis(seconds * 1000L);
        if (now.get(java.util.Calendar.YEAR) == t.get(java.util.Calendar.YEAR)) {
            return String.format(Locale.US, "%02d-%02d",
                    t.get(java.util.Calendar.MONTH) + 1, t.get(java.util.Calendar.DAY_OF_MONTH));
        }
        return String.format(Locale.US, "%04d-%02d",
                t.get(java.util.Calendar.YEAR), t.get(java.util.Calendar.MONTH) + 1);
    }

    private void paintCenterToggle() {
        Context c = getContext();
        boolean touchUi = Ui.hasTouch(c);
        boolean focused = centerToggle.hasFocus();
        boolean showPlay = userPaused || !wantPlay;
        centerToggleIcon.setType(showPlay ? IconView.PLAY : IconView.PAUSE);
        if (touchUi) {
            // 触屏版：无底盘，只留一个大号白色播放图标；播放中整个按钮不出现
            centerToggle.setBackground(null);
            // 半透明走画笔颜色，不用 View 的 alpha（后者会给整只控件开图层，多一次离屏绘制）
            centerToggleIcon.setColor(0x80FFFFFF);
            centerToggle.setContentDescription(showPlay ? "继续播放" : "播放");
            syncTouchCenterToggle();
            return;
        }
        // 电视版：白色半透明圆钮，聚焦时更实一些
        centerToggle.setBackground(Ui.pill(c, focused ? 0xCCFFFFFF : 0x4DFFFFFF));
        centerToggleIcon.setColor(focused ? 0xFF000000 : 0xFFFFFFFF);
        centerToggle.setContentDescription(showPlay ? "播放" : "暂停");
    }

    /** 触屏版只在暂停时显示中间的播放图标。 */
    private void syncTouchCenterToggle() {
        if (!Ui.hasTouch(getContext())) return;
        boolean showPlay = userPaused || !wantPlay;
        centerToggle.setVisibility(chromeVisible && showPlay ? VISIBLE : INVISIBLE);
    }

    private Ui.IconButton actionButton(LinearLayout col, String label, String description,
                                       int icon, boolean likeStyle, Runnable action) {
        Context context = getContext();
        final Ui.IconButton button = Ui.iconAction(context, icon, label, description, true, likeStyle, () -> {
            resetChromeTimeout();
            if (actions != null) action.run();
        });
        button.setOnFocusChangeListener((v, hasFocus) -> {
            button.repaint();
            if (hasFocus) resetChromeTimeout();
        });
        controlButtons.add(button);
        col.addView(button, Ui.margin(-2, -2, 0, Ui.dp(context, 9), 0, 0));
        return button;
    }

    private View buildError() {
        LinearLayout col = new LinearLayout(getContext());
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(Ui.dp(getContext(), 32), Ui.dp(getContext(), 24),
                Ui.dp(getContext(), 32), Ui.dp(getContext(), 24));
        col.setBackground(Ui.roundStroke(getContext(), Ui.SURFACE, 18, Ui.SEPARATOR, 1));
        errorTitle = Ui.bold(getContext(), "这段视频暂时播不了", 18, Ui.TEXT);
        errorHint = Ui.text(getContext(), "按 ↑ ↓ 切换视频", 13, Ui.TEXT_3, false);
        errorHint.setPadding(0, Ui.dp(getContext(), 8), 0, Ui.dp(getContext(), 16));
        TextView retry = Ui.text(getContext(), "重新加载", 14, Ui.ACCENT_TEXT, true);
        retry.setGravity(Gravity.CENTER);
        retry.setPadding(Ui.dp(getContext(), 22), Ui.dp(getContext(), 9),
                Ui.dp(getContext(), 22), Ui.dp(getContext(), 9));
        retry.setBackground(Ui.pill(getContext(), Ui.TINT_PRIMARY));
        retry.setClickable(true);
        retry.setFocusable(false);
        retry.setOnClickListener(v -> retryCurrent());
        col.addView(errorTitle);
        col.addView(errorHint);
        col.addView(retry);
        return col;
    }

    private void retryCurrent() {
        if (item == null) return;
        errorBox.setVisibility(GONE);
        hideLoadingSpinner();
        detailRefreshed = false;
        standbyMode = false;
        urlIndex = 0;
        if (wantPlay) scheduleLoadingSpinner();
        openUrl();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setActions(Actions a) {
        actions = a;
    }

    public void setOnEnded(Runnable r) {
        ended = r;
    }

    /** 倍速在播放中即时生效，暂停时等下一次起播应用。 */
    public void applySpeedSetting() {
        applySpeed();
    }

    private void applySpeed() {
        // 长按临时倍速优先，松手后回落到设置里的常驻倍速；弹幕同样跟着当前倍速
        float speed = tempSpeed > 0f ? tempSpeed : SPEEDS[speedIndex()];
        danmaku.setSpeedBoost(speed);
        if (player == null) return;
        try {
            player.setPlaybackSpeed(speed);
        } catch (Exception ignored) {}
    }

    /** 触摸屏临时倍速（按下即 2×）：传 0 恢复成设置里的倍速。 */
    public void setTempSpeed(float speed) {
        tempSpeed = speed <= 0f ? 0f : speed;
        applySpeed();
    }

    /** 手指拖动进度：直接跳到绝对位置，并把进度条变粗显示落点。 */
    public void touchSeekTo(long posMs) {
        flashSeek();
        if (player == null || !prepared) return;
        long dur = duration();
        if (posMs < 0) posMs = 0;
        if (dur > 0 && posMs > dur - 300) posMs = Math.max(0, dur - 300);
        try {
            player.seekTo(posMs);
        } catch (Throwable ignored) {}
        if (dur > 0) seek.setProgress((int) (1000L * posMs / dur));
        flashSeek();
    }

    public synchronized void setAweme(Aweme a, boolean autoPlay) {
        // 换片了就把起播静默期的等待作废，避免旧的回调把新片按静默规则拖住
        if (quietActive) {
            quietActive = false;
            quietIdleTicks = 0;
            handler.removeCallbacks(quietWatch);
        }
        if (a != null) App.get().api().applyKnownLike(a);
        if (commentsOpen) {
            commentsOpen = false;
            commentGeneration++;
            if (commentPanel != null) commentPanel.setVisibility(GONE);
            // 换作品时直接复位，不走让位动画
            resetMediaLayout();
            if (actions != null) actions.onSidePanelChanged(isCreatorOpen() || mixOpen);
        }
        boolean sameItem = item != null && a != null && item.id.equals(a.id);
        item = a;
        itemGeneration++;
        probeGeneration++;
        probePending = false;
        detailRefreshed = false;
        if (!sameItem) rotationDegrees = 0;
        videoW = a == null ? 0 : a.videoWidth;
        videoH = a == null ? 0 : a.videoHeight;
        wantPlay = autoPlay;
        userPaused = false;
        standbyMode = false;
        auto4kDowngraded = false;
        playbackRebuffers = 0;
        lastTickSec = -1;
        restorePosition = 0;
        liked = a != null && a.userDigged == 1;
        prepared = false;
        renderedFirstFrame = false;
        failed = false;
        urlIndex = 0;
        errorBox.setVisibility(GONE);
        handler.removeCallbacks(hideChromeTask);
        // 双指放大后的沉浸态跨视频保持：切下一条也继续只剩画面，单击时才恢复菜单
        applyChromeVisibilityNow(Ui.hasTouch(getContext()) && !touchImmersive, false);
        hideLoadingSpinner();
        fitMedia(videoW, videoH);
        desc.setText(a == null || a.desc == null ? "" : a.desc.trim());
        desc.setVisibility(desc.getText().length() == 0 ? GONE : VISIBLE);
        // 第一行是创作者名，第二行才是标题
        author.setText(a == null || a.authorName == null || a.authorName.trim().isEmpty()
                ? "@抖音作者" : "@" + a.authorName.trim());
        author.setVisibility(VISIBLE);
        setDigg(a == null ? 0 : a.diggCount, liked);
        setCollect(a == null ? 0 : a.collectCount, a != null && a.userCollected == 1);
        if (authorLabel != null) {
            String authorName = a == null || a.authorName == null ? "" : a.authorName.trim();
            String avatar = a == null || a.authorAvatar == null ? "" : a.authorAvatar;
            authorLabel.setAvatarUrl(avatar);
            authorLabel.setLabelText("");
            authorLabel.setContentDescription(authorName.isEmpty() ? "作者主页" : "作者主页：" + authorName);
        }
        if (commentLabel != null) {
            commentLabel.setLabelText(Ui.count(a == null ? 0 : a.commentCount));
            commentLabel.setContentDescription("评论，" + Ui.count(a == null ? 0 : a.commentCount) + " 条");
        }
        if (shareLabel != null) {
            shareLabel.setLabelText(Ui.count(a == null ? 0 : a.shareCount));
            shareLabel.setContentDescription("分享，共 " + Ui.count(a == null ? 0 : a.shareCount) + " 次");
        }
        // 合集：合集名接在时间后面，右栏多一个集数入口
        boolean hasMix = a != null && a.mixId != null && !a.mixId.isEmpty();
        if (hasMix) {
            String mixName = a.mixName == null || a.mixName.trim().isEmpty() ? "合集" : a.mixName.trim();
            StringBuilder sb = new StringBuilder("   ·   ").append(mixName);
            if (a.mixEpisode > 0) sb.append("  第 ").append(a.mixEpisode).append(" 集");
            mixSuffix = sb.toString();
        } else {
            mixSuffix = "";
        }
        if (mixButton != null) mixButton.setVisibility(hasMix ? VISIBLE : GONE);
        if (!hasMix && mixOpen) closeMixPanel();
        if (hasMix && a.mixId != null && !a.mixId.equals(mixLoadedId)) mixItems.clear();
        seek.setProgress(0);
        time.setText("00:00 / " + fmt(a == null ? 0 : a.durationMs) + mixSuffix);
        imageIndex = 0;
        musicRetry = 0;
        // 换作品：把上一条图文的分段条与背景音乐一起收掉，免得串声
        hideImageOverlays();
        hideImageNeighbor();
        releaseImageMusic();
        danmakuGeneration++;
        danmakuTimeline.clear();
        danmakuSeen.clear();
        danmakuBuckets.clear();
        danmakuPos = 0;
        danmakuLastPos = -1L;
        danmakuRequested = false;
        danmaku.clear();
        danmaku.applySettings();
        danmaku.setPaused(!autoPlay);
        handler.removeCallbacks(danmakuPump);
        releasePlayer();
        coverView.setTag(null);
        coverView.setImageDrawable(null);
        showCoverMask();
        // 图文有自己的首图，别再垫列表封面：垫了会先闪一下封面再切到首图
        boolean imagePost = a != null && a.images && !a.imageUrls.isEmpty();
        // 用原始封面（origin_cover）垫底：它最接近视频画面，配合淡出可避免封面闪现
        String poster = imagePost || a == null ? ""
                : (a.originCover != null && !a.originCover.isEmpty() ? a.originCover : a.cover);
        if (poster != null && !poster.isEmpty()) {
            // 1280 宽度：大屏上 640 一眼能看出糊。起播静默期会等图片队列空闲，所以这张在起播前就解好了
            com.android.douyin.tv.util.Images.load(poster, coverView, 1280, 0);
        }
        String q = a == null ? "720p" : App.get().store().quality();
        urls = a != null ? a.playCandidates(q) : new ArrayList<>();
        if (urls.size() > 1) urls = PlayRoute.sort(urls);
        paintCenterToggle();
        if (!autoPlay) return;
        if (imagePost) {
            // 图文：直接摆图，不进播放器流程（不探测、不建解码器）
            showImageFrame();
            if (wantPlay) startImageMusic();
            return;
        }
        // 从图文切回视频：把播放层放回来（图文时故意藏起来的）
        if (textureView.getVisibility() != VISIBLE) textureView.setVisibility(VISIBLE);
        scheduleLoadingSpinner();
        if (!urls.isEmpty()) {
            probeThenOpen(itemGeneration);
        } else if (a != null) {
            refreshDetailOrFail();
        }
    }

    private String currentUrl() {
        return urlIndex >= 0 && urlIndex < urls.size() ? urls.get(urlIndex) : null;
    }

    /**
     * 先并行探测候选地址，把真正可达的排到前面再起播。
     * 首页、我的、历史、收藏都走同一套候选与顺序，不再出现某个入口快、另一个入口慢。
     */
    private void probeThenOpen(final long gen) {
        // 记住过的好线路：直接开播，不再等探测；它变慢/失败时分数会自然变差，下次重新探测。
        if (!urls.isEmpty() && PlayRoute.isTrusted(urls.get(0))) {
            probeGeneration++;
            probePending = false;
            Diag.i("player", "route hit host=" + Diag.host(urls.get(0))
                    + " score=" + PlayRoute.scoreOf(urls.get(0)));
            openUrl();
            return;
        }
        final int pg = ++probeGeneration;
        probePending = true;
        final java.util.List<String> snapshot = new java.util.ArrayList<>(urls);
        PlayProbe.probe(snapshot, App.get().api().cookies().header(), 900L, good -> handler.post(() -> {
            if (released || pg != probeGeneration || gen != itemGeneration) return;
            probePending = false;
            if (good != null && !good.isEmpty()) urls = PlayProbe.reorder(urls, good);
            Diag.i("player", "probe good=" + (good == null ? 0 : good.size())
                    + " first=" + (urls.isEmpty() ? "?" : Diag.host(urls.get(0))));
            openUrl();
        }));
    }

    /** 设置里改了默认清晰度：当前这条立刻按新档重新选流，接着原进度播（不用重启软件）。 */
    public void reloadForQuality() {
        if (released || item == null || item.images) return;
        List<String> fresh = item.playCandidates(App.get().store().quality());
        if (fresh.isEmpty()) return;
        if (fresh.size() > 1) fresh = PlayRoute.sort(fresh);
        restorePosition = position();
        urls = fresh;
        urlIndex = 0;
        failed = false;
        errorBox.setVisibility(GONE);
        // 暂停/待机状态只换候选：下次播放自然用新档，不打断用户
        if (!wantPlay) return;
        scheduleLoadingSpinner();
        probeThenOpen(itemGeneration);
    }

    /** 后台预热下一条视频的首帧与缓冲，切入时直接起播实现无感切换。 */
    public synchronized void prepareStandby() {
        // 4K 不预热：很多盒子只支持单路 4K 硬解，后台再开一路会把正在播的那路也拖到掉帧
        if (released || !canUseStandbyDecoder() || is4kSource() || item == null || player != null || failed) return;
        if (urls.isEmpty()) urls = item.playCandidates(App.get().store().quality());
        if (urls.isEmpty()) return;
        if (urls.size() > 1) urls = PlayRoute.sort(urls);
        standbyMode = true;
        wantPlay = false;
        urlIndex = 0;
        openUrl();
    }

    public void setStandby(boolean value) {
        if (value) {
            standbyMode = false;
            hideLoadingSpinner();
            releasePlayer();
        }
    }

    private synchronized void openUrl() {
        if (item == null || urlIndex >= urls.size() || released) return;
        final String url = urls.get(urlIndex);
        final long gen = itemGeneration;
        VideoCache.cancelPreloadFor(url);
        releasePlayer();
        attemptStarted = SystemClock.elapsedRealtime();
        lastBufferedPosition = 0;
        rebufferStartPosition = 0;
        playbackRebuffers = 0;
        Diag.i("player", "open idx=" + urlIndex + "/" + urls.size()
                + " host=" + Diag.host(url) + " standby=" + standbyMode
                + " quality=" + App.get().store().quality());

        try {
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(getContext())
                    .setEnableDecoderFallback(true)
                    // 硬解优先：HEVC 4K 一旦落到软解就必然卡，这里把硬件解码器排到最前面（同上游）
                    .setMediaCodecSelector((mime, secure, tunnelingProhibited) -> {
                        List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> codecs =
                                new ArrayList<>(androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                                        .getDecoderInfos(mime, secure, tunnelingProhibited));
                        if (!androidx.media3.common.MimeTypes.VIDEO_H265.equals(mime)) return codecs;
                        List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> hw = new ArrayList<>();
                        for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo c : codecs) {
                            if (c.hardwareAccelerated && !c.softwareOnly && !isSoftwareDecoder(c.name)) {
                                hw.add(c);
                            }
                        }
                        return hw.isEmpty() ? codecs : hw;
                    });
            // 4K 码率是 1080P 的四倍，沿用 25s 开画门槛会让起播等十几秒：单独一套更短更快的时间档
            final boolean fourK = is4kSource();
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    // 4.4 电视起播时解码器/音频轨还在爬坡：低端机把开画门槛加到 2.5s，
                    // 缓冲中断后要攒到 4s 才续播，免得刚续上又断，来回抖。
                    .setBufferDurationsMs(
                            fourK ? 4000 : 25000,
                            fourK ? 12000 : (Ui.lowEnd() ? 45000 : 50000),
                            fourK ? 1000 : (Ui.lowEnd() ? 2500 : 2200),
                            fourK ? 3000 : 4000)
                    // 字节上限从 64MB 降到 32MB（低端机 24MB），避免 512MB~1GB 内存的机器被 GC 打断；
                    // 4K 单独给 64MB，时间档已经收紧，不会真的吃满
                    .setTargetBufferBytes((fourK ? 64 : Ui.lowEnd() ? 24 : 32) * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build();
            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build();

            final ExoPlayer exo = new ExoPlayer.Builder(getContext(), renderers)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(VideoCache.dataSourceFactory(getContext()))
                            .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(2)))
                    .setLoadControl(loadControl)
                    .setAudioAttributes(audioAttributes, !standbyMode)
                    .build();
            player = exo;
            attachVideoSurface(exo);
            exo.setVolume(standbyMode ? 0f : 1f);
            exo.setRepeatMode(App.get().store().autoNext() ? Player.REPEAT_MODE_OFF : Player.REPEAT_MODE_ONE);
            exo.setPlaybackSpeed(SPEEDS[speedIndex()]);
            exo.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                                                                long initializedTimestampMs,
                                                                long initializationDurationMs) {
                    Diag.i("player", "decoder=" + decoderName);
                    if (isSoftwareDecoder(decoderName)) {
                        standbyDecoderAllowed = false;
                        Diag.w("player", "software-decoder " + decoderName + " -> standby disabled");
                    }
                }

                @Override public void onDroppedVideoFrames(EventTime eventTime, int droppedFrames, long elapsedMs) {
                    if (droppedFrames >= 5) {
                        Diag.w("player", "dropped-frames=" + droppedFrames + " elapsed=" + elapsedMs + "ms");
                    }
                    // 自动档播 4K 时，短时间大量掉帧说明这台机器扛不住：本次会话改为 1080P
                    if (!standbyMode && wantPlay && droppedFrames >= 25 && !auto4kDowngraded
                            && "auto".equals(App.get().store().quality())
                            && (videoW >= 2560 || videoH >= 2560)) {
                        auto4kDowngraded = true;
                        Aweme.markAuto4kCongested();
                        Diag.w("player", "auto-4k heavy frame drop -> downgrade to 1080p");
                        handler.post(() -> {
                            if (!released && player == exo) reloadQuality();
                        });
                    }
                }
            });
            exo.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int playbackState) {
                    if (player != exo || released) return;
                    if (playbackState == Player.STATE_BUFFERING && wantPlay && !standbyMode) {
                        if (prepared && renderedFirstFrame) {
                            // 只是让预载让路几秒，别整队取消：取消了排队里的下一条就白垫了
                            VideoCache.holdPreload(6000L);
                            spinner.setVisibility(VISIBLE);
                            playbackRebuffers++;
                            // 自动档 4K 连续断流两次：这台机器的网络/解码撑不住，本次会话降到 1080P
                            if (playbackRebuffers >= 2 && !auto4kDowngraded
                                    && "auto".equals(App.get().store().quality())
                                    && (videoW >= 2560 || videoH >= 2560)) {
                                auto4kDowngraded = true;
                                Aweme.markAuto4kCongested();
                                Diag.w("player", "auto-4k rebuffered twice -> downgrade to 1080p");
                                handler.post(() -> {
                                    if (!released && player == exo) reloadQuality();
                                });
                                return;
                            }
                        } else {
                            scheduleLoadingSpinner();
                        }
                        rebufferStartPosition = safeBufferedPosition(exo);
                        scheduleRebufferWatchdog();
                        Diag.i("player", "state=buffering buffered=" + rebufferStartPosition
                                + " idx=" + urlIndex);
                    } else if (playbackState == Player.STATE_READY) {
                        prepared = true;
                        handler.removeCallbacks(startupTimeout);
                        handler.removeCallbacks(bufferTimeout);
                        Diag.i("player", "state=ready elapsed=" + (SystemClock.elapsedRealtime() - attemptStarted)
                                + " idx=" + urlIndex + " frame=" + renderedFirstFrame);
                        if (!standbyMode && wantPlay && !renderedFirstFrame) scheduleFirstFrameWatchdog();
                        if (renderedFirstFrame && !standbyMode) hideLoadingSpinner();
                        applyVideoSize(exo.getVideoSize());
                        if (!standbyMode && restorePosition > 0) {
                            long target = restorePosition;
                            restorePosition = 0;
                            exo.seekTo(target);
                        }
                        if (!standbyMode && exo.isPlaying()) startTicker();
                    } else if (playbackState == Player.STATE_ENDED) {
                        stopTicker();
                        Diag.i("player", "state=ended idx=" + urlIndex);
                        if (!standbyMode && wantPlay && App.get().store().autoNext() && ended != null) {
                            ended.run();
                        }
                    }
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    if (player != exo || released) return;
                    if (isPlaying && !standbyMode) {
                        if (renderedFirstFrame) hideLoadingSpinner();
                        startTicker();
                    } else {
                        stopTicker();
                    }
                }

                @Override public void onVideoSizeChanged(VideoSize videoSize) {
                    if (player == exo && !released && videoSize != null) {
                        androidx.media3.common.Format vf = exo.getVideoFormat();
                        String mime = vf != null && vf.sampleMimeType != null ? vf.sampleMimeType : "?";
                        String color = vf != null && vf.colorInfo != null ? String.valueOf(vf.colorInfo) : "sdr";
                        Diag.i("player", "video-size=" + videoSize.width + "x" + videoSize.height
                                + " rot=" + videoSize.unappliedRotationDegrees
                                + " fmt=" + (vf != null ? vf.width + "x" + vf.height
                                + "r" + vf.rotationDegrees : "?")
                                + " mime=" + mime + " color=" + color);
                        applyVideoSize(videoSize);
                    }
                }

                @Override public void onRenderedFirstFrame() {
                    if (player != exo || released) return;
                    renderedFirstFrame = true;
                    handler.removeCallbacks(firstFrameTimeout);
                    hideCoverMask();
                    long firstFrameMs = SystemClock.elapsedRealtime() - attemptStarted;
                    if (!standbyMode) {
                        // 成功路径写回记忆；明显偏慢的样本按失败处理，下次重新探测。
                        if (firstFrameMs <= 2200L) PlayRoute.recordSuccess(currentUrl(), firstFrameMs);
                        else PlayRoute.recordFailure(currentUrl());
                        Diag.i("player", "first-frame elapsed=" + firstFrameMs + " idx=" + urlIndex);
                    }
                    if (standbyMode) {
                        standbyDecoderErrors = 0;
                        return;
                    }
                    hideLoadingSpinner();
                    maybeLoadDanmaku();
                    if (actions != null) actions.onVideoPlaying();
                }

                @Override public void onPlayerError(PlaybackException error) {
                    if (player != exo || released) return;
                    if (standbyMode) {
                        Diag.w("player", "standby-error " + error.getErrorCodeName());
                        standbyMode = false;
                        standbyDecoderErrors++;
                        if (standbyDecoderErrors >= 2) standbyDecoderAllowed = false;
                        handler.post(() -> { if (player == exo) releasePlayer(); });
                        return;
                    }
                    Diag.e("player", "error=" + error.getErrorCodeName()
                            + " idx=" + urlIndex + " host=" + Diag.host(url));
                    String code = error.getErrorCodeName();
                    if (code.startsWith("ERROR_CODE_IO_") || code.startsWith("ERROR_CODE_PARSING_")) {
                        PlayRoute.recordFailure(url);
                    }
                    if (isDecoderError(error)) standbyDecoderAllowed = false;
                    if (prepared) restorePosition = Math.max(0, exo.getCurrentPosition());
                    handler.post(() -> {
                        if (!released && itemGeneration == gen && player == exo) tryNextUrl();
                    });
                }
            });

            exo.setMediaItem(MediaItem.fromUri(url));
            exo.setPlayWhenReady(!standbyMode && wantPlay);
            exo.prepare();
            if (!standbyMode) scheduleStartupWatchdog(STARTUP_WATCHDOG_MS);
        } catch (Throwable e) {
            Diag.e("player", "openUrl-failed " + e.getClass().getSimpleName()
                    + " host=" + Diag.host(url), e);
            PlayRoute.recordFailure(url);
            if (standbyMode) {
                standbyMode = false;
                standbyDecoderErrors++;
                if (standbyDecoderErrors >= 2) standbyDecoderAllowed = false;
                releasePlayer();
            } else {
                handler.post(() -> {
                    if (!released && itemGeneration == gen) tryNextUrl();
                });
            }
        }
    }

    private void tryNextUrl() {
        urlIndex++;
        releasePlayer();
        if (item != null && urlIndex < urls.size() && !released) {
            if (wantPlay) scheduleLoadingSpinner();
            openUrl();
            return;
        }
        refreshDetailOrFail();
    }

    private void refreshDetailOrFail() {
        final Aweme target = item;
        if (target == null || released) {
            markPlaybackFailed(target);
            return;
        }
        if (detailRefreshed || target.id == null || target.id.isEmpty()) {
            markPlaybackFailed(target);
            return;
        }
        detailRefreshed = true;
        final long gen = itemGeneration;
        final String q = App.get().store().quality();
        if (wantPlay) scheduleLoadingSpinner();
        Async.run(() -> App.get().api().detail(target.id), (fresh, err) -> {
            if (released || item != target || itemGeneration != gen) return;
            if (fresh != null) {
                // 详情带回的统计补回当前条目：本地缓存常只存了点赞数，评论/转发不能丢
                target.commentCount = fresh.commentCount;
                target.shareCount = fresh.shareCount;
                if (fresh.diggCount > 0) target.diggCount = fresh.diggCount;
                if (commentLabel != null) commentLabel.setLabelText(Ui.count(target.commentCount));
                if (shareLabel != null) shareLabel.setLabelText(Ui.count(target.shareCount));
                List<String> refreshed = fresh.playCandidates(q);
                if (!refreshed.isEmpty()) {
                    target.copyStreamsFrom(fresh);
                    urls = refreshed;
                    if (urls.size() > 1) urls = PlayRoute.sort(urls);
                    urlIndex = 0;
                    failed = false;
                    errorBox.setVisibility(GONE);
                    if (wantPlay) probeThenOpen(itemGeneration);
                    else hideLoadingSpinner();
                    return;
                }
            }
            markPlaybackFailed(target);
        });
    }

    private void markPlaybackFailed(final Aweme target) {
        Diag.e("player", "give-up id=" + (target == null ? "?" : target.id)
                + " idx=" + urlIndex + "/" + urls.size());
        failed = true;
        standbyMode = false;
        hideLoadingSpinner();
        errorTitle.setText("当前视频暂时无法播放");
        errorHint.setText("按 ↑ ↓ 切换视频");
        errorBox.setVisibility(VISIBLE);
        if (actions != null && item == target && target != null) {
            post(() -> {
                if (item == target && actions != null) actions.onPlaybackError(target);
            });
        }
    }

    private void applyVideoSize(VideoSize size) {
        if (size == null || size.width <= 0 || size.height <= 0) return;
        // 抖音服务端给的画面宽高比最准；部分电视硬解上报的宽高会被拉伸，优先用条目自带的尺寸
        if (item != null && item.videoWidth > 0 && item.videoHeight > 0) {
            videoW = item.videoWidth;
            videoH = item.videoHeight;
            post(() -> fitMedia(videoW, videoH));
            return;
        }
        int vw = size.pixelWidthHeightRatio != 1f
                ? Math.max(1, Math.round(size.width * size.pixelWidthHeightRatio))
                : size.width;
        int vh = size.height;
        // 先同步记下真实宽高：回调可能早于页面完成首次测量，避免 onSizeChanged 时拿不到尺寸
        videoW = vw;
        videoH = vh;
        post(() -> fitMedia(videoW, videoH));
    }

    /** 4K 片源：元数据长边 ≥ 2000（2160p）。这类片源不预热、优先走 SurfaceView。 */
    private boolean is4kSource() {
        return item != null && Math.max(item.videoWidth, item.videoHeight) >= 2000;
    }

    /**
     * 4K 用 SurfaceView，其余（含旋转画面、后台预热）仍用 TextureView。
     * 4K 每帧有 800 万像素，走 TextureView 要先拷成 GL 纹理再合成，大屏电视的 GPU 顶不住；
     * SurfaceView 是独立硬件层，解码器直接出画，这条路径正是上游对大屏 4K 的做法。
     */
    private boolean shouldUseSurfaceView() {
        return rotationDegrees == 0 && !standbyMode && is4kSource();
    }

    private void attachVideoSurface(ExoPlayer exo) {
        if (exo == null) return;
        if (shouldUseSurfaceView()) {
            textureView.setVisibility(GONE);
            surfaceView.setVisibility(VISIBLE);
            try { exo.clearVideoTextureView(textureView); } catch (Throwable ignored) {}
            exo.setVideoSurfaceView(surfaceView);
            Diag.i("player", "surface=SurfaceView 4k=" + videoW + "x" + videoH + " rot=" + rotationDegrees);
        } else {
            surfaceView.setVisibility(GONE);
            textureView.setVisibility(VISIBLE);
            try { exo.clearVideoSurfaceView(surfaceView); } catch (Throwable ignored) {}
            exo.setVideoTextureView(textureView);
            Diag.i("player", "surface=TextureView rot=" + rotationDegrees + " standby=" + standbyMode);
        }
    }

    public int getRotationDegrees() {
        return rotationDegrees;
    }

    /**
     * 当前是不是在用独立硬件层出画（4K）。
     * SurfaceView 在 Android 6 上不跟随 View 的位移动画，宿主切换/拖拽时要按这条走直切。
     */
    public boolean usesHardwareSurface() {
        return surfaceView.getVisibility() == VISIBLE;
    }

    public void setRotationDegrees(int deg) {
        rotationDegrees = ((deg % 360) + 360) % 360;
        if (player != null) attachVideoSurface(player);
        fitMedia(videoW, videoH);
    }

    public int rotateNext() {
        setRotationDegrees(rotationDegrees + 90);
        return rotationDegrees;
    }

    private void fitMedia(int vw, int vh) {
        if (vw > 0 && vh > 0) {
            videoW = vw;
            videoH = vh;
        }
        textureView.setRotation(rotationDegrees);
        int width = -1, height = -1;
        // 触屏版打开评论面板时，画面收进左侧，右侧整块让给评论
        int pw = mediaClipWidth > 0 ? mediaClipWidth : getWidth();
        int ph = getHeight();
        if (videoW > 0 && videoH > 0 && pw > 0 && ph > 0) {
            boolean swapped = (rotationDegrees % 180) != 0;
            float scale = swapped
                    ? Math.min(pw / (float) videoH, ph / (float) videoW)
                    : Math.min(pw / (float) videoW, ph / (float) videoH);
            width = Math.max(1, Math.round(videoW * scale));
            height = Math.max(1, Math.round(videoH * scale));
        }
        // 面板打开时画面收进左侧：视频在自己的可用区域里居中，竖屏视频不会被贴到屏幕最左边
        int gravity = mediaClipWidth > 0 ? (Gravity.LEFT | Gravity.CENTER_VERTICAL) : Gravity.CENTER;
        int leftMargin = mediaClipWidth > 0 && width > 0
                ? Math.max(0, (mediaClipWidth - width) / 2) : 0;
        FrameLayout.LayoutParams old = (FrameLayout.LayoutParams) textureView.getLayoutParams();
        if (old != null && old.width == width && old.height == height
                && old.gravity == gravity && old.leftMargin == leftMargin
                && surfaceHasLayout(width, height, gravity, leftMargin)) return;
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(width, height, gravity);
        tlp.leftMargin = leftMargin;
        textureView.setLayoutParams(tlp);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(width, height, gravity);
        slp.leftMargin = leftMargin;
        surfaceView.setLayoutParams(slp);
    }

    /** SurfaceView 尺寸没变就不再重设，避免每次尺寸回调都触发一次硬件层重排。 */
    private boolean surfaceHasLayout(int width, int height, int gravity, int leftMargin) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        return lp != null && lp.width == width && lp.height == height
                && lp.gravity == gravity && lp.leftMargin == leftMargin;
    }

    /**
     * 触屏版右侧面板（评论 / 创作者 / 合集）开合时，把画面、底部标题、进度条都收进左侧区域，
     * 并通知宿主把顶部菜单也一起收窄。电视版是悬浮卡片，压在画面上不需要收缩。
     */
    private boolean instantPanelLayout;

    private void applyCommentLayout(boolean open) {
        applyCommentLayout(open, true);
    }

    private void applyCommentLayout(boolean open, boolean animate) {
        if (!Ui.hasTouch(getContext())) return;
        final int sw = getResources().getDisplayMetrics().widthPixels;
        final int from = mediaClipWidth > 0 ? mediaClipWidth : sw;
        final int panelW = isCreatorOpen() ? CreatorPanel.panelWidth(getContext()) : sidePanelWidth();
        final int to = open
                ? Math.max(Ui.dp(getContext(), 160), sw - panelW)
                : sw;
        if (layoutAnim != null) {
            ValueAnimator old = layoutAnim;
            layoutAnim = null;          // 先摘掉，旧动画的收尾不再改尺寸
            old.cancel();
        }
        if (from == to || !animate) {
            mediaClipWidth = open ? to : -1;
            layoutMedia();
            return;
        }
        // 画面收窄和右侧面板滑入用同一时长、同一条曲线，看起来是一起让位
        final boolean opened = open;
        ValueAnimator an = ValueAnimator.ofInt(from, to);
        an.setDuration(PANEL_ANIM_MS);
        an.setInterpolator(new DecelerateInterpolator());
        an.addUpdateListener(a -> {
            mediaClipWidth = (Integer) a.getAnimatedValue();
            layoutMedia();
        });
        an.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                if (layoutAnim != a) return;
                layoutAnim = null;
                mediaClipWidth = opened ? to : -1;
                layoutMedia();
            }
        });
        layoutAnim = an;
        an.start();
    }

    /** 立即复位成全屏（换作品、退出播放时用，不播放让位动画）。 */
    private void resetMediaLayout() {
        if (layoutAnim != null) {
            ValueAnimator old = layoutAnim;
            layoutAnim = null;
            old.cancel();
        }
        mediaClipWidth = -1;
        layoutMedia();
    }

    /** 按当前 mediaClipWidth 摆画面、标题、进度条和右侧按钮栏（-1 表示全屏）。 */
    private void layoutMedia() {
        fitMedia(videoW, videoH);
        int w = mediaClipWidth > 0 ? mediaClipWidth : LayoutParams.MATCH_PARENT;
        int g = mediaClipWidth > 0 ? (Gravity.LEFT | Gravity.CENTER_VERTICAL) : Gravity.CENTER;
        LayoutParams clp = (LayoutParams) coverView.getLayoutParams();
        if (clp != null) {
            clp.width = w;
            clp.gravity = g;
            coverView.setLayoutParams(clp);
        }
        int bg = mediaClipWidth > 0 ? (Gravity.LEFT | Gravity.BOTTOM) : Gravity.BOTTOM;
        LayoutParams blp = (LayoutParams) bottomText.getLayoutParams();
        if (blp != null) {
            // 文字块固定屏宽 40%，面板打开时不超过画面可用宽度
            int sw = getResources().getDisplayMetrics().widthPixels;
            int textW = Math.max(Ui.dp(getContext(), 180), Math.round(sw * 0.40f)) + Ui.dp(getContext(), 28);
            blp.width = mediaClipWidth > 0
                    ? Math.min(textW, Math.max(Ui.dp(getContext(), 176), mediaClipWidth))
                    : textW;
            blp.gravity = bg;
            bottomText.setLayoutParams(blp);
        }
        LayoutParams slp = (LayoutParams) seek.getLayoutParams();
        if (slp != null) {
            slp.width = w;
            slp.gravity = bg;
            seek.setLayoutParams(slp);
        }
        // 右侧按钮栏：面板打开时跟着画面进到左侧，贴着画面右边缘；否则回屏幕右下角
        LayoutParams rlp = (LayoutParams) rightRail.getLayoutParams();
        if (rlp != null) {
            if (mediaClipWidth > 0) {
                int sw = getResources().getDisplayMetrics().widthPixels;
                rlp.gravity = Gravity.BOTTOM | Gravity.RIGHT;
                rlp.rightMargin = sw - mediaClipWidth + Ui.dp(getContext(), 8);
            } else {
                rlp.gravity = Gravity.BOTTOM | Gravity.END;
                rlp.rightMargin = Ui.dp(getContext(), 12);
            }
            rightRail.setLayoutParams(rlp);
        }
        // 中间播放键 / 加载动画 / 图文分页条：面板打开时一起挪到左侧画面区的正中
        centerOverMedia(centerToggle);
        centerOverMedia(spinner);
        centerOverMedia(imageDots);
        if (livePhoto != null) livePhoto.setClipWidth(mediaClipWidth);
    }

    /**
     * 居中的控件在画面让位时跟到左区中间。
     * 用 translationX 平移，不动 LayoutParams，动画每帧不触发重新布局。
     */
    private void centerOverMedia(View v) {
        if (v == null) return;
        int sw = getResources().getDisplayMetrics().widthPixels;
        float tx = mediaClipWidth > 0 ? (mediaClipWidth - sw) / 2f : 0f;
        if (v.getTranslationX() == tx) return;
        v.setTranslationX(tx);
    }

    /**
     * 右侧面板的滑入/滑出。触屏版从右边滑进来，和画面让位同一个时长、同一条曲线；
     * 电视版是悬浮卡片，直接显隐，不做位移动画。
     */
    private void slidePanel(View panel, boolean in) {
        if (panel == null) return;
        panel.animate().cancel();
        if (!Ui.hasTouch(getContext())) {
            panel.setTranslationX(0f);
            panel.setVisibility(in ? VISIBLE : GONE);
            return;
        }
        int w = sidePanelWidth();
        if (in) {
            panel.setTranslationX(w);
            panel.setVisibility(VISIBLE);
            panel.animate().translationX(0f)
                    .setDuration(PANEL_ANIM_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            panel.animate().translationX(w)
                    .setDuration(PANEL_ANIM_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        panel.setVisibility(GONE);
                        panel.setTranslationX(0f);
                    }).start();
        }
    }

    public boolean hasRenderedFrame() {
        return renderedFirstFrame && !released;
    }

    /** 当前视频还有多少毫秒的缓冲余量，用于判断"能不能腾出手去预载下一条"。 */
    public long bufferedAheadMs() {
        try {
            if (player == null || released) return 0L;
            return Math.max(0L, player.getBufferedPosition() - player.getCurrentPosition());
        } catch (Throwable t) {
            return 0L;
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) refreshSidePanelGeometry();
        if (player != null) applyVideoSize(player.getVideoSize());
        // player 已有但尺寸回调还没到（或刚记录下 item 宽高）时也要按缓存宽高重新适配
        fitMedia(videoW, videoH);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopTicker();
        releaseImageMusic();
    }

    public void setLiked(boolean value) {
        liked = value;
        // 按钮标签是点赞数，不再显示「喜欢/已赞」文字，只切换点亮状态
        diggLabel.setActive(value);
    }

    public void setDigg(long count, boolean value) {
        setLiked(value);
        diggLabel.setLabelText(Ui.count(count));
        diggLabel.setContentDescription((value ? "已点赞，" : "未点赞，") + Ui.count(count));
    }

    /** 收藏数与状态（右栏星标，点亮是金色）。 */
    public void setCollect(long count, boolean value) {
        collectLabel.setActive(value);
        collectLabel.setLabelText(Ui.count(count));
        collectLabel.setContentDescription((value ? "已收藏，" : "收藏，") + Ui.count(count));
    }

    /**
     * 抖音时间轴弹幕按 ~32 秒一片下发：播到哪一片就只拉那一片，快到片尾再把下一片预取上，
     * 一片一次请求就拿到该段全部弹幕，长视频后半段不会"弹幕播着播着就没了"。
     */
    private static final long DANMAKU_SEGMENT_MS = 32000L;
    private static final long DANMAKU_PREFETCH_AHEAD_MS = 8000L;
    /** 单条视频最多收这么多，兜住超长视频的内存；正常十几分钟也到不了。 */
    private static final int DANMAKU_MAX_ITEMS = 1200;
    /** 去重键（时间+文本）：相邻分片可能重复给同一条。 */
    private final java.util.HashSet<String> danmakuSeen = new java.util.HashSet<>();
    /** 已经发起过请求的分片号，命中直接返回，pump 每 320ms 调一次也不会多打接口。 */
    private final java.util.HashSet<Integer> danmakuBuckets = new java.util.HashSet<>();
    /** 本条视频是否已经发起过弹幕请求（切换视频时重置）。 */
    private boolean danmakuRequested;

    /**
     * 按需拉一次弹幕。预热页（standby）渲染首帧时不会走到这里，
     * 所以切集/从后台回来这些"已经渲染过首帧"的路径也要单独调一次，否则弹幕永远不出现。
     */
    private void maybeLoadDanmaku() {
        if (!wantPlay || item == null) return;
        if (!App.get().store().danmakuOn()) return;
        if (!danmakuTimeline.isEmpty()) {
            // 已经拉过（典型是从后台回来）：只需要把滚动线程续上
            handler.removeCallbacks(danmakuPump);
            handler.postDelayed(danmakuPump, 450);
            return;
        }
        if (danmakuRequested) return;
        final Aweme target = item;
        final long gen = itemGeneration;
        danmakuRequested = true;
        handler.postDelayed(() -> {
            if (released || gen != itemGeneration || target == null) return;
            if (!wantPlay || !App.get().store().danmakuOn()) return;
            if (!danmakuTimeline.isEmpty()) return;
            loadDanmaku(target);
        }, DANMAKU_START_DELAY_MS);
    }

    private void loadDanmaku(final Aweme a) {
        danmakuRequested = true;
        ++danmakuGeneration;
        danmakuTimeline.clear();
        danmakuSeen.clear();
        danmakuBuckets.clear();
        danmakuPos = 0;
        danmakuLastPos = -1L;
        ensureDanmakuBuckets(a, position());
    }

    /** 拉当前播放位置所在的分片，快到片尾时把下一片也预取上。重复调用是空转，代价只有一次取模。 */
    private void ensureDanmakuBuckets(Aweme a, long posMs) {
        if (released || a == null) return;
        long dur = duration() > 0 ? duration() : a.durationMs;
        long at = Math.max(0L, posMs);
        int bucket = (int) (at / DANMAKU_SEGMENT_MS);
        requestDanmakuBucket(a, bucket, dur);
        if (at % DANMAKU_SEGMENT_MS >= DANMAKU_SEGMENT_MS - DANMAKU_PREFETCH_AHEAD_MS) {
            requestDanmakuBucket(a, bucket + 1, dur);
        }
    }

    private void requestDanmakuBucket(final Aweme a, final int bucket, final long dur) {
        if (bucket < 0 || bucket > 120 || !danmakuBuckets.add(bucket)) return;
        final long gen = danmakuGeneration;
        final long start = bucket * DANMAKU_SEGMENT_MS;
        Async.run(() -> App.get().api().danmakuSegment(a.id, dur, start, start + DANMAKU_SEGMENT_MS),
                (value, error) -> {
            if (gen != danmakuGeneration) return;
            if (value == null) {
                danmakuBuckets.remove(bucket);   // 这次失败，下次 pump 还能再试
                return;
            }
            String title = a.desc == null ? "" : a.desc.trim();
            boolean added = false;
            for (com.android.douyin.tv.model.DanmakuItem d : value) {
                if (d == null || d.text.isEmpty()) continue;
                // 与视频标题完全相同的一般是作者置顶文案，不是弹幕
                if (!title.isEmpty() && d.text.equals(title)) continue;
                if (danmakuTimeline.size() >= DANMAKU_MAX_ITEMS) break;
                if (!danmakuSeen.add(d.offsetMs + "|" + d.text)) continue;
                danmakuTimeline.add(d);
                added = true;
            }
            if (!added) return;
            java.util.Collections.sort(danmakuTimeline);
            if (App.get().store().danmakuOn() && wantPlay) {
                handler.removeCallbacks(danmakuPump);
                handler.postDelayed(danmakuPump, 200);
            }
        });
    }

    /**
     * 按播放位置派发弹幕：每条只在它的 offsetMs 到达时滚出来，跟着进度走。
     * 跳转（快进/回看）会让位置大跳，这里按位置重新定位索引，不会漏也不会一次性倒出来。
     */
    private final Runnable danmakuPump = new Runnable() {
        @Override public void run() {
            if (released) return;
            if (!wantPlay || !App.get().store().danmakuOn()) {
                handler.postDelayed(this, 1200);
                return;
            }
            if (!isPlaying()) {
                handler.postDelayed(this, 800);
                return;
            }
            if (danmakuTimeline.isEmpty()) {
                // 首片还没到时先不派发；一直空就跟着播放位置继续补片
                ensureDanmakuBuckets(item, position());
                handler.postDelayed(this, 600);
                return;
            }
            long pos = position();
            resyncDanmakuIfNeeded(pos);
            ensureDanmakuBuckets(item, pos);
            int pushed = 0;
            while (danmakuPos < danmakuTimeline.size() && pushed < 2) {
                com.android.douyin.tv.model.DanmakuItem d = danmakuTimeline.get(danmakuPos);
                if (d.offsetMs > pos + 150L) break;
                danmakuPos++;
                // 落后超过 5 秒（卡顿/刚 seek 过）的直接丢掉，避免一次性倒出来
                if (pos - d.offsetMs > 5000L) continue;
                if (danmaku.add(d.text, false)) pushed++;
            }
            danmakuLastPos = pos;
            handler.postDelayed(this, 320);
        }
    };

    /** 位置回退或大跨度前进时，把索引重定位到当前位置之后的第一条弹幕。 */
    private void resyncDanmakuIfNeeded(long pos) {
        boolean jumped = (danmakuLastPos >= 0 && pos < danmakuLastPos)
                || (danmakuLastPos >= 0 && pos - danmakuLastPos > 3000L);
        if (!jumped) return;
        int i = 0;
        while (i < danmakuTimeline.size() && danmakuTimeline.get(i).offsetMs < pos) i++;
        danmakuPos = i;
    }

    public void refreshDanmakuSettings() {
        danmaku.applySettings();
        if (App.get().store().danmakuOn() && !danmakuTimeline.isEmpty() && wantPlay) {
            handler.removeCallbacks(danmakuPump);
            handler.postDelayed(danmakuPump, 500);
        } else if (App.get().store().danmakuOn() && danmakuTimeline.isEmpty() && item != null && wantPlay) {
            loadDanmaku(item);
        }
    }

    /**
     * 冷启动的第一个视频：等首屏封面解码、相邻封面预取、下一条视频片段预载全部干完再起播，
     * 起播后那几秒 cpu 就只归播放器用。之后每个视频都是立即起播。
     */
    private static final long STARTUP_QUIET_MIN_MS = 700L;   // 至少让首屏请求有机会发出去
    /** 低端机首帧前的解码爬坡更慢，静默期下限放长一点，别让预载和封面一起挤进来。 */
    private static long startupQuietMinMs() {
        return Ui.lowEnd() ? 1200L : STARTUP_QUIET_MIN_MS;
    }
    private static final long STARTUP_QUIET_MAX_MS = 2500L;  // 兜底：封面再慢也不能一直卡着不播
    private static final long STARTUP_QUIET_POLL_MS = 120L;
    private static final int STARTUP_QUIET_IDLE_TICKS = 2;   // 连续两次都空闲才算真干完
    private static boolean sFirstPlayHeld = false;
    private boolean quietActive = false;
    private int quietIdleTicks = 0;
    private long quietStart = 0L;
    private final Runnable quietWatch = new Runnable() {
        @Override public void run() {
            if (!quietActive) return;
            if (!wantPlay) {
                quietActive = false;
                return;
            }
            long now = SystemClock.uptimeMillis();
            boolean elapsedEnough = now - quietStart >= startupQuietMinMs();
            // 只等首屏封面画完就起播；下一条的预载不算"必须干完的活"，
            // 让它压在后台跑，否则预载量越大启动越慢。
            boolean idle = elapsedEnough && com.android.douyin.tv.util.Images.idle();
            quietIdleTicks = idle ? quietIdleTicks + 1 : 0;
            if (quietIdleTicks >= STARTUP_QUIET_IDLE_TICKS
                    || now - quietStart >= STARTUP_QUIET_MAX_MS) {
                quietActive = false;
                Diag.i("play", "startup quiet done after " + (now - quietStart) + "ms");
                play();
                return;
            }
            handler.postDelayed(this, STARTUP_QUIET_POLL_MS);
        }
    };

    public void play() {
        // 图文：没有播放器也没有起播静默期，直接把图摆出来
        if (isImagePost()) {
            playNow();
            return;
        }
        // 静默期内不再往下走，起播由 quietWatch 负责触发
        if (quietActive) return;
        // 触屏版：从后台回来时控制层要还在（后台只该停播放，不该收起菜单）
        if (Ui.hasTouch(getContext()) && !chromeVisible) {
            applyChromeVisibilityNow(true, false);
        }
        if (!sFirstPlayHeld && !standbyMode && item != null) {
            sFirstPlayHeld = true;
            quietActive = true;
            quietIdleTicks = 0;
            quietStart = SystemClock.uptimeMillis();
            wantPlay = true;
            userPaused = false;
            paintCenterToggle();
            showCoverMask();
            scheduleLoadingSpinner();
            handler.postDelayed(quietWatch, STARTUP_QUIET_POLL_MS);
            return;
        }
        playNow();
    }

    private void playNow() {
        if (isImagePost()) {
            // 图文走独立分支：不建播放器、不拉视频流，只把第 0 张图显示出来
            wantPlay = true;
            userPaused = false;
            standbyMode = false;
            releasePlayer();
            urls.clear();
            paintCenterToggle();
            if (item != null) {
                App.get().api().applyKnownLike(item);
                setDigg(item.diggCount, item.userDigged == 1);
            }
            showImageFrame();
            startImageMusic();
            danmaku.setPaused(false);
            if (chromeVisible) resetChromeTimeout();
            return;
        }
        boolean wasStandby = standbyMode;
        standbyMode = false;
        wantPlay = true;
        userPaused = false;
        paintCenterToggle();
        if (item != null) {
            App.get().api().applyKnownLike(item);
            setDigg(item.diggCount, item.userDigged == 1);
        }
        danmaku.setPaused(false);
        if (chromeVisible) resetChromeTimeout();
        if (player == null) {
            if (urls.isEmpty() && item != null) {
                urls = item.playCandidates(App.get().store().quality());
                if (urls.size() > 1) urls = PlayRoute.sort(urls);
            }
            showCoverMask();
            scheduleLoadingSpinner();
            if (probePending) return;
            if (!urls.isEmpty()) {
                urlIndex = 0;
                errorBox.setVisibility(GONE);
                openUrl();
            } else if (item != null) {
                refreshDetailOrFail();
            }
            return;
        }
        try {
            player.setVolume(1f);
            player.setPlayWhenReady(true);
            player.play();
            applySpeed();
            if (renderedFirstFrame) {
                hideCoverMask();
                hideLoadingSpinner();
                maybeLoadDanmaku();
                if (wasStandby && actions != null) actions.onVideoPlaying();
                startTicker();
            } else {
                showCoverMask();
                scheduleLoadingSpinner();
                scheduleStartupWatchdog(STARTUP_WATCHDOG_MS);
                if (prepared) scheduleFirstFrameWatchdog();
            }
        } catch (Exception ignored) {}
    }

    public void pause() {
        pause(false);
    }

    public void pauseSilently() {
        pause(true);
    }

    private void pause(boolean silent) {
        wantPlay = false;
        // 起播静默期被用户暂停就不要继续等后台任务了
        if (quietActive) {
            quietActive = false;
            quietIdleTicks = 0;
            handler.removeCallbacks(quietWatch);
        }
        userPaused = !silent;
        stopTicker();
        paintCenterToggle();
        danmaku.setPaused(true);
        handler.removeCallbacks(danmakuPump);
        hideLoadingSpinner();
        pauseImageMusic();
        stopLivePhoto();
        if (player != null) {
            try {
                player.setPlayWhenReady(false);
                player.pause();
            } catch (Exception ignored) {}
            handler.removeCallbacks(bufferTimeout);
            handler.removeCallbacks(firstFrameTimeout);
        }
        handler.removeCallbacks(hideChromeTask);
        if (!silent) {
            showChrome();
            if (!hasControlFocus()) focusCenterToggle();
        }
    }

    /** 退到后台或切换页面时保存当前进度并释放硬件解码器，防止多页面占用解码资源。 */
    public void saveAndReleasePlayer() {
        long pos = position();
        if (pos > 0) restorePosition = pos;
        wantPlay = false;
        userPaused = false;
        standbyMode = false;
        stopTicker();
        handler.removeCallbacks(danmakuPump);
        handler.removeCallbacks(hideChromeTask);
        danmaku.setPaused(true);
        // 触屏版控制层常显：切后台只停播放，菜单不能跟着消失
        applyChromeVisibilityNow(Ui.hasTouch(getContext()), false);
        hideLoadingSpinner();
        releaseImageMusic();
        stopLivePhoto();
        releasePlayer();
    }

    /** 当前实际解码出来的画质，例如 1080P / 720P；未起播时返回空串。 */
    public String currentQualityLabel() {
        try {
            if (player != null) {
                androidx.media3.common.Format f = player.getVideoFormat();
                if (f != null && f.width > 0 && f.height > 0) {
                    int side = Math.min(f.width, f.height);
                    return side >= 2000 ? "4K" : side >= 1400 ? "2K" : side >= 1000 ? "1080P"
                            : side >= 700 ? "720P" : side >= 500 ? "540P" : side + "P";
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public boolean wantsPlayback() {
        return wantPlay;
    }

    public void reloadQuality() {
        long pos = position();
        setAweme(item, wantPlay);
        restorePosition = pos;
    }

    public void applyRepeatSetting() {
        if (player == null) return;
        try {
            player.setRepeatMode(App.get().store().autoNext() ? Player.REPEAT_MODE_OFF : Player.REPEAT_MODE_ONE);
        } catch (Exception ignored) {}
    }

    public void setFullscreenSupported(boolean supported) {
    }

    public void setFullscreen(boolean full) {
    }

    // ------------------------------------------------------------ 控制层显示/隐藏

    private void setControlsFocusable(boolean focusable) {
        if (centerToggle != null) {
            centerToggle.setFocusable(focusable);
            centerToggle.setFocusableInTouchMode(focusable);
        }
        if (rightRail != null) {
            rightRail.setDescendantFocusability(focusable
                    ? FOCUS_AFTER_DESCENDANTS : FOCUS_BLOCK_DESCENDANTS);
        }
    }

    /** 播放条显示方式：0 跟随控制层、1 常驻、2 不显示（只有快进快退时闪一下）。 */
    private int seekMode() {
        try {
            return App.get().store().seekMode();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 与控制层一起显隐的视图；常驻/不显示模式下进度条不在其中。 */
    private View[] chromeGroup() {
        boolean touchUi = Ui.hasTouch(getContext());
        boolean withSeek = seekMode() == 0;
        if (touchUi) {
            // 触屏版没有渐变，但底部标题行保留
            return withSeek ? new View[]{bottomText, rightRail, centerToggle, seek}
                    : new View[]{bottomText, rightRail, centerToggle};
        }
        return withSeek ? new View[]{bottomGrad, bottomText, rightRail, centerToggle, seek}
                : new View[]{bottomGrad, bottomText, rightRail, centerToggle};
    }

    /** 切换播放条显示方式后立即生效。 */
    public void applyChromeSettings() {
        if (seekFlashActive) return;   // 快进提示还在亮，等它自己收
        if (touchImmersive) {
            seek.animate().cancel();
            seek.setAlpha(0f);
            seek.setVisibility(INVISIBLE);
            return;
        }
        if (isImagePost()) {
            // 图文没有进度可言，任何模式下都不显示进度条
            seek.animate().cancel();
            seek.setAlpha(0f);
            seek.setVisibility(INVISIBLE);
            return;
        }
        int mode = seekMode();
        seek.animate().cancel();
        if (mode == 1) {
            seek.setAlpha(1f);
            seek.setVisibility(VISIBLE);
        } else if (mode == 2) {
            seek.setAlpha(0f);
            seek.setVisibility(INVISIBLE);
        } else {
            seek.setAlpha(chromeVisible ? 1f : 0f);
            seek.setVisibility(chromeVisible ? VISIBLE : INVISIBLE);
        }
    }

    private void applyChromeVisibilityNow(boolean visible, boolean notifyHost) {
        if (visible) touchImmersive = false;
        chromeVisible = visible;
        setControlsFocusable(visible);
        float a = visible ? 1f : 0f;
        int vis = visible ? VISIBLE : INVISIBLE;
        for (View v : chromeGroup()) {
            if (v == seek && (seekFlashActive || isImagePost())) continue;
            v.animate().cancel();
            v.setAlpha(a);
            v.setVisibility(vis);
        }
        paintCenterToggle();
        if (notifyHost && actions != null) actions.onChromeVisibilityChanged(visible);
    }

    /** 显示播放控制层，autoHide=true 时无操作 4.5 秒后自动隐藏。 */
    public void showChrome() {
        showChrome(true);
    }

    public void showChrome(boolean autoHide) {
        touchImmersive = false;
        boolean opening = !chromeVisible;
        handler.removeCallbacks(hideChromeTask);
        chromeVisible = true;
        setControlsFocusable(true);
        paintCenterToggle();
        for (View v : chromeGroup()) {
            v.animate().cancel();
            if (opening) v.setAlpha(0f);
            v.setVisibility(VISIBLE);
            v.animate().alpha(1f).setDuration(160).setInterpolator(Ui.ease()).start();
        }
        syncTouchCenterToggle();
        if (actions != null) actions.onChromeVisibilityChanged(true);
        if (autoHide) resetChromeTimeout();
    }

    /** 渐隐控制层并将焦点交回视频本体。 */
    public void hideChrome() {
        // 触屏版菜单常驻，不允许被收起来
        if (Ui.hasTouch(getContext())) return;
        handler.removeCallbacks(hideChromeTask);
        boolean wasVisible = chromeVisible;
        boolean hadFocus = hasControlFocus();
        chromeVisible = false;
        setControlsFocusable(false);
        for (final View v : chromeGroup()) {
            v.animate().cancel();
            v.animate().alpha(0f).setDuration(180).setInterpolator(Ui.ease())
                    .withEndAction(() -> {
                        if (!chromeVisible) v.setVisibility(INVISIBLE);
                    }).start();
        }
        if (wasVisible && actions != null) actions.onChromeVisibilityChanged(false);
        if (hadFocus && actions != null) actions.onChromeHidden();
    }

    public void hideChromeImmediately() {
        hideChromeImmediately(true);
    }

    public void hideChromeImmediately(boolean restoreFocus) {
        // 触屏版：菜单常驻，只把焦点收回去
        if (Ui.hasTouch(getContext())) {
            if (restoreFocus && hasControlFocus() && actions != null) actions.onChromeHidden();
            return;
        }
        handler.removeCallbacks(hideChromeTask);
        boolean wasVisible = chromeVisible;
        boolean hadFocus = hasControlFocus();
        applyChromeVisibilityNow(false, wasVisible);
        if (restoreFocus && hadFocus && actions != null) actions.onChromeHidden();
    }

    /** 触屏版双指放大：隐藏所有菜单（控制层、右侧按钮、标题、进度条），只剩视频画面；单击或切视频后恢复。 */
    public void hideChromeByPinch() {
        if (!Ui.hasTouch(getContext()) || touchImmersive) return;
        touchImmersive = true;
        handler.removeCallbacks(hideChromeTask);
        boolean wasVisible = chromeVisible;
        chromeVisible = false;
        setControlsFocusable(false);
        for (View v : chromeGroup()) {
            v.animate().cancel();
            v.setAlpha(0f);
            v.setVisibility(INVISIBLE);
        }
        seek.animate().cancel();
        seek.setAlpha(0f);
        seek.setVisibility(INVISIBLE);
        if (wasVisible && actions != null) actions.onChromeVisibilityChanged(false);
    }

    /** 按确认键唤出控制层，默认聚焦中间的播放/暂停按钮。 */
    public void revealControls() {
        showChrome();
        focusCenterToggle();
    }

    /** 短按确认键：弹整套控制层，同时立刻切换播放/暂停——一次按键两件事都办了。 */
    public void togglePlayPauseAndReveal() {
        if (wantsPlayback() && !standbyMode) {
            // pause() 内部会 showChrome() 并把焦点放在中间播放键上
            pause();
        } else {
            play();
            revealControls();
        }
    }

    public void focusCenterToggle() {
        if (!chromeVisible) showChrome();
        centerToggle.requestFocus();
        centerToggle.post(() -> {
            if (chromeVisible && !hasControlFocus()) centerToggle.requestFocus();
        });
        resetChromeTimeout();
    }

    public void focusRightRail() {
        if (!chromeVisible) showChrome();
        // 进入右侧时始终从最上面的作者头像开始
        View first = firstRailButton();
        first.requestFocus();
        first.post(() -> {
            if (chromeVisible && !isRightRailFocused()) first.requestFocus();
        });
        resetChromeTimeout();
    }

    private View firstRailButton() {
        for (View b : controlButtons) {
            if (b.getVisibility() == VISIBLE) return b;
        }
        return diggLabel;
    }

    public void resetChromeTimeout() {
        handler.removeCallbacks(hideChromeTask);
        // 触屏版不自动收菜单：用户点一下才收
        if (Ui.hasTouch(getContext())) return;
        if (chromeVisible && !userPaused && wantPlay) {
            handler.postDelayed(hideChromeTask, CHROME_TIMEOUT_MS);
        }
    }

    public boolean isCenterToggleFocused() {
        return centerToggle != null && centerToggle.hasFocus();
    }

    public boolean isRightRailFocused() {
        for (View b : controlButtons) {
            if (b.hasFocus()) return true;
        }
        return false;
    }

    public boolean hasControlFocus() {
        return isCenterToggleFocused() || isRightRailFocused();
    }

    public boolean isChromeVisible() {
        return chromeVisible;
    }

    /**
     * 控制层显示期间的遥控器处理：
     * - 焦点在中间播放/暂停键：确认切换播放/暂停，↑ 进顶部导航，↓ 隐藏控制层，→ 去右侧图标栏，← 隐藏控制层。
     * - 焦点在右侧图标栏：↑/↓ 切换 5 个图标（顶部再按 ↑ 进顶部导航），← 回到中间播放/暂停键，返回隐藏控制层。
     */
    public boolean handleChromeKey(KeyEvent event) {
        if (!chromeVisible) return false;
        int key = event.getKeyCode();
        int act = event.getAction();
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_ESCAPE
                || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (act == KeyEvent.ACTION_UP && !event.isCanceled()) {
                hideChrome();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (!hasControlFocus()) return false;
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                resetChromeTimeout();
                if (isCenterToggleFocused()) {
                    if (key == KeyEvent.KEYCODE_DPAD_UP) {
                        if (actions != null) actions.onExitToNavigation();
                    } else {
                        hideChrome();
                    }
                } else if (isRightRailFocused()) {
                    moveRightRailFocus(key);
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (act == KeyEvent.ACTION_DOWN) {
                resetChromeTimeout();
                return true;
            }
            if (act == KeyEvent.ACTION_UP && !event.isCanceled() && event.getRepeatCount() == 0) {
                resetChromeTimeout();
                if (isCenterToggleFocused()) {
                    centerToggle.performClick();
                } else {
                    View focused = findFocusedRightControl();
                    if (focused != null) focused.performClick();
                    else focusCenterToggle();
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MENU) {
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && actions != null) {
                actions.onControls();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && actions != null) {
                actions.onPlayPause();
            }
            return true;
        }
        return false;
    }

    private View findFocusedRightControl() {
        for (View b : controlButtons) {
            if (b.hasFocus()) return b;
        }
        return null;
    }

    private void moveRightRailFocus(int key) {
        List<View> visible = new ArrayList<>();
        for (View b : controlButtons) {
            if (b.getVisibility() == VISIBLE) visible.add(b);
        }
        if (visible.isEmpty()) return;
        View focused = findFocusedRightControl();
        int idx = visible.indexOf(focused);
        if (idx < 0) {
            firstRailButton().requestFocus();
            return;
        }
        if (key == KeyEvent.KEYCODE_DPAD_UP) {
            if (idx == 0) {
                if (actions != null) actions.onExitToNavigation();
            } else {
                visible.get(idx - 1).requestFocus();
            }
        } else {
            if (idx + 1 < visible.size()) {
                visible.get(idx + 1).requestFocus();
            }
        }
    }

    public boolean isPlaying() {
        if (isImagePost()) return wantPlay && !userPaused;
        try {
            return player != null && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 图文作品

    /** 图文作品：只用封面 ImageView 显示，不建解码器、不下载视频流。 */
    public boolean isImagePost() {
        return item != null && item.images && !item.imageUrls.isEmpty();
    }

    /** 左右切图（遥控器/触摸/键盘共用）。返回 false 表示已经到头，交给上层决定要不要切下一条。 */
    public boolean imageStep(int dir) {
        if (!isImagePost() || dir == 0) return false;
        int count = item.imageUrls.size();
        int next = imageIndex + dir;
        if (next < 0 || next >= count) return false;
        imageIndex = next;
        showImageFrame();
        return true;
    }

    private float imageLayerWidth() {
        int w = getWidth();
        return w > 0 ? w : 1080f;
    }

    /** 图文翻页的位移动画：用 ValueAnimator 手动改 translationX，不会被图片库的 view.animate().cancel() 打断。 */
    private android.animation.ValueAnimator imageSlide;
    /** 图文左右滑时露出的相邻图：仅图文懒建，和当前图一起平移，避免滑走后才加载下一张的黑屏。 */
    private android.widget.ImageView imageSlideView;
    private int imageNeighborIndex = -1;

    private void cancelImageSlide() {
        android.animation.ValueAnimator a = imageSlide;
        imageSlide = null;
        if (a != null) a.cancel();
    }

    private void bindImageNeighbor(int dir) {
        if (!isImagePost()) return;
        int target = imageIndex + dir;
        if (target < 0 || target >= item.imageUrls.size()) {
            hideImageNeighbor();
            return;
        }
        if (imageSlideView == null) {
            imageSlideView = new android.widget.ImageView(getContext());
            imageSlideView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            imageSlideView.setVisibility(GONE);
            int at = indexOfChild(coverView) + 1;
            addView(imageSlideView, Math.max(0, at),
                    new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
        }
        if (imageNeighborIndex != target) {
            imageNeighborIndex = target;
            com.android.douyin.tv.util.Images.load(item.imageUrls.get(target), imageSlideView, 1600, 0);
        }
        imageSlideView.setVisibility(VISIBLE);
    }

    private void hideImageNeighbor() {
        if (imageSlideView != null) {
            imageSlideView.setVisibility(GONE);
            imageSlideView.setTranslationX(0f);
        }
        imageNeighborIndex = -1;
    }

    private void animateImageX(final float to, final float neighborTo, int duration, final Runnable end) {
        cancelImageSlide();
        final float c0 = coverView.getTranslationX();
        final boolean slideVisible = imageSlideView != null && imageSlideView.getVisibility() == VISIBLE;
        final float n0 = slideVisible ? imageSlideView.getTranslationX() : 0f;
        final android.animation.ValueAnimator anim =
                android.animation.ValueAnimator.ofFloat(0f, 1f);
        imageSlide = anim;
        anim.setDuration(duration);
        anim.setInterpolator(Ui.ease());
        anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                if (imageSlide != a) return;
                float f = (Float) a.getAnimatedValue();
                coverView.setTranslationX(c0 + (to - c0) * f);
                if (slideVisible) imageSlideView.setTranslationX(n0 + (neighborTo - n0) * f);
            }
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (imageSlide != anim) return;
                imageSlide = null;
                if (end != null) end.run();
            }
        });
        anim.start();
    }

    /** 手指按下：把上一次的翻图动画停住，从当前状态接手。 */
    public void imageDragBegin() {
        if (!isImagePost()) return;
        cancelImageSlide();
        coverView.animate().cancel();
        hideImageNeighbor();
        // 拖动跟手的是静态首帧：动图先收掉，松手落定后 showImageFrame 会按需再起
        stopLivePhoto();
    }

    /** 图文跟手：当前图跟着手指走，相邻图紧贴着一并平移。 */
    public void imageDrag(float dx) {
        if (!isImagePost()) return;
        float w = imageLayerWidth();
        int count = item.imageUrls.size();
        float d = dx;
        // 到头了给一点阻尼，手感上知道没图了
        if ((d < 0 && imageIndex + 1 >= count) || (d > 0 && imageIndex <= 0)) d *= 0.28f;
        if (d > w) d = w;
        else if (d < -w) d = -w;
        coverView.setTranslationX(d);
        int dir = d < 0 && imageIndex + 1 < count ? 1 : (d > 0 && imageIndex > 0 ? -1 : 0);
        if (dir == 0) {
            if (imageSlideView != null) imageSlideView.setVisibility(GONE);
            return;
        }
        bindImageNeighbor(dir);
        imageSlideView.setTranslationX(dir > 0 ? d + w : d - w);
    }

    /** 松手：图文只要做出了横向滑动手势就翻页（不设距离门槛，避免滑了又弹回去）。 */
    public void imageDragEnd(float dx) {
        if (!isImagePost()) return;
        final float w = imageLayerWidth();
        final int count = item.imageUrls.size();
        int dir = dx < 0 ? 1 : dx > 0 ? -1 : 0;
        final int target = imageIndex + dir;
        if (dir == 0 || target < 0 || target >= count) {
            float nTo = 0f;
            if (imageSlideView != null && imageSlideView.getVisibility() == VISIBLE) {
                nTo = imageSlideView.getTranslationX() >= 0 ? w : -w;
            }
            animateImageX(0f, nTo, 160, new Runnable() {
                @Override public void run() {
                    hideImageNeighbor();
                    syncLivePhoto();
                }
            });
            return;
        }
        bindImageNeighbor(dir);
        if (imageSlideView != null && imageSlideView.getVisibility() == VISIBLE) {
            imageSlideView.setTranslationX(dir > 0
                    ? coverView.getTranslationX() + w : coverView.getTranslationX() - w);
        }
        final long gen = itemGeneration;
        final float out = dir > 0 ? -w : w;
        animateImageX(out, 0f, 150, new Runnable() {
            @Override public void run() {
                if (gen != itemGeneration) return;
                imageIndex = target;
                showImageFrame();                  // 复位、隐藏相邻层并换成目标图
            }
        });
    }

    /** 底部常驻的分段进度条：几张图分几段，当前段亮色，不随控制层隐藏。 */
    private android.widget.LinearLayout imageDots;
    /** 已经点亮的那一段，切图时只动这两格。 */
    private int imageDotActive = -1;

    private void buildImageDots() {
        if (imageDots != null) return;
        imageDots = new android.widget.LinearLayout(getContext());
        imageDots.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        imageDots.setGravity(Gravity.CENTER);
        imageDots.setVisibility(GONE);
        addView(imageDots, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        ((android.widget.FrameLayout.LayoutParams) imageDots.getLayoutParams()).bottomMargin = Ui.dp(getContext(), 96);
    }

    /** 图文摆图后刷新分段条：段数变了才重建，否则只换亮的那一格。 */
    private void refreshImageDots() {
        buildImageDots();
        int count = item.imageUrls.size();
        if (imageDots.getChildCount() != count) {
            imageDots.removeAllViews();
            imageDotActive = -1;
            int segW = Ui.dp(getContext(), 44);
            int segH = Ui.dp(getContext(), 2);
            int gap = Ui.dp(getContext(), 4);
            // 图多的时候（图文最多三十几张）别把条拉出屏幕：超过屏宽 72% 就按比例缩窄
            int limit = (int) (getResources().getDisplayMetrics().widthPixels * 0.72f);
            int total = count * segW + (count - 1) * gap;
            if (count > 1 && total > limit) {
                segW = Math.max(Ui.dp(getContext(), 4), (limit - (count - 1) * gap) / count);
            }
            for (int i = 0; i < count; i++) {
                android.view.View seg = new android.view.View(getContext());
                android.widget.LinearLayout.LayoutParams lp =
                        new android.widget.LinearLayout.LayoutParams(segW, segH);
                lp.leftMargin = i == 0 ? 0 : gap;
                seg.setLayoutParams(lp);
                seg.setBackgroundColor(0x55FFFFFF);
                imageDots.addView(seg);
            }
        }
        if (imageDotActive != imageIndex) {
            if (imageDotActive >= 0 && imageDotActive < count) {
                imageDots.getChildAt(imageDotActive).setBackgroundColor(0x55FFFFFF);
            }
            if (imageIndex >= 0 && imageIndex < count) {
                imageDots.getChildAt(imageIndex).setBackgroundColor(0xFFFFFFFF);
            }
            imageDotActive = imageIndex;
        }
        imageDots.setVisibility(VISIBLE);
        // 面板开着时切到图文，分页条也要立刻在左区，而不是等下一次布局
        centerOverMedia(imageDots);
    }

    // -------------------------------------------------- 图文背景音乐

    private void startImageMusic() {
        if (!isImagePost() || item == null) return;
        String url = item.musicUrl;
        if (url == null || url.isEmpty()) return;
        if (imageMusic != null) {
            // 已经在建/在播：prepare 未完成时 start() 会抛，交给 onPrepared 回调起播
            try {
                if (wantPlay && !userPaused && !imageMusic.isPlaying()) imageMusic.start();
            } catch (Exception ignored) {}
            return;
        }
        try {
            android.media.MediaPlayer mp = new android.media.MediaPlayer();
            imageMusic = mp;
            mp.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
            mp.setLooping(true);
            // 这条判断别再加别的条件：图文进来时刚 release 掉视频解码器，
            // prepare 往往这时才回来，缺了一半就永远不响，只能靠锁屏重进才恢复。
            mp.setOnPreparedListener(p -> {
                if (imageMusic != p) return;
                try {
                    if (wantPlay && !userPaused) p.start();
                    else p.pause();
                } catch (Exception ignored) {}
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (imageMusic != p) return true;
                releaseImageMusic();
                retryImageMusicLater();
                return true;
            });
            mp.setDataSource(url);
            mp.prepareAsync();
            // 看门狗：3 秒还没响（prepare 卡住、或回调时状态不对被吞掉）就重建一次。
            // 以前这种情况要锁屏再进来才会被第二次 startImageMusic 救活，现在自己兜住。
            final android.media.MediaPlayer created = mp;
            handler.postDelayed(() -> {
                if (imageMusic != created) return;
                boolean playing;
                try {
                    playing = created.isPlaying();
                } catch (Exception e) {
                    playing = false;
                }
                if (playing || !wantPlay || userPaused) return;
                releaseImageMusic();
                retryImageMusicLater();
            }, 3000L);
        } catch (Throwable t) {
            releaseImageMusic();
            retryImageMusicLater();
        }
    }

    /**
     * 图文背景音乐起不来时补一次：刚释放视频解码器/音频焦点还没还回来，
     * MediaPlayer 这一下常失败，等一会儿重建就能响（最多两次，绝不无限重试）。
     */
    private void retryImageMusicLater() {
        if (!isImagePost() || item == null || musicRetry >= 2) return;
        musicRetry++;
        handler.postDelayed(() -> {
            if (!isImagePost() || item == null || imageMusic != null) return;
            if (!wantPlay || userPaused) return;
            startImageMusic();
        }, 600L);
    }

    private void pauseImageMusic() {
        if (imageMusic == null) return;
        try {
            if (imageMusic.isPlaying()) imageMusic.pause();
        } catch (Exception ignored) {}
    }

    private void releaseImageMusic() {
        android.media.MediaPlayer mp = imageMusic;
        imageMusic = null;
        if (mp == null) return;
        try { mp.stop(); } catch (Exception ignored) {}
        try { mp.release(); } catch (Exception ignored) {}
    }

    /**
     * 摆当前这张图。复用封面那层 ImageView：它已经是全屏 FIT_CENTER + 黑底，
     * 图文正好是同一种呈现，不再额外加视图，也就没有额外绘制开销。
     */
    private void showImageFrame() {
        if (!isImagePost()) return;
        int count = item.imageUrls.size();
        if (imageIndex < 0) imageIndex = 0;
        if (imageIndex >= count) imageIndex = count - 1;
        String url = item.imageUrls.get(imageIndex);
        renderedFirstFrame = true;
        prepared = true;
        coverView.animate().cancel();
        hideImageNeighbor();
        coverView.setTranslationX(0f);
        coverView.setAlpha(1f);
        coverView.setVisibility(VISIBLE);
        coverView.setTag(url);
        com.android.douyin.tv.util.Images.load(url, coverView, 1600, 0);
        // 图文不播视频：把播放器那层收掉。否则切图时图片淡入/平移会透出上一条视频的残留帧
        // （用户看到的「上一个视频封面在底部露出来」），顺带少一层纹理合成。
        if (textureView.getVisibility() != INVISIBLE) textureView.setVisibility(INVISIBLE);
        surfaceView.setVisibility(GONE);
        hideLoadingSpinner();
        refreshImageDots();
        // 进度条对图文没有意义，直接收掉；时间位置改成页码
        if (seek != null) {
            seek.setVisibility(INVISIBLE);
            seek.setAlpha(0f);
        }
        time.setText((imageIndex + 1) + " / " + count + mixSuffix);
        // 前后各预取一张（静态图走图片缓存，不占播放带宽）：往回滑也不会卡在解码上
        if (imageIndex + 1 < count) {
            com.android.douyin.tv.util.Images.preload(item.imageUrls.get(imageIndex + 1), 1600);
        }
        if (imageIndex > 0) {
            com.android.douyin.tv.util.Images.preload(item.imageUrls.get(imageIndex - 1), 1600);
        }
        syncLivePhoto();
    }

    /**
     * 图文里的动图（实况图）：当前这张自带一小段视频就循环播，否则把图层收掉。
     * 图层是懒创建的 —— 没开图文、或者图文里没有动图的用户，连这一层 View 都不存在。
     */
    private void syncLivePhoto() {
        if (!isImagePost() || imageIndex < 0 || imageIndex >= item.imageVideos.size()) {
            stopLivePhoto();
            return;
        }
        String v = item.imageVideos.get(imageIndex);
        if (v == null || v.isEmpty() || !wantPlay || userPaused) {
            stopLivePhoto();
            return;
        }
        if (livePhoto == null) {
            livePhoto = new LivePhotoView(getContext());
            // 压在静态首帧之上，其余层级（弹幕、控制条）仍在上层
            int at = indexOfChild(coverView) + 1;
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT,
                    LayoutParams.MATCH_PARENT, Gravity.CENTER);
            addView(livePhoto, Math.max(0, at), lp);
        }
        // 尺寸/对齐由动图自己按「当前可用画面宽度」算（面板展开时缩到左区），这里只喂宽度
        livePhoto.setClipWidth(mediaClipWidth);
        livePhoto.play(v);
    }

    private void stopLivePhoto() {
        if (livePhoto != null) livePhoto.stop();
    }

    /** 遥控器左右短按的步长。 */
    public static final long SEEK_STEP_MS = 5000L;

    /** 快进快退时临时亮出的进度条状态：亮着的时候控制层显隐同步不碰它，免得被提前掐掉或一直留着。 */
    private boolean seekFlashActive = false;

    private final Runnable hideSeekFlash = new Runnable() {
        @Override public void run() {
            // 先把设置读出来再收尾，避免中途设置变化导致误判
            final int mode = seekMode();
            seekFlashActive = false;
            restoreSeekLayout();
            if (mode == 1) {   // 常驻：一直留着
                seek.animate().cancel();
                seek.setAlpha(1f);
                seek.setVisibility(VISIBLE);
                return;
            }
            if (mode == 0) {   // 跟随菜单：交回控制层的显隐状态
                applyChromeSettings();
                return;
            }
            // 不显示：跳转提示放完就收掉
            seek.animate().cancel();
            seek.animate().alpha(0f).setDuration(200).withEndAction(() -> {
                if (!seekFlashActive) seek.setVisibility(INVISIBLE);
            }).start();
        }
    };

    /** 左右键快进/快退：进度条短暂露出来，不弹整层控制。返回落点，失败 -1。 */
    public long nudgeSeek(int dir) {
        if (dir == 0) return -1;
        // 先亮进度条：即使当前还没准备好、位置没变，用户也能看到按键生效
        flashSeek();
        long pos = seekBy(dir > 0 ? SEEK_STEP_MS : -SEEK_STEP_MS);
        if (pos < 0) return -1;
        return pos;
    }

    private void flashSeek() {
        seekFlashActive = true;
        seek.animate().cancel();
        seek.setVisibility(VISIBLE);
        seek.setAlpha(1f);
        seek.bringToFront();
        // 位置不动（贴底），只是变粗变高一点，看得清又不挡画面
        LayoutParams p = (LayoutParams) seek.getLayoutParams();
        if (p != null) {
            p.height = Ui.dp(getContext(), 8);
            p.bottomMargin = 0;
            seek.setLayoutParams(p);
        }
        seek.setEdgeToEdge(false);
        seek.setTrackDp(5f);
        seek.invalidate();
        handler.removeCallbacks(hideSeekFlash);
        handler.postDelayed(hideSeekFlash, 1800);
    }

    private void restoreSeekLayout() {
        LayoutParams p = (LayoutParams) seek.getLayoutParams();
        if (p != null) {
            p.height = Ui.dp(getContext(), 3);
            p.bottomMargin = 0;
            seek.setLayoutParams(p);
        }
        seek.setEdgeToEdge(true);
        seek.setTrackDp(3f);
        seek.invalidate();
    }

    public long seekBy(long deltaMs) {
        if (player == null || !prepared) return -1;
        try {
            long dur = player.getDuration();
            if (dur <= 0 || dur == C.TIME_UNSET) return -1;
            long pos = Math.max(0, Math.min(dur - 1L, player.getCurrentPosition() + deltaMs));
            player.seekTo(pos);
            lastTickSec = -1;
            updateProgress(pos, dur);
            return pos;
        } catch (Exception ignored) {
            return -1;
        }
    }

    public long position() {
        try {
            return player != null && prepared ? Math.max(0, player.getCurrentPosition()) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public long duration() {
        try {
            long dur = player != null && prepared ? player.getDuration() : 0;
            return dur == C.TIME_UNSET ? 0 : Math.max(0, dur);
        } catch (Exception e) {
            return 0;
        }
    }

    public synchronized void releasePlayer() {
        stopTicker();
        handler.removeCallbacks(startupTimeout);
        handler.removeCallbacks(bufferTimeout);
        handler.removeCallbacks(firstFrameTimeout);
        renderedFirstFrame = false;
        showCoverMask();
        if (player != null) {
            // 只解绑不解视图：TextureView 保持可见、SurfaceTexture 不被销毁，
            // 新播放器接上来时不用重建输出面，首帧更快出画；残留旧帧由封面遮住。
            try { player.clearVideoTextureView(textureView); } catch (Throwable ignored) {}
            try { player.clearVideoSurfaceView(surfaceView); } catch (Throwable ignored) {}
            try { player.stop(); } catch (Throwable ignored) {}
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        prepared = false;
    }

    public void releaseAll() {
        released = true;
        standbyMode = false;
        hideLoadingSpinner();
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        releaseImageMusic();
        hideImageOverlays();
        danmaku.clear();
    }

    /** 图文附加物（分段条）收起来：换条、释放时都走这里。 */
    private void hideImageOverlays() {
        if (imageDots != null) {
            imageDots.setVisibility(GONE);
            // 关掉前把点亮的那格刷回灰：否则下次打开同一条图文时它还是亮的，看起来像停在了后一张
            if (imageDotActive >= 0 && imageDotActive < imageDots.getChildCount()) {
                imageDots.getChildAt(imageDotActive).setBackgroundColor(0x55FFFFFF);
            }
        }
        imageDotActive = -1;
        stopLivePhoto();
    }

    private void updateProgress(long pos, long dur) {
        if (chromeVisible) {
            if (dur > 0 && dur != C.TIME_UNSET) {
                seek.setProgress((int) Math.min(1000L, pos * 1000L / dur));
            }
            long sec = Math.max(0L, pos / 1000L);
            if (sec != lastTickSec) {
                lastTickSec = sec;
                time.setText(fmt(pos) + " / " + fmt(dur == C.TIME_UNSET ? 0 : dur) + mixSuffix);
            }
        }
        if (listener != null) listener.onProgress(this, pos, dur == C.TIME_UNSET ? 0 : dur);
    }

    private void startTicker() {
        if (tickerRunning || released || !isAttachedToWindow()) return;
        tickerRunning = true;
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    private void stopTicker() {
        tickerRunning = false;
        handler.removeCallbacks(ticker);
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!tickerRunning || released || player == null || !isAttachedToWindow()) {
                tickerRunning = false;
                return;
            }
            try {
                long pos = Math.max(0, player.getCurrentPosition());
                long dur = player.getDuration();
                long ahead = safeBufferedPosition(player) - pos;

                if (player.isPlaying()) {
                    updateProgress(pos, dur);
                    handler.postDelayed(this, ahead < 2000L ? 250 : 500);
                } else {
                    tickerRunning = false;
                }
            } catch (Exception ignored) {
                tickerRunning = false;
            }
        }
    };

    public static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }
}

