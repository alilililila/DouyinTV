package com.android.douyin.tv.ui.widget;

import android.content.Context;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/** 自动列数、分批渲染、焦点驱动追加的卡片网格。 */
public class CardGrid extends LinearLayout {
    public static class Card {
        public String id = "";
        public String cover = "";
        public String title = "";
        public String badge = "";
        public String topBadge = "";
        public String subtitle = "";
        public Object payload;
        /** 这张卡片对应的 View（点击时从它的位置展开到全屏）。 */
        public View view;

        public Card() {}

        public Card(String id, String cover, String title) {
            this.id = id;
            this.cover = cover;
            this.title = title;
        }

        public Card(String id, String cover, String title, String badge) {
            this.id = id;
            this.cover = cover;
            this.title = title;
            this.badge = badge;
        }
    }

    /** 视频卡片统一构造：封面、点赞角标、作者副标题，关注/我的/搜索/作者页共用。 */
    public static Card videoCard(Aweme a, int index, boolean showAuthor) {
        String badge = a.diggCount > 0 ? Ui.count(a.diggCount) : "";
        Card card = new Card(a.id, a.poster(), a.desc == null ? "" : a.desc, badge);
        card.subtitle = showAuthor && a.authorName != null && !a.authorName.isEmpty()
                ? "@" + a.authorName : "";
        card.payload = index;
        return card;
    }

    public interface OnPick { void onPick(Card card); }

    /** 自定义卡片外观（例如「我的」页复用创作者卡片）；返回 null 时用默认 PosterCard。 */
    public interface CardFactory {
        View create(Card item, int index, int widthDp, int heightDp);
    }

    private final List<Card> data = new ArrayList<>();
    private OnPick onPick;
    private CardFactory cardFactory;
    private Runnable nearEnd;
    private int batch = 24;
    private int shown;
    private int cols = 4;
    private int cardW = Ui.cardWidthDp();
    private int cardH = Ui.cardHeightDp();
    private int columnGap;
    private int rowGap;
    private float density = 1f;
    private int lastWidth;
    private boolean autoBatch = true;
    private android.view.ViewTreeObserver.OnGlobalFocusChangeListener focusWatcher;
    private boolean pendingRebuild;
    private boolean loadingMore;
    /** 卡片还没生成就要聚焦时挂起，等第一批 addBatch 完成再真正 requestFocus。 */
    private boolean focusFirstPending;
    private LoadMoreFoot loadingFoot;

    public CardGrid(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);
        density = c.getResources().getDisplayMetrics().density;
        rowGap = Ui.dp(c, Ui.hasTouch(c) ? 0 : 22);
        columnGap = Ui.dp(c, 16);
        focusWatcher = (oldFocus, newFocus) -> {
            if (newFocus == null || !isDescendant(newFocus)) return;
            int index = indexOfTaggedAncestor(newFocus);
            if (index < 0) return;
            if (index >= shown - cols * 3) {
                onScrollNearBottom();
            }
        };
    }

    public void onScrollNearBottom() {
        if (shown < data.size()) addBatch();
        if (shown >= data.size() - cols * 2 && nearEnd != null && autoBatch) nearEnd.run();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (focusWatcher != null) {
            getViewTreeObserver().removeOnGlobalFocusChangeListener(focusWatcher);
            getViewTreeObserver().addOnGlobalFocusChangeListener(focusWatcher);
        }
        FocusScrollView scroller = parentScroller();
        if (scroller != null) scroller.setOnNearBottom(this::onScrollNearBottom);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (focusWatcher != null) {
            getViewTreeObserver().removeOnGlobalFocusChangeListener(focusWatcher);
        }
        FocusScrollView scroller = parentScroller();
        if (scroller != null) scroller.setOnNearBottom(null);
        super.onDetachedFromWindow();
    }

    private FocusScrollView parentScroller() {
        android.view.ViewParent p = getParent();
        while (p != null) {
            if (p instanceof FocusScrollView) return (FocusScrollView) p;
            p = p.getParent();
        }
        return null;
    }

    private boolean isDescendant(View v) {
        View cur = v;
        while (cur != null) {
            if (cur == this) return true;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return false;
    }

    private int indexOfTaggedAncestor(View v) {
        View cur = v;
        while (cur != null && cur != this) {
            Object tag = cur.getTag();
            if (tag instanceof Integer) return (Integer) tag;
            cur = cur.getParent() instanceof View ? (View) cur.getParent() : null;
        }
        return -1;
    }

    public void setOnPick(OnPick pick) { onPick = pick; }

    public void setCardFactory(CardFactory factory) { cardFactory = factory; }

    public void setOnNearEnd(Runnable callback) { nearEnd = callback; }

    public List<Card> items() { return data; }

    public void setData(List<Card> cards) {
        data.clear();
        if (cards != null) data.addAll(cards);
        shown = 0;
        loadingMore = false;
        focusFirstPending = false;
        removeAllViews();
        if (lastWidth > 0) addBatch();
    }

    public void append(List<Card> cards) {
        if (cards == null || cards.isEmpty()) return;
        data.addAll(cards);
        if (lastWidth > 0) addBatch();
    }

    public void clear() {
        data.clear();
        shown = 0;
        loadingMore = false;
        focusFirstPending = false;
        removeAllViews();
    }

    /** 翻页请求进行中：在网格末尾挂加载小标，新数据回来传 false 摘掉。 */
    public void setLoadingMore(boolean loading) {
        if (loadingMore == loading) return;
        loadingMore = loading;
        if (loading && loadingFoot == null) loadingFoot = new LoadMoreFoot(getContext());
        if (loadingFoot == null) return;
        if (loadingFoot.getParent() == this) removeView(loadingFoot);
        if (loadingMore) addView(loadingFoot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void syncLoadingFoot() {
        if (!loadingMore || loadingFoot == null) return;
        if (loadingFoot.getParent() == this) removeView(loadingFoot);
        addView(loadingFoot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    public static final class Metrics {
        public final int cols, cardW, cardH, colGap, rowGap;
        Metrics(int cols, int cardW, int cardH, int colGap, int rowGap) {
            this.cols = cols;
            this.cardW = cardW;
            this.cardH = cardH;
            this.colGap = colGap;
            this.rowGap = rowGap;
        }
    }

    public static Metrics measureMetrics(Context c, int width) {
        float density = c.getResources().getDisplayMetrics().density;
        final boolean touchUi = Ui.hasTouch(c);
        int gap = Ui.dp(c, touchUi ? 0 : 16);
        final int cardWidthDp = Ui.cardWidthDp();
        final int cardHeightDp = Ui.cardHeightDp();
        if (touchUi) {
            // 触屏版：卡片彼此紧贴、无内外留白
            int columns = Math.max(1, width / Math.max(1, Ui.dp(c, cardWidthDp)));
            int wdp = Math.max(72, (int) ((width / (float) columns) / density));
            int hdp = Math.round(wdp * (float) cardHeightDp / cardWidthDp);
            return new Metrics(columns, wdp, hdp, 0, 0);
        }
        int columns = Math.max(1, (width + gap) / (Ui.dp(c, cardWidthDp + 4) + gap));
        int wdp = Math.max(72, Math.min(cardWidthDp + 20,
                (int) (((width - gap * (columns - 1)) / columns - Ui.dp(c, 4)) / density)));
        int outer = Ui.dp(c, wdp + 4);
        int colGap = columns > 1 ? Math.max(Ui.dp(c, 8),
                (width - columns * outer) / (columns - 1)) : gap;
        int hdp = Math.round(wdp * (float) cardHeightDp / cardWidthDp);
        return new Metrics(columns, wdp, hdp, colGap, Ui.dp(c, 22));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && (w != lastWidth || (shown == 0 && !data.isEmpty()))) {
            scheduleRebuild(w);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width > 0 && (width != lastWidth || (shown == 0 && !data.isEmpty()))) {
            scheduleRebuild(width);
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private void scheduleRebuild(final int width) {
        if (pendingRebuild && width == lastWidth) return;
        pendingRebuild = true;
        post(() -> {
            pendingRebuild = false;
            if (!isAttachedToWindow()) return;
            int w = getWidth() > 0 ? getWidth() : width;
            if (w <= 0) return;
            Metrics m = measureMetrics(getContext(), w);
            boolean metricsChanged = m.cols != cols || m.cardW != cardW || m.colGap != columnGap;
            lastWidth = w;
            if (metricsChanged || (shown == 0 && !data.isEmpty())) {
                cols = m.cols;
                cardW = m.cardW;
                cardH = m.cardH;
                columnGap = m.colGap;
                int keep = shown;
                shown = 0;
                removeAllViews();
                addBatch();
                while (shown < keep && shown < data.size()) addBatch();
            }
        });
    }

    private void addBatch() {
        if (data.isEmpty()) return;
        // 加载标先摘下来，免得被当成最后一行往下拼卡片；加完本批再挂回末尾
        if (loadingFoot != null && loadingFoot.getParent() == this) removeView(loadingFoot);
        // 首批只铺三行：冷启动时一次解码二十多张封面会拖慢首屏，剩下的由滚动/聚焦补批
        int step = Math.max(Math.min(batch, cols * 3), cols);
        int rem = step % cols;
        if (rem != 0) step += cols - rem;
        int end = Math.min(data.size(), shown + step);
        LinearLayout row = null;
        int col = shown % cols;
        if (shown > 0 && col != 0 && getChildCount() > 0) {
            View last = getChildAt(getChildCount() - 1);
            if (last instanceof LinearLayout) row = (LinearLayout) last;
        }
        for (int i = shown; i < end; i++) {
            if (col == 0 || row == null) {
                row = Ui.row(getContext());
                row.setBaselineAligned(false);
                row.setClipChildren(false);
                LayoutParams rp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                rp.bottomMargin = rowGap;
                addView(row, rp);
            }
            LinearLayout.LayoutParams lp = cardParams(col);
            if (cardFactory != null) lp.height = Ui.dp(getContext(), cardH);
            row.addView(makeCard(data.get(i), i), lp);
            col = (col + 1) % cols;
        }
        shown = end;
        syncLoadingFoot();
        // 新开的页面里调用时网格还没测量、一行都没有，聚焦只能等第一批卡片落地
        if (focusFirstPending) {
            focusFirstPending = false;
            focusFirst();
        }
    }

    private LinearLayout.LayoutParams cardParams(int col) {
        boolean touchUi = Ui.hasTouch(getContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(getContext(), cardW + (touchUi ? 0 : 4)), LayoutParams.WRAP_CONTENT);
        lp.leftMargin = col == 0 ? 0 : columnGap;
        return lp;
    }

    private View makeCard(final Card item, final int index) {
        View view = cardFactory == null ? null
                : cardFactory.create(item, index, cardW, cardH);
        if (view == null) {
            PosterCard card = new PosterCard(getContext(), cardW, cardH);
            card.id = item.id;
            card.payload = item.payload;
            card.bind(item.cover, item.title, item.badge, item.topBadge, item.subtitle);
            view = card;
        }
        view.setTag(index);
        item.view = view;
        view.setOnClickListener(v -> {
            if (!v.hasFocus()) v.requestFocus();
            if (onPick != null) onPick.onPick(item);
        });
        return view;
    }

    public void focusFirst() {
        if (getChildCount() == 0) return;
        View row = getChildAt(0);
        if (row instanceof LinearLayout && ((LinearLayout) row).getChildCount() > 0) {
            ((LinearLayout) row).getChildAt(0).requestFocus();
        }
    }

    /** 新开页面用这个：网格还没测量时先挂起，第一批卡片建好后再落焦点。 */
    public void focusFirstWhenReady() {
        if (getChildCount() > 0) {
            focusFirst();
            return;
        }
        focusFirstPending = true;
    }

    public void focusIndex(int index) {
        if (index < 0 || index >= shown || cols <= 0) return;
        int r = index / cols;
        int c = index % cols;
        if (r >= getChildCount()) return;
        View row = getChildAt(r);
        if (row instanceof LinearLayout && c < ((LinearLayout) row).getChildCount()) {
            ((LinearLayout) row).getChildAt(c).requestFocus();
        }
    }

    public boolean isTopRowFocus(View focus) {
        int idx = indexOfTaggedAncestor(focus);
        return idx >= 0 && idx < cols;
    }

    public boolean isLeftEdgeFocus(View focus) {
        int idx = indexOfTaggedAncestor(focus);
        return idx >= 0 && cols > 0 && (idx % cols) == 0;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_DOWN) {
            View focus = findFocus();
            int idx = focus == null ? -1 : indexOfTaggedAncestor(focus);
            if (idx >= 0 && cols > 0) {
                if (idx >= shown - cols * 3) onScrollNearBottom();
                int nextRow = idx / cols + 1;
                int lastRow = (shown - 1) / cols;
                if (idx + cols >= shown && nextRow <= lastRow) {
                    focusIndex(shown - 1);
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
