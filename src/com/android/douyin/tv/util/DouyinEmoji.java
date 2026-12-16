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
        // 笑脸 / 表情
        put("微笑", "😊"); put("开心", "😃"); put("大笑", "😆"); put("笑哭", "😂"); put("捂脸", "😅");
        put("呲牙", "😁"); put("憨笑", "😄"); put("偷笑", "😏"); put("坏笑", "😏"); put("机智", "😏");
        put("奸笑", "😏"); put("傻笑", "😁"); put("嘻嘻", "😁"); put("嘿嘿", "😄"); put("哈哈", "😆");
        put("调皮", "😜"); put("吐舌", "😝"); put("吐", "😝"); put("色", "😍"); put("爱慕", "😍");
        put("可爱", "😘"); put("舔屏", "😋"); put("酷", "😎"); put("得意", "😎"); put("墨镜", "😎");
        put("耶", "✌"); put("胜利", "✌"); put("流泪", "😢"); put("大哭", "😭"); put("呜呜", "😭");
        put("泣不成声", "😭"); put("破涕为笑", "😂"); put("伤心", "😢"); put("快哭了", "😢"); put("感动", "😢");
        put("委屈", "😞"); put("难过", "😔"); put("可怜", "😔"); put("失落", "😞"); put("哎", "😞");
        put("衰", "😩"); put("抓狂", "😫"); put("发疯", "😫"); put("困", "😪"); put("睡", "😴"); put("晚安", "🌙");
        put("撇嘴", "😒"); put("白眼", "😒"); put("翻白眼", "😒"); put("鄙视", "😒"); put("无语", "😑");
        put("我想静静", "😑"); put("无语子", "😑"); put("尴尬", "😅"); put("冷汗", "😰"); put("流汗", "😓");
        put("擦汗", "😅"); put("慌乱", "😰"); put("惊恐", "😨"); put("震惊", "😱"); put("绝望", "😱");
        put("吓", "😱"); put("晕", "😵"); put("疑问", "😕"); put("what", "😕"); put("思考", "😕");
        put("发呆", "😶"); put("呆", "😶"); put("害羞", "😳"); put("闭嘴", "😶"); put("嘘", "😶");
        put("生气", "😠"); put("发怒", "😡"); put("咒骂", "😠"); put("愤怒", "😡"); put("傲娇", "😤");
        put("奋斗", "😤"); put("怄火", "😤"); put("哼", "😤"); put("悠闲", "😌"); put("嗯", "😌");
        put("惊讶", "😲"); put("吃惊", "😲"); put("哇", "😲"); put("困了", "😪"); put("哈欠", "😪");
        put("亲吻", "😘"); put("亲亲", "😘"); put("飞吻", "😘"); put("爱你", "😘"); put("求抱抱", "😘");
        put("献吻", "😘"); put("羞涩", "😳"); put("糗大了", "😳"); put("打脸", "😅");
        put("傲慢", "😏"); put("阴险", "😏"); put("抠鼻", "😏"); put("滑稽", "😏"); put("切", "😒");
        put("饥饿", "😋"); put("苦涩", "😖");
        // 手 / 人
        put("赞", "👍"); put("强", "💪"); put("给力", "👍"); put("666", "👍"); put("中国赞", "👍");
        put("顶", "👍"); put("加油", "💪"); put("弱", "👎"); put("踩", "👎"); put("差劲", "👎");
        put("ok", "👌"); put("OK", "👌"); put("鼓掌", "👏"); put("祈祷", "🙏"); put("作揖", "🙏");
        put("抱拳", "🙏"); put("谢谢", "🙏"); put("谢", "🙏"); put("拳头", "👊"); put("击掌", "🙌");
        put("拥抱", "👐"); put("握手", "👋"); put("再见", "👋"); put("勾引", "😉"); put("NO", "🙅");
        put("转圈", "💫"); put("磕头", "🙇"); put("跳跳", "💃"); put("乱舞", "💃"); put("发抖", "😨");
        put("回头", "↩"); put("比心", "💗"); put("送心", "💝");
        // 心 / 符号
        put("心", "❤"); put("爱心", "❤"); put("红心", "❤"); put("心碎", "💔"); put("裂开", "💔");
        put("爱情", "💑"); put("火", "🔥"); put("爆", "💥"); put("冲", "🔥"); put("星星", "⭐");
        put("星星眼", "⭐"); put("礼物", "🎁"); put("庆祝", "🎉"); put("新年", "🎉"); put("百分", "💯");
        put("问号", "❓"); put("感叹", "❗"); put("感叹号", "❗"); put("禁止", "⛔"); put("警告", "⚠");
        put("灵机一动", "💡"); put("灯泡", "💡"); put("骷髅", "💀"); put("便便", "💩"); put("炸弹", "💣");
        put("闪电", "⚡"); put("音乐", "🎶"); put("音符", "🎵"); put("相机", "📷"); put("手机", "📱");
        // 食物 / 植物 / 动物 / 天气
        put("蛋糕", "🎂"); put("啤酒", "🍺"); put("干杯", "🍻"); put("咖啡", "☕"); put("茶", "🍵");
        put("西瓜", "🍉"); put("吃瓜", "🍉"); put("苹果", "🍎"); put("香蕉", "🍌"); put("草莓", "🍓");
        put("葡萄", "🍇"); put("饭", "🍚"); put("米饭", "🍚"); put("面条", "🍜"); put("汉堡", "🍔");
        put("薯条", "🍟"); put("冰淇淋", "🍦"); put("糖果", "🍬"); put("巧克力", "🍫");
        put("太阳", "☀"); put("早安", "☀"); put("月亮", "🌙"); put("下雨", "☔"); put("雨", "☔");
        put("雪", "❄"); put("雪花", "❄"); put("云", "☁"); put("彩虹", "🌈"); put("花", "🌸");
        put("玫瑰", "🌹"); put("凋谢", "🍂"); put("树", "🌳"); put("熊猫", "🐼"); put("狗", "🐶");
        put("狗头", "🐶"); put("猫", "🐱"); put("猪", "🐷"); put("猪头", "🐷"); put("兔子", "🐰");
        put("牛", "🐮"); put("老虎", "🐯"); put("虎", "🐯"); put("猴子", "🐵"); put("龙", "🐉");
        put("蛇", "🐍"); put("马", "🐴"); put("羊", "🐑"); put("鸡", "🐔"); put("鸟", "🐦");
        put("鱼", "🐟"); put("鲸鱼", "🐳"); put("蜜蜂", "🐝"); put("蚂蚁", "🐜"); put("乌龟", "🐢");
        put("熊", "🐻"); put("大象", "🐘"); put("企鹅", "🐧"); put("章鱼", "🐙"); put("海豚", "🐬");
        put("瓢虫", "🐞"); put("足球", "⚽"); put("篮球", "🏀"); put("菜刀", "🔪"); put("刀", "🔪");
        put("敲打", "🔨"); put("嘴唇", "👄"); put("嘴唇印", "💋"); put("钥匙", "🔑"); put("锁", "🔒");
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