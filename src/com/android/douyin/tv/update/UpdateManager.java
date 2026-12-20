package com.android.douyin.tv.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.android.douyin.tv.App;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.ui.widget.TvDialog;
import com.android.douyin.tv.util.Async;

/**
 * 检查更新：只在用户点「检查更新」时查一次 GitHub 最新 Release 的 tag，
 * 不自动检查、不下载；有新版本就给一个打开 GitHub 发布页的入口。
 */
public final class UpdateManager {
    private UpdateManager() {}

    private static volatile boolean checking;
    private static volatile String status = "";
    /** 自动检查的节流间隔：和资料/列表缓存的 10 分钟一致，打开设置没必要每次都打接口。 */
    private static final long CHECK_INTERVAL_MS = 10 * 60_000L;

    /** 设置里「检查更新」右侧状态文字。 */
    public static String statusLabel() {
        return status.isEmpty() ? "检查更新" : status;
    }

    public static String versionLabel(Context c) {
        String name = UpdateChecker.versionName(c);
        return name == null || name.isEmpty() ? "抖音TV" : "抖音TV " + name;
    }

    /** 点「检查更新」：查一次 GitHub 最新 Release，查完/失败都回调 onChange 刷新文字。 */
    public static void check(final Activity host, final Runnable onChange) {
        start(host, onChange, true);
    }

    /** 进入设置页时自动检查一次：10 分钟内已查过就跳过；无更新不弹提示，只在行内显示状态。 */
    public static void checkOnOpen(final Activity host, final Runnable onChange) {
        if (host == null || host.isFinishing()) return;
        com.android.douyin.tv.util.Store store = store();
        long last = store == null ? 0L : store.lastUpdateCheckAt();
        long now = System.currentTimeMillis();
        if (last > 0L && now >= last && now - last < CHECK_INTERVAL_MS) {
            runChange(onChange);
            return;
        }
        start(host, onChange, false);
    }

    private static void start(final Activity host, final Runnable onChange, final boolean manual) {
        if (host == null || host.isFinishing()) return;
        if (checking) {
            runChange(onChange);
            if (manual) toast(host, "正在检查…");
            return;
        }
        checking = true;
        status = "正在检查…";
        runChange(onChange);
        Async.run(UpdateChecker::check, (res, err) -> {
            checking = false;
            com.android.douyin.tv.util.Store store = store();
            if (store != null) store.markUpdateChecked(System.currentTimeMillis());
            if (res == null) {
                status = "检查失败";
                runChange(onChange);
                if (manual && alive(host)) toast(host, "检查失败，请检查网络后重试");
                return;
            }
            String current = UpdateChecker.versionName(host);
            boolean newer = UpdateChecker.isNewer(res.tag, current);
            status = newer ? "发现 " + res.tag : "已是最新";
            runChange(onChange);
            if (!alive(host)) return;
            if (newer) {
                if (manual) {
                    TvDialog.confirm(host, "发现新版本 " + res.tag,
                            "当前版本 " + current + "，是否直接下载安装？下载失败会自动打开浏览器。",
                            "去下载", () -> {
                                if (res.apkUrl == null
                                        || !UpdateDownloader.start(host, res.apkUrl, res.tag, res.url)) {
                                    UpdateDownloader.openBrowser(host, res.url);
                                }
                            });
                } else {
                    toast(host, "发现新版本 " + res.tag + "，点“检查更新”可下载");
                }
            } else if (manual) {
                toast(host, "已是最新版本（" + res.tag + "）");
            }
        });
    }

    /** 点「应用版本」：打开项目 GitHub 主页。 */
    public static void openGithub(Activity host) {
        if (host == null || host.isFinishing()) return;
        openUrl(host, UpdateChecker.REPO);
    }

    /** 点「更多软件」：打开作者 GitHub 主页。 */
    public static void openMoreApps(Activity host) {
        if (host == null || host.isFinishing()) return;
        openUrl(host, "https://github.com/alilililila");
    }

    private static void openUrl(Activity host, String url) {
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable e) {
            toast(host, "没有可用的浏览器，地址：" + url);
        }
    }

    private static com.android.douyin.tv.util.Store store() {
        try {
            App app = App.get();
            return app == null ? null : app.store();
        } catch (Throwable e) {
            return null;
        }
    }

    private static void runChange(Runnable r) {
        if (r == null) return;
        try {
            r.run();
        } catch (Throwable ignored) {}
    }

    private static boolean alive(Activity host) {
        return !host.isFinishing() && (Build.VERSION.SDK_INT < 17 || !host.isDestroyed());
    }

    static void toast(Activity host, String s) {
        try {
            FrameLayout content = (FrameLayout) host.findViewById(android.R.id.content);
            if (content != null) Ui.notice(content, s);
            else Toast.makeText(host, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {}
    }
}