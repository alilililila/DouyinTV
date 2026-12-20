package com.android.douyin.tv.model;

import org.json.JSONArray;
import org.json.JSONObject;

public class UserProfile {
    public String secUid = "";
    public String nickname = "";
    public String avatar = "";
    public String signature = "";
    /** 官方主页背景图（cover_url），可能为空。 */
    public String cover = "";
    /** 抖音号：优先 unique_id，没有数字就回退 short_id。 */
    public String uniqueId = "";
    /** IP 属地（去掉「IP属地：」前缀）。 */
    public String ip = "";
    /** 性别：男 / 女，未知为空。 */
    public String gender = "";
    public long followers;
    public long following;
    public long awemes;
    public long likes;
    /** 0 未关注，1 已关注，2 互关。 */
    public int followStatus;
    /** 旧版本缓存的资料没有 follow_status 字段，用来触发一次补拉。 */
    public boolean hasFollowStatus;

    public boolean isFollowed() {
        return followStatus == 1 || followStatus == 2;
    }

    public static UserProfile from(JSONObject user) {
        if (user == null) return null;
        UserProfile p = new UserProfile();
        p.secUid = user.optString("sec_uid", "");
        p.nickname = user.optString("nickname", "");
        p.signature = user.optString("signature", "");
        p.avatar = Aweme.firstUrl(user.optJSONObject("avatar_thumb"));
        if (p.avatar.isEmpty()) p.avatar = Aweme.firstUrl(user.optJSONObject("avatar_medium"));
        if (p.avatar.isEmpty()) p.avatar = Aweme.firstUrl(user.optJSONObject("avatar_larger"));
        if (p.avatar.isEmpty()) p.avatar = Aweme.firstUrl(user.optJSONObject("avatar_168x168"));
        if (p.avatar.isEmpty()) p.avatar = Aweme.firstUrl(user.optJSONObject("avatar_300x300"));
        if (p.avatar.isEmpty()) {
            String direct = user.optString("avatar_url", "");
            if (direct.startsWith("http")) p.avatar = direct;
        }
        p.cover = firstUrl(user.opt("cover_url"));
        if (p.cover.isEmpty()) p.cover = firstUrl(user.opt("white_cover_url"));
        if (p.cover.isEmpty()) p.cover = firstUrl(user.opt("background_image"));
        String uid = user.optString("unique_id", "").trim();
        if (uid.isEmpty()) {
            long shortId = user.optLong("short_id", 0L);
            if (shortId > 0) uid = String.valueOf(shortId);
        }
        p.uniqueId = uid;
        String ip = user.optString("ip_location", "").trim();
        if (ip.isEmpty()) ip = user.optString("province", "").trim();
        if (ip.startsWith("IP属地")) ip = ip.substring(4).replace("：", "").replace(":", "").trim();
        p.ip = "未知".equals(ip) ? "" : ip;
        int gender = user.optInt("gender", 0);
        p.gender = gender == 1 ? "男" : gender == 2 ? "女" : "";
        p.followers = user.optLong("follower_count");
        p.following = user.optLong("following_count");
        p.awemes = user.optLong("aweme_count");
        p.likes = user.optLong("total_favorited");
        p.followStatus = user.optInt("follow_status", 0);
        p.hasFollowStatus = user.has("follow_status");
        return p;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("sec_uid", secUid);
            o.put("nickname", nickname);
            o.put("signature", signature);
            o.put("avatar_url", avatar);
            o.put("cover_url", cover);
            o.put("unique_id", uniqueId);
            o.put("ip_location", ip);
            o.put("gender", "男".equals(gender) ? 1 : "女".equals(gender) ? 2 : 0);
            o.put("follower_count", followers);
            o.put("following_count", following);
            o.put("aweme_count", awemes);
            o.put("total_favorited", likes);
            o.put("follow_status", followStatus);
        } catch (Exception ignored) {
        }
        return o;
    }

    /** 背景图字段可能是 url_list 数组、对象或字符串，统一取出第一个 http 链接。 */
    private static String firstUrl(Object v) {
        if (v instanceof JSONObject) {
            String u = Aweme.firstUrl((JSONObject) v);
            return u.isEmpty() ? firstUrl(((JSONObject) v).opt("url")) : u;
        }
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            for (int i = 0; i < arr.length(); i++) {
                String u = firstUrl(arr.opt(i));
                if (!u.isEmpty()) return u;
            }
            return "";
        }
        if (v instanceof String) {
            String s = (String) v;
            return s.startsWith("http") ? s : "";
        }
        return "";
    }
}