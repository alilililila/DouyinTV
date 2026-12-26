package com.android.douyin.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import com.android.douyin.tv.App;
import com.android.douyin.tv.util.DouyinEmoji;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Comment danmaku layer. Comments come from the video comment API and roll right-to-left
 * in the upper area, with configurable speed, size, and opacity controls.
 */
public class DanmakuView extends View {
    public static final float[] SPEEDS = {0.7f, 1f, 1.4f};
    public static final String[] SPEED_LABELS = {"慢", "标准", "快"};
    public static final int[] SIZES = {13, 17, 21, 26, 32};
    public static final String[] SIZE_LABELS = {"最小", "小", "中", "大", "最大"};
    public static final int[] ALPHAS = {10, 20, 30, 40, 50, 60, 70, 80, 90, 100};
    public static final String[] ALPHA_LABELS = {"10%", "20%", "30%", "40%", "50%",
            "60%", "70%", "80%", "90%", "100%"};

    private static final class Item {
        String text;
        float x;
        float width;
        int lane;
        boolean mine;
        /** 预渲染好的一行（描边+填充画在一起），屏上每帧只贴图。 */
        android.graphics.Bitmap bmp;
        int pad;
    }

    private final List<Item> items = new ArrayList<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
    private long lastFrame;
    private boolean paused;
    private int topInsetPx;
    private float cachedLineHeight;
    private float cachedPxPerMs;
    private int cachedWidth;
    /** 临时倍速（长按/按下 2×）时弹幕跟着加速，1 = 正常。 */
    private float speedBoost = 1f;
    private boolean emojiOn;

    public DanmakuView(Context c) {
        this(c, null);
    }

    public DanmakuView(Context c, AttributeSet attrs) {
        super(c, attrs);
        setWillNotDraw(false);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(0xCC000000);
        fill.setColor(0xFFFFFFFF);
        setClickable(false);
        setFocusable(false);
        applySettings();
    }

    private static com.android.douyin.tv.util.Store store() {
        return App.get().store();
    }

    public void applySettings() {
        boolean emoji = store().danmakuEmoji();
        float px = Ui.dp(getContext(), SIZES[sizeIndex()]);
        // 表情开关或字号变了，已经预渲染的旧图作废，清掉重来
        if (emoji != emojiOn || px != fill.getTextSize()) {
            emojiOn = emoji;
            clear();
        }
        fill.setTextSize(px);
        stroke.setTextSize(px);
        stroke.setStrokeWidth(Math.max(2f, px / 9f));
        fill.setFakeBoldText(true);
        fill.getFontMetrics(fontMetrics);
        cachedLineHeight = px * 1.5f;
        cachedPxPerMs = pxPerMs(cachedWidth);
        setAlpha(ALPHAS[alphaIndex()] / 100f);
        setVisibility(enabled() ? VISIBLE : GONE);
        if (!enabled()) clear();
        invalidate();
    }

    public static boolean enabled() { return store().danmakuOn(); }
    public static int speedIndex() { return clamp(store().danmakuSpeed(), SPEEDS.length); }
    public static int sizeIndex() { return clamp(store().danmakuSize(), SIZES.length); }
    public static int alphaIndex() { return clamp(store().danmakuAlpha(), ALPHAS.length); }

    private static int clamp(int v, int n) {
        return Math.max(0, Math.min(n - 1, v));
    }

    public void clear() {
        for (Item it : items) release(it);
        items.clear();
        lastFrame = 0;
        invalidate();
    }

    private static void release(Item it) {
        if (it.bmp != null) {
            it.bmp.recycle();
            it.bmp = null;
        }
    }

    public void setSpeedBoost(float value) {
        float v = value <= 0f ? 1f : value;
        if (v == speedBoost) return;
        speedBoost = v;
        cachedPxPerMs = pxPerMs(cachedWidth);
        invalidate();
    }

    /** 弹幕速度（px/ms）：宽度 + 一个出屏余量，跑完约 8.8 秒，再乘设置档位和长按倍速。 */
    private float pxPerMs(int w) {
        if (w <= 0) return 0f;
        return (w + Ui.dp(getContext(), 180)) / 8800f * SPEEDS[speedIndex()] * speedBoost;
    }

    public void setPaused(boolean value) {
        paused = value;
        lastFrame = 0;
        if (!paused) postInvalidateOnAnimation();
    }

    public int active() {
        return items.size();
    }

    private float lineHeight() {
        return cachedLineHeight > 0 ? cachedLineHeight : fill.getTextSize() * 1.5f;
    }

    /**
     * 清理 [表情] 和换行、合并空白；开启弹幕表情时把已收录的 [表情] 转成 Emoji。
     * 原来是三次 replaceAll，每条弹幕都要现编正则，一条一条来的时候是纯浪费，这里手写一遍扫完。
     */
    private String clean(String s) {
        int n = s.length();
        StringBuilder sb = new StringBuilder(n);
        boolean lastSpace = false;
        for (int i = 0; i < n; i++) {
            char ch = s.charAt(i);
            if (ch == '[') {
                int end = s.indexOf(']', i + 1);
                int len = end - i - 1;
                if (end > 0 && len >= 1 && len <= 7) {   // [表情]：1~7 个字符
                    if (emojiOn) {
                        String emoji = DouyinEmoji.get(s.substring(i + 1, end));
                        if (emoji != null) sb.append(emoji);
                    }
                    i = end;
                    continue;
                }
            }
            if (ch == '\r' || ch == '\n' || ch == '\t') ch = ' ';
            if (ch == ' ') {
                if (lastSpace) continue;
                lastSpace = true;
            } else {
                lastSpace = false;
            }
            sb.append(ch);
        }
        int from = 0, to = sb.length();
        while (from < to && sb.charAt(from) == ' ') from++;
        while (to > from && sb.charAt(to - 1) == ' ') to--;
        return sb.substring(from, to);
    }

    /** Pushes the lanes below the top bar so comments never cover the tabs. */
    public void setTopInsetPx(int px) {
        topInsetPx = px;
        invalidate();
    }

    private int lanes() {
        int usable = Math.max(0, getHeight() - topInsetPx);
        return Math.min(5, Math.max(1, (int) (usable * 0.40f / lineHeight())));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cachedWidth = w;
        cachedPxPerMs = pxPerMs(w);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        for (Item it : items) release(it);
        items.clear();
        lastFrame = 0;
    }

    /**
     * 把一条弹幕先画进 Bitmap：描边文字每帧现画要现光栅化字形，老电视上几十条就掉帧，
     * 预渲染之后屏幕上只剩平移贴图。
     */
    private void render(Item it) {
        int pad = (int) Math.ceil(stroke.getStrokeWidth()) + 1;
        int bw = (int) Math.ceil(it.width) + pad * 2;
        int bh = (int) Math.ceil(fontMetrics.descent - fontMetrics.ascent) + pad * 2;
        if (bw <= 0 || bh <= 0) return;
        try {
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bmp);
            float base = pad - fontMetrics.ascent;
            cv.drawText(it.text, pad, base, stroke);
            if (it.mine) fill.setColor(0xFF7CF29C);
            cv.drawText(it.text, pad, base, fill);
            fill.setColor(0xFFFFFFFF);
            it.bmp = bmp;
            it.pad = pad;
        } catch (Throwable ignored) {
        }
    }

    /** Adds one line; dropped when every lane is still busy (better sparse than crowded). */
    public boolean add(String text, boolean mine) {
        if (!enabled() || getWidth() <= 0 || text == null) return false;
        String t = clean(text);
        if (t.isEmpty()) return false;
        if (t.length() > 32) t = t.substring(0, 31) + "…";
        float w = fill.measureText(t);
        int lanes = lanes();
        int w0 = getWidth();
        float[] tail = new float[lanes];
        for (Item it : items) if (it.lane < lanes) tail[it.lane] = Math.max(tail[it.lane], it.x + it.width);
        float gap = Ui.dp(getContext(), 40);
        int chosen = -1;
        float bestTail = Float.MAX_VALUE;
        for (int lane = 0; lane < lanes; lane++) {
            if (tail[lane] + gap < w0 && tail[lane] < bestTail) {
                bestTail = tail[lane];
                chosen = lane;
            }
        }
        if (chosen < 0) return false;
        Item it = new Item();
        it.text = t;
        it.width = w;
        it.x = w0;
        it.lane = chosen;
        it.mine = mine;
        render(it);
        items.add(it);
        lastFrame = 0;
        postInvalidateOnAnimation();
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (items.isEmpty() || getVisibility() != VISIBLE) { lastFrame = 0; return; }
        long now = android.os.SystemClock.uptimeMillis();
        float dt = lastFrame == 0 || paused ? 0 : Math.min(64, now - lastFrame);
        lastFrame = now;
        float pxPerMs = cachedPxPerMs > 0 ? cachedPxPerMs
                : (getWidth() + Ui.dp(getContext(), 180)) / 8800f * SPEEDS[speedIndex()] * speedBoost;
        float line = lineHeight();
        float top = topInsetPx;
        float ascent = fontMetrics.ascent;
        float textOffset = (line - (fontMetrics.descent - ascent)) / 2 - ascent;
        for (Iterator<Item> i = items.iterator(); i.hasNext(); ) {
            Item it = i.next();
            it.x -= dt * pxPerMs;
            if (it.x + it.width < 0) {
                release(it);
                i.remove();
                continue;
            }
            float y = top + it.lane * line + textOffset;
            if (it.bmp != null) {
                canvas.drawBitmap(it.bmp, it.x - it.pad, y - it.pad + ascent, null);
            } else {
                canvas.drawText(it.text, it.x, y, fill);
            }
        }
        if (!items.isEmpty() && !paused && isShown()) {
            // 只重画弹幕占的那几条道，不带着整屏一起刷
            int bottom = (int) (top + lanes() * line) + 2;
            postInvalidateDelayed(Ui.lowEnd() ? 40 : 32, 0,
                    Math.max(0, (int) top), getWidth(), Math.min(getHeight(), bottom));
        }
    }
}
