package com.android.douyin.tv.model;

import java.util.ArrayList;
import java.util.List;

/** 一条视频评论：昵称、头像、正文、点赞数（用于播放页评论面板）。 */
public class CommentItem {
    public String id = "";
    public String nick = "";
    public String avatar = "";
    public String text = "";
    public long digg;
    public int replies;
    /** 评论时间（秒）。 */
    public long createTime;
    /** 归属地，抖音大屏在时间后面显示的那个城市。 */
    public String ipLabel = "";
    /** 评论人就是视频作者（接口给了「作者」标签，或 uid 与视频作者一致）。 */
    public boolean isAuthor;
    /** 视频作者赞过这条评论。 */
    public boolean authorDigged;
    /** 二级回复里「回复 @xxx」的对象昵称。 */
    public String replyToUserName = "";
    /** 接口随一级评论一起返回的前几条回复，展开时先垫着，不够再拉二级接口。 */
    public final List<CommentItem> preview = new ArrayList<>();
    /** 评论附带的图片地址（最多 9 张）。 */
    public final List<String> images = new ArrayList<>();

    public CommentItem() {}

    public CommentItem(String nick, String avatar, String text, long digg, int replies) {
        this.nick = nick;
        this.avatar = avatar;
        this.text = text;
        this.digg = digg;
        this.replies = replies;
    }
}
