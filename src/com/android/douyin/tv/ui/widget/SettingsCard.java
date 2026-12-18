package com.android.douyin.tv.ui.widget;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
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
    }

    private static final String[] QUALITY_LABELS = {"最高画质", "1080P 超清", "720P 高清", "540P 标清"};
    private static final String[] QUALITY_VALUES = {"auto", "1080p", "720p", "540p"};
    private static final String[] LIVE_Q_KEYS = {"auto", "FULL_HD1", "HD1", "SD1", "SD2"};
    private static final String[] LIVE_Q_LABELS = {"自动", "原画", "超清", "高清", "标清"};
    private static final String[] LIVE_PROTOS = {"HLS 优先", "FLV 优先"};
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
        buildRows(act, list, host, null);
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
    }

    /** 把全部设置项填进 parent；rows 不为空时记下 key→行。 */
    public static void buildRows(final Activity act, final LinearLayout parent, final Host host,
                                     final Map<String, View> rows) {
        final Context c = act;

        addSectionTitle(parent, "播放");
        addSettingRow(parent, rows, "quality", "默认清晰度", SettingsCard::qualityLabel, row ->
                TvDialog.choose(act, "默认清晰度", "视频源支持的清晰度会自动回退，改完当前这条立刻切",
                        QUALITY_LABELS, qualityIndex(), row, idx -> {
                            App.get().store().setQuality(QUALITY_VALUES[idx]);
                            host.applyQualitySetting();
                            refreshSettingsValue(row, SettingsCard::qualityLabel);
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
                TvDialog.choose(act, "播放条", "不显示时进度条只在快进快退时闪一下",
                        new String[]{"跟随菜单", "常驻", "不显示"}, App.get().store().seekMode(), row, idx -> {
                            App.get().store().setSeekMode(idx);
                            host.refreshPlaybackSettings();
                            refreshSettingsValue(row,
                                    () -> VideoPage.seekModeLabel(App.get().store().seekMode()));
                        }));
        addSettingRow(parent, rows, "live_q", "直播清晰度",
                () -> LIVE_Q_LABELS[liveQualityIndex()], row ->
                TvDialog.choose(act, "直播清晰度", null, LIVE_Q_LABELS, liveQualityIndex(), row, idx -> {
                    App.get().store().setLiveQuality(LIVE_Q_KEYS[idx]);
                    refreshSettingsValue(row, () -> LIVE_Q_LABELS[liveQualityIndex()]);
                }));
        addSettingRow(parent, rows, "live_proto", "拉流协议",
                () -> LIVE_PROTOS[liveProtoIndex()], row ->
                TvDialog.choose(act, "拉流协议", null, LIVE_PROTOS, liveProtoIndex(), row, idx -> {
                    App.get().store().setLiveProtocol(idx);
                    refreshSettingsValue(row, () -> LIVE_PROTOS[liveProtoIndex()]);
                }));
        addSettingRow(parent, rows, "sync_history", "上报已看记录给抖音",
                () -> App.get().store().syncWatchHistory() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().syncWatchHistory();
                    TvDialog.choose(act, "上报已看记录给抖音",
                            "把电视端看过的视频反馈给抖音推荐，同题材重复推送会明显变少；关闭后本机不再上报",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setSyncWatchHistory(idx == 0);
                                refreshSettingsValue(row,
                                        () -> App.get().store().syncWatchHistory() ? "开启" : "关闭");
                            });
                });
        addSettingRow(parent, rows, "img_feed", "播放流显示图文",
                () -> App.get().store().imagesInFeed() ? "开启" : "关闭", row -> {
                    boolean on = App.get().store().imagesInFeed();
                    TvDialog.choose(act, "播放流显示图文",
                            "打开后推荐与关注流里会夹着图文作品，左右可切图",
                            new String[]{"开启", "关闭"}, on ? 0 : 1, row, idx -> {
                                App.get().store().setImagesInFeed(idx == 0);
                                host.refreshFeedSources();
                                refreshSettingsValue(row,
                                        () -> App.get().store().imagesInFeed() ? "开启" : "关闭");
                            });
                });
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

        addSectionTitle(parent, "外观与缓存");
        addSettingRow(parent, rows, "text_scale", "字号大小",
                () -> Ui.TEXT_SCALE_LABELS[Ui.textScaleIndex()], row ->
                TvDialog.choose(act, "字号大小", "整体放大界面文字，卡片与画面尺寸不变",
                        Ui.TEXT_SCALE_LABELS, Ui.textScaleIndex(), row, idx -> {
                            if (idx == Ui.textScaleIndex()) return;
                            App.get().store().setTextScaleIndex(idx);
                            Ui.adaptScreen(act);
                            if (act instanceof MainActivity) {
                                ((MainActivity) act).applyThemeInPlace("text_scale");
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
        addSettingRow(parent, rows, "theme", "界面主题",
                () -> Ui.THEME_LABELS[Ui.themeMode(c)], row ->
                TvDialog.choose(act, "界面主题", null, Ui.THEME_LABELS, Ui.themeMode(c), row, mode -> {
                    if (mode == Ui.themeMode(c)) return;
                    Ui.saveTheme(c, mode);
                    if (act instanceof MainActivity) {
                        ((MainActivity) act).applyThemeInPlace("theme");
                    } else {
                        act.recreate();
                    }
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

    private static String qualityLabel() {
        return QUALITY_LABELS[qualityIndex()];
    }

    private static int liveQualityIndex() {
        String q = App.get().store().liveQuality();
        for (int i = 0; i < LIVE_Q_KEYS.length; i++) if (LIVE_Q_KEYS[i].equals(q)) return i;
        return 0;
    }

    private static int liveProtoIndex() {
        int v = App.get().store().liveProtocol();
        return v >= 0 && v < LIVE_PROTOS.length ? v : 0;
    }

    private static String formatMb(long bytes) {
        if (bytes < 1024 * 1024L) return (bytes / 1024L) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }
}