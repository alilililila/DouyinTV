package com.android.douyin.tv.util;

import java.util.HashMap;
import java.util.Map;

/**
 * 抖音评论里的 [表情名] 文本转成系统 Emoji。
 * 只映射 Android 4.4 自带的 NotoColorEmoji 也认识的字符（Unicode 6.x）：
 * 不联网、不引资源、不增加任何请求。
 */
public final class DouyinEmoji {
    private DouyinEmoji() {}

    private static final Map<String, String> MAP = new HashMap<>();

    private static void put(String name, String emoji) {
        MAP.put(name, emoji);
    }

    static {
        put("微笑", "😊"); put("开心", "😃"); put("大笑", "😆"); put("笑哭", "😂"); put("捂脸", "😅");
        put("呲牙", "😁"); put("憨笑", "😄"); put("偷笑", "😏"); put("坏笑", "😏"); put("机智", "😏");
        put("调皮", "😜"); put("吐舌", "😝"); put("色", "😍"); put("爱慕", "😍"); put("可爱", "😘");
        put("舔屏", "😋"); put("酷", "😎"); put("得意", "😎"); put("耶", "✌"); put("胜利", "✌");
        put("流泪", "😢"); put("大哭", "😭"); put("伤心", "😢"); put("委屈", "😞"); put("难过", "😔");
        put("可怜", "😔"); put("衰", "😩"); put("抓狂", "😫"); put("困", "😪"); put("睡", "😴");
        put("撇嘴", "😒"); put("白眼", "😒"); put("无语", "😑"); put("我想静静", "😑"); put("尴尬", "😅");
        put("冷汗", "😰"); put("惊恐", "😨"); put("震惊", "😱"); put("晕", "😵"); put("疑问", "😕");
        put("害羞", "😳"); put("闭嘴", "😶"); put("生气", "😠"); put("发怒", "😡"); put("打脸", "😅");
        put("赞", "👍"); put("强", "💪"); put("弱", "👎"); put("ok", "👌"); put("OK", "👌");
        put("鼓掌", "👏"); put("祈祷", "🙏"); put("作揖", "🙏"); put("拳头", "👊"); put("击掌", "🙌");
        put("玫瑰", "🌹"); put("心", "❤"); put("爱心", "❤"); put("红心", "❤"); put("心碎", "💔");
        put("比心", "💗"); put("送心", "💝"); put("飞吻", "😘"); put("666", "👍"); put("给力", "👍");
        put("中国赞", "👍"); put("火", "🔥"); put("爆", "💥"); put("星星", "⭐"); put("礼物", "🎁");
        put("蛋糕", "🎂"); put("啤酒", "🍺"); put("咖啡", "☕"); put("茶", "🍵"); put("西瓜", "🍉");
        put("苹果", "🍎"); put("太阳", "☀"); put("月亮", "🌙"); put("下雨", "☔"); put("雪", "❄");
        put("花", "🌸"); put("树", "🌳"); put("熊猫", "🐼"); put("狗", "🐶"); put("猫", "🐱");
        put("猪", "🐷"); put("兔子", "🐰"); put("牛", "🐮"); put("老虎", "🐯"); put("猴子", "🐵");
    }

    /** 把文本里的 [表情名] 替换成对应 Emoji；没收录的原样保留。 */
    public static String decode(String text) {
        if (text == null) return "";
        int open = text.indexOf('[');
        if (open < 0) return text;
        StringBuilder out = null;
        int i = 0, n = text.length();
        while (i < n) {
            open = text.indexOf('[', i);
            if (open < 0) break;
            int close = text.indexOf(']', open + 1);
            if (close < 0) break;
            String emoji = MAP.get(text.substring(open + 1, close));
            if (emoji != null) {
                if (out == null) {
                    out = new StringBuilder(n);
                    out.append(text, 0, open);
                }
                out.append(emoji);
            } else if (out != null) {
                out.append(text, open, close + 1);
            }
            i = close + 1;
        }
        if (out == null) return text;
        out.append(text, i, n);
        return out.toString();
    }
}