package com.android.douyin.tv.model;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LiveRoom implements Serializable {
    private static final long serialVersionUID = 1L;
    public String id = "";
    public String title = "";
    public String cover = "";
    public String nick = "";
    public String avatar = "";
    /** 主播 sec_uid：进主播主页用，直播接口的 owner 里可能没有，缺失时页面只提示。 */
    public String ownerSecUid = "";
    public String ownerId = "";
    public String webRid = "";
    public String hlsUrl = "";
    public String flvUrl = "";
    public final Map<String, String> hlsMap = new LinkedHashMap<>();
    public final Map<String, String> flvMap = new LinkedHashMap<>();
    public long viewers;

    public static List<LiveRoom> list(JSONArray data) {
        return list(data, false);
    }

    /** 关注直播接口的条目可能是 {room:...}/{data:...} 外层包装，并允许按 web_rid 待进房解析。 */
    public static List<LiveRoom> list(JSONArray data, boolean allowLookup) {
        List<LiveRoom> out = new ArrayList<>();
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject wrap = data.optJSONObject(i);
            if (wrap == null) continue;
            JSONObject envelope = obj(wrap, "data");
            if (envelope == null) envelope = wrap;
            JSONObject payload = obj(wrap, "room");
            if (payload == null) payload = obj(envelope, "room");
            if (payload == null) payload = envelope;
            if (allowLookup && payload.optInt("status", 2) == 4) continue;
            LiveRoom r = from(payload);
            if (r == null) continue;
            String webRid = wrap.optString("web_rid", envelope.optString("web_rid", r.webRid));
            if (!webRid.isEmpty()) r.webRid = webRid;
            if ((!r.id.isEmpty() && r.playable())
                    || (allowLookup && r.webRid.matches("[0-9]{1,22}"))) out.add(r);
        }
        return out;
    }

    private static JSONObject obj(JSONObject parent, String key) {
        JSONObject child = parent.optJSONObject(key);
        if (child != null) return child;
        Object value = parent.opt(key);
        if (value instanceof String && ((String) value).trim().startsWith("{")) {
            try { return new JSONObject((String) value); } catch (Exception ignored) {}
        }
        return null;
    }

    public boolean playable() {
        return hlsUrl.startsWith("http") || flvUrl.startsWith("http")
                || !hlsMap.isEmpty() || !flvMap.isEmpty();
    }

    public static LiveRoom from(JSONObject o) {
        if (o == null) return null;
        LiveRoom r = new LiveRoom();
        r.id = Aweme.optId(o, "id_str");
        if (r.id.isEmpty()) r.id = Aweme.optId(o, "id");
        if (r.id.isEmpty()) r.id = Aweme.optId(o, "room_id");
        r.title = o.optString("title", "");
        r.cover = Aweme.firstUrl(o.optJSONObject("cover"));
        if (r.cover.isEmpty()) r.cover = Aweme.firstUrl(o.optJSONObject("dynamic_cover"));
        JSONObject owner = o.optJSONObject("owner");
        if (owner != null) {
            r.nick = owner.optString("nickname", "");
            r.webRid = owner.optString("web_rid", "");
            r.ownerId = Aweme.optId(owner, "id_str");
            if (r.ownerId.isEmpty()) r.ownerId = Aweme.optId(owner, "id");
            if (r.ownerId.isEmpty()) r.ownerId = Aweme.optId(owner, "uid");
            r.avatar = Aweme.firstUrl(owner.optJSONObject("avatar_thumb"));
            r.ownerSecUid = owner.optString("sec_uid", "");
            if (r.ownerSecUid.isEmpty()) r.ownerSecUid = owner.optString("secure_id", "");
            if (r.ownerSecUid.isEmpty()) r.ownerSecUid = owner.optString("sec_uid_str", "");
        }
        if (r.webRid.isEmpty()) r.webRid = o.optString("web_rid", "");
        JSONObject stats = o.optJSONObject("stats");
        if (stats != null) r.viewers = stats.optLong("user_count");
        JSONObject su = o.optJSONObject("stream_url");
        if (su != null) {
            fillMap(su.optJSONObject("hls_pull_url_map"), r.hlsMap);
            r.hlsUrl = pick(su.optJSONObject("hls_pull_url_map"));
            if (r.hlsUrl.isEmpty()) r.hlsUrl = su.optString("hls_pull_url", "");
            fillMap(su.optJSONObject("flv_pull_url"), r.flvMap);
            r.flvUrl = pick(su.optJSONObject("flv_pull_url"));
            if (r.flvUrl.isEmpty()) r.flvUrl = su.optString("rtmp_pull_url", "");
            if (!r.playable()) r.readSdkStreams(su);
        }
        return r;
    }

    /** 新版直播流只在 live_core_sdk_data.pull_data.stream_data 里给出。 */
    private void readSdkStreams(JSONObject streamUrl) {
        JSONObject sdk = streamUrl.optJSONObject("live_core_sdk_data");
        JSONObject pull = sdk == null ? null : sdk.optJSONObject("pull_data");
        if (pull == null) return;
        try {
            JSONObject data = new JSONObject(pull.optString("stream_data")).optJSONObject("data");
            if (data == null) return;
            for (String q : new String[]{"uhd", "hd", "sd", "origin", "ld"}) {
                JSONObject main = data.optJSONObject(q) == null ? null : data.optJSONObject(q).optJSONObject("main");
                if (main == null) continue;
                String hls = main.optString("hls", "");
                String flv = main.optString("flv", "");
                if (hls.startsWith("http")) hlsMap.put(q, hls);
                if (flv.startsWith("http")) flvMap.put(q, flv);
            }
            if (hlsUrl.isEmpty()) hlsUrl = pickMap(hlsMap);
            if (flvUrl.isEmpty()) flvUrl = pickMap(flvMap);
        } catch (Exception ignored) {}
    }

    private static String pickMap(Map<String, String> map) {
        String prefer = map.get("hd");
        if (prefer == null) prefer = map.get("sd");
        if (prefer == null) prefer = map.get("origin");
        if (prefer != null && prefer.startsWith("http")) return prefer;
        for (String u : map.values()) if (u.startsWith("http")) return u;
        return "";
    }

    private static void fillMap(JSONObject map, Map<String, String> out) {
        if (map == null) return;
        JSONArray names = map.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i, "");
            String v = map.optString(k, "");
            if (!k.isEmpty() && v.startsWith("http")) out.put(k, v);
        }
    }

    public String[] urlList(String qualityKey) {
        List<String> flvs = new ArrayList<>();
        List<String> hlss = new ArrayList<>();
        String qHls = qualityUrl(hlsMap, qualityKey);
        String qFlv = qualityUrl(flvMap, qualityKey);
        addUnique(flvs, qFlv);
        addUnique(flvs, flvMap.get("HD1"));
        addUnique(flvs, flvUrl);
        for (String u : flvMap.values()) addUnique(flvs, u);

        addUnique(hlss, qHls);
        addUnique(hlss, hlsMap.get("HD1"));
        addUnique(hlss, hlsUrl);
        for (String u : hlsMap.values()) addUnique(hlss, u);

        // FLV 低延迟优先，HLS 作为备用交替排入；失败时按顺序自动切协议，不再单独设置优先项
        List<String> out = new ArrayList<>();
        int max = Math.max(flvs.size(), hlss.size());
        for (int i = 0; i < max && out.size() < 4; i++) {
            if (i < flvs.size()) addUnique(out, flvs.get(i));
            if (out.size() < 4 && i < hlss.size()) addUnique(out, hlss.get(i));
        }
        return out.toArray(new String[0]);
    }

    private static String qualityUrl(Map<String, String> map, String key) {
        if (key == null || "auto".equals(key)) return null;
        String v = map.get(key);
        if (v == null) {
            if ("FULL_HD1".equals(key)) v = map.get("uhd");
            if (v == null && ("FULL_HD1".equals(key) || "HD1".equals(key))) v = map.get("hd");
            if (v == null && "SD1".equals(key)) v = map.get("sd");
            if (v == null && "SD2".equals(key)) v = map.get("ld");
        }
        return v != null && v.startsWith("http") ? v : null;
    }

    private static void addUnique(List<String> out, String u) {
        if (u != null && u.startsWith("http") && !out.contains(u)) out.add(u);
    }

    private static String pick(JSONObject map) {
        if (map == null) return "";
        String[] prefer = {"HD1", "FULL_HD1", "SD1", "SD2", "FULL_HD"};
        for (String k : prefer) {
            String v = map.optString(k, "");
            if (v.startsWith("http")) return v;
        }
        JSONArray names = map.names();
        if (names != null) {
            for (int i = 0; i < names.length(); i++) {
                String v = map.optString(names.optString(i), "");
                if (v.startsWith("http")) return v;
            }
        }
        return "";
    }
}
