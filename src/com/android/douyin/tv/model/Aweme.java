package com.android.douyin.tv.model;

import android.media.MediaCodecInfo;

import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class Aweme {
    private static volatile Boolean cachedHwHevc;
    private static volatile Boolean cachedHw4kHevc;
    /** 自动档下 4K 卡过一次（掉帧或连续重缓冲），本次会话不再自动选 4K。 */
    private static volatile boolean autoCapAt1080p;

    public static void markAuto4kCongested() {
        autoCapAt1080p = true;
    }

    /** 硬件 HEVC 与 4K HEVC 支持情况一次扫完：老盒子只解 H.264，别让它去碰 HEVC/4K。 */
    private static synchronized void detectHevc() {
        if (cachedHwHevc != null && cachedHw4kHevc != null) return;
        boolean supported = false;
        boolean supports4k = false;
        try {
            Class<?> cl = Class.forName("android.media.MediaCodecList");
            int regular = cl.getField("REGULAR_CODECS").getInt(null);
            Object list = cl.getConstructor(int.class).newInstance(regular);
            MediaCodecInfo[] infos = (MediaCodecInfo[]) cl.getMethod("getCodecInfos").invoke(list);
            for (MediaCodecInfo info : infos) {
                if (info == null || info.isEncoder()) continue;
                String name = info.getName();
                if (name == null) continue;
                String lower = name.toLowerCase(Locale.US);
                if (lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
                        || lower.contains(".sw.") || lower.contains("software")) {
                    continue;
                }
                for (String type : info.getSupportedTypes()) {
                    if (!"video/hevc".equalsIgnoreCase(type)) continue;
                    supported = true;
                    if (!supports4k) {
                        try {
                            MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(type);
                            MediaCodecInfo.VideoCapabilities vc = caps == null ? null : caps.getVideoCapabilities();
                            if (vc != null && vc.isSizeSupported(3840, 2160)) supports4k = true;
                        } catch (Throwable ignored) {}
                    }
                    break;
                }
                if (supported && supports4k) break;
            }
        } catch (Throwable ignored) {}
        cachedHwHevc = supported;
        cachedHw4kHevc = supports4k;
    }

    /** Detect hardware HEVC decoder once so legacy H.264-only boxes never regress. */
    public static boolean hasHardwareHevcDecoder() {
        if (cachedHwHevc == null) detectHevc();
        return Boolean.TRUE.equals(cachedHwHevc);
    }

    /** 只有真能硬解 2160p 的机器才值得自动上 4K；软解 4K 一定卡。 */
    public static boolean hasHardware4kHevcDecoder() {
        if (cachedHw4kHevc == null) detectHevc();
        return Boolean.TRUE.equals(cachedHw4kHevc);
    }

    /** 自动档：屏幕物理分辨率超过 1080P、有 4K 硬解、本次会话没卡过，才选 4K。 */
    private static boolean shouldAutoUse4k() {
        if (autoCapAt1080p || !hasHardware4kHevcDecoder()) return false;
        try {
            com.android.douyin.tv.App app = com.android.douyin.tv.App.get();
            if (app == null) return false;
            android.view.WindowManager wm = (android.view.WindowManager)
                    app.getSystemService(android.content.Context.WINDOW_SERVICE);
            android.view.Display d = wm == null ? null : wm.getDefaultDisplay();
            if (d == null) return false;
            android.view.Display.Mode mode = d.getMode();
            return mode != null && Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight()) > 2048;
        } catch (Throwable ignored) {}
        return false;
    }

    public String id = "";
    public String desc = "";
    public long createTime;
    public long durationMs;
    public int videoWidth;
    public int videoHeight;
    public String authorSecUid = "";
    public String authorName = "";
    public String authorUid = "";
    public String authorAvatar = "";
    /** 作者粉丝数：抖音 feed 的 author 对象自带，不用额外请求。 */
    public long authorFollowerCount;
    public String cover = "";
    /** 原始封面，通常最接近视频画面（切集垫底用）。 */
    public String originCover = "";
    /** 图文的背景音乐（音频直链 + 标题）。视频不用它，播放器自己出声音。 */
    public String musicUrl = "";
    public String musicTitle = "";

    /** 列表卡片的封面：统一用「我的」页那一张（抖音裁好的 cover），别再各页面各挑一张。 */
    public String poster() {
        if (cover != null && !cover.isEmpty()) return cover;
        if (originCover != null && !originCover.isEmpty()) return originCover;
        // 图文偶尔只有图、没有 cover：卡片直接用第一张图，免得出现空白格子
        return imageUrls.isEmpty() ? "" : imageUrls.get(0);
    }
    public long diggCount;
    public long commentCount;
    public long shareCount;
    /** 收藏数 / 我是否已收藏（右栏星标用）。 */
    public long collectCount;
    public int userCollected;
    /** 合集信息：mixId 非空表示这条视频属于某个合集（抖音的「合集」/短剧）。 */
    public String mixId = "";
    public String mixName = "";
    public int mixEpisode;
    public int mixTotal;
    public int userDigged;
    public boolean images;
    /** 图文作品的图片地址（顺序即左右切换顺序）。 */
    public final List<String> imageUrls = new ArrayList<>();
    /**
     * 与 imageUrls 一一对应：该位是「动图」时给出它自带的那小段视频，静态图给空串。
     * 抖音的实况图（动态壁纸）就是静态图 + 一段 mp4，解析时不额外发请求，只是多读几个字段。
     */
    public final List<String> imageVideos = new ArrayList<>();
    public boolean isAd;
    public String videoUri = "";
    public final List<String> playUrls = new ArrayList<>();
    private final List<Rendition> compatible = new ArrayList<>();

    private static final class Rendition {
        final int width;
        final int height;
        final int pixels;
        final int bitrate;
        final boolean hevc;
        final boolean hdr10;
        final String gearName;
        final Set<String> urls = new LinkedHashSet<>();

        Rendition(JSONObject address, int bitrate, boolean hevc, boolean hdr10, String gearName) {
            width = address.optInt("width");
            height = address.optInt("height");
            pixels = Math.min(width, height);
            this.bitrate = bitrate;
            this.hevc = hevc;
            this.hdr10 = hdr10;
            this.gearName = gearName == null ? "" : gearName;
            addUrls(urls, address);
        }

        /** Portrait >2160px tall (e.g. 2160x3840) triggers TextureView YUV stride corruption on Android TV SoCs. */
        boolean exceedsTextureHeight() {
            return height > 2160;
        }

        boolean riskyOnCurrentApi() {
            if (exceedsTextureHeight()) return true;
            return hdr10 && Build.VERSION.SDK_INT < 29;
        }

        long effectiveBitrate() {
            // HEVC/ByteVC1 delivers ~1.4x perceptual quality per bit vs H.264
            long base = Math.max(bitrate, 1);
            return hevc ? (base * 14L) / 10L : base;
        }
    }

    public List<String> playCandidates(String ratio) {
        Set<String> out = new LinkedHashSet<>();
        boolean hwHevc = hasHardwareHevcDecoder();
        boolean force4k = "4k".equals(ratio);
        boolean autoMode = ratio == null || "auto".equals(ratio);
        // 自动档只在「大屏 + 4K 硬解 + 没卡过」时才上 4K，其余一律按 1080P 排
        boolean maxQuality = force4k || (autoMode && shouldAutoUse4k());
        String resolvedRatio = maxQuality || autoMode ? "1080p" : ratio;
        final int target = maxQuality ? 2160
                : "1080p".equals(resolvedRatio) ? 1080
                : "540p".equals(resolvedRatio) ? 540 : 720;
        List<Rendition> sorted = new ArrayList<>();
        for (Rendition r : compatible) {
            if (!r.hevc || hwHevc) sorted.add(r);
        }
        if (sorted.isEmpty()) sorted.addAll(compatible);
        java.util.Collections.sort(sorted, (a, b) -> {
            // Always prefer safe TextureView renditions (height <= 2160, 8-bit on Android <= 9)
            if (a.riskyOnCurrentApi() != b.riskyOnCurrentApi()) {
                return Boolean.compare(a.riskyOnCurrentApi(), b.riskyOnCurrentApi());
            }
            if (maxQuality) {
                if (a.pixels != b.pixels) return Integer.compare(b.pixels, a.pixels);
                int cmp = Long.compare(b.effectiveBitrate(), a.effectiveBitrate());
                if (cmp != 0) return cmp;
                return Boolean.compare(b.hevc, a.hevc);
            }
            int da = Math.abs(a.pixels - target);
            int db = Math.abs(b.pixels - target);
            if (da != db) return Integer.compare(da, db);
            int cmp = Long.compare(b.effectiveBitrate(), a.effectiveBitrate());
            if (cmp != 0) return cmp;
            return Boolean.compare(b.hevc, a.hevc);
        });
        // Tier 1: per-rendition signed /aweme/v1/play/?...file_id=... URLs (keeps exact HEVC/4K stream).
        // 实测直连 CDN 域名（v*-web/-weba.douyinvod.com）在这类电视上稳定 403，
        // 而签名的 play 接口每次都成功；先试它，避免每条片源白白多等 4×1.2s 的重试。
        // 4K 档只占前 3 个槽位，后面必须留 1080P 签名流兜底，4K 全挂时还能降档播
        int tier1Cap = maxQuality ? 3 : 5;
        for (Rendition r : sorted) {
            for (String url : r.urls) {
                if (url != null && url.contains("/aweme/v1/play/") && out.size() < tier1Cap) {
                    out.add(url);
                }
            }
        }
        if (maxQuality) {
            for (Rendition r : sorted) {
                if (r.pixels > 1088) continue;
                for (String url : r.urls) {
                    if (url != null && url.contains("/aweme/v1/play/") && out.size() < 5) out.add(url);
                }
            }
        }
        // Tier 2: direct non-web-prime CDN URLs from top-ranked renditions
        for (Rendition r : sorted) {
            for (String url : r.urls) {
                if (url != null && !url.contains("/aweme/v1/play/") && !url.contains("-web-prime.")
                        && out.size() < 6) {
                    out.add(url);
                }
            }
        }
        // Ensure at least one H.264 fallback URL exists for decoder resilience
        for (Rendition r : sorted) {
            if (r.hevc) continue;
            for (String url : r.urls) {
                if (url != null && !url.contains("-web-prime.") && out.size() < 6) {
                    out.add(url);
                    break;
                }
            }
        }
        // Tier 3: remaining non-web-prime fallback URLs
        for (String url : playUrls) {
            if (url != null && !url.contains("-web-prime.") && out.size() < 6) out.add(url);
        }
        // Tier 4: generic play fallback
        String play = videoUri.isEmpty() ? "" : "https://www.douyin.com/aweme/v1/play/?video_id="
                + videoUri + "&ratio=" + resolvedRatio + "&line=0";
        if (!play.isEmpty() && out.size() < 6) out.add(play);
        // Tier 5: -web-prime. CDN URLs only as last resort
        for (Rendition r : sorted) {
            for (String url : r.urls) {
                if (url != null && url.contains("-web-prime.") && out.size() < 6) out.add(url);
            }
        }
        return new ArrayList<>(out);
    }

    public String shareUrl() {
        return "https://www.douyin.com/video/" + id;
    }

    public boolean playable() {
        return !videoUri.isEmpty() || !playUrls.isEmpty();
    }

    public void copyStreamsFrom(Aweme fresh) {
        if (fresh == null) return;
        playUrls.clear();
        playUrls.addAll(fresh.playUrls);
        compatible.clear();
        compatible.addAll(fresh.compatible);
        if (!fresh.videoUri.isEmpty()) videoUri = fresh.videoUri;
        if (fresh.videoWidth > 0 && fresh.videoHeight > 0) {
            videoWidth = fresh.videoWidth;
            videoHeight = fresh.videoHeight;
        }
        if (fresh.durationMs > 0) durationMs = fresh.durationMs;
        if (!fresh.cover.isEmpty()) cover = fresh.cover;
        if (!fresh.originCover.isEmpty()) originCover = fresh.originCover;
    }

    public static Aweme from(JSONObject o) {
        if (o == null) return null;
        Aweme a = new Aweme();
        a.id = optId(o, "aweme_id");
        a.desc = o.optString("desc", "");
        a.createTime = o.optLong("create_time");
        a.userDigged = o.optBoolean("user_digged", false) || o.optInt("user_digged", 0) == 1 ? 1 : 0;
        a.userCollected = o.optBoolean("collect_stat", false) || o.optInt("collect_stat", 0) == 1
                || o.optInt("is_collects_selected", 0) == 1 ? 1 : 0;
        a.isAd = looksLikeAd(o);
        JSONObject stats = o.optJSONObject("statistics");
        if (stats != null) {
            a.diggCount = stats.optLong("digg_count");
            a.commentCount = stats.optLong("comment_count");
            a.collectCount = stats.optLong("collect_count");
            a.shareCount = stats.optLong("share_count");
        }
        // 图文自带背景音乐：只有图文会用，视频一律不读，省得白解析
        JSONObject music = o.optJSONObject("music");
        if (music != null) {
            a.musicTitle = music.optString("title", "");
            a.musicUrl = httpFirst(music.optJSONObject("play_url"));
            if (a.musicUrl.isEmpty()) a.musicUrl = httpFirst(music.optJSONObject("play_url_lowbr"));
        }
        JSONObject mix = o.optJSONObject("mix_info");
        if (mix == null) mix = o.optJSONObject("mixInfo");
        if (mix != null) {
            a.mixId = optId(mix, "mix_id");
            if (a.mixId.isEmpty()) a.mixId = mix.optString("mixId", "");
            a.mixName = mix.optString("mix_name", "");
            if (a.mixName.isEmpty()) a.mixName = mix.optString("mixName", "");
            JSONObject st = mix.optJSONObject("statis");
            if (st == null) st = mix.optJSONObject("statistics");
            if (st != null) {
                a.mixEpisode = st.optInt("current_episode", 0);
                a.mixTotal = st.optInt("updated_to_episode", 0);
                if (a.mixTotal <= 0) a.mixTotal = st.optInt("collect_count", 0);
            }
        }
        JSONObject author = o.optJSONObject("author");
        if (author != null) {
            a.authorUid = optId(author, "uid");
            a.authorSecUid = author.optString("sec_uid", "");
            a.authorName = author.optString("nickname", "");
            a.authorFollowerCount = author.optLong("follower_count", 0L);
            a.authorAvatar = firstUrl(author.optJSONObject("avatar_thumb"));
            if (a.authorAvatar.isEmpty()) a.authorAvatar = firstUrl(author.optJSONObject("avatar_medium"));
        }
        JSONObject video = o.optJSONObject("video");
        if (video != null) {
            a.durationMs = video.optLong("duration");
            a.videoWidth = video.optInt("width");
            a.videoHeight = video.optInt("height");
            a.cover = firstUrl(video.optJSONObject("cover"));
            if (a.cover.isEmpty()) a.cover = firstUrl(video.optJSONObject("origin_cover"));
            if (a.cover.isEmpty()) a.cover = firstUrl(video.optJSONObject("dynamic_cover"));
            // 原始封面（origin_cover）最接近视频本身的画面，切集时用它垫底，避免与首帧错位
            a.originCover = firstUrl(video.optJSONObject("origin_cover"));
            if (a.originCover.isEmpty()) a.originCover = a.cover;
            Set<String> urls = new LinkedHashSet<>();
            JSONObject play = video.optJSONObject("play_addr_h264");
            if (play == null) play = video.optJSONObject("play_addr");
            if (play != null) {
                a.videoUri = play.optString("uri", "");
                if (a.videoUri.isEmpty()) a.videoUri = play.optString("url_key", "");
                if (a.videoWidth <= 0) a.videoWidth = play.optInt("width");
                if (a.videoHeight <= 0) a.videoHeight = play.optInt("height");
            }
            JSONObject hevcAddr = video.optJSONObject("play_addr_265");
            if (hevcAddr == null) hevcAddr = video.optJSONObject("play_addr_bytevc1");
            if (hevcAddr != null) {
                a.addCompatible(hevcAddr, 0, true, false, "play_addr_265");
                addUrls(urls, hevcAddr);
            }
            JSONObject playDefault = video.optJSONObject("play_addr");
            if (playDefault != null) {
                a.addCompatible(playDefault, 0, false, false, "play_addr");
                addUrls(urls, playDefault);
            }
            JSONObject avc = video.optJSONObject("play_addr_h264");
            if (avc != null) {
                a.addCompatible(avc, 0, false, false, "play_addr_h264");
                addUrls(urls, avc);
            }
            JSONArray rates = video.optJSONArray("bit_rate");
            if (rates != null) {
                for (int i = 0; i < rates.length(); i++) {
                    JSONObject rate = rates.optJSONObject(i);
                    if (rate == null) continue;
                    String fmt = rate.optString("format", "");
                    if ("dash".equalsIgnoreCase(fmt)) continue;
                    boolean isHevc = rate.optInt("is_h265") != 0 || rate.optInt("is_bytevc1") != 0;
                    String gear = rate.optString("gear_name", "");
                    String hdrBit = rate.optString("HDR_bit", "");
                    String hdrType = rate.optString("HDR_type", "");
                    boolean isHdr10 = "10".equals(hdrBit)
                            || (!hdrType.isEmpty() && !"0".equals(hdrType))
                            || gear.toLowerCase(Locale.US).contains("hdr")
                            || gear.toLowerCase(Locale.US).contains("10bit");
                    JSONObject address = rate.optJSONObject("play_addr");
                    if (address != null) {
                        a.addCompatible(address, rate.optInt("bit_rate"), isHevc, isHdr10, gear);
                        addUrls(urls, address);
                    }
                }
            }
            a.playUrls.addAll(urls);
        }
        JSONArray imgs = o.optJSONArray("images");
        JSONObject post = o.optJSONObject("image_post_info");
        if (imgs == null || imgs.length() == 0) {
            if (post != null) imgs = post.optJSONArray("images");
        }
        if (imgs == null || imgs.length() == 0) imgs = o.optJSONArray("image_list");
        if (imgs != null && imgs.length() > 0) {
            a.images = true;
            for (int i = 0; i < imgs.length(); i++) {
                JSONObject it = imgs.optJSONObject(i);
                if (it == null) continue;
                // 有的给 url_list，有的包一层 display_image / origin_image
                String url = firstUrlIn(it);
                if (url.isEmpty()) url = firstUrlIn(it.optJSONObject("display_image"));
                if (url.isEmpty()) url = firstUrlIn(it.optJSONObject("origin_image"));
                if (url.isEmpty()) continue;
                a.imageUrls.add(url);
                a.imageVideos.add(liveVideoIn(it));
            }
        }
        return a;
    }

    /**
     * 这张图是「动图」（实况图/动态壁纸）时返回它那一段视频的地址。
     * 抖音挂在 images[i].video.play_addr 上（已按实际返回核对过），没有就是普通静图。
     */
    private static String liveVideoIn(JSONObject it) {
        JSONObject v = it.optJSONObject("video");
        if (v == null) {
            JSONObject live = it.optJSONObject("live_photo");
            if (live != null) v = live.optJSONObject("video");
        }
        if (v == null) return "";
        String u = firstUrlIn(v.optJSONObject("play_addr"));
        if (u.isEmpty()) u = firstUrlIn(v.optJSONObject("play_addr_h264"));
        if (u.isEmpty()) {
            String direct = v.optString("play_url", "");
            if (direct.startsWith("http")) u = direct;
        }
        return u;
    }

    private static String firstUrlIn(JSONObject o) {
        if (o == null) return "";
        JSONArray urls = o.optJSONArray("url_list");
        if (urls == null || urls.length() == 0) return "";
        for (int i = 0; i < urls.length(); i++) {
            String u = urls.optString(i, "");
            if (!u.isEmpty()) return u;
        }
        return "";
    }

    private void addCompatible(JSONObject address, int bitrate, boolean hevc, boolean hdr10, String gearName) {
        Rendition rendition = new Rendition(address, bitrate, hevc, hdr10, gearName);
        if (rendition.pixels > 0 && !rendition.urls.isEmpty()) compatible.add(rendition);
    }

    private static boolean looksLikeAd(JSONObject o) {
        if (o.optBoolean("is_ad", false) || o.optBoolean("is_ads", false)) return true;
        if (o.optInt("is_ad", 0) == 1 || o.optInt("is_ads", 0) == 1) return true;
        if (o.optJSONObject("raw_ad_data") != null || o.optJSONObject("adv_promotion") != null
                || o.optJSONObject("ad_info") != null) return true;
        if (o.optLong("ad_id", 0) > 0) return true;
        String src = o.optString("ad_aweme_source", "");
        return !src.isEmpty() && !"0".equals(src);
    }

    private static boolean isCleanStreamUrl(String u) {
        if (u == null || !u.startsWith("http")) return false;
        return !u.contains("playwm") && !u.contains("watermark=1");
    }

    private static void addUrls(Set<String> out, JSONObject addr) {
        if (addr == null) return;
        JSONArray list = addr.optJSONArray("url_list");
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            String u = list.optString(i, "");
            if (isCleanStreamUrl(u)) out.add(u);
        }
    }

    public static String firstUrl(JSONObject img) {
        if (img == null) return "";
        JSONArray list = img.optJSONArray("url_list");
        if (list == null) return "";
        for (int i = 0; i < list.length(); i++) {
            String u = list.optString(i, "");
            if (u.startsWith("http")) return u;
        }
        return "";
    }

    /** 音频地址优先取 http：老安卓（4.x）的 MediaPlayer 走 https 容易连不上。 */
    private static String httpFirst(JSONObject obj) {
        if (obj == null) return "";
        JSONArray list = obj.optJSONArray("url_list");
        if (list == null) return "";
        String fallback = "";
        for (int i = 0; i < list.length(); i++) {
            String u = list.optString(i, "");
            if (!u.startsWith("http")) continue;
            if (u.startsWith("http://")) return u;
            if (fallback.isEmpty()) fallback = u;
        }
        return fallback;
    }

    public static String optId(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return "";
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            return String.format(java.util.Locale.US, "%.0f", d);
        }
        return String.valueOf(v);
    }

    public static List<Aweme> list(JSONArray arr) {
        List<Aweme> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            Aweme a = from(arr.optJSONObject(i));
            if (a != null && !a.id.isEmpty() && !a.isAd) out.add(a);
        }
        return out;
    }
}
