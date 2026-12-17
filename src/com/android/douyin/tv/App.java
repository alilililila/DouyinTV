package com.android.douyin.tv;

import android.app.Application;

import com.android.douyin.tv.net.CookieStore;
import com.android.douyin.tv.net.DouyinApi;
import com.android.douyin.tv.util.Diag;
import com.android.douyin.tv.util.Images;
import com.android.douyin.tv.util.ShareHub;
import com.android.douyin.tv.util.Store;
import com.android.douyin.tv.util.VideoCache;

public class App extends Application {
    private static App instance;
    private DouyinApi api;
    private Store store;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        enableLegacyTls();
        Diag.init(this);
        final Thread.UncaughtExceptionHandler prevHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                Diag.e("crash", "Uncaught on " + t.getName(), e);
                java.io.File f = new java.io.File(getCacheDir(), "last_crash.txt");
                try (java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.FileWriter(f))) {
                    pw.println("Thread: " + t.getName());
                    e.printStackTrace(pw);
                }
                // 再往外部存储写一份，电视上用文件管理器能直接看到
                try {
                    java.io.File pub = new java.io.File(
                            android.os.Environment.getExternalStorageDirectory(), "DouyinTV-crash.txt");
                    try (java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.FileWriter(pub, false))) {
                        pw.println("SDK=" + android.os.Build.VERSION.SDK_INT + " time=" + new java.util.Date());
                        pw.println("Thread: " + t.getName());
                        e.printStackTrace(pw);
                    }
                } catch (Throwable ignored2) { }
            } catch (Throwable ignored) {}
            if (prevHandler != null) prevHandler.uncaughtException(t, e);
        });
        store = new Store(this);
        api = new DouyinApi(new CookieStore(this));
        // 触摸版滚动列表很长，逐张淡入在老 GPU 上很费，直接上屏
        com.android.douyin.tv.util.Images.setNoFade(com.android.douyin.tv.ui.Ui.hasTouch(this));
        // 缓存目录若有孤儿分片（索引丢失/进程被杀），会一路涨到几百 M，启动时先对账清掉。
        // 放到后台做：目录里文件多时主线程等不起，而首次播放远在后面。
        // 顺手把 SimpleCache 建起来：它要扫目录+开索引库，冷启动第一次播放时在主线程做要白等几百毫秒，
        // 这里先建好，首播直接拿到现成的（必须排在 trim 之后：trim 要求还没建过实例）。
        new Thread(() -> {
            try {
                com.android.douyin.tv.util.VideoCache.trimOnStart(App.this);
            } catch (Throwable ignored) {
            }
            try {
                com.android.douyin.tv.util.VideoCache.cache(App.this);
            } catch (Throwable ignored) {
            }
        }, "cache-trim").start();
        ShareHub.start(store);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    api.bootstrap();
                    // 冷启动校验一次登录态：服务端已踢掉的 sessionid 会被标记，
                    // 之后 loggedIn() 返回 false，各页面正确显示未登录。
                    if (api.loggedIn()) api.selfName();
                } catch (Exception ignored) {
                }
                while (true) {
                    try {
                        Thread.sleep(15 * 60 * 1000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        api.bootstrap();
                        if (api.loggedIn()) api.selfName();
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "session-heartbeat").start();
    }

    public static App get() {
        return instance;
    }

    /** Android 4.4（API 19）默认不启用 TLS 1.2，这里给 HttpsURLConnection 换上 TLS 1.2 工厂。 */
    private void enableLegacyTls() {
        if (android.os.Build.VERSION.SDK_INT >= 21) return;
        try {
            javax.net.ssl.TrustManagerFactory tmf =
                    javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            tmf.init((java.security.KeyStore) null);
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLSv1.2");
            ctx.init(null, tmf.getTrustManagers(), new java.security.SecureRandom());
            javax.net.ssl.HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
        } catch (Throwable ignored) {}
    }

    /** 取走上一次崩溃记录（读一次即删），用于启动时提示用户。 */
    public static String takePendingCrash() {
        if (instance == null) return null;
        try {
            java.io.File f = new java.io.File(instance.getCacheDir(), "last_crash.txt");
            if (!f.isFile()) return null;
            StringBuilder sb = new StringBuilder();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            try {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            } finally {
                r.close();
            }
            f.delete();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    public DouyinApi api() {
        return api;
    }

    public Store store() {
        return store;
    }

    /**
     * 系统内存吃紧时先丢图片缓存、停掉视频预载：
     * 老电视堆只有 128MB，封面位图是最大的一块可回收内存，留着只会被 LMK 杀进程。
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // 只是切到后台：用户随时会回来，清了反而要重新下封面
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return;
        // CRITICAL(15) 和 BACKGROUND(40) 不是同一个数量级，分开判
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
                || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            Images.clear();
            VideoCache.cancelPreload();
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            // 只是偏低：砍一半图就够，别把预载也停了，否则下一条又要现下
            Images.trimToHalf();
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        Images.clear();
        VideoCache.cancelPreload();
    }
}
