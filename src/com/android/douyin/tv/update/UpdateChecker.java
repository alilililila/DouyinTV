package com.android.douyin.tv.update;

import android.content.Context;
import android.content.pm.PackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/** 查 GitHub 仓库最新 Release 的 tag。所有异常都吞掉，失败返回 null，绝不向外抛。 */
final class UpdateChecker {
    private UpdateChecker() {}

    static final String REPO = "https://github.com/alilililila/DouyinTV";
    private static final String LATEST_API =
            "https://api.github.com/repos/alilililila/DouyinTV/releases/latest";
    private static final int CONNECT_TIMEOUT_MS = 4000, READ_TIMEOUT_MS = 6000;

    static final class Result {
        final String tag, url, apkUrl;

        Result(String tag, String url, String apkUrl) {
            this.tag = tag;
            this.url = url;
            this.apkUrl = apkUrl;
        }
    }

    static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable e) {
            return "";
        }
    }

    /** 手动检查才调用；失败返回 null。 */
    static Result check() {
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(LATEST_API).openConnection();
            h.setConnectTimeout(CONNECT_TIMEOUT_MS);
            h.setReadTimeout(READ_TIMEOUT_MS);
            h.setRequestProperty("User-Agent", "DouyinTV");
            h.setRequestProperty("Accept", "application/vnd.github+json");
            if (h.getResponseCode() != 200) return null;
            String body;
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n, total = 0;
                while ((n = in.read(buf)) > 0 && (total += n) < 65536) bo.write(buf, 0, n);
                body = bo.toString("UTF-8");
            }
            JSONObject j = new JSONObject(body);
            String tag = j.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String url = j.optString("html_url", "").trim();
            if (!url.startsWith(REPO + "/releases/")) url = REPO + "/releases/latest";
            return new Result(tag, url, apkAsset(j));
        } catch (Throwable e) {
            return null;
        } finally {
            if (h != null) h.disconnect();
        }
    }

    /** 取 Release 里的 APK 资产地址；优先本分支的 api23/6.0 包，没有则返回 null 交给浏览器兜底。 */
    private static String apkAsset(JSONObject release) {
        try {
            JSONArray assets = release.optJSONArray("assets");
            if (assets == null) return null;
            String first = null;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "").toLowerCase(Locale.US);
                String u = a.optString("browser_download_url", "");
                if (!name.endsWith(".apk") || !u.startsWith("https://")) continue;
                // 同一次发布里 4.4 包（…android4.4 / …api19）和 6.0 包会一起传，只认本分支那一支
                if (name.contains("api19") || name.contains("android4.4")) continue;
                if (name.contains("api23") || name.contains("android6")) return u;
                if (first == null) first = u;
            }
            return first;
        } catch (Throwable e) {
            return null;
        }
    }

    /** 最新 tag 是否比当前版本新：都按数字段比较（忽略开头的 v），非纯数字 tag 只要不同就算新。 */
    static boolean isNewer(String tag, String current) {
        String next = stripV(tag), cur = stripV(current);
        if (next.isEmpty() || next.equalsIgnoreCase(cur)) return false;
        if (next.matches("\\d+(?:\\.\\d+)*") && cur.matches("\\d+(?:\\.\\d+)*")) {
            String[] a = next.split("\\."), b = cur.split("\\.");
            int count = Math.max(a.length, b.length);
            for (int i = 0; i < count; i++) {
                long x = 0, y = 0;
                try {
                    x = i < a.length ? Long.parseLong(a[i]) : 0;
                    y = i < b.length ? Long.parseLong(b[i]) : 0;
                } catch (NumberFormatException ignored) {
                    return false;
                }
                if (x != y) return x > y;
            }
            return false;
        }
        return true;
    }

    private static String stripV(String s) {
        if (s == null) return "";
        String v = s.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        return v.trim();
    }
}