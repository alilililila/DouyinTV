package com.android.douyin.tv.update;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.widget.Toast;

import java.io.File;

/**
 * 用系统 DownloadManager 下载更新包：不在应用内起线程、不做轮询，几乎零开销。
 * 下载失败或无法调起安装器时，自动打开浏览器用 Release 页面兜底。
 */
final class UpdateDownloader {
    private UpdateDownloader() {}

    private static final String MIME = "application/vnd.android.package-archive";
    private static final String FILE_NAME = "DouyinTV-update.apk";
    private static long downloadId = -1;
    private static String fallbackUrl;
    private static boolean receiverRegistered;

    private static final BroadcastReceiver RECEIVER = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id <= 0 || id != downloadId) return;
            downloadId = -1;
            String url = fallbackUrl;
            fallbackUrl = null;
            Context app = context.getApplicationContext();
            DownloadManager dm;
            try {
                dm = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
            } catch (Throwable e) {
                dm = null;
            }
            boolean success = false;
            if (dm != null) {
                Cursor c = null;
                try {
                    c = dm.query(new DownloadManager.Query().setFilterById(id));
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                        success = idx >= 0 && c.getInt(idx) == DownloadManager.STATUS_SUCCESSFUL;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) try { c.close(); } catch (Throwable ignored) {}
                }
            }
            Uri uri = success && dm != null ? dm.getUriForDownloadedFile(id) : null;
            if (uri != null && install(app, uri)) return;
            try {
                Toast.makeText(app, success ? "无法调起安装器，已打开浏览器" : "更新下载失败，已打开浏览器",
                        Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {}
            openBrowser(app, url);
        }
    };

    /** 入队系统下载；返回 false 表示未能开始（已由调用方决定是否直接打开浏览器）。 */
    static boolean start(Activity host, String apkUrl, String tag, String browserFallback) {
        if (host == null || host.isFinishing()) return false;
        if (downloadId != -1) {
            UpdateManager.toast(host, "正在下载更新…");
            return true;
        }
        Context app = host.getApplicationContext();
        try {
            DownloadManager dm = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return false;
            cleanOld(app);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl))
                    .setTitle("抖音TV " + tag)
                    .setDescription("正在下载更新")
                    .setMimeType(MIME)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, FILE_NAME);
            downloadId = dm.enqueue(req);
            fallbackUrl = browserFallback;
            ensureReceiver(app);
            UpdateManager.toast(host, "开始下载更新…");
            return true;
        } catch (Throwable e) {
            downloadId = -1;
            fallbackUrl = null;
            return false;
        }
    }

    private static void cleanOld(Context app) {
        try {
            File dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            File[] fs = dir == null ? null : dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                if (f.getName().startsWith("DouyinTV-update")) f.delete();
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureReceiver(Context app) {
        if (receiverRegistered) return;
        try {
            app.registerReceiver(RECEIVER, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
            receiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private static boolean install(Context ctx, Uri uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (i.resolveActivity(ctx.getPackageManager()) == null) return false;
            ctx.startActivity(i);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static void openBrowser(Context ctx, String url) {
        if (ctx == null || url == null || url.isEmpty()) return;
        try {
            ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable e) {
            try {
                Toast.makeText(ctx, "没有可用的浏览器，地址：" + url, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {}
        }
    }
}