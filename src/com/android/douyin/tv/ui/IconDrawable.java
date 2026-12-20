package com.android.douyin.tv.ui;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/**
 * 统一的 24 网格矢量图标。
 *
 * 规则：内容落在 3–21 的安全框内；描边 1.8、圆头圆角；
 * 实心图标（播放/暂停/上下集/星）用 CornerPathEffect 做圆角，避免尖角；
 * 每个图标是一条连续的轮廓或几条完整笔画，不再有断开的拼接段。
 */
public final class IconDrawable extends Drawable {
    private static final float STROKE = 1.8f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final CornerPathEffect soft = new CornerPathEffect(1.6f);
    private final CornerPathEffect softer = new CornerPathEffect(1.1f);
    private int type, color;
    private boolean filled;
    private float strokeWidth = STROKE;

    public IconDrawable(int type, int color) { this.type = type; this.color = color; }
    public void setColor(int value) { color = value; invalidateSelf(); }
    public void setType(int value) { type = value; invalidateSelf(); }
    public void setFilled(boolean value) { filled = value; invalidateSelf(); }
    public void setStrokeWidth(float value) { strokeWidth = value; invalidateSelf(); }

    private void stroke() { paint.setStyle(Paint.Style.STROKE); paint.setPathEffect(null); }
    private void fill(CornerPathEffect round) { paint.setStyle(Paint.Style.FILL); paint.setPathEffect(round); }
    private void flush(Canvas c) { c.drawPath(path, paint); path.reset(); }

    /** 快进快退专用：弧线 + 实心三角箭头（尖端沿转动方向，底边骑在弧线上），小尺寸下也清楚。 */
    private void arcArrowAt(Canvas c, float cx, float cy, float r, float start, float sweep, float size) {
        path.addArc(new RectF(cx - r, cy - r, cx + r, cy + r), start, sweep);
        flush(c);
        double end = Math.toRadians(start + sweep);
        float ex = cx + r * (float) Math.cos(end), ey = cy + r * (float) Math.sin(end);
        double fwd = end + (sweep > 0 ? Math.PI / 2 : -Math.PI / 2);
        float fx = (float) Math.cos(fwd), fy = (float) Math.sin(fwd), nx = -fy, ny = fx;
        path.moveTo(ex + fx * size, ey + fy * size);
        path.lineTo(ex - fx * size * .35f + nx * size, ey - fy * size * .35f + ny * size);
        path.lineTo(ex - fx * size * .35f - nx * size, ey - fy * size * .35f - ny * size);
        path.close();
        fill(new CornerPathEffect(.8f)); c.drawPath(path, paint); path.reset(); stroke();
    }

    /** 圆弧 + 顺着弧走向的箭头（刷新、快进快退共用）。 */
    private void arcArrow(Canvas c, float cx, float cy, float r, float start, float sweep) {
        path.addArc(new RectF(cx - r, cy - r, cx + r, cy + r), start, sweep);
        double end = Math.toRadians(start + sweep);
        float ex = cx + r * (float) Math.cos(end), ey = cy + r * (float) Math.sin(end);
        double dir = end + (sweep > 0 ? Math.PI / 2 : -Math.PI / 2);
        float wing = 3.6f;
        for (double off : new double[]{Math.toRadians(150), Math.toRadians(-150)}) {
            path.moveTo(ex, ey);
            path.lineTo(ex + wing * (float) Math.cos(dir + off), ey + wing * (float) Math.sin(dir + off));
        }
        flush(c);
    }

    @Override public void draw(Canvas canvas) {
        int save = canvas.save();
        Rect b = getBounds();
        float size = Math.min(b.width(), b.height());
        canvas.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f);
        canvas.scale(size / 24f, size / 24f);
        float[] off = optical(type);
        canvas.translate(off[0], off[1]);
        paint.setColor(color);
        paint.setStrokeWidth(strokeWidth);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        stroke();
        path.reset();
        // 侧栏这几枚换成抖音官方 SVG 形状
        if (OfficialIcons.has(type)) {
            OfficialIcons.draw(canvas, paint, type, color, filled);
            canvas.restoreToCount(save);
            return;
        }
        switch (type) {
            case IconView.HOME:
                path.moveTo(3.5f, 10.4f); path.lineTo(12, 3.6f); path.lineTo(20.5f, 10.4f);
                path.lineTo(20.5f, 18.6f); path.quadTo(20.5f, 20.5f, 18.6f, 20.5f);
                path.lineTo(14.6f, 20.5f); path.lineTo(14.6f, 15f); path.quadTo(14.6f, 14.2f, 13.8f, 14.2f);
                path.lineTo(10.2f, 14.2f); path.quadTo(9.4f, 14.2f, 9.4f, 15f); path.lineTo(9.4f, 20.5f);
                path.lineTo(5.4f, 20.5f); path.quadTo(3.5f, 20.5f, 3.5f, 18.6f); path.close();
                if (filled) fill(null);
                break;
            case IconView.SEARCH:
                path.addCircle(10.8f, 10.8f, 6.8f, Path.Direction.CW);
                path.moveTo(15.9f, 15.9f); path.lineTo(20.5f, 20.5f); break;
            case IconView.FILTER:
                for (int r = 0; r < 2; r++) for (int col = 0; col < 2; col++)
                    path.addRoundRect(new RectF(3.5f + col * 10, 3.5f + r * 10, 10.5f + col * 10, 10.5f + r * 10), 2.2f, 2.2f, Path.Direction.CW);
                break;
            case IconView.EPISODES:
                for (int r = 0; r < 3; r++) { float y = 6.5f + r * 5.5f; path.moveTo(9, y); path.lineTo(20.5f, y); }
                flush(canvas); fill(null);
                for (int r = 0; r < 3; r++) path.addCircle(4.8f, 6.5f + r * 5.5f, 1.3f, Path.Direction.CW);
                break;
            case IconView.HISTORY:
                path.addCircle(12, 12, 8.8f, Path.Direction.CW);
                path.moveTo(12, 7.4f); path.lineTo(12, 12); path.lineTo(15.2f, 14); break;
            case IconView.SLIDERS:
            case IconView.SETTING:
                // 更多/设置：三点横向铺开，半径按侧栏图标的视觉重量定（官方那枚在 32dp 下偏小）
                fill(null);
                path.addCircle(6.1f, 12, 1.85f, Path.Direction.CW);
                path.addCircle(12, 12, 1.85f, Path.Direction.CW);
                path.addCircle(17.9f, 12, 1.85f, Path.Direction.CW);
                break;
            case IconView.USER:
                path.addCircle(12, 8.2f, 3.9f, Path.Direction.CW);
                path.moveTo(4.6f, 20.4f); path.cubicTo(4.6f, 16.4f, 7.9f, 13.8f, 12, 13.8f); path.cubicTo(16.1f, 13.8f, 19.4f, 16.4f, 19.4f, 20.4f); break;
            case IconView.PHONE:
                path.addRoundRect(new RectF(6.4f, 2.8f, 17.6f, 21.2f), 3, 3, Path.Direction.CW);
                path.moveTo(10.6f, 18.2f); path.lineTo(13.4f, 18.2f); break;
            case IconView.REFRESH:
                // 侧栏和官方实心图标并排，这里加粗描边把视觉重量顶上去
                paint.setStrokeWidth(3.0f);
                arcArrow(canvas, 12, 12, 8.3f, 18, 300);
                paint.setStrokeWidth(STROKE);
                break;
            case IconView.PLAY:
                path.moveTo(8.5f, 5.0f); path.lineTo(19.0f, 12.0f); path.lineTo(8.5f, 19.0f); path.close();
                fill(soft); break;
            case IconView.PAUSE:
                fill(null);
                path.addRoundRect(new RectF(6.6f, 5.0f, 10.2f, 19.0f), 1.6f, 1.6f, Path.Direction.CW);
                path.addRoundRect(new RectF(13.8f, 5.0f, 17.4f, 19.0f), 1.6f, 1.6f, Path.Direction.CW); break;
            case IconView.NEXT:
                path.moveTo(5.2f, 5.6f); path.lineTo(15.2f, 12); path.lineTo(5.2f, 18.4f); path.close();
                fill(soft); flush(canvas); fill(null);
                path.addRoundRect(new RectF(16.4f, 5.4f, 18.8f, 18.6f), 1.2f, 1.2f, Path.Direction.CW); break;
            case IconView.PREVIOUS:
                path.moveTo(18.8f, 5.6f); path.lineTo(8.8f, 12); path.lineTo(18.8f, 18.4f); path.close();
                fill(soft); flush(canvas); fill(null);
                path.addRoundRect(new RectF(5.2f, 5.4f, 7.6f, 18.6f), 1.2f, 1.2f, Path.Direction.CW); break;
            case IconView.REWIND:
            case IconView.FAST_FORWARD: {
                boolean back = type == IconView.REWIND;
                arcArrowAt(canvas, 12, 13.2f, 7.4f, back ? -150 : -30, back ? -296 : 296, 2.6f);
                fill(null);
                paint.setTextSize(7.4f);
                paint.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("10", 12, 15.85f, paint);
                break;
            }
            case IconView.SPEED:
                path.addArc(new RectF(3.6f, 4.6f, 20.4f, 21.4f), 150, 240);
                path.moveTo(12, 13); path.lineTo(15.6f, 9.4f); flush(canvas); fill(null);
                path.addCircle(12, 13, 1.6f, Path.Direction.CW); break;
            case IconView.QUALITY:
                path.addRoundRect(new RectF(2.8f, 5.2f, 21.2f, 18.8f), 3.4f, 3.4f, Path.Direction.CW);
                path.moveTo(7, 9.2f); path.lineTo(7, 14.8f); path.moveTo(10.6f, 9.2f); path.lineTo(10.6f, 14.8f);
                path.moveTo(7, 12); path.lineTo(10.6f, 12);
                path.moveTo(13.6f, 9.2f); path.lineTo(13.6f, 14.8f); path.lineTo(15.2f, 14.8f);
                path.quadTo(17.8f, 14.8f, 17.8f, 12); path.quadTo(17.8f, 9.2f, 15.2f, 9.2f); path.close(); break;
            case IconView.LOCATE:
                path.addCircle(12, 12, 6.4f, Path.Direction.CW);
                path.moveTo(12, 2.8f); path.lineTo(12, 5.6f); path.moveTo(12, 18.4f); path.lineTo(12, 21.2f);
                path.moveTo(2.8f, 12); path.lineTo(5.6f, 12); path.moveTo(18.4f, 12); path.lineTo(21.2f, 12);
                flush(canvas); fill(null); path.addCircle(12, 12, 1.9f, Path.Direction.CW); break;
            case IconView.WIFI_OFF: {
                int layer = canvas.saveLayer(new RectF(0f, 0f, 24f, 24f), null, Canvas.ALL_SAVE_FLAG);
                float cy = 18.2f;
                for (float r : new float[]{4.2f, 8.3f, 12.4f})
                    path.addArc(new RectF(12 - r, cy - r, 12 + r, cy + r), 226, 88);
                flush(canvas);
                fill(null); path.addCircle(12, cy, 1.35f, Path.Direction.CW); flush(canvas);
                stroke();
                paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR)); paint.setStrokeWidth(STROKE + 1.9f);
                path.moveTo(3.6f, 3.6f); path.lineTo(20.4f, 20.4f); flush(canvas);
                paint.setXfermode(null); paint.setStrokeWidth(STROKE);
                path.moveTo(3.6f, 3.6f); path.lineTo(20.4f, 20.4f); flush(canvas);
                canvas.restoreToCount(layer);
                break;
            }
            case IconView.LOGOUT:
                path.moveTo(10.5f, 4f); path.lineTo(6.2f, 4f); path.quadTo(4f, 4f, 4f, 6.2f);
                path.lineTo(4f, 17.8f); path.quadTo(4f, 20f, 6.2f, 20f); path.lineTo(10.5f, 20f);
                path.moveTo(10f, 12f); path.lineTo(20f, 12f);
                path.moveTo(16.2f, 8.2f); path.lineTo(20f, 12f); path.lineTo(16.2f, 15.8f);
                break;
            case IconView.DISCOVER:
                path.addRoundRect(new RectF(5.4f, 2.8f, 18.6f, 21.2f), 3.2f, 3.2f, Path.Direction.CW);
                flush(canvas); fill(soft);
                path.moveTo(10.2f, 8.6f); path.lineTo(15.4f, 12f); path.lineTo(10.2f, 15.4f); path.close(); break;
            case IconView.RANK:
                path.addRoundRect(new RectF(3.6f, 11.6f, 8.4f, 20.2f), 1.6f, 1.6f, Path.Direction.CW);
                path.addRoundRect(new RectF(9.6f, 4.2f, 14.4f, 20.2f), 1.6f, 1.6f, Path.Direction.CW);
                path.addRoundRect(new RectF(15.6f, 8.2f, 20.4f, 20.2f), 1.6f, 1.6f, Path.Direction.CW); break;
            case IconView.DANMAKU:
                path.addRoundRect(new RectF(2.8f, 4.6f, 21.2f, 19.4f), 3.4f, 3.4f, Path.Direction.CW);
                path.moveTo(6.6f, 9.2f); path.lineTo(13.4f, 9.2f);
                path.moveTo(10.6f, 12.4f); path.lineTo(17.4f, 12.4f);
                path.moveTo(6.6f, 15.6f); path.lineTo(11.4f, 15.6f); break;
            case IconView.APPEARANCE:
                path.addCircle(12, 12, 8.6f, Path.Direction.CW);
                flush(canvas);
                fill(null); path.moveTo(12, 3.4f); path.arcTo(new android.graphics.RectF(3.4f, 3.4f, 20.6f, 20.6f), -90, 180); path.close(); break;
            case IconView.STORAGE:
                path.addOval(new android.graphics.RectF(5, 3.8f, 19, 8.2f), Path.Direction.CW);
                path.moveTo(5, 6); path.lineTo(5, 18); path.quadTo(5, 20.2f, 12, 20.2f); path.quadTo(19, 20.2f, 19, 18); path.lineTo(19, 6);
                path.moveTo(5, 12); path.quadTo(5, 14.2f, 12, 14.2f); path.quadTo(19, 14.2f, 19, 12); break;
            case IconView.PLAY_CIRCLE:
                path.addCircle(12, 12, 9, Path.Direction.CW);
                flush(canvas);
                fill(new CornerPathEffect(1.2f)); path.moveTo(10.2f, 8.4f); path.lineTo(15.8f, 12); path.lineTo(10.2f, 15.6f); path.close(); break;
            case IconView.INFO:
                path.addCircle(12, 12, 9, Path.Direction.CW);
                path.moveTo(12, 11); path.lineTo(12, 16.8f);
                flush(canvas); fill(null); path.addCircle(12, 7.6f, 1.2f, Path.Direction.CW); break;
            case IconView.ALERT:
                path.addCircle(12, 12, 9, Path.Direction.CW);
                path.moveTo(12, 7.2f); path.lineTo(12, 13.2f);
                flush(canvas); fill(null); path.addCircle(12, 16.6f, 1.2f, Path.Direction.CW); break;
            case IconView.CHEVRON_RIGHT:
                path.moveTo(9.4f, 5.6f); path.lineTo(15.8f, 12); path.lineTo(9.4f, 18.4f); break;
            case IconView.BACK:
                path.moveTo(14.6f, 5.6f); path.lineTo(8.2f, 12); path.lineTo(14.6f, 18.4f); break;
            case IconView.CLOSE:
                path.moveTo(6.2f, 6.2f); path.lineTo(17.8f, 17.8f); path.moveTo(17.8f, 6.2f); path.lineTo(6.2f, 17.8f); break;
            case IconView.CHECK:
                path.moveTo(5, 12.6f); path.lineTo(9.6f, 17.2f); path.lineTo(19, 7.4f); break;
            case IconView.PLUS:
                path.moveTo(12, 5); path.lineTo(12, 19); path.moveTo(5, 12); path.lineTo(19, 12); break;
            case IconView.TRASH:
                path.moveTo(4, 6.8f); path.lineTo(20, 6.8f);
                path.moveTo(9.4f, 6.8f); path.lineTo(9.4f, 4.9f); path.quadTo(9.4f, 4, 10.3f, 4); path.lineTo(13.7f, 4); path.quadTo(14.6f, 4, 14.6f, 4.9f); path.lineTo(14.6f, 6.8f);
                path.moveTo(6.1f, 6.8f); path.lineTo(7, 19); path.quadTo(7.1f, 20.4f, 8.5f, 20.4f); path.lineTo(15.5f, 20.4f); path.quadTo(16.9f, 20.4f, 17, 19); path.lineTo(17.9f, 6.8f);
                path.moveTo(10.2f, 10.6f); path.lineTo(10.2f, 16.4f); path.moveTo(13.8f, 10.6f); path.lineTo(13.8f, 16.4f); break;
            case IconView.DOWNLOAD:
                path.moveTo(12, 3.8f); path.lineTo(12, 14.6f); path.moveTo(7.6f, 10.4f); path.lineTo(12, 14.8f); path.lineTo(16.4f, 10.4f);
                path.moveTo(4.4f, 15.8f); path.lineTo(4.4f, 18.4f); path.quadTo(4.4f, 20.2f, 6.2f, 20.2f); path.lineTo(17.8f, 20.2f); path.quadTo(19.6f, 20.2f, 19.6f, 18.4f); path.lineTo(19.6f, 15.8f); break;
            case IconView.LOCK:
                path.moveTo(8, 10.6f); path.lineTo(8, 7.8f); path.cubicTo(8, 5.4f, 9.8f, 3.8f, 12, 3.8f); path.cubicTo(14.2f, 3.8f, 16, 5.4f, 16, 7.8f); path.lineTo(16, 10.6f);
                path.addRoundRect(new RectF(5, 10.6f, 19, 20.4f), 2.4f, 2.4f, Path.Direction.CW);
                path.moveTo(12, 14.4f); path.lineTo(12, 16.6f); break;
            case IconView.MOON: {
                Path cut = new Path();
                cut.addCircle(16.2f, 7.6f, 7.4f, Path.Direction.CW);
                path.addCircle(11.6f, 12.4f, 8.6f, Path.Direction.CW);
                path.op(cut, Path.Op.DIFFERENCE);
                if (filled) fill(null);
                break;
            }
            case IconView.SUN: {
                path.addCircle(12, 12, 4.4f, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    path.moveTo(12 + (float) Math.cos(a) * 7.6f, 12 + (float) Math.sin(a) * 7.6f);
                    path.lineTo(12 + (float) Math.cos(a) * 10f, 12 + (float) Math.sin(a) * 10f);
                }
                break;
            }
            case IconView.HIDE_CONTROLS:
                path.addRoundRect(new RectF(3.5f, 3.5f, 20.5f, 20.5f), 3.5f, 3.5f, Path.Direction.CW);
                path.moveTo(8.4f, 10); path.lineTo(12, 13.6f); path.lineTo(15.6f, 10); break;
            case IconView.LIVE: {   // 直播：圆点 + 两侧信号弧（广播信号）
                path.addCircle(12, 12, 2.3f, Path.Direction.CW);
                flush(canvas); fill(null);
                path.addArc(new RectF(6.6f, 6.6f, 17.4f, 17.4f), -48, 96);
                path.addArc(new RectF(6.6f, 6.6f, 17.4f, 17.4f), 132, 96);
                path.addArc(new RectF(3.1f, 3.1f, 20.9f, 20.9f), -48, 96);
                path.addArc(new RectF(3.1f, 3.1f, 20.9f, 20.9f), 132, 96);
                break;
            }
            case IconView.FRIENDS: {   // 朋友：两个人
                path.addCircle(9, 8.6f, 3.1f, Path.Direction.CW);
                path.moveTo(3.4f, 19.8f); path.cubicTo(3.4f, 16.4f, 5.9f, 14.4f, 9, 14.4f); path.cubicTo(12.1f, 14.4f, 14.6f, 16.4f, 14.6f, 19.8f);
                path.moveTo(15.2f, 5.9f); path.cubicTo(17.0f, 6.2f, 18.3f, 7.7f, 18.3f, 9.5f); path.cubicTo(18.3f, 11.3f, 17.0f, 12.8f, 15.2f, 13.1f);
                path.moveTo(17.0f, 14.8f); path.cubicTo(19.4f, 15.5f, 20.8f, 17.3f, 20.8f, 19.8f);
                break;
            }
            case IconView.FULLSCREEN:
                path.moveTo(4, 8.6f); path.lineTo(4, 4); path.lineTo(8.6f, 4);
                path.moveTo(15.4f, 4); path.lineTo(20, 4); path.lineTo(20, 8.6f);
                path.moveTo(20, 15.4f); path.lineTo(20, 20); path.lineTo(15.4f, 20);
                path.moveTo(8.6f, 20); path.lineTo(4, 20); path.lineTo(4, 15.4f);
                break;
            case IconView.EXIT_FULLSCREEN:
                path.moveTo(4, 8.6f); path.lineTo(8.6f, 8.6f); path.lineTo(8.6f, 4);
                path.moveTo(15.4f, 4); path.lineTo(15.4f, 8.6f); path.lineTo(20, 8.6f);
                path.moveTo(20, 15.4f); path.lineTo(15.4f, 15.4f); path.lineTo(15.4f, 20);
                path.moveTo(8.6f, 20); path.lineTo(8.6f, 15.4f); path.lineTo(4, 15.4f);
                break;
            case IconView.COLLECT:   // 合集：两张叠起来的实心卡片，和官方那几枚实心图标同一重量
                fill(null);
                path.addRoundRect(new RectF(9.0f, 3.4f, 21.0f, 15.4f), 2.8f, 2.8f, Path.Direction.CW);
                path.addRoundRect(new RectF(3.0f, 8.6f, 15.0f, 20.6f), 2.8f, 2.8f, Path.Direction.CW);
                break;
        }
        canvas.drawPath(path, paint);
        paint.setPathEffect(null);
        canvas.restoreToCount(save);
    }

    private static float[] optical(int type) {
        switch (type) {
            case IconView.BACK: return new float[]{0.6f, 0};
            case IconView.CHEVRON_RIGHT: return new float[]{-0.6f, 0};
            case IconView.EPISODES: return new float[]{-0.6f, 0};
            case IconView.REFRESH: return new float[]{0.35f, 0.4f};
            case IconView.SPEED: return new float[]{0, 1.1f};
            case IconView.CHECK: return new float[]{0, -0.4f};
            case IconView.USER: return new float[]{0, -0.3f};
            default: return new float[]{0, 0};
        }
    }

    @Override public int getIntrinsicWidth() {
        int w = getBounds().width();
        return w > 0 ? w : -1;
    }

    @Override public int getIntrinsicHeight() {
        int h = getBounds().height();
        return h > 0 ? h : -1;
    }

    @Override public void setAlpha(int alpha) { color = (color & 0x00ffffff) | (alpha << 24); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
