package com.android.douyin.tv.net;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.model.Friend;
import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.model.UserProfile;
import com.android.douyin.tv.util.Diag;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DouyinApi {
    private static final String HOST = "https://www.douyin.com";
    /** Passport calls must use the same origin as the web client, or the phone flow will not bind the QR token. */
    private static final String LOGIN_HOST = HOST;
    private static final String LIVE_HOST = "https://live.douyin.com";
    private static final String MOBILE_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";
    private static final Pattern SHARE_PAGE_DATA = Pattern.compile(
            "window\\._ROUTER_DATA\\s*=\\s*(\\{.*?\\})\\s*;?\\s*</script>", Pattern.DOTALL);

    /** Webmssdk environment fingerprint; without it the passport QR poll is risk-blocked (4031). */
    private static final String ACCOUNT_SDK_INFO = decodeXor5("7e276d64776172647760466a6b66707777606b667c273f3437292772606761776c736077273f63646976602927666d776a686061776c736077273f63646976602927766d60696961776c736077273f63646976602927756970626c6b76273f3029276c6b6b60774d606c626d71273f32323529276c6b6b6077526c61716d273f3437323729276a707160774d606c626d71273f3529276a70716077526c61716d273f3529277260676269273f7e2773606b616a77273f27426a6a626960254c6b662b252d486c66776a766a63712c27292777606b6160776077273f27444b424940252d486c66776a766a63712925486c66776a766a6371254764766c662557606b6160772541776c736077252d357d3535353535353d462c25416c77606671364134342573765a305a352575765a305a35292541364134342c277829276470716a6864716c6a6b273f7e2776273f27353535353535353527292766273f273535353427292775273f27353535353535352729277634273f2735353535353535352729276634273f27353535352729277534273f273527782927756077636a7768646b6660273f7e27716c68604a776c626c6b273f34323c31333031313334333d3d2b322927707660614f564d606475566c7f60273f34313c34363333303129276b64736c6264716c6a6b516c686c6b62273f7e276160666a616061476a617c566c7f60273f3c343c3235362927606b71777c517c7560273f276b64736c6264716c6a6b2729276c6b6c716c64716a77517c7560273f276b64736c6264716c6a6b2729276b646860273f276d717175763f2a2a7272722b616a707c6c6b2b666a682a27292777606b61607747696a666e6c6b62567164717076273f276b6a6b2867696a666e6c6b62272927766077736077516c686c6b62273f2766616b286664666d602960616260296a776c626c6b296c6b6b60772971715a646272272927627069605671647771273f3d31362b3029276270696041707764716c6a6b273f34372b307878292767776a72766077273f7e2771273f27373d303c3231313033313c3234272927676c715a75776a716a666a69273f276364697660272927676c715a6d6069756077273f63646976607878");

    private final CookieStore cookies;
    private final TicketGuard ticketGuard;
    private final java.util.concurrent.atomic.AtomicLong likeRevision = new java.util.concurrent.atomic.AtomicLong();
    private final Map<String, Boolean> likedInSession =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Boolean> followedInSession =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String lastLikeError = "";
    private volatile boolean lastLikeAuthError = false;
    private final Set<String> reportedWatchIds = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Object watchReportLock = new Object();
    private volatile boolean watchReportDisabled = false;
    private final AtomicInteger watchReportFailures = new AtomicInteger();
    private String watchReportSessionId;
    private int watchReportSessionVersion;
    private int refreshIndex = 1;
    private int liveFeedOffset = 0;
    private int liveFollowOffset = 0;
    private volatile long initializedAt;
    private final java.util.concurrent.locks.ReentrantLock bootstrapLock =
            new java.util.concurrent.locks.ReentrantLock();
    private volatile JSONObject cachedSelfUser;
    private volatile long selfUserAt;

    public DouyinApi(CookieStore cookies) {
        this.cookies = cookies;
        ticketGuard = new TicketGuard(cookies);
        String ms = cookies.get("msToken");
        msTokenCaptured = cookies.isMsCaptured() || (ms != null && ms.length() > 120);
    }

    public CookieStore cookies() {
        return cookies;
    }

    public void bootstrap() throws IOException {
        bootstrap(false);
    }

    public void bootstrap(boolean force) throws IOException {
        bootstrap(force, 8000L);
    }

    /**
     * 登录页使用：后台心跳线程可能正在 bootstrap，最多等 2 秒；
     * 拿不到锁就直接继续，二维码请求不能再被别的线程无限期卡住。
     */
    public void bootstrapQuick() throws IOException {
        bootstrap(false, 2000L);
    }

    private void bootstrap(boolean force, long maxWaitMs) throws IOException {
        if (!force && isBootstrapFresh()) return;
        boolean locked;
        try {
            locked = bootstrapLock.tryLock(Math.max(0L, maxWaitMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (!locked) {
            android.util.Log.d("dytvlogin", "bootstrap busy, continue without waiting");
            return;
        }
        try {
            doBootstrap(force);
        } finally {
            bootstrapLock.unlock();
        }
    }

    private boolean isBootstrapFresh() {
        return initializedAt != 0
                && android.os.SystemClock.elapsedRealtime() - initializedAt < 60000L
                && cookies.lastWebBootstrapMs() != 0L
                && System.currentTimeMillis() - cookies.lastWebBootstrapMs() <= 30 * 60 * 1000L;
    }

    private void doBootstrap(boolean force) throws IOException {
        long wall = System.currentTimeMillis();
        boolean staleWeb = cookies.lastWebBootstrapMs() == 0L
                || wall - cookies.lastWebBootstrapMs() > 30 * 60 * 1000L;

        if (force || staleWeb || !cookies.has("__ac_nonce") || !msTokenCaptured) {
            try {
                Http.Resp home = Http.get(HOST + "/",
                        Http.map("Accept", "text/html,application/xhtml+xml"), cookies);
                captureResponseMeta(home);
                cookies.markWebBootstrap();
            } catch (Exception ignored) {
            }
        }
        boolean staleTtwid = cookies.lastTtwidMs() == 0L
                || wall - cookies.lastTtwidMs() > 12 * 3600 * 1000L;
        if (force || !cookies.has("ttwid") || staleTtwid) {
            registerTtwid();
        }
        if (!cookies.has("msToken")) cookies.put("msToken", rand(107));
        if (!cookies.has("UIFID_TEMP")) cookies.put("UIFID_TEMP", hex(80));
        if (!cookies.has("s_v_web_id")) cookies.put("s_v_web_id", verifyFp());
        if (cookies.get("webid") == null || cookies.get("webid").isEmpty()) fetchWebId();
        initializedAt = android.os.SystemClock.elapsedRealtime();
    }

    /** 网页端每个请求都会带 webid/uifid；写操作（点赞等）缺 webid 会被静默拒绝。 */
    private void fetchWebId() {
        try {
            String body = "{\"app_id\":6383,\"url\":\"" + HOST + "/\",\"user_agent\":\""
                    + Http.UA + "\",\"referer\":\"\",\"user_unique_id\":\"\"}";
            Map<String, String> h = Http.map("Content-Type", "application/json");
            Http.Resp r = Http.postForm("https://mcs.zijieapi.com/webid", h, body, null);
            JSONObject o = json(r);
            String id = o == null ? "" : o.optString("web_id", "");
            if (id.matches("[0-9]{6,25}")) cookies.put("webid", id);
        } catch (Exception ignored) {
        }
    }

    private void registerTtwid() {
        try {
            String body = "{\"aid\":10006,\"service\":\"sso.douyin.com\",\"needFid\":false,"
                    + "\"union\":true,\"unionHost\":\"https://ttwid.bytedance.com\",\"migrate_info\":null,\"fid\":\"\"}";
            Map<String, String> h = Http.map("Content-Type", "application/json",
                    "Accept", "application/json, text/plain, */*");
            Http.Resp r = Http.postForm("https://ttwid.bytedance.com/ttwid/union/register/", h, body, cookies);
            JSONObject o = json(r);
            String redirect = o == null ? "" : o.optString("redirect_url", "");
            if (redirect.startsWith("http")) {
                Http.get(redirect, Http.map("Accept", "application/json, text/plain, */*"), cookies);
            }
            if (cookies.has("ttwid")) cookies.markTtwid();
        } catch (Exception ignored) {
        }
    }

    public boolean loggedIn() {
        return loginSessionVersion() != 0;
    }

    /** A process-local identifier for the current login, or zero while signed out. */
    public int loginSessionVersion() {
        synchronized (watchReportLock) {
            String sid = cookies.get("sessionid");
            if (sid == null || sid.isEmpty()) sid = cookies.get("sessionid_ss");
            if (sid != null && (sid.isEmpty() || sid.equals(cookies.readInvalidSession()))) sid = null;
            if (!java.util.Objects.equals(watchReportSessionId, sid)) resetWatchReports(sid);
            return sid == null ? 0 : watchReportSessionVersion;
        }
    }

    private void resetWatchReports(String sessionId) {
        watchReportSessionId = sessionId;
        watchReportSessionVersion++;
        reportedWatchIds.clear();
        watchReportDisabled = false;
        watchReportFailures.set(0);
    }

    private Map<String, String> base() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("device_platform", "webapp");
        p.put("aid", "6383");
        p.put("channel", "channel_pc_web");
        p.put("pc_client_type", "1");
        p.put("version_code", "190500");
        p.put("version_name", "19.5.0");
        p.put("cookie_enabled", "true");
        p.put("screen_width", "1536");
        p.put("screen_height", "864");
        p.put("browser_language", "zh-CN");
        p.put("browser_platform", "Win32");
        p.put("browser_name", "Chrome");
        p.put("browser_version", "131.0.0.0");
        p.put("browser_online", "true");
        p.put("engine_name", "Blink");
        p.put("engine_version", "131.0.0.0");
        p.put("os_name", "Windows");
        p.put("os_version", "10");
        p.put("cpu_core_num", "16");
        p.put("device_memory", "8");
        p.put("platform", "PC");
        p.put("downlink", "10");
        p.put("effective_type", "4g");
        p.put("round_trip_time", "50");
        String webid = cookies.get("webid");
        if (webid != null && !webid.isEmpty()) p.put("webid", webid);
        String uifid = cookies.get("UIFID");
        if (uifid == null || uifid.isEmpty()) uifid = cookies.get("UIFID_TEMP");
        if (uifid != null && !uifid.isEmpty()) p.put("uifid", uifid);
        return p;
    }

    private Map<String, String> headers(String referer, boolean argus) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json, text/plain, */*");
        h.put("Referer", referer);
        h.put("Origin", referer.startsWith(LIVE_HOST) ? LIVE_HOST : HOST);
        if (argus) {
            h.put("x-tt-argus", "1");
            String uifid = cookies.get("UIFID");
            if (uifid == null) uifid = cookies.get("UIFID_TEMP");
            if (uifid != null && !uifid.isEmpty()) h.put("uifid", uifid);
        }
        return h;
    }

    private Http.Resp getJson(String host, String path, Map<String, String> params, String referer, boolean argus) throws IOException {
        String qs = Http.query(params);
        String full = path + "?" + qs + "&a_bogus=" + Http.enc(Abogus.sign(qs));
        Http.Resp r = Http.get(host + full, headers(referer, argus), cookies);
        captureResponseMeta(r);
        return r;
    }

    /** GET for protected endpoints: adds ticket-guard signature and session dTrait. */
    private Http.Resp getAuthedJson(String host, String path, Map<String, String> params, String referer) throws IOException {
        String qs = Http.query(params);
        String full = path + "?" + qs + "&a_bogus=" + Http.enc(Abogus.sign(qs));
        Map<String, String> h = headers(referer, true);
        try {
            h.putAll(ticketGuard.headers(path));
        } catch (Exception e) {
            try { h.putAll(ticketGuard.publicHeaders()); } catch (Exception ignored) {}
        }
        if (sessionDtrait == null) sessionDtrait = Dtrait.build();
        h.put("x-tt-session-dtrait", sessionDtrait);
        Http.Resp r = Http.get(host + full, h, cookies);
        captureResponseMeta(r);
        return r;
    }

    private JSONObject json(Http.Resp r) {
        if (r == null || r.text == null) return null;
        try {
            return new JSONObject(r.text);
        } catch (Exception e) {
            return null;
        }
    }

    public static final class SearchPageResult {
        public final List<Aweme> items = new ArrayList<>();
        public int nextOffset;
        public boolean hasMore;
        public String searchId = "";
        public String backtrace = "";
        public boolean verificationRequired;
        public int httpStatus;
        public String debugNote = "";
    }

    public SearchPageResult searchVideos(String keyword, int offset, String searchId) throws IOException {
        return searchVideos(keyword, offset, searchId, "");
    }

    private static final Object SEARCH_LOCK = new Object();
    /** 搜索是风控最敏感的接口：两次请求间隔 3.6~4.5 秒随机抖动，触发风控后按倍数退避。 */
    private static final long SEARCH_MIN_GAP_MS = 3600L;
    private static final long SEARCH_JITTER_MS = 900L;
    private static final long SEARCH_BLOCK_MS = 60_000L;
    private static final long SEARCH_BLOCK_MAX_MS = 900_000L;
    private static final long SEARCH_CACHE_MS = 600_000L;
    private static int searchBlockStreak;
    private static long searchLastAt;
    private static long searchBlockedUntil;

    private static final class CachedSearch {
        final SearchPageResult result;
        final long at;

        CachedSearch(SearchPageResult result) {
            this.result = result;
            this.at = System.currentTimeMillis();
        }
    }

    private static final LinkedHashMap<String, CachedSearch> SEARCH_CACHE =
            new LinkedHashMap<String, CachedSearch>(8, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                    return size() > 12;
                }
            };

    public SearchPageResult searchVideos(String keyword, int offset, String searchId, String backtrace) throws IOException {
        SearchPageResult res = new SearchPageResult();
        res.nextOffset = offset;
        if (keyword == null) return res;
        String kw = keyword.trim();
        if (kw.isEmpty()) return res;
        bootstrap();

        // 缓存按登录态分开：游客搜到的页不能顶给登录态（反之亦然），否则状态字段是错的
        final String cacheKey = (loggedIn() ? "u:" : "g:") + kw + "|" + offset + "|"
                + (searchId == null ? "" : searchId);
        synchronized (SEARCH_LOCK) {
            long now = System.currentTimeMillis();
            if (now < searchBlockedUntil) {
                // 冷却期不再打接口（越试越黑），但同关键词的旧结果先顶上，界面不至于一片空白
                CachedSearch stale = SEARCH_CACHE.get(cacheKey);
                if (stale != null) {
                    res.items.addAll(stale.result.items);
                    res.nextOffset = stale.result.nextOffset;
                    res.hasMore = stale.result.hasMore;
                    res.searchId = stale.result.searchId;
                    res.backtrace = stale.result.backtrace;
                    res.debugNote = "cooldown, showing cached page";
                    return res;
                }
                res.verificationRequired = true;
                res.debugNote = "cooldown remaining=" + ((searchBlockedUntil - now) / 1000) + "s";
                return res;
            }
            CachedSearch cached = SEARCH_CACHE.get(cacheKey);
            if (cached != null && now - cached.at < SEARCH_CACHE_MS) return cached.result;
            long wait = searchLastAt + SEARCH_MIN_GAP_MS
                    + (long) (Math.random() * SEARCH_JITTER_MS) - now;
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            searchLastAt = System.currentTimeMillis();
        }

        // Primary: general/search/single with aweme_video_web, ticket-guard headers like the web client.
        boolean ok = querySearchEndpoint("/aweme/v1/web/general/search/single/", "aweme_video_web", "tab_search",
                kw, offset, searchId, backtrace, HOST + "/search", true, false, res);
        // 匿名会话被打上 verify_check 时，用登录态的 ticket-guard 头再打一次，成功率明显高一些
        if (!ok && res.verificationRequired && loggedIn()) {
            res.verificationRequired = false;
            res.items.clear();
            ok = querySearchEndpoint("/aweme/v1/web/general/search/single/", "aweme_video_web", "tab_search",
                    kw, offset, searchId, backtrace, HOST + "/search", true, true, res);
        }
        if (ok) {
            rememberSearchResult(cacheKey, res);
            return res;
        }
        // 被 verify_check 拦下时不再换端点硬打：备用端点同样吃整套风控，
        // 多打两次只会把账号打得更黑。真被拦就进冷却，让用户过一会儿再搜。
        if (!res.verificationRequired && offset == 0 && res.items.isEmpty()) {
            boolean ok2 = querySearchEndpoint("/aweme/v1/web/search/item/", "aweme_video_web", "tab_search",
                    kw, offset, searchId, backtrace, HOST + "/search/" + Http.enc(kw) + "?type=video", true, false, res);
            if (!ok2 && res.verificationRequired && loggedIn()) {
                res.verificationRequired = false;
                ok2 = querySearchEndpoint("/aweme/v1/web/search/item/", "aweme_video_web", "tab_search",
                        kw, offset, searchId, backtrace, HOST + "/search/" + Http.enc(kw) + "?type=video", true, true, res);
            }
        }
        rememberSearchResult(cacheKey, res);
        return res;
    }

    private void rememberSearchResult(String cacheKey, SearchPageResult res) {
        synchronized (SEARCH_LOCK) {
            long now = System.currentTimeMillis();
            if (res.verificationRequired) {
                // 连续被风控就按倍数拉长静默期，避免越刷越黑
                long block = SEARCH_BLOCK_MS << Math.min(searchBlockStreak, 4);
                if (block > SEARCH_BLOCK_MAX_MS) block = SEARCH_BLOCK_MAX_MS;
                searchBlockStreak++;
                searchBlockedUntil = now + block;
                // 不清缓存：冷却期拿同关键词的旧结果顶一下，比整页空白体验好
                Diag.w("search", "verify_check, cooldown " + (block / 1000) + "s");
            } else if (!res.items.isEmpty()) {
                searchBlockStreak = 0;
                SEARCH_CACHE.put(cacheKey, new CachedSearch(res));
            }
        }
    }

    /** 还剩多少秒才能再搜（0 表示现在可以）。 */
    public long searchCooldownSeconds() {
        synchronized (SEARCH_LOCK) {
            long left = searchBlockedUntil - System.currentTimeMillis();
            return left <= 0 ? 0 : (left + 999) / 1000;
        }
    }

    private boolean querySearchEndpoint(String path, String channel, String source,
                                        String keyword, int offset, String searchId, String backtrace,
                                        String referer, boolean argus, boolean authed,
                                        SearchPageResult out) throws IOException {
        Map<String, String> p = base();
        p.put("search_channel", channel);
        p.put("enable_history", "1");
        p.put("keyword", keyword);
        p.put("search_source", source);
        p.put("query_correct_type", "1");
        p.put("is_filter_search", "0");
        p.put("from_group_id", "");
        p.put("offset", String.valueOf(Math.max(0, offset)));
        p.put("count", "20");
        p.put("need_filter_settings", "0");
        p.put("list_type", "single");
        p.put("disable_rs", "0");
        if (searchId != null && !searchId.isEmpty()) p.put("search_id", searchId);
        if (backtrace != null && !backtrace.isEmpty()) p.put("backtrace", backtrace);
        String ms = cookies.get("msToken");
        if (ms != null && !ms.isEmpty()) p.put("msToken", ms);

        Http.Resp r = authed ? getAuthedJson(HOST, path, p, referer) : getJson(HOST, path, p, referer, argus);
        out.httpStatus = r == null ? -1 : r.status;
        JSONObject o = json(r);
        if (o == null) {
            out.debugNote = "null-json status=" + out.httpStatus;
            // 200 却给空包，是抖音搜索最常见的静默风控形态
            if (out.httpStatus == 200) out.verificationRequired = true;
            com.android.douyin.tv.util.Diag.w("search", path + " kw=" + keyword + " " + out.debugNote);
            return false;
        }
        JSONObject nilInfo = o.optJSONObject("search_nil_info");
        String nilType = nilInfo == null ? "" : nilInfo.optString("search_nil_type", "");
        if ("verify_check".equals(nilType) || "verify_code".equals(nilType)
                || "risk_control".equals(nilType) || "captcha".equals(nilType)) {
            out.verificationRequired = true;
        }
        JSONObject biz = o.optJSONObject("business_config");
        JSONObject nextPage = biz != null ? biz.optJSONObject("next_page") : null;
        if (nextPage != null) {
            String sid = nextPage.optString("search_id", "");
            if (!sid.isEmpty()) out.searchId = sid;
            String bt = nextPage.optString("backtrace", "");
            if (!bt.isEmpty()) out.backtrace = bt;
        }
        if (out.searchId.isEmpty()) {
            JSONObject logPb = o.optJSONObject("log_pb");
            if (logPb != null && !logPb.optString("impr_id", "").isEmpty()) {
                out.searchId = logPb.optString("impr_id", "");
            } else {
                JSONObject extra = o.optJSONObject("extra");
                if (extra != null && !extra.optString("logid", "").isEmpty()) {
                    out.searchId = extra.optString("logid", "");
                }
            }
        }
        int cursor = nextPage != null && nextPage.optInt("cursor", 0) > 0 ? nextPage.optInt("cursor")
                : (nextPage != null && nextPage.optInt("offset", 0) > 0 ? nextPage.optInt("offset")
                : o.optInt("cursor", offset + 20));
        out.nextOffset = cursor > offset ? cursor : offset + 20;
        int hasMoreVal = biz != null && biz.has("has_more") ? biz.optInt("has_more", 0) : o.optInt("has_more", 0);
        out.hasMore = hasMoreVal != 0 || o.optBoolean("has_more", false);

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Aweme existing : out.items) seen.add(existing.id);
        int rawCount = 0;
        for (String arrKey : new String[]{"data", "search_item_list", "aweme_list"}) {
            JSONArray data = o.optJSONArray(arrKey);
            if (data == null) continue;
            rawCount += data.length();
            for (int i = 0; i < data.length(); i++) {
                JSONObject row = data.optJSONObject(i);
                if (row == null) continue;
                JSONObject info = row.optJSONObject("aweme_info");
                if (info == null && row.has("aweme_id")) info = row;
                if (info == null) continue;
                Aweme a = Aweme.from(info);
                if (a != null && !a.id.isEmpty() && !a.isAd && !a.images && a.playable() && seen.add(a.id)) {
                    out.items.add(a);
                }
            }
        }
        int statusCode = o.optInt("status_code", 0);
        if (statusCode == 2154 || statusCode == 10000 || statusCode == 8) out.verificationRequired = true;
        String msg = o.optString("status_msg", "");
        out.debugNote = "sc=" + statusCode + " nil=" + nilType + " raw=" + rawCount
                + " playable=" + out.items.size() + (msg.isEmpty() ? "" : " msg=" + msg);
        com.android.douyin.tv.util.Diag.i("search", path + " kw=" + keyword
                + " offset=" + offset + " " + out.debugNote + " more=" + out.hasMore);
        return !out.items.isEmpty();
    }

    public List<Aweme> feed(int count) throws IOException {
        return feed(count, null, true, this::nextRefreshIndex);
    }

    public interface FeedRefreshIndex {
        int next();
    }

    private static final Object FEED_PACE_LOCK = new Object();
    private static long lastFeedAt;

    private synchronized int nextRefreshIndex() {
        int next = refreshIndex;
        refreshIndex = next == 9999 ? 1 : next + 1;
        return next;
    }

    public List<Aweme> feed(int count, Set<String> excludeIds, boolean firstPage,
                            FeedRefreshIndex refreshIndices) throws IOException {
        // 推荐流相邻两次请求至少隔 0.65~0.95 秒：补量循环、快速重试、切页都不会连打
        synchronized (FEED_PACE_LOCK) {
            long wait = lastFeedAt + 650L + (long) (Math.random() * 300L) - System.currentTimeMillis();
            if (wait > 0 && wait < 2000L) {
                try { Thread.sleep(wait); } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            lastFeedAt = System.currentTimeMillis();
        }
        bootstrap();
        List<Aweme> out = new ArrayList<>();
        List<Aweme> lastPlayableFallback = Collections.emptyList();
        Set<String> batchSeen = new HashSet<>();
        int reqCount = Math.max(count, 16);
        for (int attempt = 0; attempt < 4 && out.size() < Math.min(count, 6); attempt++) {
            int refreshIdx = refreshIndices.next();
            String pullType = firstPage && attempt == 0 ? "0" : "2";
            Map<String, String> p = base();
            p.put("count", String.valueOf(reqCount));
            p.put("offset", "0");
            p.put("type", "0");
            p.put("max_cursor", "0");
            p.put("min_cursor", "0");
            p.put("refresh_index", String.valueOf(refreshIdx));
            p.put("video_type_select", "1");
            p.put("aweme_publish_time", "0");
            p.put("pull_type", pullType);
            p.put("tag_id", "");
            p.put("music_id", "");
            p.put("msToken", cookies.get("msToken"));
            String attemptInfo = "attempt=" + (attempt + 1) + " pullType=" + pullType
                    + " refreshIdx=" + refreshIdx;
            JSONObject o;
            try {
                o = json(getJson(HOST, "/aweme/v1/web/tab/feed/", p, HOST + "/", false));
            } catch (IOException e) {
                Diag.i("feed", attemptInfo + " raw=0 filteredDup=0 fresh=0 error="
                        + e.getClass().getSimpleName());
                if (out.isEmpty() && (!firstPage || lastPlayableFallback.isEmpty())) throw e;
                break;
            }
            JSONArray arr = o == null ? null : o.optJSONArray("aweme_list");
            int raw = arr == null ? 0 : arr.length();
            int filteredDup = 0;
            int before = out.size();
            List<Aweme> playable = new ArrayList<>();
            Set<String> responseIds = new HashSet<>();
            // 设置里打开「播放流显示图文」才收图文；默认仍然只要视频，列表更紧凑也省得白占一条
            final boolean keepImages = com.android.douyin.tv.App.get().store().imagesInFeed();
            final boolean filterPortrait = com.android.douyin.tv.App.get().store().filterPortrait();
            for (Aweme a : Aweme.list(arr)) {
                boolean imagePost = a.images && keepImages && !a.imageUrls.isEmpty();
                if (!imagePost && (!a.playable() || a.images)) continue;
                if (!imagePost && filterPortrait && isPortraitVideo(a)) continue;
                if (responseIds.add(a.id)) playable.add(a);
                if (!batchSeen.add(a.id) || (excludeIds != null && excludeIds.contains(a.id))) {
                    filteredDup++;
                } else {
                    out.add(a);
                }
            }
            if (!playable.isEmpty()) lastPlayableFallback = playable;
            Diag.i("feed", attemptInfo + " raw=" + raw + " filteredDup=" + filteredDup
                    + " fresh=" + (out.size() - before));
            if (raw == 0) break;
        }
        if (firstPage && out.isEmpty() && !lastPlayableFallback.isEmpty()) {
            Diag.w("feed", "all items filtered by seen cache, falling back to raw=" + lastPlayableFallback.size());
            return lastPlayableFallback;
        }
        return out;
    }

    public List<LiveRoom> liveFeed(int count) throws IOException {
        return liveList("/webcast/feed/", count, true);
    }

    /** 播放流过滤竖屏用：宽高比明确为竖向的才算，拿不到尺寸的不误杀。 */
    private static boolean isPortraitVideo(Aweme a) {
        return a != null && a.videoWidth > 0 && a.videoHeight > a.videoWidth;
    }

    /** 关注流最近一次探测的细节，界面上出错时直接带出来，省得只能看日志。 */
    public volatile String lastFollowDebug = "";

    /**
     * 关注流：登录态接口，只返回自己关注的人发的视频。
     * 抖音这个端点对签名组合比较挑（普通 a_bogus / argus / ticket-guard 三种都见过能出数的版本），
     * 所以按顺序各试一次，谁能出数据就用谁；全空就把每次的 HTTP 状态与 status_code 记下来。
     */
    public List<Aweme> followFeed(int count) throws IOException {
        lastFollowDebug = "";
        if (!loggedIn()) return Collections.emptyList();
        bootstrap();
        final boolean filterPortrait = com.android.douyin.tv.App.get().store().filterPortrait();
        StringBuilder log = new StringBuilder();
        String[] modes = {"argus", "plain", "authed"};
        List<Aweme> noUrlFallback = Collections.emptyList();
        for (String mode : modes) {
            JSONArray arr = followFeedOnce(count, mode, log);
            if (arr == null) continue;
            int raw = arr.length();
            int parsed = 0, images = 0, playable = 0;
            List<Aweme> out = new ArrayList<>();
            List<Aweme> noUrl = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < raw; i++) {
                Aweme a = unwrapAweme(arr.optJSONObject(i));
                if (a == null || a.id.isEmpty() || !seen.add(a.id)) continue;
                parsed++;
                if (a.images) {
                    images++;
                    // 图文同样占一条流位置，设置里开关打开才收
                    if (com.android.douyin.tv.App.get().store().imagesInFeed() && !a.imageUrls.isEmpty()) out.add(a);
                    continue;
                }
                if (filterPortrait && isPortraitVideo(a)) continue;
                if (a.playable()) {
                    playable++;
                    out.add(a);
                } else {
                    // 没有播放地址（关注流偶尔给的是直播回放/待转码的卡），先留着
                    noUrl.add(a);
                }
            }
            log.append(mode).append(":raw").append(raw).append("/parsed").append(parsed)
                    .append("/img").append(images).append("/play").append(playable).append("; ");
            if (!out.isEmpty()) {
                Diag.i("follow", mode + " → " + out.size() + " items; " + log);
                lastFollowDebug = "";
                return out;
            }
            if (noUrlFallback.isEmpty() && !noUrl.isEmpty()) noUrlFallback = noUrl;
        }
        if (!noUrlFallback.isEmpty()) {
            // 解析得出来但没有直链：交给播放器自己再试一次解析，比直接说"拉不到"有用
            Diag.w("follow", "only no-url items: " + noUrlFallback.size() + "; " + log);
            lastFollowDebug = log.toString();
            return noUrlFallback;
        }
        lastFollowDebug = log.toString();
        Diag.w("follow", "all modes empty: " + lastFollowDebug);
        return Collections.emptyList();
    }

    /**
     * 关注流的卡片有时会在外面再包一层（aweme_info / aweme / aweme_detail），
     * 直接按顶层解析会全部拿不到 id，看起来像"接口没数据"。
     */
    private static Aweme unwrapAweme(JSONObject item) {
        if (item == null) return null;
        Aweme direct = Aweme.from(item);
        if (direct != null && !direct.id.isEmpty()) return direct;
        String[] keys = {"aweme_info", "aweme", "aweme_detail", "item", "card_aweme"};
        for (String key : keys) {
            JSONObject inner = item.optJSONObject(key);
            if (inner == null) continue;
            Aweme a = Aweme.from(inner);
            if (a != null && !a.id.isEmpty()) return a;
        }
        return null;
    }

    private JSONArray followFeedOnce(int count, String mode, StringBuilder log) {
        Map<String, String> p = base();
        p.put("count", String.valueOf(Math.max(count, 10)));
        p.put("offset", "0");
        p.put("type", "0");
        p.put("max_cursor", "0");
        p.put("min_cursor", "0");
        p.put("refresh_index", "1");
        p.put("video_type_select", "1");
        p.put("aweme_publish_time", "0");
        p.put("pull_type", "argus".equals(mode) ? "1" : "0");
        p.put("filterGids", "");
        p.put("need_toutiao_switch", "0");
        p.put("tag_id", "");
        p.put("music_id", "");
        p.put("msToken", cookies.get("msToken"));
        final String path = "/aweme/v1/web/follow/feed/";
        try {
            Http.Resp r;
            if ("authed".equals(mode)) {
                r = getAuthedJson(HOST, path, p, HOST + "/follow");
            } else {
                r = getJson(HOST, path, p, "argus".equals(mode) ? HOST + "/follow" : HOST + "/",
                        "argus".equals(mode));
            }
            String body = r == null ? null : r.text;
            int len = body == null ? 0 : body.trim().length();
            if (len == 0) {
                log.append(mode).append("=HTTP").append(r == null ? -1 : r.status).append("/empty; ");
                return null;
            }
            JSONArray arr = null;
            int code = 0;
            try {
                JSONObject o = new JSONObject(body);
                arr = o.optJSONArray("aweme_list");
                if (arr == null) arr = o.optJSONArray("data");
                code = o.optInt("status_code", 0);
            } catch (Exception e) {
                try {
                    arr = new JSONArray(body);
                } catch (Exception ignored) {
                    log.append(mode).append("=HTTP").append(r.status).append("/badjson(").append(len).append("); ");
                    return null;
                }
            }
            log.append(mode).append("=HTTP").append(r.status).append("/code").append(code)
                    .append("/len").append(arr == null ? 0 : arr.length()).append("; ");
            return arr;
        } catch (Exception e) {
            log.append(mode).append("=").append(e.getClass().getSimpleName()).append("; ");
            return null;
        }
    }

    public List<LiveRoom> liveFollowing(int count) throws IOException {
        return liveList("/webcast/web/feed/follow/", count, false);
    }

    public static final class FollowingLivePage {
        public final List<LiveRoom> rooms;
        public final int nextOffset;
        public final boolean hasMore;

        private FollowingLivePage(List<LiveRoom> rooms, int nextOffset, boolean hasMore) {
            this.rooms = rooms;
            this.nextOffset = nextOffset;
            this.hasMore = hasMore;
        }
    }

    /** 关注页「正在直播」：走登录态 web 接口，支持分页。 */
    public FollowingLivePage followingLivePage(int offset) throws IOException {
        if (!loggedIn()) throw new IOException("请先扫码登录");
        Map<String, String> p = base();
        p.put("scene", "aweme_pc_follow_top");
        p.put("version_code", "170400");
        p.put("version_name", "17.4.0");
        p.put("update_version_code", "170400");
        p.put("pc_libra_divert", "Windows");
        p.put("verifyFp", cookies.get("s_v_web_id"));
        p.put("fp", cookies.get("s_v_web_id"));
        p.put("msToken", cookies.get("msToken"));
        p.put("count", "20");
        p.put("offset", String.valueOf(offset));
        Http.Resp response = getJson(HOST, "/webcast/web/feed/follow/", p, HOST + "/?recommend=1", true);
        JSONObject o = json(response);
        if (response.status != 200 || o == null || o.optInt("status_code", -1) != 0) {
            int code = o == null ? -1 : o.optInt("status_code", -1);
            throw new IOException(code == 20003 ? "抖音要求登录后查看关注直播" : "关注直播加载失败");
        }
        JSONObject pageObj = o.optJSONObject("data");
        JSONArray data = pageObj == null ? o.optJSONArray("data") : pageObj.optJSONArray("data");
        int received = data == null ? 0 : data.length();
        List<LiveRoom> rooms = LiveRoom.list(data, true);
        int next = pageObj == null ? offset : pageObj.optInt("offset", offset);
        if (next <= offset) next = offset + received;
        JSONObject extra = o.optJSONObject("extra");
        JSONObject page = (pageObj == null || !pageObj.has("has_more")) && extra != null && extra.has("has_more")
                ? extra : (pageObj == null ? o : pageObj);
        boolean more = page.has("has_more")
                ? page.optBoolean("has_more") || page.optInt("has_more") == 1 : received >= 20;
        return new FollowingLivePage(rooms, next, more && received > 0);
    }

    /** 后台静默检测作者是否开播：开播返回直播间，未开播或异常返回 null。 */
    public LiveRoom checkLive(String secUid) {
        try {
            if (secUid == null || secUid.isEmpty()) return null;
            Map<String, String> p = new LinkedHashMap<>();
            p.put("app_id", "1128");
            p.put("live_id", "1");
            p.put("type_id", "0");
            p.put("room_id", "2");
            p.put("sec_user_id", secUid);
            String vf = cookies.get("s_v_web_id");
            p.put("verifyFp", vf == null ? "" : vf);
            Http.Resp r = Http.get("https://webcast.amemv.com/webcast/room/reflow/info/?" + Http.query(p),
                    Http.map("Accept", "application/json, text/plain, */*",
                            "Referer", LIVE_HOST + "/", "Origin", LIVE_HOST), cookies);
            JSONObject o = json(r);
            JSONObject data = o == null ? null : o.optJSONObject("data");
            JSONObject roomObj = data == null ? null : data.optJSONObject("room");
            if (roomObj == null || roomObj.optInt("status", 0) != 2) return null;
            LiveRoom room = LiveRoom.from(roomObj);
            if (room == null) return null;
            if (room.ownerSecUid == null || room.ownerSecUid.isEmpty()) room.ownerSecUid = secUid;
            if (room.id.isEmpty() && !room.playable()) return null;
            return room;
        } catch (Exception e) {
            return null;
        }
    }

    /** 关注直播条目缺少流地址时，按 web_rid 进入直播间详情补全。 */
    public LiveRoom liveRoom(String webRid) throws IOException {
        if (webRid == null || !webRid.matches("[0-9]{1,22}")) throw new IOException("直播间号格式有误");
        Map<String, String> p = liveParams();
        p.put("web_rid", webRid);
        p.put("is_need_double_stream", "false");
        JSONObject o = json(getJson(LIVE_HOST, "/webcast/room/web/enter/", p, LIVE_HOST + "/" + webRid, false));
        if (o == null || o.optInt("status_code", 0) != 0) throw new IOException("直播间加载失败");
        JSONObject data = o.optJSONObject("data");
        JSONArray list = data == null ? null : data.optJSONArray("data");
        JSONObject payload = list == null ? null : list.optJSONObject(0);
        if (payload == null || payload.optInt("status", 2) != 2) return null;
        LiveRoom room = LiveRoom.from(payload);
        if (room == null || room.id.isEmpty() || !room.playable()) return null;
        room.webRid = webRid;
        JSONObject owner = data.optJSONObject("user");
        if (owner != null && room.nick.isEmpty()) room.nick = owner.optString("nickname", "");
        return room;
    }

    public static final class FollowingPage {
        public final List<Friend> authors;
        public final long nextCursor;
        public final boolean hasMore;

        private FollowingPage(List<Friend> authors, long nextCursor, boolean hasMore) {
            this.authors = authors;
            this.nextCursor = nextCursor;
            this.hasMore = hasMore;
        }
    }

    /** 关注页：已关注博主列表（第一页）。 */
    public FollowingPage followingPage(long cursor) throws IOException {
        if (!loggedIn()) throw new IOException("请先扫码登录");
        JSONObject self = selfUser();
        String secUid = self == null ? null : self.optString("sec_uid", "");
        if (secUid == null || secUid.isEmpty()) throw new IOException("未取得抖音账号信息");
        long maxTime = cursor == 0L ? System.currentTimeMillis() / 1000L : cursor;
        Map<String, String> p = base();
        p.put("user_id", Aweme.optId(self, "uid"));
        p.put("sec_user_id", secUid);
        p.put("max_time", String.valueOf(maxTime));
        p.put("min_time", "0");
        p.put("offset", "0");
        p.put("count", "20");
        p.put("source_type", "1");
        p.put("is_top", "1");
        p.put("verifyFp", cookies.get("s_v_web_id"));
        p.put("fp", cookies.get("s_v_web_id"));
        p.put("msToken", cookies.get("msToken"));
        JSONObject o = json(getAuthedJson(HOST, "/aweme/v1/web/user/following/list/", p,
                HOST + "/user/" + Http.enc(secUid)));
        if (o == null || o.optInt("status_code", 0) != 0) throw new IOException("关注列表加载失败");
        if (!o.has("followings")) throw new IOException("抖音未返回关注列表");
        JSONArray data = o.optJSONArray("followings");
        List<Friend> authors = new ArrayList<>();
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject u = data.optJSONObject(i);
                if (u == null) continue;
                Friend author = new Friend();
                author.secUid = u.optString("sec_uid", "");
                if (author.secUid.isEmpty()) continue;
                author.id = Aweme.optId(u, "uid");
                author.name = u.optString("nickname", "");
                author.uniqueId = u.optString("unique_id", "");
                if (author.uniqueId.isEmpty()) {
                    String shortId = Aweme.optId(u, "short_id");
                    if (!"0".equals(shortId)) author.uniqueId = shortId;
                }
                author.avatar = Aweme.firstUrl(u.optJSONObject("avatar_thumb"));
                if (author.avatar.isEmpty()) author.avatar = Aweme.firstUrl(u.optJSONObject("avatar_small"));
                // 关注页拿到的就是已关注列表，直接沉淀到会话关注态，创作者侧栏不用再依赖资料缓存里的旧字段
                if (!followedInSession.containsKey(author.secUid)) followedInSession.put(author.secUid, true);
                authors.add(author);
            }
        }
        long next = o.optLong("min_time");
        boolean more = o.optBoolean("has_more") || o.optInt("has_more") == 1;
        return new FollowingPage(authors, next, more && next > 0L && next != maxTime);
    }

    public void resetLiveOffsets() {
        liveFeedOffset = 0;
        liveFollowOffset = 0;
    }

    private Map<String, String> liveParams() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("aid", "6383");
        p.put("app_name", "douyin_web");
        p.put("live_id", "1");
        p.put("device_platform", "web");
        p.put("language", "zh-CN");
        p.put("enter_from", "web_live");
        p.put("cookie_enabled", "true");
        p.put("screen_width", "1536");
        p.put("screen_height", "864");
        p.put("browser_language", "zh-CN");
        p.put("browser_platform", "Win32");
        p.put("browser_name", "Chrome");
        p.put("browser_version", "131.0.0.0");
        p.put("webcast_sdk_version", "1.0.14");
        p.put("msToken", cookies.get("msToken"));
        return p;
    }

    private List<LiveRoom> liveList(String path, int count, boolean recommend) throws IOException {
        Map<String, String> p = liveParams();
        p.put("count", String.valueOf(count));
        p.put("offset", String.valueOf(recommend ? liveFeedOffset : liveFollowOffset));
        Http.Resp r = getJson(LIVE_HOST, path, p, LIVE_HOST + "/", false);
        JSONObject o = json(r);
        if (o == null) return new ArrayList<>();
        List<LiveRoom> list = LiveRoom.list(o.optJSONArray("data"));
        if (!list.isEmpty()) {
            if (recommend) liveFeedOffset += list.size();
            else liveFollowOffset += list.size();
        }
        return list;
    }

    /** 一次网络尝试：返回 null 视为没拿到，交给 retry 再试。 */
    private interface Attempt<T> { T run() throws Exception; }

    /** 重试退避：第 n 次重试前等 320*n 毫秒，被中断返回 false。 */
    private static boolean backoff(int attempt) {
        if (attempt <= 0) return true;
        try {
            Thread.sleep(320L * attempt);
            return true;
        } catch (InterruptedException ie) {
            return false;
        }
    }

    /** 拿不到就重试（最多 3 次，和二级评论同一套节奏），始终没拿到返回 null。 */
    private static <T> T retry(Attempt<T> task) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (!backoff(attempt)) break;
            try {
                T v = task.run();
                if (v != null) return v;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public UserProfile profile(String secUid) {
        try {
            Map<String, String> p = base();
            p.put("sec_user_id", secUid);
            p.put("publish_video_strategy_type", "2");
            p.put("personal_center_strategy", "1");
            p.put("msToken", cookies.get("msToken"));
            String referer = HOST + "/user/" + secUid;
            return retry(() -> {
                JSONObject o = json(getJson(HOST, "/aweme/v1/web/user/profile/other/", p, referer, false));
                UserProfile up = o == null ? null : UserProfile.from(o.optJSONObject("user"));
                return up == null || (up.nickname.isEmpty() && up.avatar.isEmpty() && up.secUid.isEmpty())
                        ? null : up;
            });
        } catch (Exception ignored) {
            return null;
        }
    }

    public AwemePage postPage(String secUid, long maxCursor) throws IOException {
        Map<String, String> p = base();
        p.put("sec_user_id", secUid);
        p.put("count", "18");
        p.put("max_cursor", String.valueOf(maxCursor));
        p.put("locate_query", "false");
        p.put("publish_video_strategy_type", "2");
        p.put("msToken", cookies.get("msToken"));
        JSONObject o = json(getJson(HOST, "/aweme/v1/web/aweme/post/", p, HOST + "/user/" + secUid, true));
        return new AwemePage(o, "max_cursor", false);
    }

    /** 合集（mix）里的视频列表：/aweme/v1/web/mix/aweme/，游标字段是 cursor。 */
    public AwemePage mixPage(String mixId, long cursor) throws IOException {
        Map<String, String> p = base();
        p.put("mix_id", mixId);
        p.put("cursor", String.valueOf(cursor));
        p.put("count", "20");
        p.put("msToken", cookies.get("msToken"));
        JSONObject o = json(getJson(HOST, "/aweme/v1/web/mix/aweme/", p, HOST + "/collection/" + mixId, true));
        return new AwemePage(o, "cursor", false);
    }

    public Aweme detail(String awemeId) {
        if (awemeId == null || !awemeId.matches("[0-9]{6,22}")) return null;
        try {
            Map<String, String> p = base();
            p.put("aweme_id", awemeId);
            p.put("msToken", cookies.get("msToken"));
            p.put("verifyFp", cookies.get("s_v_web_id"));
            p.put("fp", cookies.get("s_v_web_id"));
            JSONObject o = json(getJson(HOST, "/aweme/v1/web/aweme/detail/", p, HOST + "/video/" + awemeId, true));
            if (o != null) {
                Aweme a = Aweme.from(o.optJSONObject("aweme_detail"));
                if (a != null && awemeId.equals(a.id) && a.playable() && !a.images) return a;
            }
        } catch (Exception ignored) {
        }
        return resolveSharePage(awemeId);
    }

    /**
     * 抖音热榜（/aweme/v1/web/hot/search/list/），匿名可取，返回 data.word_list。
     * 拿词条给搜索页做「点一下直接搜」。
     */
    public List<String> hotSearch(int limit) {
        List<String> out = new ArrayList<>();
        try {
            Map<String, String> p = base();
            p.put("detail_list", "1");
            JSONObject o = json(getJson(HOST, "/aweme/v1/web/hot/search/list/", p, HOST + "/", false));
            if (o != null) {
                JSONObject data = o.optJSONObject("data");
                JSONArray arr = data == null ? null : data.optJSONArray("word_list");
                if (arr != null) {
                    for (int i = 0; i < arr.length() && out.size() < limit; i++) {
                        JSONObject w = arr.optJSONObject(i);
                        if (w == null) continue;
                        String word = w.optString("word", "");
                        if (word != null && !word.trim().isEmpty()) out.add(word.trim());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * 视频弹幕（创作者开启弹幕后观众发的滚动评论），与评论区是两套数据。
     *
     * 服务端按条数分页：一次约 10 条，`count` 参数被忽略，只有 `offset` 有效，
     * 且 `start_time`/`end_time` 也不起作用。所以只拉一页的话热门视频只能拿到开头那 10 条，
     * 后面整段都没有弹幕——调用方需要按累计条数一页页往后翻。
     *
     * @param offset 已拿到的条数（不是页码）
     */
    /**
     * 抖音原生时间轴弹幕：/aweme/v1/web/danmaku/get_v2/ 按时间窗返回，offset_time 是毫秒时间戳。
     * 只取 [startMs, endMs) 这一段，服务端一片约 32 秒，返回的是该片全部弹幕，
     * 所以播放位置推进时按片拉就行，不会像 offset 翻页那样把长视频后半段截掉。
     * 返回 null 表示这次请求失败（可以重试），空表表示这一段确实没有弹幕。
     */
    public List<com.android.douyin.tv.model.DanmakuItem> danmakuSegment(String awemeId, long durationMs,
                                                                     long startMs, long endMs) {
        if (awemeId == null || !awemeId.matches("[0-9]{6,22}")) return null;
        try {
            long start = Math.max(0L, startMs);
            long dur = Math.max(start + 32000L, durationMs > 0 ? durationMs : 60000L);
            long end = Math.max(start + 1000L, Math.min(dur, endMs));
            Map<String, String> p = base();
            p.put("app_id", "1128");
            p.put("format", "json");
            p.put("group_id", awemeId);
            p.put("item_id", awemeId);
            p.put("duration", String.valueOf(dur));
            p.put("start_time", String.valueOf(start));
            p.put("end_time", String.valueOf(end));
            String ms = cookies.get("msToken");
            if (ms != null && !ms.isEmpty()) p.put("msToken", ms);
            JSONObject o = json(getJson(HOST, "/aweme/v1/web/danmaku/get_v2/", p, HOST + "/video/" + awemeId, false));
            if (o == null || o.optInt("status_code", -1) != 0) return null;
            List<com.android.douyin.tv.model.DanmakuItem> out = new ArrayList<>();
            JSONArray arr = o.optJSONArray("danmaku_list");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject d = arr.optJSONObject(i);
                if (d == null || d.optBoolean("is_ad", false)) continue;
                String text = d.optString("text", "").trim();
                if (text.isEmpty()) continue;
                out.add(new com.android.douyin.tv.model.DanmakuItem(text,
                        d.optLong("offset_time", 0L), d.optLong("digg_count", 0L)));
            }
            java.util.Collections.sort(out);
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 评论一页：带游标与「还有更多」，面板滚到底时用同一个方法再拉下一页。 */
    public static final class CommentPage {
        public final List<com.android.douyin.tv.model.CommentItem> items = new ArrayList<>();
        public long cursor;
        public boolean hasMore;
    }

    /** 评论列表（结构化：昵称、头像、正文、点赞），供播放页评论面板用。cursor = 0 取第一页。 */
    public CommentPage commentList(String awemeId, String authorUid, String authorSecUid,
                                   int count, long cursor) {
        CommentPage page = new CommentPage();
        if (awemeId == null || awemeId.isEmpty()) return page;
        try {
            Map<String, String> p = base();
            p.put("aweme_id", awemeId);
            p.put("cursor", String.valueOf(Math.max(0L, cursor)));
            p.put("count", String.valueOf(Math.max(10, Math.min(50, count))));
            p.put("item_type", "0");
            p.put("insert_ids", "");
            p.put("whale_cut_token", "");
            p.put("cut_version", "1");
            p.put("msToken", cookies.get("msToken"));
            JSONObject o = null;
            try {
                o = json(getJson(HOST, "/aweme/v1/web/comment/list/", p, HOST + "/video/" + awemeId, false));
            } catch (Exception ignored) {
            }
            if (o == null || o.optInt("status_code", 0) != 0) {
                // Web 评论接口未登录或风控时段常返回空包 / 非 0：降级走 iesdouyin 公共评论接口（上游同款兜底）
                Map<String, String> fp = new LinkedHashMap<>();
                fp.put("aweme_id", awemeId);
                fp.put("cursor", String.valueOf(Math.max(0L, cursor)));
                fp.put("count", String.valueOf(Math.max(10, Math.min(30, count))));
                Http.Resp fr = Http.get("https://www.iesdouyin.com/web/api/v2/comment/list/?" + Http.query(fp),
                        Http.map("User-Agent", MOBILE_UA, "Referer", HOST + "/video/" + awemeId), null);
                o = json(fr);
            }
            if (o != null) {
                // 抖音偶尔不给 cursor（只给 has_more）：按已加载条数往后推，翻页不会卡在第一页
                long next = o.optLong("cursor", 0L);
                page.cursor = next > cursor ? next : cursor + 20;
                page.hasMore = o.optBoolean("has_more", false) || o.optInt("has_more", 0) == 1;
                JSONArray arr = o.optJSONArray("comments");
                java.util.Set<String> seenIds = new java.util.HashSet<>();
                // 部分接口/风控版本会把作者评论或置顶评论单独放在顶层字段，不只混在 comments 里
                JSONObject top = o.optJSONObject("top_comment");
                if (top == null) top = o.optJSONObject("author_comment");
                if (top != null) {
                    com.android.douyin.tv.model.CommentItem item = parseCommentThreadItem(top, authorUid, authorSecUid);
                    if (item != null) {
                        item.pinned = true;
                        if (item.id.isEmpty() || seenIds.add(item.id)) page.items.add(item);
                    }
                }
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject c = arr.optJSONObject(i);
                        if (c == null) continue;
                        com.android.douyin.tv.model.CommentItem item = parseCommentThreadItem(c, authorUid, authorSecUid);
                        if (item == null) continue;
                        if (!item.id.isEmpty() && !seenIds.add(item.id)) continue;
                        page.items.add(item);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return page;
    }

    /** 某条评论下的二级回复一页（展开内联回复时按游标拉，一次默认只取 5 条，少触发风控）。
     *  风控/抖动的空响应重试几次，参数复用同一份。 */
    public CommentPage commentReplies(String awemeId, String commentId, String authorUid,
                                      String authorSecUid, int count, long cursor) {
        CommentPage page = new CommentPage();
        if (awemeId == null || awemeId.isEmpty() || commentId == null || commentId.isEmpty()) return page;
        try {
            Map<String, String> p = base();
            p.put("item_id", awemeId);
            p.put("comment_id", commentId);
            p.put("cut_version", "1");
            p.put("cursor", String.valueOf(Math.max(0L, cursor)));
            p.put("count", String.valueOf(Math.max(5, Math.min(20, count))));
            p.put("item_type", "0");
            String ms = cookies.get("msToken");
            if (ms != null && !ms.isEmpty()) p.put("msToken", ms);
            String referer = HOST + "/video/" + awemeId;
            JSONObject o = retry(() -> {
                JSONObject r = json(getJson(HOST, "/aweme/v1/web/comment/list/reply/", p, referer, false));
                JSONArray arr = r == null ? null : r.optJSONArray("comments");
                return arr != null && arr.length() > 0 ? r : null;
            });
            if (o == null) return page;
            JSONArray arr = o.optJSONArray("comments");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    com.android.douyin.tv.model.CommentItem item =
                            parseComment(arr.optJSONObject(i), authorUid, authorSecUid);
                    if (item != null) page.items.add(item);
                }
            }
            if (!page.items.isEmpty()) {
                long next = o.optLong("cursor", 0L);
                page.cursor = next > cursor ? next : cursor + 5;
                page.hasMore = o.optBoolean("has_more", false) || o.optInt("has_more", 0) == 1;
            }
        } catch (Exception ignored) {
        }
        return page;
    }

    /** 一级评论 + 接口随附的前几条回复。 */
    private static com.android.douyin.tv.model.CommentItem parseCommentThreadItem(
            JSONObject c, String authorUid, String authorSecUid) {
        com.android.douyin.tv.model.CommentItem item = parseComment(c, authorUid, authorSecUid);
        if (item == null) return null;
        JSONArray rp = c.optJSONArray("reply_comment");
        if (rp == null) rp = c.optJSONArray("reply_comments");
        if (rp != null) {
            for (int k = 0; k < rp.length(); k++) {
                com.android.douyin.tv.model.CommentItem r =
                        parseComment(rp.optJSONObject(k), authorUid, authorSecUid);
                if (r != null) item.preview.add(r);
            }
            if (item.replies <= 0) item.replies = item.preview.size();
        }
        return item;
    }

    /** 一条评论 / 二级回复的公共解析：作者标签、置顶、回复对象、[表情] 文本都在这里处理。 */
    private static com.android.douyin.tv.model.CommentItem parseComment(JSONObject c,
                                                                         String authorUid, String authorSecUid) {
        if (c == null) return null;
        String cid = c.optString("cid", "");
        if (cid.isEmpty()) cid = c.optString("comment_id", "");
        if (cid.isEmpty()) cid = c.optString("id", "");
        String text = c.optString("text", "");
        if (text.isEmpty()) text = c.optString("content", "");
        text = text.trim();
        java.util.List<String> images = commentImages(c);
        if (text.isEmpty()) {
            // 纯表情 / 图片评论没有文字，别直接丢掉；表情评论有的把文案放在 sticker 里
            if (!images.isEmpty()) {
                text = "[图片]";
            } else {
                JSONObject sticker = c.optJSONObject("sticker");
                if (sticker != null) {
                    String st = sticker.optString("text", "").trim();
                    if (st.isEmpty()) st = sticker.optString("desc", "").trim();
                    text = st.isEmpty() ? "[表情]" : st;
                } else if (!cid.isEmpty()) {
                    text = "[表情]";
                }
            }
        }
        if (text.isEmpty()) return null;
        com.android.douyin.tv.model.CommentItem item = new com.android.douyin.tv.model.CommentItem();
        item.id = cid;
        item.text = com.android.douyin.tv.util.DouyinEmoji.decode(text);
        item.images.addAll(images);
        item.digg = c.optLong("digg_count", 0L);
        item.replies = c.optInt("reply_comment_total", 0);
        item.createTime = c.optLong("create_time", 0L);
        if (item.createTime == 0L) item.createTime = c.optLong("createTime", 0L);
        String ip = c.optString("ip_label", "").trim();
        if (ip.startsWith("IP属地：") || ip.startsWith("IP属地:")) ip = ip.substring(5).trim();
        item.ipLabel = ip;
        String uid = "";
        String secUid = "";
        JSONObject user = c.optJSONObject("user");
        if (user != null) {
            item.nick = user.optString("nickname", "");
            item.avatar = com.android.douyin.tv.model.Aweme.firstUrl(user.optJSONObject("avatar_thumb"));
            uid = com.android.douyin.tv.model.Aweme.optId(user, "uid");
            secUid = user.optString("sec_uid", "");
        }
        item.isAuthor = "作者".equals(c.optString("label_text", "").trim())
                || c.optInt("label_type", 0) == 1
                || (authorUid != null && !authorUid.isEmpty() && authorUid.equals(uid))
                || (authorSecUid != null && !authorSecUid.isEmpty() && authorSecUid.equals(secUid));
        item.pinned = c.optInt("stick_position", 0) > 0
                || c.optBoolean("is_top", false) || c.optBoolean("is_sticky", false);
        item.replyToUserName = c.optString("reply_to_username", "").trim();
        return item;
    }

    /** 评论图片：image_list 里每张图取一个 http 地址，最多 9 张（和抖音九宫格一致）。 */
    private static java.util.List<String> commentImages(JSONObject c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONArray list = c.optJSONArray("image_list");
        if (list == null) return out;
        for (int i = 0; i < list.length() && out.size() < 9; i++) {
            JSONObject img = list.optJSONObject(i);
            if (img == null) continue;
            String url = com.android.douyin.tv.model.Aweme.firstUrl(img);
            if (url.isEmpty()) url = firstHttp(img.optJSONArray("download_url_list"));
            if (url.isEmpty()) url = com.android.douyin.tv.model.Aweme.firstUrl(img.optJSONObject("origin_url"));
            if (url.isEmpty()) {
                String u = img.optString("url", img.optString("image_url", ""));
                if (u.startsWith("http")) url = u;
            }
            if (!url.isEmpty()) out.add(url);
        }
        return out;
    }

    private static String firstHttp(JSONArray list) {
        if (list == null) return "";
        for (int i = 0; i < list.length(); i++) {
            String u = list.optString(i, "");
            if (u.startsWith("http")) return u;
        }
        return "";
    }

    /** Fallback: public iesdouyin share page, no signature required. */
    private Aweme resolveSharePage(String awemeId) {
        try {
            Map<String, String> h = Http.map("User-Agent", MOBILE_UA,
                    "Accept", "text/html,application/xhtml+xml", "Referer", HOST + "/");
            Http.Resp r = Http.get("https://www.iesdouyin.com/share/video/" + awemeId + "/", h, null);
            if (r.text == null) return null;
            Matcher m = SHARE_PAGE_DATA.matcher(r.text);
            if (!m.find()) return null;
            JSONObject root = new JSONObject(m.group(1));
            JSONObject item = findItem(root.optJSONObject("loaderData"), awemeId);
            if (item == null) return null;
            Aweme a = Aweme.from(item);
            return a != null && a.playable() && !a.images ? a : null;
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject findItem(Object node, String awemeId) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (awemeId.equals(Aweme.optId(o, "aweme_id")) && o.optJSONObject("video") != null) {
                return o;
            }
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                JSONObject r = findItem(o.opt(it.next()), awemeId);
                if (r != null) return r;
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = findItem(arr.opt(i), awemeId);
                if (r != null) return r;
            }
        }
        return null;
    }

    private Map<String, String> minimalWebParams(boolean includeWebId) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("device_platform", "webapp");
        p.put("aid", "6383");
        p.put("channel", "channel_pc_web");
        p.put("version_code", "170400");
        p.put("version_name", "17.4.0");
        if (includeWebId) {
            String webid = cookies.get("webid");
            if (webid != null && !webid.isEmpty()) p.put("webid", webid);
        }
        String uifid = cookies.get("UIFID");
        if (uifid == null || uifid.isEmpty()) uifid = cookies.get("UIFID_TEMP");
        if (uifid != null && !uifid.isEmpty()) p.put("uifid", uifid);
        return p;
    }

    private String ensureVerifyFp() {
        String svid = cookies.get("s_v_web_id");
        if (svid == null || svid.isEmpty()) {
            svid = verifyFp();
            cookies.put("s_v_web_id", svid);
        }
        return svid;
    }

    private Http.Resp postSignedForm(String path, Map<String, String> p, String form, String referer)
            throws IOException {
        return postSignedForm(path, p, form, referer, true);
    }

    private Http.Resp postSignedForm(String path, Map<String, String> p, String form, String referer,
                                     boolean includeClientData) throws IOException {
        String qs = Http.query(p);
        String url = HOST + path + "?" + qs + "&a_bogus=" + Http.enc(Abogus.sign(qs));
        Map<String, String> h = headers(referer, true);
        String uifid = cookies.get("UIFID");
        if (uifid == null || uifid.isEmpty()) uifid = cookies.get("UIFID_TEMP");
        if (uifid != null && !uifid.isEmpty()) h.put("uifid", uifid);
        if (includeClientData) {
            try {
                h.putAll(ticketGuard.headers(path));
            } catch (Exception e) {
                android.util.Log.d("dytv-actions", "ticketGuard.headers fallback: " + e);
                h.putAll(ticketGuard.publicHeaders());
            }
        } else {
            h.putAll(ticketGuard.publicHeaders());
        }
        if (sessionDtrait == null) sessionDtrait = Dtrait.build();
        h.put("x-tt-session-dtrait", sessionDtrait);
        String csrf = webCsrf(referer);
        if (!csrf.isEmpty()) h.put("x-secsdk-csrf-token", csrf);
        h.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        Http.Resp r = Http.postFormNoRedirect(url, h, form, cookies);
        captureResponseMeta(r);
        return r;
    }

    public String lastLikeError() { return lastLikeError; }
    public boolean lastLikeAuthError() { return lastLikeAuthError; }

    public boolean like(String awemeId, boolean like) {
        lastLikeError = "";
        lastLikeAuthError = false;
        if (!loggedIn()) {
            lastLikeAuthError = true;
            lastLikeError = "请先扫码登录";
            return false;
        }
        if (awemeId == null || !awemeId.matches("[0-9]{6,22}")) return false;
        if (System.currentTimeMillis() < likeBlockedUntil) {
            // 上一次被风控拦下：先静一会儿再打，连点只会越点越黑
            lastLikeError = "操作太频繁，请稍后再点";
            return false;
        }
        try {
            boolean ok = like ? commitDigg(awemeId, true, LIKE_TRIES)
                    : (cancelDiggMulti(awemeId) || commitDigg(awemeId, false, LIKE_TRIES));
            if (ok) {
                lastLikeError = "";
                lastLikeAuthError = false;
                likeBlockedUntil = 0L;
                likedInSession.put(awemeId, like);
                likeRevision.incrementAndGet();
            } else {
                likeBlockedUntil = System.currentTimeMillis() + LIKE_COOLDOWN_MS;
            }
            return ok;
        } catch (Exception e) {
            android.util.Log.d("dytv-actions", (like ? "like" : "unlike") + " error " + e);
            lastLikeError = e.getMessage() == null ? "网络异常" : e.getMessage();
            return false;
        }
    }

    /** 被风控拦下后的静默期：不拦就会连点连黑，拦太久又像卡死，8 秒够新一轮签名刷新。 */
    private static final long LIKE_COOLDOWN_MS = 8_000L;
    private static final int LIKE_TRIES = 4;
    private static volatile long likeBlockedUntil;

    /**
     * 点赞提交。风控（滑块参数 / 403 / ticket 校验失败 / 频繁）时换一套设备指纹与签名重试，
     * 每次间隔递增——这是抖音网页端自己也会走的路，单纯放弃只会让用户以为点不动。
     */
    private boolean commitDigg(String awemeId, boolean like, int retriesLeft) throws IOException {
        Map<String, String> p = base();
        String svid = ensureVerifyFp();
        p.put("verifyFp", svid);
        p.put("fp", svid);
        p.put("msToken", cookies.get("msToken"));
        String form = Http.query(Http.map("aweme_id", awemeId, "item_type", "0", "type", like ? "1" : "0"));
        Http.Resp r = postSignedForm("/aweme/v1/web/commit/item/digg/", p, form,
                HOST + "/?recommend=1", true);
        JSONObject o = json(r);
        int code = o == null ? -1 : o.optInt("status_code", -1);
        boolean ok = o != null && code == 0;
        String bdt = r.header("X-Vc-Bdturing-Parameters");
        String tgRes = r.header("Bd-Ticket-Guard-Result");
        String tgKey = r.header("Bd-Ticket-Guard-Key-Sign-Result");
        android.util.Log.d("dytv-actions", (like ? "like" : "unlike-commit")
                + " HTTP " + r.status + ", code=" + code
                + ", bdt=" + (bdt != null) + ", tg=" + tgRes + "/" + tgKey
                + ", body=" + (r.text == null ? "null" : r.text.substring(0, Math.min(200, r.text.length()))));
        if (!ok && retriesLeft > 0 && diggRetryable(r, o, code, bdt, tgRes)) {
            // bdturing 滑块绑定旧的 s_v_web_id，ticket 校验失败多半是签名/令牌过期：
            // 换指纹 + 重新 bootstrap（刷新 msToken 与签名环境）再打一次。
            cookies.put("s_v_web_id", verifyFp());
            try { bootstrap(true); } catch (Throwable ignored) {}
            try { Thread.sleep(retriesLeft >= LIKE_TRIES ? 400L : 1000L); } catch (InterruptedException ignored) {}
            return commitDigg(awemeId, like, retriesLeft - 1);
        }
        if (!ok) {
            describeActionFailure(r, o, code, bdt, tgRes);
        }
        return ok;
    }

    /** 收藏 / 取消收藏：接口是 collect，参数 action=1/0。错误文案与点赞共用一套（同为互动操作）。 */
    public boolean collect(String awemeId, boolean collect) {
        lastLikeError = "";
        lastLikeAuthError = false;
        if (!loggedIn()) {
            lastLikeAuthError = true;
            lastLikeError = "请先扫码登录";
            return false;
        }
        if (awemeId == null || !awemeId.matches("[0-9]{6,22}")) return false;
        try {
            return commitCollect(awemeId, collect, LIKE_TRIES);
        } catch (Exception e) {
            android.util.Log.d("dytv-actions", (collect ? "collect" : "uncollect") + " error " + e);
            lastLikeError = e.getMessage() == null ? "网络异常" : e.getMessage();
            return false;
        }
    }

    private boolean commitCollect(String awemeId, boolean collect, int retriesLeft) throws IOException {
        Map<String, String> p = base();
        String svid = ensureVerifyFp();
        p.put("verifyFp", svid);
        p.put("fp", svid);
        p.put("msToken", cookies.get("msToken"));
        String form = Http.query(Http.map("action", collect ? "1" : "0",
                "aweme_id", awemeId, "aweme_type", "0"));
        Http.Resp r = postSignedForm("/aweme/v1/web/aweme/collect/", p, form,
                HOST + "/?recommend=1", true);
        JSONObject o = json(r);
        int code = o == null ? -1 : o.optInt("status_code", -1);
        boolean ok = o != null && code == 0;
        String bdt = r.header("X-Vc-Bdturing-Parameters");
        String tgRes = r.header("Bd-Ticket-Guard-Result");
        android.util.Log.d("dytv-actions", (collect ? "collect" : "uncollect")
                + " HTTP " + r.status + ", code=" + code + ", bdt=" + (bdt != null) + ", tg=" + tgRes);
        if (!ok && retriesLeft > 0 && diggRetryable(r, o, code, bdt, tgRes)) {
            cookies.put("s_v_web_id", verifyFp());
            try { bootstrap(true); } catch (Throwable ignored) {}
            try { Thread.sleep(retriesLeft >= LIKE_TRIES ? 400L : 1000L); } catch (InterruptedException ignored) {}
            return commitCollect(awemeId, collect, retriesLeft - 1);
        }
        if (!ok) describeActionFailure(r, o, code, bdt, tgRes);
        return ok;
    }

    /** 作者是否已关注：本次会话内以刚操作的结果为准，否则用资料接口返回的 follow_status。 */
    public boolean isFollowed(String secUid, boolean fallback) {
        if (secUid != null && !secUid.isEmpty()) {
            Boolean cached = followedInSession.get(secUid);
            if (cached != null) return cached;
        }
        return fallback;
    }

    public boolean isFollowed(String secUid, UserProfile profile) {
        return isFollowed(secUid, profile != null && profile.isFollowed());
    }

    /** 关注 / 取消关注：和点赞/收藏共用重试、失败归类逻辑。 */
    public boolean follow(String secUid, String uid, boolean follow) {
        lastLikeError = "";
        lastLikeAuthError = false;
        if (!loggedIn()) {
            lastLikeAuthError = true;
            lastLikeError = "请先扫码登录";
            return false;
        }
        String cleanSec = secUid == null ? "" : secUid.trim();
        String cleanUid = uid == null ? "" : uid.trim();
        if (cleanSec.isEmpty() && cleanUid.isEmpty()) {
            lastLikeError = "缺少作者标识";
            return false;
        }
        try {
            boolean ok = commitFollow(cleanSec, cleanUid, follow, LIKE_TRIES);
            if (ok) {
                lastLikeError = "";
                lastLikeAuthError = false;
                if (!cleanSec.isEmpty()) followedInSession.put(cleanSec, follow);
            }
            return ok;
        } catch (Exception e) {
            android.util.Log.d("dytv-actions", (follow ? "follow" : "unfollow") + " error " + e);
            lastLikeError = e.getMessage() == null ? "网络异常" : e.getMessage();
            return false;
        }
    }

    private boolean commitFollow(String secUid, String uid, boolean follow, int retriesLeft) throws IOException {
        Map<String, String> p = base();
        String svid = ensureVerifyFp();
        p.put("verifyFp", svid);
        p.put("fp", svid);
        p.put("msToken", cookies.get("msToken"));
        Map<String, String> body = new LinkedHashMap<>();
        if (!uid.isEmpty()) body.put("user_id", uid);
        if (!secUid.isEmpty()) body.put("sec_user_id", secUid);
        body.put("type", follow ? "1" : "0");
        body.put("from", "19");
        body.put("from_pre", "0");
        body.put("channel_id", "0");
        String referer = !secUid.isEmpty() ? HOST + "/user/" + Http.enc(secUid) : HOST + "/?recommend=1";
        Http.Resp r = postSignedForm("/aweme/v1/web/commit/follow/user/", p, Http.query(body), referer, true);
        JSONObject o = json(r);
        int code = o == null ? -1 : o.optInt("status_code", -1);
        boolean ok = o != null && code == 0;
        String bdt = r.header("X-Vc-Bdturing-Parameters");
        String tgRes = r.header("Bd-Ticket-Guard-Result");
        if (!ok && r.status == 403) {
            // 个别账号要求把表单参数放到 query 上再签一次
            Map<String, String> p2 = base();
            p2.putAll(body);
            p2.put("verifyFp", svid);
            p2.put("fp", svid);
            p2.put("msToken", cookies.get("msToken"));
            r = postSignedForm("/aweme/v1/web/commit/follow/user/", p2, "", referer, true);
            o = json(r);
            code = o == null ? -1 : o.optInt("status_code", -1);
            ok = o != null && code == 0;
            bdt = r.header("X-Vc-Bdturing-Parameters");
            tgRes = r.header("Bd-Ticket-Guard-Result");
        }
        if (!ok && retriesLeft > 0 && diggRetryable(r, o, code, bdt, tgRes)) {
            cookies.put("s_v_web_id", verifyFp());
            try { bootstrap(true); } catch (Throwable ignored) {}
            try { Thread.sleep(retriesLeft >= LIKE_TRIES ? 400L : 1000L); } catch (InterruptedException ignored) {}
            return commitFollow(secUid, uid, follow, retriesLeft - 1);
        }
        if (!ok) describeActionFailure(r, o, code, bdt, tgRes);
        return ok;
    }

    /** 互动写接口（点赞 / 收藏 / 关注）失败时统一归类：会话失效、滑块、签名不通过、接口自带提示。 */
    private void describeActionFailure(Http.Resp r, JSONObject o, int code, String bdt, String tgRes) {
        if (code == 8) {
            lastLikeAuthError = true;
            lastLikeError = "登录会话已失效，请重新扫码";
        } else if (bdt != null) {
            lastLikeError = "触发安全验证，请稍后再试";
        } else if (r != null && (r.status == 403 || "1104".equals(tgRes))) {
            lastLikeError = "请求签名校验未通过（" + r.status + "）";
        } else if (o != null && !o.optString("status_msg").isEmpty()) {
            lastLikeError = o.optString("status_msg");
        }
    }

    /** 这次失败值不值得换指纹重来：滑块、403、ticket 校验、频繁、会话过期都算。 */
    private static boolean diggRetryable(Http.Resp r, JSONObject o, int code, String bdt, String tgRes) {
        if (code == 0) return false;
        if (bdt != null) return true;
        if (r != null && (r.status == 403 || r.status == 429)) return true;
        if ("1104".equals(tgRes)) return true;
        if (code == 8) return true;
        String msg = o == null ? "" : o.optString("status_msg", "");
        return msg.contains("verify") || msg.contains("验证") || msg.contains("频繁") || msg.contains("too");
    }

    private boolean cancelDiggMulti(String awemeId) throws IOException {
        Map<String, String> p = minimalWebParams(true);
        String svid = ensureVerifyFp();
        p.put("verifyFp", svid);
        p.put("fp", svid);
        p.put("msToken", cookies.get("msToken"));
        String itemTypeMap = "{\"" + awemeId + "\":0}";
        String form = Http.query(Http.map("aweme_ids", awemeId, "item_type_map", itemTypeMap));
        Http.Resp r = postSignedForm("/aweme/v1/web/cancel/item/digg/multi/", p, form,
                HOST + "/user/self?showTab=like", true);
        JSONObject o = json(r);
        int code = o == null ? -1 : o.optInt("status_code", -1);
        boolean ok = o != null && code == 0;
        String tgRes = r.header("Bd-Ticket-Guard-Result");
        android.util.Log.d("dytv-actions", "unlike-multi HTTP " + r.status
                + ", code=" + code + ", tg=" + tgRes
                + ", body=" + (r.text == null ? "null" : r.text.substring(0, Math.min(200, r.text.length()))));
        if (!ok && code == 8) {
            lastLikeAuthError = true;
            lastLikeError = "登录会话已失效，请重新扫码";
        }
        return ok;
    }

    public long likeRevision() { return likeRevision.get(); }

    public void applyKnownLike(Aweme item) {
        Boolean liked = likedInSession.get(item.id);
        if (liked != null) item.userDigged = liked ? 1 : 0;
    }

    /** 本会话里明确点过"取消赞"（接口返回的默认 0 不算，那种只是没信息）。 */
    public boolean knownUnliked(String awemeId) {
        if (awemeId == null) return false;
        Boolean liked = likedInSession.get(awemeId);
        return liked != null && !liked;
    }

    private String webCsrf(String referer) {
        try {
            Http.Resp response = Http.request("HEAD", HOST + "/service/2/abtest_config/",
                    Http.map("Referer", referer, "x-secsdk-csrf-request", "1", "x-secsdk-csrf-version", "1.2.22"),
                    (String) null, cookies, false, false);
            String raw = response.header("X-Ware-Csrf-Token");
            if (raw != null) {
                String[] parts = raw.split(",", -1);
                if (parts.length > 1) return parts[1].trim();
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    public String selfSecUid() {
        JSONObject u = selfUser();
        if (u == null) return null;
        String sec = u.optString("sec_uid", "");
        return sec.isEmpty() ? null : sec;
    }

    public AwemePage likedPage(String secUid, long maxCursor) throws IOException {
        // 喜欢列表需要 base() 浏览器参数 + uifid + verifyFp/fp（不能带 webid）且始终保留 x-tt-argus=1。
        Map<String, String> p = base();
        p.put("sec_user_id", secUid);
        p.put("max_cursor", String.valueOf(maxCursor));
        p.put("min_cursor", "0");
        p.put("count", "18");
        p.put("msToken", cookies.get("msToken"));
        String svid = ensureVerifyFp();
        p.put("verifyFp", svid);
        p.put("fp", svid);
        p.remove("webid");
        String path = "/aweme/v1/web/aweme/favorite/";
        String referer = HOST + "/user/" + Http.enc(secUid) + "?showTab=like";
        Http.Resp response = getJson(HOST, path, p, referer, true);
        JSONObject o = json(response);
        int[] waits = {500, 800, 1200, 1500};
        for (int attempt = 0; attempt < waits.length && o == null && response.status == 200; attempt++) {
            // Douyin /aweme/favorite/ 对短时连续请求容易返回 200 空响应(bdt)；保持原 s_v_web_id 退避重试。
            android.os.SystemClock.sleep(waits[attempt]);
            if (attempt % 2 == 0) {
                p.put("msToken", "");
            } else {
                String tok = cookies.get("msToken");
                p.put("msToken", tok == null ? "" : tok);
            }
            response = getJson(HOST, path, p, referer, true);
            o = json(response);
        }
        int status = o == null ? -1 : o.optInt("status_code", -1);
        if (status != 0) {
            android.util.Log.d("dytv-actions", "Liked list HTTP " + response.status + ", status=" + status
                    + ", bdt=" + (response.header("X-Vc-Bdturing-Parameters") != null)
                    + ", body=" + (response.text == null ? "null"
                    : response.text.substring(0, Math.min(200, response.text.length()))));
            throw new IOException("喜欢列表加载失败");
        }
        return new AwemePage(o, "max_cursor", true);
    }

    public AwemePage collectionPage(int count, long cursor) throws IOException {
        Map<String, String> p = base();
        p.put("count", String.valueOf(count));
        p.put("cursor", String.valueOf(cursor));
        p.put("publish_video_strategy_type", "2");
        p.put("msToken", cookies.get("msToken"));
        String qs = Http.query(p);
        String url = HOST + "/aweme/v1/web/aweme/listcollection/?" + qs
                + "&a_bogus=" + Http.enc(Abogus.signForm(qs, "{}"));
        Map<String, String> h = headers(HOST + "/user/self", true);
        h.put("Content-Type", "application/json");
        Http.Resp r = Http.postForm(url, h, "{}", cookies);
        JSONObject o = json(r);
        return new AwemePage(o, "cursor", false);
    }

    public static final class AwemePage {
        public final List<Aweme> items = new ArrayList<>();
        public final long nextCursor;
        public final boolean hasMore;

        private AwemePage(JSONObject response, String cursorField, boolean liked) throws IOException {
            if (response == null || response.optInt("status_code", 0) != 0) {
                throw new IOException("抖音未返回作品列表");
            }
            nextCursor = response.optLong(cursorField);
            hasMore = response.optBoolean("has_more") || response.optInt("has_more") == 1;
            for (Aweme item : Aweme.list(response.optJSONArray("aweme_list"))) {
                // 作品 / 喜欢 / 收藏里也有图文：设置打开就收进来，卡片照样能显示、点开能翻图
                boolean imagePost = item.images && com.android.douyin.tv.App.get().store().imagesInFeed()
                        && !item.imageUrls.isEmpty();
                if (item.images && !imagePost) continue;
                if (liked) item.userDigged = 1;
                items.add(item);
            }
        }
    }

    /**
     * 云端观看历史里的 aweme_id（旧→新）：手机/平板看过的也算，跨端去重不会重复推同一条。
     * 只解析 id（不建 Aweme，省一次全量解析），页数有上限、页间小睡，登录会话内只跑一次。
     */
    public java.util.LinkedHashSet<String> historyIds(int maxPages) {
        List<String> newestFirst = new ArrayList<>();
        long cursor = 0L;
        int pages = Math.max(1, Math.min(6, maxPages));
        for (int i = 0; i < pages; i++) {
            if (i > 0) {
                try { Thread.sleep(120L); } catch (InterruptedException ignored) {}
            }
            JSONObject o;
            try {
                Map<String, String> p = base();
                String svid = ensureVerifyFp();
                p.put("verifyFp", svid);
                p.put("fp", svid);
                p.put("count", "30");
                p.put("max_cursor", String.valueOf(cursor));
                p.put("msToken", cookies.get("msToken"));
                o = json(getJson(HOST, "/aweme/v1/web/history/read/", p,
                        HOST + "/user/self?from_tab_name=main&showTab=record", true));
            } catch (Exception e) {
                break;
            }
            if (o == null || o.optInt("status_code", -1) != 0) break;
            int before = newestFirst.size();
            JSONArray arr = o.optJSONArray("aweme_list");
            if (arr != null) {
                for (int k = 0; k < arr.length(); k++) {
                    JSONObject item = arr.optJSONObject(k);
                    String id = item == null ? "" : Aweme.optId(item, "aweme_id");
                    if (!id.isEmpty()) newestFirst.add(id);
                }
            }
            // 历史接口还会按日期分组再给一遍 id，漏网的补上
            JSONObject dateMap = o.optJSONObject("aweme_date");
            if (dateMap != null) {
                java.util.Iterator<String> keys = dateMap.keys();
                while (keys.hasNext()) {
                    String id = keys.next();
                    if (id != null && id.matches("[0-9]{6,22}") && !newestFirst.contains(id)) newestFirst.add(id);
                }
            }
            if (newestFirst.size() == before) break;
            boolean more = o.optInt("has_more", 0) == 1 || o.optBoolean("has_more", false);
            long next = o.optLong("max_cursor", 0L);
            if (!more || next <= 0L || next == cursor) break;
            cursor = next;
        }
        java.util.LinkedHashSet<String> oldestFirst = new java.util.LinkedHashSet<>();
        for (int i = newestFirst.size() - 1; i >= 0; i--) oldestFirst.add(newestFirst.get(i));
        return oldestFirst;
    }

    public void reportWatch(Aweme a, long progressMs, String prevAwemeId, boolean prevSeen) {
        if (a == null || a.id == null || !a.id.matches("[0-9]{6,22}")) return;
        try {
            final int session;
            synchronized (watchReportLock) {
                session = loginSessionVersion();
                if (session == 0 || watchReportDisabled || !reportedWatchIds.add(a.id)) return;
            }
            Map<String, String> p = base();
            String fp = ensureVerifyFp();
            p.put("verifyFp", fp);
            p.put("fp", fp);
            p.put("msToken", cookies.get("msToken"));

            String authorId = a.authorUid;
            if (authorId == null || authorId.isEmpty()) authorId = a.authorSecUid;
            Map<String, String> history = Http.map("aweme_id", a.id, "item_id", a.id,
                    "author_id", authorId == null ? "" : authorId,
                    "play_progress", Math.max(0, progressMs), "duration", Math.max(0, a.durationMs));
            if (prevAwemeId != null && !prevAwemeId.isEmpty()) {
                history.put("pre_item_id", prevAwemeId);
                history.put("pre_item_seen", String.valueOf(prevSeen));
            }
            String result = "history=" + postWatchForm("/aweme/v1/web/history/write/", p, history,
                    HOST + "/video/" + a.id, session);
            // 只上报观看历史；/aweme/v1/web/aweme/stats/ 属于播放埋点，按条上报很容易被判定异常，
            // 对功能又没有收益，这里不再发送，降低整机风控概率。
            Diag.i("watch", "id=" + a.id + " " + result);
        } catch (Exception e) {
            Diag.i("watch", "id=" + a.id + " error=" + e.getClass().getSimpleName());
        }
    }

    private String postWatchForm(String path, Map<String, String> query, Map<String, String> form,
                                 String referer, int session) {
        if (loginSessionVersion() != session || watchReportDisabled) return "skipped";
        try {
            Http.Resp response = postSignedForm(path, query, Http.query(form), referer);
            JSONObject body = json(response);
            int code = body == null ? -1 : body.optInt("status_code", -1);
            boolean blocked = response.header("X-Vc-Bdturing-Parameters") != null;
            synchronized (watchReportLock) {
                if (loginSessionVersion() == session && !watchReportDisabled) {
                    if (blocked) {
                        watchReportDisabled = true;
                        Diag.w("watch", "reporting disabled after risk-control response");
                    } else if (response.status == 403 || code == 8) {
                        if (watchReportFailures.incrementAndGet() >= 3) {
                            watchReportDisabled = true;
                            Diag.w("watch", "reporting disabled after 3 authorization failures");
                        }
                    } else if (code == 0) {
                        watchReportFailures.set(0);
                    }
                }
            }
            return response.status + "/" + code;
        } catch (Exception e) {
            return e.getClass().getSimpleName();
        }
    }

    // ---------- QR login ----------

    private static final String PASSPORT_APP_KEY = "163e7ce78d58971a41f5b969996d85c2";
    private String passportTraceId = hex(4);
    private String verifyPortrait = java.util.UUID.randomUUID().toString() + ".login";
    private String sessionDtrait;
    private volatile boolean msTokenCaptured;

    private void startLoginSession() {
        synchronized (watchReportLock) {
            resetWatchReports(watchReportSessionId);
        }
        passportTraceId = hex(4);
        verifyPortrait = java.util.UUID.randomUUID().toString() + ".login";
        sessionDtrait = Dtrait.build();
        cookies.put("biz_trace_id", passportTraceId);
    }

    private enum PassportRequest { STRATEGY, QR, STATUS }

    /** Common parameters for the three steps of a QR login session. */
    private Map<String, String> passportBase(PassportRequest request) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("passport_jssdk_version", "3.4.13");
        p.put("passport_jssdk_type", "normal");
        p.put("is_from_ttaccountsdk", "1");
        p.put("aid", "6383");
        p.put("language", "zh");
        p.put("account_app_language", "zh-CN");
        p.put("ts", dayTs());
        if (request == PassportRequest.QR) {
            p.put("next", HOST);
            p.put("need_short_url", "true");
            p.put("need_logo", "false");
            p.put("is_new_login", "1");
        }
        if (request != PassportRequest.STRATEGY) {
            p.put("is_from_iesaccountsaas", "1");
            p.put("p_ui", "2.4.15");
            p.put("p_ca", "4.0.26");
            p.put("p_ca_real", "1.0.0.1013");
            String fp = cookies.get("s_v_web_id");
            if (fp == null || fp.isEmpty()) {
                fp = verifyFp();
                cookies.put("s_v_web_id", fp);
            }
            p.put("fp", fp);
            p.put("verifyFp", fp);
        }
        p.put("account_sdk_source", "web");
        // The hex-encoded value participates in sign as well as in the transmitted query.
        p.put("account_sdk_source_info", x5(dynamicAccountSdkInfo()));
        p.put("p_js_v", "3.4.13");
        p.put("p_js_t", "pro");
        p.put("p_zt", "3.3.34-beta.10");
        p.put("p_ver", "1.1.4-beta.5");
        p.put("p_ver_real", "0");
        // The web client sends request_host already URL-encoded, then encodes it again.
        p.put("request_host", "https%3A%2F%2Fwww.douyin.com");
        p.put("p_bd", "1.0.1.19-fix.01");
        String pTs = String.valueOf(System.currentTimeMillis());
        p.put("p_ts", pTs);
        p.put("p_no", pNo(pTs, p.containsKey("p_ca") ? p.get("p_ca") : "0"));
        p.put("biz_trace_id", passportTraceId);
        p.put("device_platform", "web_app");
        return p;
    }

    private static String pNo(String pTs, String pCa) {
        String raw = "p_bd=1.0.1.19-fix.01"
                + "&p_ca=" + pCa
                + "&p_ts=" + pTs
                + "&p_ver=1.1.4-beta.5"
                + "&p_zt=3.3.34-beta.10"
                + "&passport_jssdk_version=3.4.13";
        return sha256Hex(raw);
    }

    private static String dayTs() {
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        c.add(java.util.Calendar.HOUR_OF_DAY, 12);
        return String.valueOf(c.getTimeInMillis() / 1000L);
    }

    private static String sha256Hex(String raw) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(raw.getBytes("UTF-8"));
            return toHex(d);
        } catch (Exception e) {
            return hex(32);
        }
    }

    private static String decodeXor5(String h) {
        int n = h.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) (Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16) ^ 0x05);
        }
        try {
            return new String(b, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) throws Exception {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] hkdf(byte[] prk, int length) throws Exception {
        byte[] out = new byte[length];
        byte[] block = new byte[0];
        int offset = 0;
        int counter = 1;
        while (offset < length) {
            byte[] input = new byte[block.length + 1];
            System.arraycopy(block, 0, input, 0, block.length);
            input[block.length] = (byte) counter;
            block = hmacSha256(prk, input);
            int n = Math.min(block.length, length - offset);
            System.arraycopy(block, 0, out, offset, n);
            offset += n;
            counter++;
        }
        return out;
    }

    /** x-tt-passport-aid-sign: HMAC-SHA256(HKDF(HMAC-SHA256(ts, appKey)), aid&path&ts). */
    private static String aidSign(String path) {
        try {
            String ts = dayTs();
            byte[] prk = hmacSha256(ts.getBytes("UTF-8"), PASSPORT_APP_KEY.getBytes("UTF-8"));
            byte[] okm = hkdf(prk, 32);
            byte[] msg = ("aid=6383&path=" + path + "&ts=" + ts).getBytes("UTF-8");
            return toHex(hmacSha256(okm, msg));
        } catch (Exception e) {
            return "";
        }
    }

    private static String toHex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    /** enc(s) = hex(utf8(s) XOR 0x05), used for qs and body fields. */
    private static String x5(String text) {
        try {
            byte[] b = text.getBytes("UTF-8");
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (byte v : b) sb.append(String.format(java.util.Locale.US, "%02x", (v ^ 0x05) & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** encodeURIComponent-compatible percent encoding (space -> %20). */
    private static String encComponent(String s) {
        try {
            byte[] b = s.getBytes("UTF-8");
            StringBuilder sb = new StringBuilder(b.length);
            for (byte v : b) {
                int c = v & 0xff;
                boolean plain = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '!' || c == '~'
                        || c == '*' || c == '\'' || c == '(' || c == ')';
                if (plain) {
                    sb.append((char) c);
                } else {
                    sb.append('%')
                            .append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xf, 16)))
                            .append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String joinSorted(Map<String, String> map) {
        List<String> keys = new ArrayList<>(map.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (sb.length() > 0) sb.append('&');
            sb.append(k).append('=').append(map.get(k));
        }
        return sb.toString();
    }

    /**
     * Adds sign/qs (and captured msToken) to the params, serialises the query and
     * appends a_bogus signed over the wire query and form.
     */
    private String signedQuery(Map<String, String> params, Map<String, String> body) {
        List<String> keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        List<String> first = keys.subList(0, Math.min(10, keys.size()));
        StringBuilder raw = new StringBuilder();
        for (String k : first) {
            if (raw.length() > 0) raw.append('&');
            raw.append(k).append('=').append(params.get(k));
        }
        raw.append('&').append(joinSorted(body)).append("&app_key=").append(PASSPORT_APP_KEY);
        params.put("sign", sha256Hex(raw.toString()));
        StringBuilder qs = new StringBuilder();
        for (String k : first) {
            if (qs.length() > 0) qs.append(',');
            qs.append(k);
        }
        params.put("qs", x5(qs.toString()));
        if (msTokenCaptured) {
            String ms = cookies.get("msToken");
            if (ms != null && !ms.isEmpty()) params.put("msToken", ms);
        }
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (query.length() > 0) query.append('&');
            query.append(e.getKey()).append('=').append(encComponent(e.getValue() == null ? "" : e.getValue()));
        }
        String rawQuery = query.toString();
        return rawQuery + "&a_bogus=" + encComponent(Abogus.signForm(rawQuery, Http.query(body)));
    }

    private Map<String, String> passportHeaders(String path, boolean post) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json, text/javascript");
        h.put("Origin", HOST);
        h.put("Referer", HOST + "/");
        h.put("web-sdk-version", "1");
        if (sessionDtrait == null) sessionDtrait = Dtrait.build();
        h.put("x-tt-session-dtrait", sessionDtrait);
        h.put("x-tt-passport-aid-sign", aidSign(path));
        String csrf = cookies.get("passport_csrf_token");
        if (csrf == null || csrf.isEmpty()) csrf = cookies.get("passport_csrf_token_default");
        if (csrf != null && !csrf.isEmpty()) h.put("x-tt-passport-csrf-token", csrf);
        h.put("x-tt-passport-trace-id", passportTraceId);
        h.put("x-tt-passport-verify-portrait", verifyPortrait);
        if (post) {
            h.put("Content-Type", "application/x-www-form-urlencoded");
            h.put("x-secsdk-csrf-token", "DOWNGRADE");
        }
        return h;
    }

    private static String dynamicAccountSdkInfo() {
        String origin = String.format(java.util.Locale.US, "%.1f", System.currentTimeMillis() - 1250.3);
        return ACCOUNT_SDK_INFO.replaceFirst("\"timeOrigin\":[0-9.]+", "\"timeOrigin\":" + origin);
    }

    private void captureResponseMeta(Http.Resp r) {
        if (r == null) return;
        captureMsToken(r);
        ticketGuard.capture(r);
    }

    private void captureMsToken(Http.Resp r) {
        if (r == null) return;
        String v = r.header("X-Ms-Token");
        if (v != null && !v.isEmpty()) {
            cookies.put("msToken", v);
            cookies.setMsCaptured(true);
            msTokenCaptured = true;
        }
    }

    public JSONObject getQrCode() throws Exception {
        startLoginSession();
        ticketGuard.prepareLogin();
        prepareQrLogin();
        Map<String, String> p = passportBase(PassportRequest.QR);
        String query = signedQuery(p, new LinkedHashMap<String, String>());
        Http.Resp r = Http.get(LOGIN_HOST + "/passport/web/get_qrcode/?" + query,
                passportHeaders("/passport/web/get_qrcode/", false), cookies);
        captureMsToken(r);
        ticketGuard.capture(r);
        JSONObject o = json(r);
        JSONObject data = o == null ? null : o.optJSONObject("data");
        android.util.Log.d("dytvlogin", "QR HTTP " + r.status + ", ready="
                + (data != null && !data.optString("qrcode").isEmpty()));
        return data == null ? o : data;
    }

    private void prepareQrLogin() {
        String path = "/passport/general/login_guiding_strategy/";
        try {
            String query = signedQuery(passportBase(PassportRequest.STRATEGY), Collections.emptyMap());
            Map<String, String> headers = passportHeaders(path, false);
            headers.remove("web-sdk-version");
            headers.remove("x-tt-session-dtrait");
            headers.remove("x-tt-passport-verify-portrait");
            captureMsToken(Http.getNoRedirect(LOGIN_HOST + path + "?" + query, headers, cookies));
        } catch (IOException e) {
            android.util.Log.d("dytvlogin", "Login strategy request failed");
        }
    }

    public JSONObject checkQr(String token, String verifyTicket, String stdVerifyWay)
            throws Exception {
        Map<String, String> p = passportBase(PassportRequest.STATUS);
        Map<String, String> body = new LinkedHashMap<>();
        body.put("need_logo", "false");
        // 原生端通过 HTTP 接收扫码确认，避免等待网页 WebSocket 推送。
        body.put("is_frontier", "false");
        body.put("token", token);
        body.put("is_new_login", "1");
        body.put("next", HOST);
        body.put("need_short_url", "true");
        if (verifyTicket != null && !verifyTicket.isEmpty()) {
            body.put("verify_ticket", verifyTicket);
            body.put("std_verify_way", stdVerifyWay == null ? "mobile_sms_verify" : stdVerifyWay);
        }
        String query = signedQuery(p, body);
        Http.Resp r = Http.postFormNoRedirect(LOGIN_HOST + "/passport/web/check_qrconnect/?" + query,
                passportHeaders("/passport/web/check_qrconnect/", true), Http.query(body), cookies);
        captureMsToken(r);
        ticketGuard.capture(r);
        String location = r.header("Location");
        if (location != null && !location.isEmpty()) {
            JSONObject d = new JSONObject();
            d.put("redirect_url", location);
            d.put("status", "3");
            return d;
        }
        JSONObject o = json(r);
        if (o == null) return null;
        JSONObject data = o.optJSONObject("data");
        if (data == null) data = o;
        String[] promoted = {"redirect_url", "redirect_uri", "login_url", "scan_url", "url",
                "status", "status_code", "error_code", "description"};
        for (String k : promoted) {
            if (!data.has(k) && o.has(k)) data.put(k, o.opt(k));
        }
        String status = data.optString("status", "");
        android.util.Log.d("dytvlogin", "Poll HTTP " + r.status + ", code="
                + data.optInt("error_code", 0) + ", state="
                + (status.matches("[a-zA-Z_0-9]{1,20}") ? status : "?"));
        return data;
    }

    public synchronized void logout() {
        cachedSelfUser = null;
        selfUserAt = 0;
        likedInSession.clear();
        followedInSession.clear();
        likeRevision.incrementAndGet();
        ticketGuard.clear();
        cookies.clear();
        loginSessionVersion();
        initializedAt = 0;
        msTokenCaptured = false;
        if (com.android.douyin.tv.App.get() != null && com.android.douyin.tv.App.get().store() != null) {
            com.android.douyin.tv.App.get().store().clearRecent();
            com.android.douyin.tv.App.get().store().setAccountName("");
            com.android.douyin.tv.App.get().store().setAccountAvatar("");
        }
    }

    // ---------- SMS secondary verification (account_flow=verify) ----------

    public static boolean mfaNeedsSms(JSONObject data) {
        return smsWay(data) != null;
    }

    public static String mfaMobile(JSONObject data) {
        JSONObject way = smsWay(data);
        String mobile = way == null ? "" : way.optString("mobile", "");
        if (mobile.length() == 11) return mobile.substring(0, 3) + "****" + mobile.substring(7);
        return mobile;
    }

    private static JSONObject smsWay(JSONObject data) {
        if (data == null) return null;
        JSONArray ways = data.optJSONArray("verify_ways");
        if (ways == null) return null;
        for (int i = 0; i < ways.length(); i++) {
            JSONObject w = ways.optJSONObject(i);
            if (w != null && "mobile_sms_verify".equals(w.optString("verify_way"))) return w;
        }
        return null;
    }

    public void sendMfaCode(JSONObject mfa) throws Exception {
        mfaRequest("/passport/web/send_code/", mfaForm(mfa, null));
    }

    /** Returns the verify ticket that must accompany the following check_qrconnect calls. */
    public String validateMfaCode(JSONObject mfa, String code) throws Exception {
        JSONObject data = mfaRequest("/passport/web/validate_code/", mfaForm(mfa, code));
        String ticket = data.optString("ticket", "");
        if (ticket.isEmpty() && data.optJSONObject("data") != null) {
            ticket = data.optJSONObject("data").optString("ticket", "");
        }
        if (ticket.isEmpty()) throw new IOException("验证成功但未返回登录票据");
        return ticket;
    }

    private Map<String, String> mfaForm(JSONObject data, String code) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("encrypt_uid", data.optString("encrypt_uid", ""));
        f.put("verify_ticket", data.optString("verify_ticket", ""));
        JSONObject common = data.optJSONObject("common_params");
        if (common != null) {
            java.util.Iterator<String> it = common.keys();
            while (it.hasNext()) {
                String k = it.next();
                f.put(k, String.valueOf(common.opt(k)));
            }
        }
        String actType = "22";
        JSONObject way = smsWay(data);
        if (way != null) {
            String at = way.optString("act_type", "");
            if (!at.isEmpty()) actType = at;
        }
        f.put("type", xor5Hex(actType));
        f.put("aid", "6383");
        f.put("std_verify_way", "mobile_sms_verify");
        f.put("new_authn_sdk_version", "1.0.0.413");
        f.put("mix_mode", "1");
        if (code != null && !code.isEmpty()) f.put("code", xor5Hex(code));
        return f;
    }

    private JSONObject mfaRequest(String path, Map<String, String> form) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("passport_jssdk_version", "5.1.2");
        q.put("passport_jssdk_type", "lite");
        q.put("is_from_ttaccountsdk", "1");
        q.put("aid", "6383");
        q.put("language", "zh");
        q.put("account_app_language", "zh-CN");
        q.put("new_authn_sdk_version", "1.0.0.413");
        StringBuilder payload = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (payload.length() > 0) payload.append('&');
            payload.append(e.getKey()).append('=').append(encComponent(e.getValue()));
        }
        Http.Resp r = Http.postForm(LOGIN_HOST + path + "?" + Http.query(q),
                Http.map("Accept", "application/json, text/javascript",
                        "Origin", HOST, "Referer", HOST + "/",
                        "Content-Type", "application/x-www-form-urlencoded"),
                payload.toString(), cookies);
        JSONObject o = json(r);
        if (o == null) throw new IOException("验证服务无响应");
        JSONObject data = o.optJSONObject("data");
        int err = data != null ? data.optInt("error_code", 0) : o.optInt("error_code", 0);
        if (err != 0) {
            String desc = data != null ? data.optString("description", "") : o.optString("description", "");
            throw new IOException(desc.isEmpty() ? "验证服务返回错误 (" + err + ")" : desc);
        }
        return data == null ? new JSONObject() : data;
    }

    private static String xor5Hex(String value) {
        byte[] raw = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) raw[i] ^= 5;
        return toHex(raw);
    }

    /** Follows the confirmed redirect chain, merging session cookies. */
    public boolean completeLogin(String redirectUrl) {
        cookies.saveInvalidSession(null);
        cachedSelfUser = null;
        selfUserAt = 0;
        try {
            java.net.URL url = new java.net.URL(new java.net.URL(HOST), redirectUrl);
            for (int i = 0; i < 6 && !redirectUrl.isEmpty() && isDouyinHttps(url); i++) {
                Http.Resp r = Http.getNoRedirect(url.toString(),
                        Http.map("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                                "Referer", HOST + "/"),
                        cookies);
                captureResponseMeta(r);
                String loc = r.header("Location");
                if (r.status >= 300 && r.status < 400 && loc != null) {
                    url = new java.net.URL(url, loc);
                } else {
                    break;
                }
            }
        } catch (IOException ignored) {
        }
        if (!loggedIn() || !ticketGuard.hasPendingTicket() || !msTokenCaptured) {
            // Ensure homepage hop runs so fresh msToken / server_data / __ac_nonce settle on the new session.
            try {
                Http.Resp home = Http.getNoRedirect(HOST + "/",
                        Http.map("Accept", "text/html,application/xhtml+xml"), cookies);
                captureResponseMeta(home);
                cookies.markWebBootstrap();
            } catch (Exception ignored) {
            }
        }
        boolean ready = loggedIn();
        if (ready) {
            cookies.saveInvalidSession(null);
            android.util.Log.d("dytvlogin", "Session ready, private-message ticket="
                    + ticketGuard.finishLogin());
        }
        return ready;
    }

    private static boolean isDouyinHttps(java.net.URL url) {
        String host = url.getHost().toLowerCase(java.util.Locale.ROOT);
        return "https".equals(url.getProtocol())
                && (host.equals("douyin.com") || host.endsWith(".douyin.com")
                || host.equals("snssdk.com") || host.endsWith(".snssdk.com"));
    }

    public String selfName() {
        JSONObject u = selfUser();
        if (u != null && !u.optString("nickname", "").isEmpty()) return u.optString("nickname");
        return "已登录";
    }

    Map<String, String> imIdentity() throws Exception {
        String path = "/passport/safe/get_identity_security_token/";
        String trace = hex(4);
        String query = Http.query(Http.map("passport_jssdk_version", "4.2.3",
                "passport_jssdk_type", "lite", "is_from_ttaccountsdk", "1", "aid", "6383",
                "language", "zh", "scene", "web_im", "auto_retry_req", "0",
                "skip_verify", "false", "identity_token_force_get_tag", "0",
                "biz_trace_id", trace, "id_token_version", "1.2.10",
                "msToken", cookies.get("msToken")));
        Map<String, String> headers = passportHeaders(path, false);
        headers.putAll(imSignedHeaders(path));
        headers.put("Referer", HOST + "/chat?isPopup=1");
        headers.put("x-tt-passport-trace-id", trace);
        JSONObject response = json(Http.getNoRedirect(HOST + path + "?" + query
                + "&a_bogus=" + Http.enc(Abogus.sign(query)), headers, cookies));
        JSONObject data = response == null ? null : response.optJSONObject("data");
        String token = data == null ? "" : data.optString("identity_security_token", "");
        String did = data == null ? "" : data.optString("device_id", "");
        android.util.Log.d("dytv-im", "imIdentity tokenLen=" + token.length()
                + " didLen=" + did.length());
        if (token.isEmpty()) throw new IOException("抖音未授权当前会话发送私信");
        return Http.map("identity_security_token", new JSONObject().put("token", token).toString(),
                "identity_security_device_id", did);
    }

    Map<String, String> imSignedHeaders(String path) throws Exception {
        Map<String, String> headers = ticketGuard.headers(path);
        if (sessionDtrait == null) sessionDtrait = Dtrait.build();
        headers.put("x-tt-session-dtrait", sessionDtrait);
        headers.put("x-tt-argus", "1");
        String uifid = cookies.get("UIFID");
        if (uifid == null || uifid.isEmpty()) uifid = cookies.get("UIFID_TEMP");
        if (uifid != null && !uifid.isEmpty()) headers.put("uifid", uifid);
        if ("/v1/message/send".equals(path)) {
            String csrf = webCsrf(HOST + "/");
            if (!csrf.isEmpty()) headers.put("x-secsdk-csrf-token", csrf);
        }
        return headers;
    }

    private final Object selfUserLock = new Object();

    public JSONObject selfUser() {
        JSONObject cached = cachedSelfUser;
        if (cached != null && android.os.SystemClock.elapsedRealtime() - selfUserAt < 120000L) {
            return cached;
        }
        synchronized (selfUserLock) {
            cached = cachedSelfUser;
            if (cached != null && android.os.SystemClock.elapsedRealtime() - selfUserAt < 120000L) {
                return cached;
            }
            try {
                bootstrap(false);
            } catch (Exception ignored) {
            }
            boolean sawNotLogged = false;
            for (int attempt = 0; attempt < 3; attempt++) {
                boolean authed = false;
                if (attempt > 0) {
                    if (!backoff(attempt)) break;
                    try {
                        bootstrap(true);
                    } catch (Exception ignored) {
                    }
                    authed = ticketGuard.hasTicket();
                }
                JSONObject o = querySelfProfile(authed);
                if (o == null) continue;
                int sc = o.optInt("status_code", 0);
                if (sc == 8 || o.optString("status_msg", "").contains("未登录")) {
                    sawNotLogged = true;
                    continue;
                }
                JSONObject u = extractSelfUser(o);
                if (u != null && !u.optString("nickname", "").isEmpty()) {
                    cookies.saveInvalidSession(null);
                    cachedSelfUser = u;
                    selfUserAt = android.os.SystemClock.elapsedRealtime();
                    UserProfile up = UserProfile.from(u);
                    if (up != null && com.android.douyin.tv.App.get() != null
                            && com.android.douyin.tv.App.get().store() != null) {
                        if (!up.nickname.isEmpty()) com.android.douyin.tv.App.get().store().setAccountName(up.nickname);
                        if (!up.avatar.isEmpty()) com.android.douyin.tv.App.get().store().setAccountAvatar(up.avatar);
                    }
                    return u;
                }
            }
            if (sawNotLogged && confirmPassportExpired()) {
                String sid = cookies.get("sessionid");
                if (sid == null || sid.isEmpty()) sid = cookies.get("sessionid_ss");
                if (sid != null && !sid.isEmpty()) cookies.saveInvalidSession(sid);
            }
            return null;
        }
    }

    private JSONObject querySelfProfile(boolean useAuthed) {
        try {
            String svid = ensureVerifyFp();
            Map<String, String> p = base();
            p.put("verifyFp", svid);
            p.put("fp", svid);
            p.put("msToken", cookies.get("msToken"));
            Http.Resp r = useAuthed
                    ? getAuthedJson(HOST, "/aweme/v1/web/user/profile/self/", p, HOST + "/")
                    : getJson(HOST, "/aweme/v1/web/user/profile/self/", p, HOST + "/", true);
            JSONObject o = json(r);
            android.util.Log.d("dytv-actions", "selfUser profile/self (auth=" + useAuthed + ") -> "
                    + (o == null ? "null" : o.toString().substring(0, Math.min(300, o.toString().length()))));
            return o;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static JSONObject extractSelfUser(JSONObject o) {
        if (o == null) return null;
        JSONObject u = o.optJSONObject("user");
        if (u == null) u = o.optJSONObject("user_info");
        if (u == null && o.optJSONObject("data") != null) {
            u = o.optJSONObject("data").optJSONObject("user");
            if (u == null) u = o.optJSONObject("data").optJSONObject("user_info");
        }
        return u;
    }

    private boolean confirmPassportExpired() {
        try {
            Http.Resp r = Http.get(LOGIN_HOST + "/passport/account/info/v2/?aid=6383",
                    Http.map("Accept", "application/json, text/plain, */*",
                            "Referer", HOST + "/", "Origin", HOST),
                    cookies);
            JSONObject o = json(r);
            JSONObject data = o == null ? null : o.optJSONObject("data");
            int err = data == null ? 0 : data.optInt("error_code", 0);
            android.util.Log.d("dytv-actions", "passport/account/info/v2 HTTP " + r.status + " err=" + err);
            return err == 13 || r.status == 401;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static String rand(int n) {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    public static String hex(int bytes) {
        byte[] b = new byte[bytes];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) sb.append(String.format(java.util.Locale.US, "%02x", x));
        return sb.toString();
    }

    public static String verifyFp() {
        String c = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder("verify_");
        int[] lens = {8, 8, 4, 4, 11};
        for (int k = 0; k < lens.length; k++) {
            if (k > 0) sb.append('_');
            for (int i = 0; i < lens[k]; i++) sb.append(c.charAt(r.nextInt(c.length())));
        }
        return sb.toString();
    }
}
