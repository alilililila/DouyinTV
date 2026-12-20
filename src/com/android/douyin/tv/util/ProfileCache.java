package com.android.douyin.tv.util;

import java.util.HashMap;
import java.util.Map;

import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.net.DouyinApi;

/**
 * 作者资料 + 首屏作品的共用缓存。
 * 创作者侧栏和作者主页要的是同一组接口（profile + postPage 第一页），
 * 两处共用一份内存和一个 TTL，既不重复请求，也不各存一份。
 *
 * 只留最近 8 个作者、10 分钟：首屏 20 条作品带着播放地址，体积不小，
 * 再多就是拿内存换那几秒，不划算。
 */
public final class ProfileCache {
    public static final class Entry {
        public final UserProfile profile;
        public final DouyinApi.AwemePage page;
        public final long at;

        Entry(UserProfile profile, DouyinApi.AwemePage page) {
            this.profile = profile;
            this.page = page;
            this.at = System.currentTimeMillis();
        }

        /** 资料和首屏作品都在才算完整；缺一半时调用方要补拉缺的那个。 */
        public boolean complete() {
            return profile != null && page != null;
        }
    }

    private static final int MAX_ENTRIES = 8;
    /**
     * 作者资料和第一页作品都变得很慢：10 分钟内重复开同一个人的面板直接吃缓存，
     * 一次面板省两个接口，这是最省的一刀（也不会让用户觉得数据旧）。
     */
    private static final long TTL_MS = 600000L;
    /** 两个接口都空手而归后，60 秒内不再为同一个人打请求（风控只会越打越死）。 */
    private static final long MISS_TTL_MS = 60000L;
    private static final Map<String, Entry> CACHE = new HashMap<>();
    private static final Map<String, Long> MISSED = new HashMap<>();

    private ProfileCache() {}

    public static synchronized Entry get(String secUid) {
        if (secUid == null || secUid.isEmpty()) return null;
        Entry e = CACHE.get(secUid);
        if (e != null) {
            if (System.currentTimeMillis() - e.at <= TTL_MS) return e;
            CACHE.remove(secUid);
        }
        // 内存过期后回落到本地长缓存：资料/背景图立刻显示，作品页缺的再补拉
        UserProfile saved = com.android.douyin.tv.App.get().store().cachedProfile(secUid);
        if (saved == null) return null;
        e = new Entry(saved, null);
        store(secUid, e);
        return e;
    }

    public static synchronized void put(String secUid, UserProfile profile, DouyinApi.AwemePage page) {
        if (secUid == null || secUid.isEmpty() || (profile == null && page == null)) return;
        MISSED.remove(secUid);
        // 合并而不是覆盖：两个接口各自会失败，这次只有作品页成功时不能把上次拿到的资料抹成 null，
        // 否则创作者面板的粉丝行会在下一次命中缓存时整行消失（这条以前就出过问题）。
        Entry old = CACHE.get(secUid);
        UserProfile keepProfile = profile != null ? profile : (old == null ? null : old.profile);
        DouyinApi.AwemePage keepPage = page != null ? page : (old == null ? null : old.page);
        store(secUid, new Entry(keepProfile, keepPage));
        if (profile != null) {
            com.android.douyin.tv.App.get().store().cacheProfile(secUid, keepProfile);
        }
    }

    private static void store(String key, Entry e) {
        if (!CACHE.containsKey(key) && CACHE.size() >= MAX_ENTRIES) {
            String oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<String, Entry> en : CACHE.entrySet()) {
                if (en.getValue().at < oldestAt) {
                    oldestAt = en.getValue().at;
                    oldest = en.getKey();
                }
            }
            if (oldest != null) CACHE.remove(oldest);
        }
        CACHE.put(key, e);
    }

    /** 两个接口都没拿到东西：记一笔，短时间内别再来。 */
    public static synchronized void markMiss(String secUid) {
        if (secUid == null || secUid.isEmpty()) return;
        MISSED.put(secUid, System.currentTimeMillis());
    }

    public interface Loaded {
        void onLoaded(String secUid, UserProfile profile, DouyinApi.AwemePage page);
    }

    /** 作者资料 + 首屏作品统一加载：缓存命中/半份先回调，缺的再补一次请求；调用方自行判断页面是否还在。 */
    public static void fetch(final String secUid, final Loaded cb) {
        if (secUid == null || secUid.isEmpty() || cb == null) return;
        final Entry cached = get(secUid);
        if (cached != null) {
            cb.onLoaded(secUid, cached.profile, cached.page);
            if (cached.complete()) return;
        }
        if (recentlyMissed(secUid)) {
            if (cached == null) cb.onLoaded(secUid, null, null);
            return;
        }
        final UserProfile known = cached == null ? null : cached.profile;
        final DouyinApi.AwemePage knownPage = cached == null ? null : cached.page;
        Async.run(() -> {
            UserProfile p = known;
            DouyinApi.AwemePage page = knownPage;
            boolean needProfile = p == null || !p.hasFollowStatus;
            if (needProfile) {
                try {
                    UserProfile fresh = com.android.douyin.tv.App.get().api().profile(secUid);
                    if (fresh != null) p = fresh;
                } catch (Exception ignored) {
                }
            }
            if (page == null) {
                try {
                    page = com.android.douyin.tv.App.get().api().postPage(secUid, 0);
                } catch (Exception ignored) {
                }
            }
            return new Object[]{p, page};
        }, (value, error) -> {
            UserProfile p = value == null ? null : (UserProfile) value[0];
            DouyinApi.AwemePage page = value == null ? null : (DouyinApi.AwemePage) value[1];
            if (value != null) {
                put(secUid, p, page);
                if (p == null && page == null) markMiss(secUid);
            }
            cb.onLoaded(secUid, p, page);
        });
    }

    /** 刚刚失败过（风控/断网），这段时间内改成本地兜底渲染，不再打请求。 */
    public static synchronized boolean recentlyMissed(String secUid) {
        if (secUid == null || secUid.isEmpty()) return false;
        Long at = MISSED.get(secUid);
        if (at == null) return false;
        if (System.currentTimeMillis() - at > MISS_TTL_MS) {
            MISSED.remove(secUid);
            return false;
        }
        return true;
    }
}
