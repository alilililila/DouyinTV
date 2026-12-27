package com.android.douyin.tv.util;

import android.content.Context;
import android.net.Uri;

import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheWriter;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;

import com.android.douyin.tv.App;
import com.android.douyin.tv.model.Aweme;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 基于 Media3 SimpleCache 的分段视频缓存与预加载器。
 * 只预取「下一条」开篇的一小段（够起播即可），不给每条视频额外挂两路大流量请求。
 */
public final class VideoCache {
    /** 磁盘预算上限：大内存大屏机器 256MB，低端老盒子 96MB；再被「剩余空间二分之一」兜一层。 */
    private static long maxBytes() {
        return (com.android.douyin.tv.ui.Ui.lowEnd() ? 96L : 256L) * 1024L * 1024L;
    }
    /**
     * 预取片段的字节数：低端机（老盒子，堆 ≤64MB）只垫 1MB 且不预取再下一条——
     * 这类机器上 3MB 的缓存写入会和正在播的那一路抢带宽抢磁盘，开头卡、中间也容易缓冲。
     */
    private static long preloadNearBytes() {
        return com.android.douyin.tv.ui.Ui.lowEnd() ? 1024L * 1024L : 3072L * 1024L;
    }

    /** 再下一条的垫底量；低端机返回 0，表示这一路干脆不发。 */
    private static long preloadFarBytes() {
        return com.android.douyin.tv.ui.Ui.lowEnd() ? 0L : 1024L * 1024L;
    }

    /** 缓冲偏薄时给下一条垫的最小一份。 */
    private static long preloadBriefBytes() {
        return com.android.douyin.tv.ui.Ui.lowEnd() ? 512L * 1024L : 1024L * 1024L;
    }

    private static SimpleCache instance;
    // 单线程：只预载一条，串行跑，不和起播抢带宽，也不和另一路并发请求叠在一起
    private static final java.util.concurrent.ThreadPoolExecutor EXEC =
            (java.util.concurrent.ThreadPoolExecutor) Executors.newFixedThreadPool(1, r -> {
                Thread t = new Thread(r, "dytv-preload");
                t.setPriority(Thread.MIN_PRIORITY);
                t.setDaemon(true);
                return t;
            });
    private static final AtomicInteger SEQ = new AtomicInteger();
    // 类型必须写成 ConcurrentMap：用 android-35 的 android.jar 编译时，
    // ConcurrentHashMap.keySet() 的返回类型是 KeySetView（API 24 才有），
    // 到 Android 6 上会 NoSuchMethodError；走 Map 接口则生成 Set 描述符，各版本一致
    private static final java.util.concurrent.ConcurrentMap<String, CacheWriter> ACTIVE_WRITERS = new java.util.concurrent.ConcurrentHashMap<>();

    private VideoCache() {}

    public static synchronized SimpleCache cache(Context c) {
        if (instance == null) {
            Context app = c.getApplicationContext();
            File dir = new File(app.getCacheDir(), "media3_video");
            if (!dir.exists()) dir.mkdirs();
            instance = new SimpleCache(
                    dir,
                    new LeastRecentlyUsedCacheEvictor(cacheBudgetBytes(app)),
                    new StandaloneDatabaseProvider(app));
        }
        return instance;
    }

    /**
     * 就两档：空间够给 maxBytes()（预载留得住，往下刷不再现拉），空间紧退到 96MB。
     * 兜底：最多只占剩余空间的一半，最少留 48MB，免得又把电视塞满。
     */
    private static long cacheBudgetBytes(Context c) {
        long budget = maxBytes();
        try {
            android.os.StatFs sf = new android.os.StatFs(c.getCacheDir().getAbsolutePath());
            long free = sf.getAvailableBlocks() * (long) sf.getBlockSize();
            budget = free > 1024L * 1024 * 1024 ? maxBytes() : 96L * 1024 * 1024;
            long cap = free / 2L;
            if (cap < budget) budget = Math.max(48L * 1024 * 1024, cap);
        } catch (Throwable ignored) {}
        return budget;
    }

    /** 缓存目录实际占用的磁盘字节数（索引里记的和真实文件可能不一致，这里直接量磁盘）。 */
    public static long diskUsage(Context c) {
        try {
            return dirSize(new File(c.getApplicationContext().getCacheDir(), "media3_video"));
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /**
     * 启动早期调用（必须早于任何播放、SimpleCache 还没建立）：目录真实占用超过上限的 2 倍就整体清空。
     * 索引损坏或索引丢失时旧分片会变成孤儿文件，只有这样才能把它们收回来。
     *
     * 注意锁的粒度：量目录（可能上千个文件）放在锁外做，否则首播建 SimpleCache 会排队等它，
     * 冷启动点第一条视频就慢半拍。真正要删之前再抢锁并复查一次 instance。
     */
    public static void trimOnStart(Context c) {
        final Context app = c.getApplicationContext();
        final File dir = new File(app.getCacheDir(), "media3_video");
        if (!dir.exists()) return;
        final long budget = cacheBudgetBytes(app) * 2;
        long size;
        try {
            size = dirSize(dir);
        } catch (Throwable t) {
            return;
        }
        if (size <= budget) return;
        synchronized (VideoCache.class) {
            if (instance != null) return;      // 已经在播了，就别动目录
            try {
                deleteTree(dir);
                dir.mkdirs();
            } catch (Throwable ignored) {
            }
        }
    }

    private static long dirSize(File dir) {
        if (dir == null) return 0L;
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        long total = 0L;
        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory()) total += dirSize(f);
            else total += f.length();
        }
        return total;
    }

    private static void deleteTree(File dir) {
        if (dir == null) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory()) deleteTree(f);
            f.delete();
        }
    }

    public static DefaultHttpDataSource.Factory httpFactory() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Origin", "https://www.douyin.com");
        headers.put("Referer", "https://www.douyin.com/");
        headers.put("Accept", "*/*");
        String cookies = App.get().api().cookies().header();
        if (!cookies.isEmpty()) headers.put("Cookie", cookies);
        return new DefaultHttpDataSource.Factory()
                .setUserAgent(com.android.douyin.tv.net.Http.UA)
                .setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(6000)
                .setReadTimeoutMs(10000);
    }

    public static DataSource.Factory dataSourceFactory(Context c) {
        return new CacheDataSource.Factory()
                .setCache(cache(c))
                .setUpstreamDataSourceFactory(httpFactory())
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    public static void cancelPreload() {
        SEQ.incrementAndGet();
        for (String key : new ArrayList<>(ACTIVE_WRITERS.keySet())) {
            CacheWriter w = ACTIVE_WRITERS.remove(key);
            if (w != null) {
                try { w.cancel(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 让预载给正在播的这条让路一段时间，到点自己接着干。
     * 播放缓冲见底时如果用 cancelPreload()，排队的那几路就彻底没了，
     * 切到下一条只能从零开始拉——那才是"切过去很慢"的真正原因。
     */
    private static volatile long holdUntil = 0L;

    public static void holdPreload(long ms) {
        long next = System.currentTimeMillis() + Math.max(1000L, ms);
        if (next > holdUntil) holdUntil = next;
    }

    /** 仅取消当前准备开播 URL 的预载写入，保留后续视频的并发预载任务。 */
    public static void cancelPreloadFor(String url) {
        if (url == null || url.isEmpty()) return;
        CacheWriter w = ACTIVE_WRITERS.remove(url);
        if (w != null) {
            try { w.cancel(); } catch (Exception ignored) {}
        }
    }

    /** 预载接下来的视频：下一条足量垫，再下一条垫一点；低端机缩到 1MB 且不发第二路。 */
    public static void preloadUpcoming(Context c, Aweme first, Aweme second) {
        if (!App.get().store().preload()) return;
        final int token = SEQ.incrementAndGet();
        submitPreload(c, first, token, preloadNearBytes());
        long far = preloadFarBytes();
        if (second != null && far > 0) submitPreload(c, second, token, far);
    }

    /**
     * 只给下一条垫"够开播"的最小一份（低端 512KB / 正常 1MB）。
     * 当前这条缓冲不算厚的时候用：既不把带宽抢走，切过去也不用从零开始。
     */
    public static void preloadUpcomingBrief(Context c, Aweme next) {
        if (!App.get().store().preload() || next == null) return;
        final int token = SEQ.incrementAndGet();
        submitPreload(c, next, token, preloadBriefBytes());
    }

    private static void submitPreload(Context c, Aweme item, final int token, final long bytes) {
        if (item == null) return;
        final List<String> candidates = item.playCandidates(App.get().store().quality());
        String chosen = null;
        for (String u : candidates) {
            if (u != null && u.startsWith("http") && !u.contains("-web-prime.")) {
                chosen = u;
                break;
            }
        }
        if (chosen == null && !candidates.isEmpty()) chosen = candidates.get(0);
        if (chosen == null) return;
        final String targetUrl = chosen;
        if (ACTIVE_WRITERS.containsKey(targetUrl)) return;
        final Context app = c.getApplicationContext();
        EXEC.execute(() -> {
            // 让路期：正在播的这条缓冲见底时先等它缓过来，别把带宽和磁盘都占了
            long wait = holdUntil - System.currentTimeMillis();
            if (wait > 0) {
                try { Thread.sleep(Math.min(wait, 4000L)); } catch (InterruptedException ignored) {}
            }
            if (SEQ.get() != token) return;
            CacheWriter writer = null;
            try {
                SimpleCache sc = cache(app);
                if (sc.getCachedBytes(targetUrl, 0, bytes) >= bytes / 2) return;
                CacheDataSource ds = new CacheDataSource.Factory()
                        .setCache(sc)
                        .setUpstreamDataSourceFactory(httpFactory())
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                        .createDataSourceForDownloading();
                DataSpec spec = new DataSpec(Uri.parse(targetUrl), 0, bytes);
                writer = new CacheWriter(ds, spec, null, null);
                if (ACTIVE_WRITERS.putIfAbsent(targetUrl, writer) != null) return;
                if (SEQ.get() == token) writer.cache();
            } catch (Exception ignored) {
            } finally {
                if (writer != null) ACTIVE_WRITERS.remove(targetUrl, writer);
            }
        });
    }

    public static long usedBytes(Context c) {
        try {
            return cache(c).getCacheSpace();
        } catch (Exception e) {
            return 0L;
        }
    }

    public static synchronized void clear(Context c) {
        cancelPreload();
        SimpleCache sc = instance;
        try {
            sc = cache(c);
            for (String key : new ArrayList<>(sc.getKeys())) {
                sc.removeResource(key);
            }
        } catch (Exception ignored) {}
        // 索引里已经删干净但磁盘还占着，说明是索引丢失留下的孤儿分片：直接清目录重建。
        // 必须先 release 再置空：SimpleCache 对同一目录加全局独占锁（isCacheFolderLocked），
        // 旧实例不释放就新建会抛 IllegalStateException，之后所有播放都建不出缓存数据源。
        try {
            Context app = c.getApplicationContext();
            File dir = new File(app.getCacheDir(), "media3_video");
            if (dirSize(dir) > 8L * 1024L * 1024L) {
                if (sc != null) {
                    try { sc.release(); } catch (Throwable ignored) {}
                }
                instance = null;
                deleteTree(dir);
                dir.mkdirs();
            }
        } catch (Throwable ignored) {}
    }
}
