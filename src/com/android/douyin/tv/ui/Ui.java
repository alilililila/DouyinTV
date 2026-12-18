package com.android.douyin.tv.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 抖音 TV 标志绿影院设计系统：
 * 深炭绿黑背景 + 分层通透质感 + 标志亮绿高亮（#C6ED92）；聚焦元素变成亮绿实底配深墨字。
 */
public final class Ui {
    public static final int THEME_DARK = 0, THEME_LIGHT = 1, THEME_SYSTEM = 2;
    public static final String[] THEME_LABELS = {"深色", "浅色", "跟随系统"};
    public static final int VIDEO_TEXT = 0xFFF5F7F6;
    public static final int VIDEO_MUTED = 0xFFD1D9D5;
    public static final int VIDEO_ACCENT = 0xFFFF4D6D;
    /** 收藏点亮色（抖音金星）。 */
    public static final int COLLECT_GOLD = 0xFFFACE15;
    public static int BG, GROUPED_BG, SURFACE, SURFACE_2, SURFACE_3, ELEVATED;
    public static int FILL, FILL_2, SEPARATOR;
    public static int PRIMARY, PRIMARY_DIM, ACCENT_TEXT, TINT_PRIMARY, ON_ACCENT, ACCENT, GOLD;
    public static int TEXT, TEXT_2, TEXT_3, TEXT_4, SKELETON;
    public static int FOCUS_FILL, ON_FOCUS, FOCUS_RING;

    static { setPalette(false); }

    public static int themeMode(Context context) {
        int mode = context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getInt("theme_v2", THEME_DARK);
        return mode >= THEME_DARK && mode <= THEME_SYSTEM ? mode : THEME_DARK;
    }

    public static void applyTheme(Context context) {
        int mode = themeMode(context);
        int system = context.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        setPalette(mode == THEME_LIGHT || (mode == THEME_SYSTEM
                && system == android.content.res.Configuration.UI_MODE_NIGHT_NO));
    }

    public static void saveTheme(Context context, int mode) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putInt("theme_v2", mode).apply();
    }

    private static void setPalette(boolean light) {
        BG = GROUPED_BG = light ? 0xFFF2F2F7 : 0xFF0D1110;
        SURFACE = ELEVATED = light ? 0xFFFFFFFF : 0xFF191F1D;
        SURFACE_2 = light ? 0xFFF2F3F5 : 0xFF232B28;
        SURFACE_3 = light ? 0xFFE7E8EC : 0xFF2E3833;
        FILL = light ? 0x14000000 : 0x1FFFFFFF;
        SEPARATOR = light ? 0x333C3C43 : 0x22FFFFFF;
        FILL_2 = light ? 0x0A000000 : 0x15FFFFFF;
        // 强调色由绿改白：深色主题用纯白，浅色主题改近黑以保证白底可见
        PRIMARY = light ? 0xFF1C1C1E : 0xFFFFFFFF;
        PRIMARY_DIM = light ? 0xFF3A3A3C : 0xFFBFBFBF;
        ACCENT_TEXT = light ? 0xFF1C1C1E : 0xFFFFFFFF;
        TINT_PRIMARY = light ? 0x141C1C1E : 0x1FFFFFFF;
        ON_ACCENT = light ? 0xFFFFFFFF : 0xFF000000;
        ACCENT = light ? 0xFF1C1C1E : 0xFFFFFFFF;
        GOLD = light ? 0xFFB07A14 : 0xFFE8B65A;
        TEXT = light ? 0xFF1C1C1E : VIDEO_TEXT;
        TEXT_2 = light ? 0xFF55555A : 0xFFBFC8C4;
        TEXT_3 = light ? 0xFF8A8A8E : 0xFF8A938F;
        TEXT_4 = light ? 0xFFB0B0B5 : 0xFF6E756F;
        SKELETON = light ? 0xFFE3E3E8 : 0xFF252929;
        FOCUS_FILL = PRIMARY;
        ON_FOCUS = ON_ACCENT;
        FOCUS_RING = PRIMARY;
    }

    // ---- 尺寸
    /** 视频卡片按抖音官方的 3:4 竖卡片出图。 */
    public static final int CARD_W = 3;
    public static final int CARD_H = 4;
    /** 视频卡片尺寸档位宽度（宽高比例沿用 CARD_H / CARD_W）。 */
    public static final int[] CARD_SIZE_W = {92, 134, 178, 222, 270};
    public static final String[] CARD_SIZE_LABELS = {"最小", "小", "中", "大", "最大"};

    /** 界面字号档位：最小 / 小 / 中 / 大 / 最大；默认 2（中，比最初默认大一档）。 */
    public static final String[] TEXT_SCALE_LABELS = {"最小", "小", "中", "大", "最大"};
    private static final float[] TEXT_SCALE_FACTORS = {0.90f, 1.00f, 1.12f, 1.24f, 1.36f};

    public static int textScaleIndex() {
        int i = 2;
        try {
            i = com.android.douyin.tv.App.get().store().textScaleIndex();
        } catch (Throwable ignored) {
        }
        return i < 0 || i >= TEXT_SCALE_FACTORS.length ? 2 : i;
    }

    public static float textScaleFactor() {
        return TEXT_SCALE_FACTORS[textScaleIndex()];
    }

    public static int cardSizeIndex() {
        int i = 2;
        try {
            i = com.android.douyin.tv.App.get().store().cardSize();
        } catch (Throwable ignored) {}
        return i < 0 || i >= CARD_SIZE_W.length ? 2 : i;
    }

    public static int cardWidthDp() {
        return CARD_SIZE_W[cardSizeIndex()];
    }

    public static int cardHeightDp() {
        return Math.round(cardWidthDp() * (float) CARD_H / CARD_W);
    }
    /** 顶部常驻 Tab 栏高度。 */
    public static final int BAR_H = 78;

    private Ui() {}

    public static int alpha(int rgb, int a) { return (rgb & 0x00FFFFFF) | (a << 24); }

    private static float sDensity = 0f;

    /**
     * 被点卡片相对 parent 的位置与缩放比：{x, y, 缩放X, 缩放Y}；量不出来返回 null。
     * 卡片展开（页内播放层、侧栏换列表）共用这一套换算。
     */
    public static float[] cardTransform(View src, View parent) {
        if (src == null) return null;
        int pw = parent != null ? parent.getWidth() : 0;
        int ph = parent != null ? parent.getHeight() : 0;
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (pw <= 0 || ph <= 0 || sw <= 0 || sh <= 0) return null;
        int[] sl = new int[2];
        int[] pl = new int[2];
        src.getLocationOnScreen(sl);
        if (parent != null) parent.getLocationOnScreen(pl);
        return new float[]{sl[0] - pl[0], sl[1] - pl[1], sw / (float) pw, sh / (float) ph};
    }

    /** 双指间距：点播/直播共用的双指放大手势。 */
    public static float pinchDistance(android.view.MotionEvent e) {
        if (e.getPointerCount() < 2) return 0f;
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    public static int dp(Context c, float v) {
        float d = sDensity;
        if (d <= 0f) {
            d = c.getResources().getDisplayMetrics().density;
            if (d <= 0f) d = 1f;
            sDensity = d;
        }
        return (int) (v * d);
    }

    public static int dp(View v, float val) { return dp(v.getContext(), val); }

    private static float sSysDensity = -1f, sSysScaledDensity = -1f;
    private static int sSysDensityDpi = -1;
    /**
     * 屏幕适配后的基准（不含用户字号档位）。只按本进程第一次 adaptScreen 时的窗口算一次，
     * 之后各 Activity 共用同一份：播放页/投屏页的窗口尺寸和主界面不同，若每次都重算，
     * 会把共享的 DisplayMetrics 改小，导致评论栏这类后建的文字突然变小（重启才恢复）。
     */
    private static float sBaseDensity = -1f, sBaseScaled = -1f;
    private static int sBaseDpi = -1;
    /** textPx() 的结果缓存：Ui.text 在列表滚动里调用很密，别每次都读偏好+算一遍。 */
    private static float sTextPx = -1f;

    /** 有触摸屏的机器（车机、平板、手机）走触摸交互；电视盒子/电视没有触摸屏，行为完全不变。 */
    private static int sTouch = -1;

    public static boolean hasTouch(android.content.Context c) {
        if (c == null) return false;
        // hasSystemFeature 在 4.4 上是一次 Binder 调用，卡片测量/绘制里调用极频繁，缓存一次
        int cached = sTouch;
        if (cached >= 0) return cached == 1;
        boolean touch = false;
        try {
            touch = c.getPackageManager().hasSystemFeature(
                    android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
        } catch (Throwable ignored) {
        }
        sTouch = touch ? 1 : 0;
        return touch;
    }

    /**
     * 低端机（老盒子/老平板/小内存车机）：堆上限 128MB 以下基本就是 512MB~1GB 内存的机子。
     * 这类机器上解码和网络本来就吃紧，预载和起播策略要收着来。
     */
    private static int sLowEnd = -1;

    public static boolean lowEnd() {
        int cached = sLowEnd;
        if (cached >= 0) return cached == 1;
        long heap;
        try {
            heap = Runtime.getRuntime().maxMemory();
        } catch (Throwable e) {
            heap = Long.MAX_VALUE;
        }
        boolean low = heap <= 128L * 1024L * 1024L;
        sLowEnd = low ? 1 : 0;
        return low;
    }

    /** 按 960×540dp 最小视口基准自适应缩放，避免 960×720 等小屏/高分屏下页面拥挤与裁切。 */
    public static void adaptScreen(android.app.Activity activity) {
        if (activity == null) return;
        sTextPx = -1f;   // 档位可能变了，字号缓存重建
        android.util.DisplayMetrics appDm = activity.getApplication().getResources().getDisplayMetrics();
        android.util.DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        if (sBaseScaled <= 0f) {
            sSysDensity = appDm.density;
            sSysScaledDensity = appDm.scaledDensity;
            sSysDensityDpi = appDm.densityDpi;
            int longSide = Math.max(dm.widthPixels, dm.heightPixels);
            int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
            float target = Math.min(longSide / 960f, shortSide / 540f);
            if (target > 0.4f && target < sSysDensity - 0.01f) {
                float fontScale = sSysDensity > 0f ? (sSysScaledDensity / sSysDensity) : 1f;
                fontScale = Math.max(0.85f, Math.min(1.15f, fontScale));
                sBaseDensity = target;
                // 只放大文字（scaledDensity），density 不动，卡片/控件尺寸与布局不受影响。
                sBaseScaled = target * fontScale;
                sBaseDpi = Math.max(120, Math.round(target * 160f));
            } else {
                sBaseDensity = sSysDensity;
                sBaseScaled = sSysScaledDensity;
                sBaseDpi = sSysDensityDpi;
            }
        }
        float useDensity = sBaseDensity;
        float useScaled = sBaseScaled * textScaleFactor();
        // 已经是这一档就别再写（每个 Activity 创建都会走到这里，省掉一次无意义的全局改写）
        if (dm.density == useDensity && dm.scaledDensity == useScaled
                && dm.densityDpi == sBaseDpi) return;
        dm.density = useDensity;
        dm.scaledDensity = useScaled;
        dm.densityDpi = sBaseDpi;
        appDm.density = useDensity;
        appDm.scaledDensity = useScaled;
        appDm.densityDpi = sBaseDpi;
    }

    public static String count(long n) {
        if (n >= 100000000L) return trim(n / 10000000L / 10.0) + "亿";
        if (n >= 10000L) return trim(n / 1000L / 10.0) + "万";
        return String.valueOf(n);
    }

    private static String trim(double v) {
        if (v == Math.floor(v)) return String.valueOf((long) v);
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    // ------------------------------------------------------------ 形状

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable roundStroke(Context c, int color, float radiusDp,
                                               int strokeColor, float strokeDp) {
        GradientDrawable d = round(c, color, radiusDp);
        d.setStroke(dp(c, strokeDp), strokeColor);
        return d;
    }

    public static GradientDrawable pill(Context c, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, 100));
        return d;
    }

    public static GradientDrawable scrimBottom(Context c) {
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xF20B0E11, 0xCC0B0E11, 0x400B0E11, 0x000B0E11});
    }

    // ------------------------------------------------------------ 文字

    /**
     * 全站字号的 px/sp 换算基准：进程内只由第一次 adaptScreen 定一次。
     * 字号不再走 TextView 的 SP 默认换算——那样会被任何一次 DisplayMetrics 变化带着漂
     * （切到投屏页/播放页再回来评论栏字变小，就是这么来的）。
     */
    public static float textPx() {
        float cached = sTextPx;
        if (cached > 0f) return cached;
        float base = sBaseScaled;
        if (base <= 0f) {
            try {
                base = android.content.res.Resources.getSystem().getDisplayMetrics().scaledDensity;
            } catch (Throwable e) {
                base = 2f;
            }
        }
        cached = base * textScaleFactor();
        sTextPx = cached;
        return cached;
    }

    /** 把设计稿里的 sp 值换成实际 px（四处直接 setTextSize 的地方也走这里，全站一个基准）。 */
    public static float pxSp(float sizeSp) {
        return sizeSp * textPx();
    }

    public static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s == null ? "" : s);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pxSp(sizeSp));
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.defaultFromStyle(bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(dp(c, 5), 1f);
        return t;
    }

    /** 旧接口：非粗体。 */
    public static TextView text(Context c, String s, int sizeSp, int color) {
        return text(c, s, (float) sizeSp, color, false);
    }

    /** 旧接口：粗体。 */
    public static TextView bold(Context c, String s, int sizeSp, int color) {
        return text(c, s, (float) sizeSp, color, true);
    }

    public static TextView ellipsis(Context c, String s, float sizeSp, int color, int maxLines) {
        TextView t = text(c, s, sizeSp, color, false);
        t.setMaxLines(maxLines);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    public static void icon(TextView view, int type, int color, int size) {
        IconDrawable drawable = new IconDrawable(type, color);
        int px = dp(view, size);
        drawable.setBounds(0, 0, px, px);
        view.setCompoundDrawables(drawable, null, null, null);
        view.setCompoundDrawablePadding(dp(view, 8));
    }

    /** 图标与文字使用同一前景色。 */
    private static final class ActionText extends TextView {
        boolean centerGroup;
        ActionText(Context context) { super(context); }
        @Override public void setTextColor(int color) { super.setTextColor(color); tintIcons(this, color); }
        @Override public void setCompoundDrawables(android.graphics.drawable.Drawable left,
                android.graphics.drawable.Drawable top, android.graphics.drawable.Drawable right,
                android.graphics.drawable.Drawable bottom) {
            super.setCompoundDrawables(left, top, right, bottom);
            tintIcons(this, getCurrentTextColor());
        }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            android.graphics.drawable.Drawable[] d = getCompoundDrawables();
            if (centerGroup && d[0] != null && getText() != null) {
                float textW = getPaint().measureText(getText().toString());
                float content = d[0].getIntrinsicWidth() + getCompoundDrawablePadding() + textW;
                float avail = getWidth() - getPaddingLeft() - getPaddingRight();
                float shift = Math.max(0, (avail - content) / 2f);
                if (shift > 0) {
                    canvas.save();
                    canvas.translate(shift, 0);
                    super.onDraw(canvas);
                    canvas.restore();
                    return;
                }
            }
            super.onDraw(canvas);
        }
    }

    public static void tintIcons(TextView view, int color) {
        for (android.graphics.drawable.Drawable drawable : view.getCompoundDrawables())
            if (drawable instanceof IconDrawable) ((IconDrawable) drawable).setColor(color);
    }

    /** 胶囊按钮的三种状态：聚焦=亮绿实底，选中=淡绿底，常态=淡白底。 */
    public static void buttonState(TextView view, boolean focused, boolean selected) {
        Context c = view.getContext();
        if (focused || view.getScaleX() != 1f) focus(view);
        view.setBackground(pill(c, focused ? FOCUS_FILL : selected ? TINT_PRIMARY : FILL_2));
        int foreground = focused ? ON_FOCUS : selected ? ACCENT_TEXT : TEXT;
        view.setTextColor(foreground);
        tintIcons(view, foreground);
        view.setTypeface(Typeface.defaultFromStyle(
                focused || selected ? Typeface.BOLD : Typeface.NORMAL));
    }

    /** 可选中块的统一画法：静止=淡底正文色；选中=品牌淡底+品牌粗体；聚焦=实心高亮+反色粗体。 */
    public static void tile(TextView v, boolean focused, boolean selected, float radiusDp) {
        Context c = v.getContext();
        v.setBackground(round(c, focused ? FOCUS_FILL : selected ? TINT_PRIMARY : FILL_2, radiusDp));
        v.setTextColor(focused ? ON_FOCUS : selected ? ACCENT_TEXT : TEXT);
        v.setTypeface(Typeface.defaultFromStyle(
                focused || selected ? Typeface.BOLD : Typeface.NORMAL));
        tintIcons(v, v.getCurrentTextColor());
    }

    public static TextView action(Context c, String label, int type, boolean primary) {
        TextView view = new ActionText(c);
        view.setText(label);
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pxSp(14));
        view.setIncludeFontPadding(false);
        view.setTypeface(Typeface.defaultFromStyle(Typeface.NORMAL));
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER);
        view.setFocusable(true);
        view.setMinHeight(dp(c, 44));
        padding(view, 20, 0, 20, 0);
        if (type >= 0) icon(view, type, TEXT, 18);
        else view.setCompoundDrawables(null, null, null, null);
        buttonState(view, false, false);
        view.setOnFocusChangeListener((v, has) -> buttonState(view, has, false));
        return view;
    }

    // ------------------------------------------------------------ 聚焦状态

    public static void focus(View v) {
        v.animate().cancel();
        v.setScaleX(1f);
        v.setScaleY(1f);
        com.android.douyin.tv.compat.Compat.translationZ(v, 0f);
    }

    public static void enter(View v, float dxDp, float dyDp, long ms) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationX(dp(v.getContext(), (int) dxDp));
        v.setTranslationY(dp(v.getContext(), (int) dyDp));
        v.animate().alpha(1f).translationX(0).translationY(0).setDuration(ms)
                .setInterpolator(ease()).start();
    }

    /** 标准缓出曲线（Material emphasized decelerate），所有位移/淡入动画共用。 */
    public static android.animation.TimeInterpolator ease() {
        return new android.view.animation.DecelerateInterpolator();
    }

    /** 平滑淡出后隐藏，结束时恢复不透明度，方便下次直接显示。 */
    public static void fadeOut(final View v, long ms) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        v.animate().cancel();
        v.animate().alpha(0f).setDuration(ms).setInterpolator(ease()).withEndAction(() -> {
            v.setVisibility(View.GONE);
            v.setAlpha(1f);
        }).start();
    }

    /** 白底圆角品牌图标（充足留白，深浅主题下均保持白底质感）。 */
    /** 登录页左上角品牌位：直接用软件自己的应用图标，不再套白底方块。 */
    public static android.widget.ImageView brandIcon(Context c) {
        android.widget.ImageView mark = new android.widget.ImageView(c);
        mark.setImageResource(com.android.douyin.tv.R.mipmap.ic_launcher);
        mark.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        return mark;
    }

    /** 「抖音TV」字标：TV 两个字使用标志绿强调。 */
    public static TextView wordmark(Context c, float sizeSp) {
        android.text.SpannableString word = new android.text.SpannableString("抖音TV");
        word.setSpan(new android.text.style.ForegroundColorSpan(ACCENT_TEXT), 2, 4, 0);
        TextView t = text(c, "", sizeSp, TEXT, true);
        t.setText(word);
        t.setSingleLine(true);
        t.setLineSpacing(0, 1f);
        return t;
    }

    /** 骨架屏呼吸动画：挂到窗口时开始，移除时停止，不占用后台资源。 */
    public static <T extends View> T pulse(final T v) {
        final android.animation.ObjectAnimator anim = android.animation.ObjectAnimator.ofFloat(v, "alpha", 1f, .45f);
        anim.setDuration(820);
        anim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        anim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        anim.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { if (!anim.isStarted()) anim.start(); }
            @Override public void onViewDetachedFromWindow(View view) { anim.cancel(); view.setAlpha(1f); }
        });
        return v;
    }

    public static void popIn(View v) {
        v.setAlpha(0f);
        v.setScaleX(.94f);
        v.setScaleY(.94f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200)
                .setInterpolator(ease()).start();
    }

    private static final class NoticeText extends TextView {
        Runnable hideTask;
        NoticeText(Context c) { super(c); }
    }

    /** 顶部轻提示：深色半透明胶囊，顶部居中滑入，2.2 秒后自动滑出，同容器内复用单实例不堆叠。 */
    public static void notice(final android.widget.FrameLayout host, String message) {
        if (host == null || message == null || message.isEmpty()) return;
        final Context c = host.getContext();
        NoticeText view = null;
        for (int i = 0; i < host.getChildCount(); i++) {
            View child = host.getChildAt(i);
            if (child instanceof NoticeText) {
                view = (NoticeText) child;
                break;
            }
        }
        if (view == null) {
            view = new NoticeText(c);
            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pxSp(16));
            view.setTextColor(0xFFFFFFFF);
            view.setIncludeFontPadding(false);
            view.setGravity(Gravity.CENTER);
            view.setBackground(round(c, 0xEB1C1C1F, 24));
            padding(view, 24, 13, 24, 13);
            view.setMaxWidth(dp(c, 720));
            view.setVisibility(View.GONE);
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(c, 76);
            host.addView(view, lp);
        }
        final NoticeText target = view;
        if (target.hideTask != null) target.removeCallbacks(target.hideTask);
        target.animate().cancel();
        target.setText(message);
        host.bringChildToFront(target);
        if (target.getVisibility() != View.VISIBLE) {
            target.setAlpha(0f);
            target.setTranslationY(dp(c, 8));
            target.setVisibility(View.VISIBLE);
        }
        target.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(ease()).start();
        target.hideTask = () -> target.animate().alpha(0f).translationY(dp(c, 8)).setDuration(220)
                .setInterpolator(ease()).withEndAction(() -> target.setVisibility(View.GONE)).start();
        target.postDelayed(target.hideTask, 2200);
    }

    /** 返回键完整消费（含长按重复），避免弹窗被同一次按键关两次。 */
    public static void closeOnBack(android.app.Dialog dialog) {
        final boolean[] pressed = {false};
        final long openedAt = android.os.SystemClock.uptimeMillis();
        dialog.setOnKeyListener((d, key, event) -> {
            if (key != android.view.KeyEvent.KEYCODE_BACK
                    && key != android.view.KeyEvent.KEYCODE_ESCAPE
                    && key != android.view.KeyEvent.KEYCODE_BUTTON_B) return false;
            if (event.getDownTime() < openedAt) return true;
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
                pressed[0] = true;
            if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                boolean close = pressed[0] && !event.isCanceled();
                pressed[0] = false;
                if (close) dialog.dismiss();
            }
            return true;
        });
    }

    // ------------------------------------------------------------ 常用容器

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBaselineAligned(false);
        return l;
    }

    public static View spacer(Context c) { return new View(c); }

    public static View spacer(Context c, int height) {
        View v = new View(c);
        v.setLayoutParams(new ViewGroup.LayoutParams(1, height));
        return v;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams lpm(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    public static LinearLayout.LayoutParams margin(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static void padding(View v, float l, float t, float r, float b) {
        v.setPadding(dp(v, l), dp(v, t), dp(v, r), dp(v, b));
    }

    public static void margin(View v, float l, float t, float r, float b) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) p;
            m.setMargins(dp(v, l), dp(v, t), dp(v, r), dp(v, b));
            v.setLayoutParams(m);
        }
    }

    public static void show(View v) { if (v != null) v.setVisibility(View.VISIBLE); }

    /** 压在画面上的主文字投影（标题）：2dp 模糊、下移 1dp、纯黑八成。 */
    public static void shadowText(TextView v) {
        if (v != null) v.setShadowLayer(dp(v, 2), 0, dp(v, 1), 0x80000000);
    }

    /** 压在画面上的副文字投影（作者、时间、统计）：比主文字淡一点，避免糊成一片。 */
    public static void shadowMeta(TextView v) {
        if (v != null) v.setShadowLayer(dp(v, 2), 0, dp(v, 1), 0x77000000);
    }

    /** 供旧代码调用：窗口底色（深色）。 */
    public static int bg(Context c) { return BG; }
    public static int text(Context c) { return TEXT; }
    public static int sub(Context c) { return TEXT_3; }

    /**
     * 轻量纯图标按钮（无外圈、无胶囊、无下划线）：图标居中 + 下方 2 字小标题；
     * 选中/聚焦时以主题色 + 缩放标出；喜欢按钮仅在「已喜欢」时呈现红色实心。
     */
    public static final class IconButton extends LinearLayout {
        private final android.widget.FrameLayout iconBadge;
        private final IconView icon;
        private final TextView label;
        private final boolean overlay;
        private final boolean likeStyle;
        private com.android.douyin.tv.ui.widget.RoundFrame avatarBox;
        private android.widget.ImageView avatarView;
        private boolean active;
        /** 点亮时用的颜色：0 表示默认（点赞红）；收藏传金星色。 */
        private int activeColor;
        private int focusColorOverride;

        public IconButton(Context c, int iconType, String text, String description,
                          boolean overlay, boolean likeStyle) {
            super(c);
            this.overlay = overlay;
            this.likeStyle = likeStyle;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setFocusable(true);
            setClickable(true);
            setClipChildren(false);
            setClipToPadding(false);
            com.android.douyin.tv.compat.Compat.noFocusHighlight(this);
            setContentDescription(description);
            setMinimumWidth(dp(c, overlay ? 54 : 42));
            setBackground(null);

            int iconDp = overlay ? (hasTouch(c) ? 33 : 23) : 20;
            icon = new IconView(c, iconType, iconDp);
            if (overlay && hasTouch(c)) {
                // 触屏版：图标自带一点点投影（和文字阴影同观感），底盘尺寸不变
                icon.setSoftShadow(0x99000000, 0f, 1f);
            }
            if (overlay) {
                iconBadge = new android.widget.FrameLayout(c);
                // 按钮底盘：触摸版收到 40dp 让整列更紧凑，电视版保持 44dp
                int badgePx = dp(c, hasTouch(c) ? 40 : 44);
                android.widget.FrameLayout.LayoutParams iconLp =
                        new android.widget.FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.CENTER);
                iconBadge.addView(icon, iconLp);
                // 作者位可以换成创作者头像：圆形裁切，盖在图标上面（尺寸与底盘同源）
                avatarBox = new com.android.douyin.tv.ui.widget.RoundFrame(c, -1f);
                avatarView = new android.widget.ImageView(c);
                avatarView.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                avatarBox.addView(avatarView, new android.widget.FrameLayout.LayoutParams(-1, -1));
                iconBadge.addView(avatarBox, new android.widget.FrameLayout.LayoutParams(
                        badgePx, badgePx, Gravity.CENTER));
                avatarBox.setVisibility(GONE);
                addView(iconBadge, lp(badgePx, badgePx));
            } else {
                iconBadge = null;
                addView(icon, lp(dp(c, iconDp), dp(c, iconDp)));
            }

            label = Ui.text(c, text == null ? "" : text, overlay ? 11.5f : 11, 0xE6FFFFFF, false);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            label.setIncludeFontPadding(false);
            if (overlay) {
                label.setShadowLayer(dp(c, 4), 0, dp(c, 1), 0xCC000000);
            }
            LayoutParams lpLabel = lp(-2, -2);
            lpLabel.topMargin = dp(c, 3);
            addView(label, lpLabel);

            setOnFocusChangeListener((v, has) -> repaint());
            repaint();
        }

        public void setLabelText(String text) {
            label.setText(text == null ? "" : text);
            repaint();
        }

        /** 只留图标：把下面那行文字收掉，按钮不会再被文字撑高（触摸版右侧栏用）。 */
        public void hideLabel() {
            label.setVisibility(GONE);
        }

        /** 用创作者头像替换图标；url 为空则退回默认图标。 */
        public void setAvatarUrl(String url) {
            if (avatarBox == null || avatarView == null) return;
            boolean has = url != null && !url.isEmpty();
            avatarBox.setVisibility(has ? VISIBLE : GONE);
            icon.setVisibility(has ? GONE : VISIBLE);
            if (has) {
                com.android.douyin.tv.util.Images.load(url, avatarView, dp(getContext(), 44), 0);
            }
            repaint();
        }

        public void setActive(boolean value) {
            active = value;
            if (likeStyle) icon.setFilled(value);
            repaint();
        }

        public void setFocusColor(int color) {
            focusColorOverride = color;
            repaint();
        }

        /** 点亮色（收藏用金色）：不调就是点赞那套红色。 */
        public void setActiveColor(int color) {
            activeColor = color;
            repaint();
        }

        public void repaint() {
            Context c = getContext();
            boolean focused = hasFocus();
            setBackground(null);
            com.android.douyin.tv.compat.Compat.translationZ(this, 0f);

            boolean hasText = label.getText() != null && label.getText().length() > 0;
            label.setVisibility(hasText ? VISIBLE : GONE);

            if (overlay && iconBadge != null) {
                int hotColor = activeColor != 0 ? activeColor : VIDEO_ACCENT;
                int hotText = activeColor != 0 ? activeColor : 0xFFFF5C77;
                padding(this, 4, 2, 4, 2);
                boolean touchRail = hasTouch(c);
                float scale = focused ? (touchRail ? 1.14f : 1.08f) : 1f;
                animate().cancel();
                animate().scaleX(scale).scaleY(scale).setDuration(120).setInterpolator(ease()).start();

                if (avatarBox != null && avatarBox.getVisibility() == VISIBLE) {
                    // 头像态：不加底色胶囊，只描一圈白边（常驻，和下面按钮的圆环一致）
                    iconBadge.setBackground(null);
                    avatarBox.setRing(true, focused ? 0xFFFFFFFF : 0x55FFFFFF, focused ? 2f : 1f);
                    return;
                }

                if (touchRail) {
                    // 触屏版：按钮不要底盘，只留更大的图标 + 数字，靠放大和纯白表示焦点
                    iconBadge.setBackground(null);
                    boolean hot = likeStyle && active;
                    icon.setColor(hot ? hotColor : (focused ? 0xFFFFFFFF : 0xF0FFFFFF));
                    label.setTextColor(hot ? hotText : (focused ? 0xFFFFFFFF : 0xE6FFFFFF));
                    label.setTypeface(Typeface.defaultFromStyle(
                            (focused || hot) ? Typeface.BOLD : Typeface.NORMAL));
                    return;
                }

                if (likeStyle && active) {
                    if (focused) {
                        iconBadge.setBackground(pill(c, hotColor));
                        icon.setColor(0xFFFFFFFF);
                        label.setTextColor(hotText);
                    } else {
                        iconBadge.setBackground(roundStroke(c,
                                (hotColor & 0xFFFFFF) | 0x66000000, 22,
                                (hotColor & 0xFFFFFF) | 0x99000000, 1));
                        icon.setColor(hotColor);
                        label.setTextColor(hotText);
                    }
                    label.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                    return;
                }

                int accent = focusColorOverride != 0 ? focusColorOverride : 0xFFFFFFFF;
                if (focused) {
                    iconBadge.setBackground(pill(c, accent));
                    icon.setColor(0xFF000000);
                    label.setTextColor(accent);
                    label.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                } else if (active && !likeStyle) {
                    iconBadge.setBackground(roundStroke(c, 0x401B2913, 22, 0x80FFFFFF, 1));
                    icon.setColor(accent);
                    label.setTextColor(accent);
                    label.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                } else {
                    iconBadge.setBackground(roundStroke(c, 0x730E1211, 22, 0x33FFFFFF, 1));
                    icon.setColor(0xF5FFFFFF);
                    label.setTextColor(0xEBFFFFFF);
                    label.setTypeface(Typeface.defaultFromStyle(Typeface.NORMAL));
                }
                return;
            }

            float scale = focused ? 1.12f : 1f;
            animate().cancel();
            setScaleX(scale);
            setScaleY(scale);
            padding(this, 6, 3, 6, 3);

            if (likeStyle && active) {
                int red = VIDEO_ACCENT;
                icon.setColor(red);
                label.setTextColor(red);
                label.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                return;
            }

            int accent = focusColorOverride != 0 ? focusColorOverride : ACCENT_TEXT;
            int iconColor = focused ? accent
                    : (active && !likeStyle) ? accent : TEXT_2;
            int textColor = focused ? accent
                    : (active && !likeStyle) ? accent : TEXT_3;
            icon.setColor(iconColor);
            label.setTextColor(textColor);
            label.setTypeface(Typeface.defaultFromStyle(focused ? Typeface.BOLD : Typeface.NORMAL));
        }
    }

    public static IconButton iconAction(Context c, int icon, String label, String description,
                                        boolean overlay, boolean likeStyle, Runnable onClick) {
        IconButton btn = new IconButton(c, icon, label, description, overlay, likeStyle);
        btn.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return btn;
    }

    // ------------------------------------------------------------ 骨架屏

    public static View skeletonBlock(Context c, int widthDp, int heightDp, float radiusDp) {
        View v = new View(c);
        v.setBackground(round(c, SKELETON, radiusDp));
        v.setLayoutParams(lp(widthDp < 0 ? widthDp : dp(c, widthDp), dp(c, heightDp)));
        return v;
    }

    public static LinearLayout skeletonGrid(Context c, int cols, int rows) {
        return pulse(new SkeletonGrid(c, cols, rows));
    }

    private static final class SkeletonGrid extends LinearLayout {
        private final int fallbackCols;
        private final int rows;
        private int builtWidth = -1;

        SkeletonGrid(Context c, int fallbackCols, int rows) {
            super(c);
            this.fallbackCols = Math.max(1, fallbackCols);
            this.rows = Math.max(1, rows);
            setOrientation(VERTICAL);
            setClipChildren(false);
            setClipToPadding(false);
            rebuild(fallbackCols, cardWidthDp(), cardHeightDp(), dp(c, 16), dp(c, 22));
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && w != builtWidth) {
                builtWidth = w;
                post(() -> {
                    if (!isAttachedToWindow()) return;
                    com.android.douyin.tv.ui.widget.CardGrid.Metrics m =
                            com.android.douyin.tv.ui.widget.CardGrid.measureMetrics(getContext(), builtWidth);
                    rebuild(m.cols, m.cardW, m.cardH, m.colGap, m.rowGap);
                });
            }
        }

        private void rebuild(int cols, int cardWDp, int cardHDp, int colGapPx, int rowGapPx) {
            Context c = getContext();
            removeAllViews();
            int outerW = dp(c, cardWDp + 4);
            int w = dp(c, cardWDp);
            int h = dp(c, cardHDp);
            int titleW = Math.max(dp(c, 48), Math.round(w * 0.78f));
            int titleH = dp(c, 13);
            int topPad = dp(c, 2);
            int sidePad = dp(c, 2);
            for (int r = 0; r < rows; r++) {
                LinearLayout line = row(c);
                line.setBaselineAligned(false);
                for (int i = 0; i < cols; i++) {
                    LinearLayout card = column(c);
                    card.setPadding(sidePad, topPad, sidePad, 0);
                    View poster = new View(c);
                    poster.setBackground(round(c, SKELETON, 12));
                    card.addView(poster, lp(w, h));
                    View title = new View(c);
                    title.setBackground(round(c, SKELETON, 6));
                    card.addView(title, margin(titleW, titleH, 0, dp(c, 10), 0, dp(c, 3)));
                    line.addView(card, margin(outerW, -2, i == 0 ? 0 : colGapPx, 0, 0, 0));
                }
                addView(line, margin(-1, -2, 0, 0, 0, rowGapPx));
            }
        }
    }

    public static LinearLayout skeletonProfileHeader(Context c) {
        LinearLayout card = row(c);
        card.setBackground(roundStroke(c, SURFACE, 20, SEPARATOR, 1));
        padding(card, 26, 20, 26, 20);
        View avatar = new View(c);
        avatar.setBackground(pill(c, SKELETON));
        card.addView(avatar, lp(dp(c, 74), dp(c, 74)));
        LinearLayout info = column(c);
        padding(info, 20, 0, 16, 0);
        info.addView(skeletonBlock(c, 130, 20, 8));
        info.addView(skeletonBlock(c, 190, 12, 6), margin(dp(c, 190), dp(c, 12), 0, dp(c, 10), 0, 0));
        card.addView(info, lp(0, -2, 1f));
        for (int i = 0; i < 3; i++) {
            LinearLayout stat = column(c);
            stat.setGravity(Gravity.CENTER_HORIZONTAL);
            stat.addView(skeletonBlock(c, 34, 18, 6));
            stat.addView(skeletonBlock(c, 28, 10, 5), margin(dp(c, 28), dp(c, 10), 0, dp(c, 6), 0, 0));
            card.addView(stat, margin(-2, -2, dp(c, 12), 0, dp(c, 12), 0));
        }
        return pulse(card);
    }
}
