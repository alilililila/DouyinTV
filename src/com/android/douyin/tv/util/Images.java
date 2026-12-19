package com.android.douyin.tv.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class Images {
    // 按核数取 3~4 个：2 核老电视给 3，够首屏铺满又不至于互相抢时间片
    private static final int POOL_SIZE = Math.max(3, Math.min(4,
            Runtime.getRuntime().availableProcessors()));
    private static final java.util.concurrent.ThreadPoolExecutor IMAGE_POOL =
            (java.util.concurrent.ThreadPoolExecutor) java.util.concurrent.Executors.newFixedThreadPool(POOL_SIZE, r -> {
                Thread t = new Thread(r, "dytv-img");
                t.setPriority(Thread.MIN_PRIORITY);
                t.setDaemon(true);
                return t;
            });
    private static final int MAX_IMAGE_BYTES = 6 * 1024 * 1024;
    /**
     * 缓存预算：低端机 12MB 上限（RGB_565 + 小图），大内存机 24MB。
     * 全屏封面是 ARGB_8888 的 1080p（约 8MB/张），16MB 只能放两张，翻两下就重新下载。
     */
    private static final int CACHE_BYTES = (int) Math.min(
            (com.android.douyin.tv.ui.Ui.lowEnd() ? 12L : 24L) * 1024L * 1024L,
            Math.max(6L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 10L));
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(CACHE_BYTES) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value == null || value.isRecycled() ? 0 : value.getByteCount();
        }
    };
    /** 同一个 URL 正在加载时，后来的请求挂在这里等结果，避免重复下载和解码。 */
    private static final java.util.Map<String, java.util.List<Runnable>> PENDING =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 下载/解码失败过的 key，短时间内不再重复尝试。 */
    private static final java.util.Map<String, Long> FAILED =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long FAIL_TTL_MS = 8_000L;
    /** 触摸版滚动时不做淡入动画：老 GPU 上省掉大量临时重绘。 */
    private static volatile boolean noFade = false;

    public static void setNoFade(boolean value) {
        noFade = value;
    }

    private Images() {}

    public static void clear() {
        CACHE.evictAll();
    }

    /** 内存吃紧时先砍一半，保留刚看过的封面。 */
    public static void trimToHalf() {
        CACHE.trimToSize(Math.max(0, CACHE.size() / 2));
    }

    public static long usedBytes() {
        return CACHE.size();
    }

    public static int cacheCount() {
        return CACHE.snapshot().size();
    }

    /** 封面这块的活是不是全干完了：没有进行中的请求、也没有排队的。 */
    public static boolean idle() {
        return PENDING.isEmpty()
                && IMAGE_POOL.getActiveCount() == 0
                && IMAGE_POOL.getQueue().isEmpty();
    }

    public static void preload(final String url, final int widthPx) {
        if (url == null || url.isEmpty()) return;
        final String key = url + "#" + widthPx + "#0";
        if (CACHE.get(key) != null) return;
        if (recentlyFailed(key)) return;
        synchronized (PENDING) {
            if (PENDING.containsKey(key)) return;
            PENDING.put(key, new java.util.ArrayList<Runnable>(1));
        }
        IMAGE_POOL.execute(() -> {
            final Bitmap loaded = fetchAndDecode(url, key, widthPx, 0);
            if (loaded == null) markFailed(key);
            java.util.List<Runnable> pending;
            synchronized (PENDING) {
                pending = PENDING.remove(key);
            }
            if (pending != null) {
                for (Runnable r : pending) Async.ui(r);
            }
        });
    }

    public static void load(final String url, final ImageView view, final int widthPx, final int radiusPx) {
        if (url == null || url.isEmpty()) return;
        final String key = url + "#" + widthPx + "#" + radiusPx;
        final Bitmap cached = CACHE.get(key);
        // 已经在显示同一张图：不再碰 ImageView（省掉 setImageBitmap 触发的重绘与动画取消）
        if (cached != null && !cached.isRecycled() && key.equals(view.getTag())
                && view.getDrawable() != null && view.getAlpha() == 1f) {
            return;
        }
        view.setTag(key);
        if (view.getAlpha() != 1f) {
            view.animate().cancel();
            view.setAlpha(1f);
        }
        if (cached != null && !cached.isRecycled()) {
            view.setImageBitmap(cached);
            return;
        }
        if (recentlyFailed(key)) {
            view.setImageDrawable(null);
            return;
        }
        view.setImageDrawable(null);
        // 加入同 key 的等待队列：只让第一个请求真正下载解码
        Runnable apply = () -> {
            if (!key.equals(view.getTag())) return;
            final Bitmap loaded = CACHE.get(key);
            if (loaded != null && !loaded.isRecycled()) {
                view.setImageBitmap(loaded);
                if (!noFade) {
                    view.setAlpha(0f);
                    view.animate().alpha(1f).setDuration(160)
                            .setInterpolator(com.android.douyin.tv.ui.Ui.ease()).start();
                } else {
                    view.setAlpha(1f);
                }
            } else {
                // 这次没拿到图：保持空白，不留上一张的残影，等下次绑定重试
                view.setImageDrawable(null);
            }
        };
        synchronized (PENDING) {
            java.util.List<Runnable> list = PENDING.get(key);
            if (list != null) {
                list.add(apply);
                return;
            }
            list = new java.util.ArrayList<>(2);
            list.add(apply);
            PENDING.put(key, list);
        }
        IMAGE_POOL.execute(() -> {
            // 这里不让路：这是当前视频的封面，用户正等着看
            final Bitmap loaded = fetchAndDecode(url, key, widthPx, radiusPx);
            if (loaded == null) markFailed(key);
            java.util.List<Runnable> pending;
            synchronized (PENDING) {
                pending = PENDING.remove(key);
            }
            // 不管成功失败都要唤醒队列，否则等着的封面会一直空着
            if (pending != null) {
                for (Runnable r : pending) Async.ui(r);
            } else {
                Async.ui(apply);
            }
        });
    }

    private static boolean recentlyFailed(String key) {
        Long at = FAILED.get(key);
        if (at == null) return false;
        if (System.currentTimeMillis() - at < FAIL_TTL_MS) return true;
        FAILED.remove(key);
        return false;
    }

    private static void markFailed(String key) {
        if (FAILED.size() > 256) FAILED.clear();
        FAILED.put(key, System.currentTimeMillis());
    }

    /** 网络偶发抖动很常见，失败再给一次机会，成功率高很多又不至于拖慢首屏。 */
    private static Bitmap fetchAndDecode(String url, String key, int widthPx, int radiusPx) {
        Bitmap first = fetchOnce(url, key, widthPx, radiusPx);
        if (first != null) return first;
        try {
            Thread.sleep(180L);
        } catch (InterruptedException e) {
            return null;
        }
        return fetchOnce(url, key, widthPx, radiusPx);
    }

    private static Bitmap fetchOnce(String url, String key, int widthPx, int radiusPx) {
        Bitmap cached = CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            com.android.douyin.tv.net.Http.Resp resp = com.android.douyin.tv.net.Http.request(
                    "GET", url, com.android.douyin.tv.net.Http.map("Referer", "https://www.douyin.com/"),
                    (byte[]) null, null, true, true);
            if (resp.status >= 400 || resp.bytes == null || resp.bytes.length == 0) return null;
            byte[] data = resp.bytes;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            // 上限给到 1600：全屏封面在 1080p/720p 电视上不会被二次放大发虚；
            // 卡片传进来的宽度本来就小，不受这个上限影响。
            int cap = widthPx > 420 ? Math.min(widthPx, 1600) : 420;
            int targetWidth = widthPx > 0 ? Math.min(widthPx, cap) : 420;
            int sample = 1;
            if (bounds.outWidth > 0) {
                while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            if (radiusPx == 0) {
                // 全屏封面（widthPx 大）用 ARGB_8888：RGB_565 只有 16 位色，
                // 渐变天空/暗部会出色带、发灰，看着就像被糊了一层。卡片小图仍用 565 省内存。
                boolean big = widthPx >= 900 && !com.android.douyin.tv.ui.Ui.lowEnd();
                o.inPreferredConfig = big ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (bmp != null) {
                if (bmp.getWidth() > targetWidth) {
                    int h = Math.max(1, bmp.getHeight() * targetWidth / bmp.getWidth());
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, targetWidth, h, true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
                if (radiusPx != 0) bmp = round(bmp, radiusPx);
                // 解码出来的位图默认按 160dpi 标记，高密度屏上 BitmapDrawable 会把这些图放大
                // (放大倍数 = 屏幕dpi/160)，于是"按像素定好尺寸"的 ImageView 里图片会溢出、压到旁边的文字。
                // 这里把密度标成屏幕密度，图片的固有尺寸就等于它的像素尺寸。
                bmp.setDensity(android.content.res.Resources.getSystem()
                        .getDisplayMetrics().densityDpi);
                CACHE.put(key, bmp);
                return bmp;
            }
        } catch (OutOfMemoryError oom) {
            trimToHalf();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] read(HttpURLConnection c) throws Exception {
        try (InputStream is = c.getInputStream()) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > MAX_IMAGE_BYTES) return null;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static Bitmap round(Bitmap src, int radiusPx) {
        int w = src.getWidth(), h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new android.graphics.BitmapShader(src, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
        Path path = new Path();
        if (radiusPx < 0) {
            canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, paint);
        } else {
            path.addRoundRect(new RectF(0, 0, w, h), radiusPx, radiusPx, Path.Direction.CW);
            canvas.drawPath(path, paint);
        }
        src.recycle();
        return out;
    }

    public static Bitmap qr(String text, int size) {
        try {
            java.util.Map<com.google.zxing.EncodeHintType, Object> hints = new java.util.HashMap<>();
            hints.put(com.google.zxing.EncodeHintType.MARGIN, 1);
            com.google.zxing.qrcode.QRCodeWriter writer = new com.google.zxing.qrcode.QRCodeWriter();
            com.google.zxing.common.BitMatrix matrix = writer.encode(
                    text, com.google.zxing.BarcodeFormat.QR_CODE, size, size, hints);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    bmp.setPixel(x, y, matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF);
                }
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }
}
