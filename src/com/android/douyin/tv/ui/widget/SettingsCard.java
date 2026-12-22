package com.android.douyin.tv.ui.widget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.android.douyin.tv.App;
import com.android.douyin.tv.MainActivity;
import com.android.douyin.tv.ui.DanmakuView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.VideoPage;
import com.android.douyin.tv.update.UpdateManager;
import com.android.douyin.tv.util.Images;
import com.android.douyin.tv.util.VideoCache;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 播放页「设置」卡片：和分享卡片同一套样式（CardDialog），里面是「我的 → 设置」那一整套设置项。
 * 两处共用 buildRows，只维护这一份设置界面。
 */
public final class SettingsCard {
    /** 设置项生效后要通知外边刷新；不需要的交给默认空实现。 */
    public interface Host {
        void applyQualitySetting();

        void refreshPlaybackSettings();

        void refreshDanmakuSettings();

        void toast(String msg);

        /** 播放流的取数规则变了（例如是否收图文）：把已拉的列表作废，下次重新拉。 */
        default void refreshFeedSources() {}

        /** 字号/卡片大小这类要整页重建的选项（我的页用；弹窗里不用重建）。 */
        default void rebuildPage() {}

        /** 清空历史后刷新历史列表（我的页用）。 */
        default void historyCleared() {}

        /** 当前播放视频实际拿到的画质，设置里的「最高画质」会显示在括号里。 */
        default String currentQuality() { return ""; }
    }

    private static final String[] QUALITY_LABELS = {"最高画质", "1080P 超清", "720P 高清", "540P 标清"};
    private static final String[] QUALITY_VALUES = {"auto", "1080p", "720p", "540p"};
    /** 弹幕不透明度选项，和 DanmakuView.ALPHAS 一一对应。 */
    private static final String[] DM_ALPHA_LABELS = {"10%", "20%", "30%", "40%", "50%",
            "60%", "70%", "80%", "90%", "100%"};

    private interface SettingVal { String get(); }
    private interface SettingClick { void run(View row); }

    private SettingsCard() {}

    /** 在播放页弹出设置卡片：和分享卡片同一套卡片样式，内容就是全部设置。 */
    public static void show(final Activity act, final Host host, final Runnable onDismiss) {
        if (act == null || act.isFinishing() || host == null) return;
        if (Build.VERSION.SDK_INT >= 17 && act.isDestroyed()) return;
        final int width = Ui.dp(act, 700);
        final int bodyH = Math.max(Ui.dp(act, 220),
                (int) (act.getResources().getDisplayMetrics().heightPixels * 0.62f));

        LinearLayout panel = CardDialog.panel(act);
        panel.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = Ui.row(act);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.bold(act, "设置", 22, Ui.TEXT), Ui.lp(0, -2, 1f));
        View close = CardDialog.closeIconButton(act);
        head.addView(close);
        panel.addView(head, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(act, 12)));

        FocusScrollView scroll = new FocusScrollView(act);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout list = Ui.column(act);
        final Map<String, View> rows = new HashMap<>();
        buildRows(act, list, host, rows);
        scroll.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        panel.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, bodyH));

        final Dialog dialog = CardDialog.create(act, panel, width, LinearLayout.LayoutParams.WRAP_CONTENT,
                onDismiss);
        close.setOnClickListener(v -> dialog.dismiss());
        dialog.show();
        // 默认把焦点放在第一行设置上，遥控器可以直接上下选
        if (list.getChildCount() > 1) {
            final View first = list.getChildAt(1);
            first.post(first::requestFocus);
        }
        final View updateRow = rows.get("update");
        if (updateRow != null) {
            UpdateManager.checkOnOpen(act,
                    () -> refreshSettingsValue(updateRow, UpdateManager::statusLabel));
        }
    }

    /** 把全部设置项填进 parent；rows 不为空时记下 key→行。 */
    public static void buildRows(final Activity act, final LinearLayout parent, final Host host,
                                     final Map<String, View> rows) {
        final Context c = act;

        addSectionTitle(parent, "播放");
        final String curQ = host.currentQuality();
        final String[] qLabels = QUALITY_LABELS.clone();
        if (curQ != null && !curQ.isEmpty()) qLabels[0] = QUALITY_LABELS[0] + "（" + curQ + "）";
        addSettingRow(parent, rows, "quality", "默认清晰度", () -> qualityLabel(host), row ->
                TvDialog.choose(act, "默认清晰度", "不支持的清晰度会自动回退",
                        qLabels, qualityIndex(), row, idx -> {
                            App.get().store().setQuality(QUALITY_VALUES[idx]);
                            host.applyQualitySetting();
                            refreshSettingsValue(row, () -> qualityLabel(host));
                        }));
        addSettingRow(parent, rows, "speed", "播放倍速", VideoPage::speedLabel, row ->
                TvDialog.choose(act, "播放倍速", "立即作用于正在播放的视频",
                        VideoPage.SPEED_LABELS, VideoPage.speedIndex(), row, idx -> {
                            App.get().store().setSpeedIndex(idx);
                            host.refreshPlaybackSettings();
                            refreshSettingsValue(row, VideoPage::speedLabel);
                        }));
        addSettingRow(parent, rows, "autonext", "自动连播",
                () -> App.get().store().autoNext() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().autoNext();
                    TvDialog.choose(act, "自动连播", "开启后视频播完自动切到下一个",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setAutoNext(idx == 0);
                                host.refreshPlaybackSettings();
                                refreshSettingsValue(row, () -> App.get().store().autoNext() ? "开启" : "关闭");
                            });
                });
        addSettingRow(parent, rows, "seek_persist", "播放条",
                () -> VideoPage.seekModeLabel(App.get().store().seekMode()), row ->
                TvDialog.choose(act, "播放条", null,
                        new String[]{"跟随菜单", "常驻", "不显示"}, App.get().store().seekMode(), row, idx -> {
                            App.get().store().setSeekMode(idx);
                            host.refreshPlaybackSettings();
                            refreshSettingsValue(row,
                                    () -> VideoPage.seekModeLabel(App.get().store().seekMode()));
                        }));
        addSettingRow(parent, rows, "gesture_guide", "手势学习", () -> "查看",
                row -> showGestureGuide(act, row));
        addSettingRow(parent, rows, "filter_portrait", "过滤竖屏",
                () -> App.get().store().filterPortrait() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().filterPortrait();
                    TvDialog.choose(act, "过滤竖屏",
                            "开启后推荐与关注流里会过滤掉竖屏视频，默认关闭",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setFilterPortrait(idx == 0);
                                host.refreshFeedSources();
                                refreshSettingsValue(row,
                                        () -> App.get().store().filterPortrait() ? "开启" : "关闭");
                            });
                });
        addSettingRow(parent, rows, "img_feed", "显示图文内容",
                () -> App.get().store().imagesInFeed() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().imagesInFeed();
                    TvDialog.choose(act, "显示图文内容",
                            "打开后推荐与关注流里会夹着图文作品，左右可切图",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setImagesInFeed(idx == 0);
                                host.refreshFeedSources();
                                refreshSettingsValue(row,
                                        () -> App.get().store().imagesInFeed() ? "开启" : "关闭");
                            });
                });
        addSettingRow(parent, rows, "bg_play", "后台播放",
                () -> App.get().store().backgroundPlay() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().backgroundPlay();
                    TvDialog.choose(act, "后台播放",
                            "开启后切到后台或返回桌面继续播放声音，默认关闭",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setBackgroundPlay(idx == 0);
                                refreshSettingsValue(row,
                                        () -> App.get().store().backgroundPlay() ? "开启" : "关闭");
                            });
                });
        addSettingRow(parent, rows, "sync_history", "同步已看记录",
                () -> App.get().store().syncWatchHistory() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().syncWatchHistory();
                    TvDialog.choose(act, "同步已看记录",
                            "把电视端看过的视频反馈给抖音推荐，同题材重复推送会明显变少；关闭后本机不再上报",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setSyncWatchHistory(idx == 0);
                                refreshSettingsValue(row,
                                        () -> App.get().store().syncWatchHistory() ? "开启" : "关闭");
                            });
                });

        addSectionTitle(parent, "弹幕");
        addSettingRow(parent, rows, "dm_on", "弹幕显示",
                () -> App.get().store().danmakuOn() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().danmakuOn();
                    TvDialog.choose(act, "弹幕显示", null, new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                        App.get().store().setDanmakuOn(idx == 0);
                        host.refreshDanmakuSettings();
                        refreshSettingsValue(row, () -> App.get().store().danmakuOn() ? "开启" : "关闭");
                    });
                });
        addSettingRow(parent, rows, "dm_speed", "弹幕速度",
                () -> DanmakuView.SPEED_LABELS[DanmakuView.speedIndex()], row ->
                TvDialog.choose(act, "弹幕速度", null, DanmakuView.SPEED_LABELS,
                        DanmakuView.speedIndex(), row, idx -> {
                            App.get().store().setDanmakuSpeed(idx);
                            host.refreshDanmakuSettings();
                            refreshSettingsValue(row, () -> DanmakuView.SPEED_LABELS[DanmakuView.speedIndex()]);
                        }));
        addSettingRow(parent, rows, "dm_size", "弹幕字号",
                () -> DanmakuView.SIZE_LABELS[DanmakuView.sizeIndex()], row ->
                TvDialog.choose(act, "弹幕字号", null, DanmakuView.SIZE_LABELS,
                        DanmakuView.sizeIndex(), row, idx -> {
                            App.get().store().setDanmakuSize(idx);
                            host.refreshDanmakuSettings();
                            refreshSettingsValue(row, () -> DanmakuView.SIZE_LABELS[DanmakuView.sizeIndex()]);
                        }));
        addSettingRow(parent, rows, "dm_alpha", "弹幕不透明度",
                () -> DanmakuView.ALPHAS[DanmakuView.alphaIndex()] + "%", row ->
                TvDialog.choose(act, "弹幕不透明度", null, DM_ALPHA_LABELS,
                        DanmakuView.alphaIndex(), row, idx -> {
                            App.get().store().setDanmakuAlpha(idx);
                            host.refreshDanmakuSettings();
                            refreshSettingsValue(row, () -> DanmakuView.ALPHAS[DanmakuView.alphaIndex()] + "%");
                        }));
        addSettingRow(parent, rows, "dm_emoji", "弹幕表情",
                () -> App.get().store().danmakuEmoji() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().danmakuEmoji();
                    TvDialog.choose(act, "弹幕表情", null, new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                        App.get().store().setDanmakuEmoji(idx == 0);
                        host.refreshDanmakuSettings();
                        refreshSettingsValue(row, () -> App.get().store().danmakuEmoji() ? "开启" : "关闭");
                    });
                });

        addSectionTitle(parent, "外观与缓存");
        addSettingRow(parent, rows, "text_scale", "字号大小",
                () -> Ui.TEXT_SCALE_LABELS[Ui.textScaleIndex()], row ->
                TvDialog.choose(act, "字号大小", "整体放大界面文字，卡片与画面尺寸不变",
                        Ui.TEXT_SCALE_LABELS, Ui.textScaleIndex(), row, idx -> {
                            if (idx == Ui.textScaleIndex()) return;
                            App.get().store().setTextScaleIndex(idx);
                            Ui.adaptScreen(act);
                            if (act instanceof MainActivity) {
                                ((MainActivity) act).rebuildInPlace("text_scale");
                            } else {
                                act.recreate();
                            }
                        }));
        addSettingRow(parent, rows, "card_size", "视频卡片大小",
                () -> Ui.CARD_SIZE_LABELS[Ui.cardSizeIndex()], row ->
                TvDialog.choose(act, "视频卡片大小", "影响作品、喜欢、收藏与搜索结果的卡片尺寸",
                        Ui.CARD_SIZE_LABELS, Ui.cardSizeIndex(), row, idx -> {
                            if (idx == Ui.cardSizeIndex()) return;
                            App.get().store().setCardSize(idx);
                            host.rebuildPage();
                            refreshSettingsValue(row, () -> Ui.CARD_SIZE_LABELS[Ui.cardSizeIndex()]);
                        }));
        addSettingRow(parent, rows, "cache", "图片与视频缓存",
                () -> formatMb(Images.usedBytes() + VideoCache.diskUsage(c))
                        + "（图片 " + Images.cacheCount() + " 张）",
                row -> TvDialog.confirm(act, "清理缓存？", "将释放已缓存的封面图片与预加载视频片段。", "清理", () -> {
                    Images.clear();
                    VideoCache.clear(c);
                    host.toast("缓存已清理");
                    refreshSettingsValue(row, () -> formatMb(Images.usedBytes() + VideoCache.diskUsage(c)));
                }));
        addSettingRow(parent, rows, "history", "历史记录",
                () -> App.get().store().recent().size() + " 条",
                row -> TvDialog.confirm(act, "清空历史？", "将清空本机保存的历史视频记录。", "清空", () -> {
                    App.get().store().clearRecent();
                    host.historyCleared();
                    host.toast("历史记录已清空");
                    refreshSettingsValue(row, () -> App.get().store().recent().size() + " 条");
                }));

        // 关于与更新放在最后：设置里最不常用的部分，不占前排
        addSectionTitle(parent, "关于与更新");
        addSettingRow(parent, rows, "update", "检查更新", UpdateManager::statusLabel, row ->
                UpdateManager.check(act, () -> refreshSettingsValue(row, UpdateManager::statusLabel)));
        addSettingRow(parent, rows, "version", "应用版本",
                () -> UpdateManager.versionLabel(c), row -> UpdateManager.openGithub(act));
        addSettingRow(parent, rows, "more_apps", "更多软件",
                () -> "GitHub", row -> UpdateManager.openMoreApps(act));
    }

    /** 手势说明弹窗：列出点播/直播页的触摸操作，不改变任何播放状态。 */
    private static void showGestureGuide(final Activity act, final View returnFocus) {
        final Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = Ui.column(act);
        Ui.padding(panel, 26, 22, 26, 20);
        panel.setBackground(Ui.roundStroke(act, Ui.SURFACE, 16, Ui.SEPARATOR, 1));
        panel.addView(Ui.text(act, "手势学习", 22, Ui.TEXT, true), Ui.lp(-1, -2));
        TextView body = Ui.text(act,
                "单击：暂停 / 继续\n"
                        + "双击：点赞\n"
                        + "长按：2× 倍速播放\n"
                        + "左右滑：拖动进度（图文左右翻图）\n"
                        + "上下滑：切换上一个 / 下一个视频\n"
                        + "双指张开：放大画面并隐藏菜单\n"
                        + "直播页：上下滑切换直播，左右滑切换栏目",
                15, Ui.TEXT_2, false);
        body.setLineSpacing(Ui.dp(act, 6), 1f);
        panel.addView(body, Ui.margin(-1, -2, 0, Ui.dp(act, 14), 0, 0));
        LinearLayout actions = Ui.row(act);
        actions.setGravity(Gravity.RIGHT);
        TextView ok = Ui.action(act, "知道了", -1, false);
        ok.setOnClickListener(v -> d.dismiss());
        actions.addView(ok, Ui.lp(-2, Ui.dp(act, 44)));
        panel.addView(actions, Ui.margin(-1, -2, 0, Ui.dp(act, 18), 0, 0));
        d.setContentView(panel);
        Ui.popIn(panel);
        d.setCanceledOnTouchOutside(true);
        Ui.closeOnBack(d);
        d.setOnDismissListener(dd -> {
            if (returnFocus != null) returnFocus.post(returnFocus::requestFocus);
        });
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(Math.min(Ui.dp(act, 560),
                    act.getResources().getDisplayMetrics().widthPixels - Ui.dp(act, 40)), -2);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(.55f);
        }
        ok.requestFocus();
    }

    private static void addSectionTitle(LinearLayout parent, String title) {
        Context c = parent.getContext();
        TextView t = Ui.bold(c, title, 14, Ui.TEXT_3);
        parent.addView(t, Ui.margin(-1, -2, 0, Ui.dp(c, 14), 0, Ui.dp(c, 8)));
    }

    private static void addSettingRow(LinearLayout parent, Map<String, View> rows,
                                      String key, String title, SettingVal valFn, SettingClick click) {
        Context c = parent.getContext();
        LinearLayout row = Ui.row(c);
        row.setId(View.generateViewId());
        row.setGravity(Gravity.CENTER_VERTICAL);
        Ui.padding(row, 18, 16, 18, 16);
        TextView name = Ui.bold(c, title, 16, Ui.TEXT);
        row.addView(name, Ui.lp(0, -2, 1f));
        TextView val = Ui.text(c, valFn.get(), 14, Ui.TEXT_2, false);
        row.addView(val, Ui.lp(-2, -2));
        row.setTag(val);
        if (rows != null) rows.put(key, row);

        if (click != null) {
            row.setFocusable(true);
            row.setClickable(true);
            com.android.douyin.tv.compat.Compat.noFocusHighlight(row);
            row.setOnFocusChangeListener((v, has) -> {
                row.setBackground(has
                        ? Ui.roundStroke(c, Ui.TINT_PRIMARY, 10, Ui.ACCENT_TEXT, 1)
                        : Ui.round(c, Ui.FILL_2, 10));
                name.setTextColor(has ? Ui.ACCENT_TEXT : Ui.TEXT);
                val.setTextColor(has ? Ui.ACCENT_TEXT : Ui.TEXT_2);
            });
            row.setBackground(Ui.round(c, Ui.FILL_2, 10));
            row.setOnClickListener(v -> click.run(row));
        } else {
            row.setBackground(Ui.round(c, Ui.FILL_2, 14));
        }
        parent.addView(row, Ui.margin(-1, -2, 0, 0, 0, Ui.dp(c, 8)));
    }

    private static void refreshSettingsValue(View row, SettingVal fn) {
        Object tag = row.getTag();
        if (tag instanceof TextView) ((TextView) tag).setText(fn.get());
    }

    private static int qualityIndex() {
        String q = App.get().store().quality();
        for (int i = 0; i < QUALITY_VALUES.length; i++) if (QUALITY_VALUES[i].equals(q)) return i;
        return 0;
    }

    private static String qualityLabel(Host host) {
        int i = qualityIndex();
        if (i == 0) {
            String q = host == null ? "" : host.currentQuality();
            if (q != null && !q.isEmpty()) return QUALITY_LABELS[0] + "（" + q + "）";
        }
        return QUALITY_LABELS[i];
    }

    private static String formatMb(long bytes) {
        if (bytes < 1024 * 1024L) return (bytes / 1024L) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }
}