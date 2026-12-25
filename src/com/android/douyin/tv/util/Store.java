package com.android.douyin.tv.util;

import android.content.Context;
import android.content.SharedPreferences;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.UserProfile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class Store {
    public static class ShareEntry {
        public String awemeId = "";
        public String title = "";
        public String fromId = "";
        public String fromName = "";
        public boolean outgoing;
        public long time;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", awemeId);
                o.put("title", title);
                o.put("fromId", fromId);
                o.put("fromName", fromName);
                o.put("outgoing", outgoing);
                o.put("time", time);
            } catch (Exception ignored) {}
            return o;
        }

        public static ShareEntry from(JSONObject o) {
            ShareEntry e = new ShareEntry();
            e.awemeId = o.optString("id", "");
            e.title = o.optString("title", "");
            e.fromId = o.optString("fromId", "");
            e.fromName = o.optString("fromName", "");
            e.outgoing = o.optBoolean("outgoing", false);
            e.time = o.optLong("time");
            return e;
        }
    }

    private final SharedPreferences prefs;
    /** 最近观看的后台写线程：JSON 解析/序列化不进主线程。 */
    private static final java.util.concurrent.ExecutorService RECENT_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "recent-writer");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
    /** 已看过的 feed 集合常驻内存，避免每切一条视频都重新 split 上千个 id。 */
    private String seenCacheKey;
    private LinkedHashSet<String> seenCache;

    public Store(Context c) {
        prefs = c.getSharedPreferences("data", Context.MODE_PRIVATE);
    }

    public void addRecent(Aweme a) {
        if (a == null || a.id == null || a.id.isEmpty()) return;
        final JSONObject item;
        try {
            item = awemeJson(a);
        } catch (Exception e) {
            return;
        }
        if (item == null) return;
        final String id = a.id;
        // 解析旧列表 + 重新序列化 60 条都在后台做，切视频时不再占用主线程
        RECENT_EXEC.execute(() -> {
            try {
                JSONArray arr = recentJson();
                JSONArray out = new JSONArray();
                out.put(item);
                for (int i = 0; i < arr.length() && out.length() < 60; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null && !id.equals(o.optString("id"))) out.put(o);
                }
                prefs.edit().putString("recent", out.toString()).apply();
            } catch (Exception ignored) {
            }
        });
    }

    public List<Aweme> recent() {
        List<Aweme> out = new ArrayList<>();
        JSONArray arr = recentJson();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Aweme a = parseAweme(o);
            if (a != null) out.add(a);
        }
        return out;
    }

    /** 我的页「作品 / 喜欢 / 收藏」首屏本地缓存：先显示上次的内容，再探服务器首屏是否有变化。 */
    public List<Aweme> cachedList(String name) {
        List<Aweme> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("list_" + name, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Aweme a = parseAweme(o);
                if (a != null) out.add(a);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public void cacheList(final String name, List<Aweme> list) {
        if (name == null || list == null || list.isEmpty()) return;
        final List<Aweme> snap = new ArrayList<>(list.subList(0, Math.min(list.size(), 24)));
        RECENT_EXEC.execute(() -> {
            try {
                JSONArray arr = new JSONArray();
                for (Aweme a : snap) {
                    JSONObject o = awemeJson(a);
                    if (o != null) arr.put(o);
                }
                prefs.edit().putString("list_" + name, arr.toString()).apply();
            } catch (Exception ignored) {
            }
        });
    }

    /** 创作者资料/个人主页头部（含背景图和头像地址）本地长缓存，和列表缓存一样不过期。 */
    public UserProfile cachedProfile(String name) {
        try {
            String s = prefs.getString("profile_" + name, "");
            return s.isEmpty() ? null : UserProfile.from(new JSONObject(s));
        } catch (Exception e) {
            return null;
        }
    }

    public void cacheProfile(String name, UserProfile p) {
        if (name == null || name.isEmpty() || p == null) return;
        prefs.edit().putString("profile_" + name, p.toJson().toString()).apply();
    }

    /** 上次检查软件更新的时间（只复用 data 偏好缓存，不额外建文件）。 */
    public long lastUpdateCheckAt() {
        return prefs.getLong("update_check_at", 0L);
    }

    public void markUpdateChecked(long at) {
        prefs.edit().putLong("update_check_at", at).apply();
    }

    public void clearListCache() {
        // 先同步清内存里的 prefs，避免换号后立刻 hydrate 读到上一个号；再排进写队列清掉可能还在排队的旧写入
        prefs.edit().remove("list_works").remove("list_likes").remove("list_collects")
                .remove("profile_self").apply();
        RECENT_EXEC.execute(() -> prefs.edit()
                .remove("list_works").remove("list_likes").remove("list_collects")
                .remove("profile_self").apply());
    }

    private Aweme parseAweme(JSONObject o) {
        Aweme a = new Aweme();
        a.id = o.optString("id");
        a.desc = o.optString("desc");
        a.cover = o.optString("cover");
        a.originCover = o.optString("originCover");
        a.authorName = o.optString("author");
        a.authorUid = o.optString("authorUid", "");
        a.authorSecUid = o.optString("secUid");
        a.authorAvatar = o.optString("authorAvatar", "");
        a.videoWidth = o.optInt("videoWidth");
        a.videoHeight = o.optInt("videoHeight");
        a.durationMs = o.optLong("duration");
        a.videoUri = o.optString("uri");
        a.userDigged = o.optInt("userDigged");
        a.diggCount = o.optLong("diggCount");
        // 评论/转发/收藏数也要随作品一起存，否则从历史记录、喜欢列表点进去会显示 0
        a.commentCount = o.optLong("commentCount");
        a.shareCount = o.optLong("shareCount");
        a.collectCount = o.optLong("collectCount");
        a.userCollected = o.optInt("userCollected");
        JSONArray urls = o.optJSONArray("urls");
        if (urls != null) {
            for (int k = 0; k < urls.length(); k++) a.playUrls.add(urls.optString(k));
        }
        JSONArray imgs = o.optJSONArray("images");
        if (imgs != null) {
            JSONArray lives = o.optJSONArray("imageVideos");
            for (int k = 0; k < imgs.length(); k++) {
                String u = imgs.optString(k);
                if (u.isEmpty()) continue;
                a.imageUrls.add(u);
                // 实况图那段视频跟图片同序，缺了就从缓存回来的图文只剩静态帧
                a.imageVideos.add(lives != null && k < lives.length() ? lives.optString(k, "") : "");
            }
            a.images = !a.imageUrls.isEmpty();
            // 图文的背景音乐跟着作品一起存，最近观看里重开也还有声
            a.musicUrl = o.optString("musicUrl", "");
            a.musicTitle = o.optString("musicTitle", "");
        }
        return a.id.isEmpty() ? null : a;
    }

    private JSONArray recentJson() {
        try {
            return new JSONArray(prefs.getString("recent", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public void clearRecent() {
        prefs.edit().remove("recent").apply();
    }

    private JSONObject awemeJson(Aweme a) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", a.id);
        o.put("desc", a.desc);
        o.put("cover", a.cover);
        o.put("originCover", a.originCover);
        o.put("author", a.authorName);
        o.put("authorUid", a.authorUid);
        o.put("secUid", a.authorSecUid);
        o.put("authorAvatar", a.authorAvatar);
        o.put("videoWidth", a.videoWidth);
        o.put("videoHeight", a.videoHeight);
        o.put("duration", a.durationMs);
        o.put("uri", a.videoUri);
        o.put("userDigged", a.userDigged);
        o.put("diggCount", a.diggCount);
        o.put("commentCount", a.commentCount);
        o.put("shareCount", a.shareCount);
        o.put("collectCount", a.collectCount);
        o.put("userCollected", a.userCollected);
        JSONArray urls = new JSONArray();
        for (int i = 0; i < Math.min(a.playUrls.size(), 3); i++) urls.put(a.playUrls.get(i));
        o.put("urls", urls);
        // 图文也要能从最近观看 / 收藏重新打开，最多存 9 张，别把 prefs 撑大
        if (a.images && !a.imageUrls.isEmpty()) {
            int n = Math.min(a.imageUrls.size(), 9);
            JSONArray imgs = new JSONArray();
            JSONArray lives = new JSONArray();
            boolean hasLive = false;
            for (int i = 0; i < n; i++) {
                imgs.put(a.imageUrls.get(i));
                String v = i < a.imageVideos.size() ? a.imageVideos.get(i) : "";
                if (v == null) v = "";
                lives.put(v);
                if (!v.isEmpty()) hasLive = true;
            }
            o.put("images", imgs);
            if (hasLive) o.put("imageVideos", lives);
            if (a.musicUrl != null && !a.musicUrl.isEmpty()) {
                o.put("musicUrl", a.musicUrl);
                o.put("musicTitle", a.musicTitle);
            }
        }
        return o;
    }

    public synchronized void addShare(ShareEntry e) {
        if (e == null || e.awemeId.isEmpty()) return;
        try {
            JSONArray arr = sharesJson();
            JSONArray out = new JSONArray();
            JSONObject jo = e.toJson();
            out.put(jo);
            for (int i = 0; i < arr.length() && out.length() < 80; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                boolean same = e.awemeId.equals(o.optString("id"))
                        && e.fromId.equals(o.optString("fromId"))
                        && e.outgoing == o.optBoolean("outgoing", false);
                if (!same) out.put(o);
            }
            prefs.edit().putString("shares", out.toString()).apply();
        } catch (Exception ignored) {}
    }

    public List<ShareEntry> shares() {
        List<ShareEntry> out = new ArrayList<>();
        JSONArray arr = sharesJson();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(ShareEntry.from(o));
        }
        return out;
    }

    public synchronized void renameShare(String awemeId, String title) {
        try {
            JSONArray arr = sharesJson();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && awemeId.equals(o.optString("id"))) o.put("title", title);
            }
            prefs.edit().putString("shares", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    private JSONArray sharesJson() {
        try {
            return new JSONArray(prefs.getString("shares", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public String lastAccountName() {
        return prefs.getString("account", "");
    }

    public void setAccountName(String name) {
        prefs.edit().putString("account", name).apply();
    }

    public String lastAccountAvatar() {
        return prefs.getString("account_avatar", "");
    }

    public void setAccountAvatar(String url) {
        prefs.edit().putString("account_avatar", url == null ? "" : url).apply();
    }

    public String quality() {
        String q = prefs.getString("quality", null);
        if (q == null) return "auto";
        // 4.4 版把默认档写死成了 720P（带 quality_seeded 标记），这里一次性改回「最高画质」，
        // 之后用户在设置里选过的档位不会再被覆盖。
        if (prefs.getBoolean("quality_seeded", false)) {
            prefs.edit().remove("quality_seeded").apply();
            if ("720p".equals(q)) {
                prefs.edit().putString("quality", "auto").apply();
                return "auto";
            }
        }
        return q;
    }

    public void setQuality(String q) {
        prefs.edit().putString("quality", q).apply();
    }

    public boolean preload() {
        return prefs.getBoolean("preload", true);
    }

    /** 双播放器首帧预热。会额外占用一路硬解，默认关闭，仅确认设备支持多路硬解时开启。 */
    public boolean standbyPreload() {
        return prefs.getBoolean("standby_preload", false);
    }

    /** 视频卡片尺寸档位：0 最小 / 1 小 / 2 中 / 3 大 / 4 最大。 */
    /** 界面字号档位：0 小 / 1 标准 / 2 大 / 3 特大 / 4 超大；默认 2（比旧默认大一档）。 */
    public int textScaleIndex() {
        int v = prefs.getInt("text_scale", 2);
        return Math.max(0, Math.min(4, v));
    }

    public void setTextScaleIndex(int value) {
        prefs.edit().putInt("text_scale", Math.max(0, Math.min(4, value))).apply();
    }
    public int cardSize() {
        return prefs.getInt("card_size", 2);
    }

    public void setCardSize(int value) {
        prefs.edit().putInt("card_size", value).apply();
    }

    /**
     * 播放条（进度条）显示方式：0=跟随控制层显隐（默认），1=常驻，2=不显示（只有快进快退时闪出来）。
     */
    public int seekMode() {
        if (!prefs.contains("seek_mode")) {
            // 老版本只存过布尔值，迁移一次
            return prefs.getBoolean("seek_persistent", false) ? 1 : 0;
        }
        int v = prefs.getInt("seek_mode", 0);
        return v < 0 || v > 2 ? 0 : v;
    }

    public void setSeekMode(int value) {
        int v = value < 0 ? 0 : (value > 2 ? 2 : value);
        prefs.edit().putInt("seek_mode", v).putBoolean("seek_persistent", v == 1).apply();
    }

    public boolean danmakuOn() {
        // 抖音作品本身没有滚动弹幕，这里滚的是评论区内容，默认关闭，由用户自行打开。
        if (!prefs.getBoolean("dm_seeded", false)) {
            prefs.edit().putBoolean("dm_on", false).putBoolean("dm_seeded", true).apply();
            return false;
        }
        return prefs.getBoolean("dm_on", false);
    }

    public void setDanmakuOn(boolean value) {
        prefs.edit().putBoolean("dm_on", value).putBoolean("dm_seeded", true).apply();
    }

    /** 弹幕里的 [表情] 是否转成 Emoji 显示，默认关闭；关闭时沿用旧版直接过滤。 */
    public boolean danmakuEmoji() {
        return prefs.getBoolean("dm_emoji", false);
    }

    public void setDanmakuEmoji(boolean value) {
        prefs.edit().putBoolean("dm_emoji", value).apply();
    }

    /** 播放流（推荐/关注）里是否放图文作品，默认关闭：图文不占解码器，但会改变流的长度构成。 */
    public boolean imagesInFeed() {
        return prefs.getBoolean("img_feed", false);
    }

    public void setImagesInFeed(boolean value) {
        prefs.edit().putBoolean("img_feed", value).apply();
    }

    /** 播放流（推荐/关注）过滤竖屏视频，默认关闭。 */
    public boolean filterPortrait() {
        return prefs.getBoolean("filter_portrait", false);
    }

    public void setFilterPortrait(boolean value) {
        prefs.edit().putBoolean("filter_portrait", value).apply();
    }

    /** 退到后台继续播放，默认关闭。 */
    public boolean backgroundPlay() {
        return prefs.getBoolean("background_play", false);
    }

    public void setBackgroundPlay(boolean value) {
        prefs.edit().putBoolean("background_play", value).apply();
    }

    /** 是否把电视端看过的视频上报给抖音（history/write）。默认开启：上报后同题材重复推送明显变少。 */
    public boolean syncWatchHistory() {
        return prefs.getBoolean("sync_history", true);
    }

    public void setSyncWatchHistory(boolean value) {
        prefs.edit().putBoolean("sync_history", value).apply();
    }

    public int danmakuSpeed() {
        return prefs.getInt("dm_speed", 1);
    }

    public void setDanmakuSpeed(int value) {
        prefs.edit().putInt("dm_speed", value).apply();
    }

    public int danmakuSize() {
        if (!prefs.getBoolean("dm_size_v2", false)) {
            // 字号档位新增「最小」「最大」，旧版 0/1/2（小/中/大）整体后移一位，保持原选择不变。
            int old = Math.max(0, Math.min(2, prefs.getInt("dm_size", 1)));
            prefs.edit().putInt("dm_size", old + 1).putBoolean("dm_size_v2", true).apply();
            return old + 1;
        }
        return prefs.getInt("dm_size", 2);
    }

    public void setDanmakuSize(int value) {
        prefs.edit().putInt("dm_size", value).putBoolean("dm_size_v2", true).apply();
    }

    public int danmakuAlpha() {
        // 10 档（10%~100%），默认 80% 与旧版 75% 观感接近
        return prefs.getInt("dm_alpha", 7);
    }

    public void setDanmakuAlpha(int value) {
        prefs.edit().putInt("dm_alpha", value).apply();
    }

    public int speedIndex() {
        return prefs.getInt("speed", 0);
    }

    public void setSpeedIndex(int value) {
        prefs.edit().putInt("speed", value).apply();
    }

    public boolean autoNext() {
        return prefs.getBoolean("auto_next", true);
    }

    public void setAutoNext(boolean value) {
        prefs.edit().putBoolean("auto_next", value).apply();
    }

    public String liveQuality() {
        return prefs.getString("live_quality", "auto");
    }

    public void setLiveQuality(String q) {
        prefs.edit().putString("live_quality", q).apply();
    }

    /** 直播音量增强（dB），默认关闭。 */
    public int liveAudioGainDb() {
        int v = prefs.getInt("live_audio_gain_db", 0);
        return (v == 0 || v == 6 || v == 9 || v == 12) ? v : 0;
    }

    public void setLiveAudioGainDb(int db) {
        prefs.edit().putInt("live_audio_gain_db", db).apply();
    }

    private String feedAccountKey() {
        String name = lastAccountName();
        return name == null || name.isEmpty() ? "anon" : name;
    }

    private LinkedHashSet<String> readSeenFeedIds(String key) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        String raw = prefs.getString(key, "");
        if (raw == null || raw.isEmpty()) return seen;
        for (String id : raw.split(",")) if (!id.isEmpty()) seen.add(id);
        return seen;
    }

    /** 已看集合只解析一次，之后挂在内存里增量维护。 */
    private LinkedHashSet<String> seenFor(String key) {
        if (seenCache != null && key.equals(seenCacheKey)) return seenCache;
        seenCache = readSeenFeedIds(key);
        seenCacheKey = key;
        return seenCache;
    }

    public synchronized Set<String> seenFeedIds() {
        Set<String> seen = new LinkedHashSet<>(seenFor("feed_seen_" + feedAccountKey()));
        for (Aweme a : recent()) seen.add(a.id);
        return seen;
    }

    public synchronized void markFeedSeen(String awemeId) {
        markFeedSeen(Collections.singleton(awemeId));
    }

    public synchronized void markFeedSeen(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        String key = "feed_seen_" + feedAccountKey();
        LinkedHashSet<String> seen = seenFor(key);
        boolean changed = false;
        for (String id : ids) {
            if (id != null && !id.isEmpty() && id.indexOf(',') < 0 && seen.add(id)) changed = true;
        }
        if (!changed) return;
        Iterator<String> oldest = seen.iterator();
        while (seen.size() > 1000) {
            oldest.next();
            oldest.remove();
        }
        StringBuilder raw = new StringBuilder();
        for (String id : seen) {
            if (raw.length() > 0) raw.append(',');
            raw.append(id);
        }
        prefs.edit().putString(key, raw.toString()).apply();
    }

    public synchronized int nextFeedRefreshIndex() {
        String key = "feed_refresh_" + feedAccountKey();
        int next = prefs.getInt(key, 1);
        prefs.edit().putInt(key, next == 9999 ? 1 : next + 1).apply();
        return next;
    }

    public List<String> searchHistory() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("search_history", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized void addSearchHistory(String keyword) {
        if (keyword == null) return;
        String kw = keyword.trim();
        if (kw.isEmpty()) return;
        List<String> prev = searchHistory();
        JSONArray out = new JSONArray();
        out.put(kw);
        for (String item : prev) {
            if (!kw.equals(item) && out.length() < 12) out.put(item);
        }
        prefs.edit().putString("search_history", out.toString()).apply();
    }

    public void clearSearchHistory() {
        prefs.edit().remove("search_history").apply();
    }
}
