package com.android.douyin.tv.ui.page;

import com.android.douyin.tv.model.LiveRoom;
import com.android.douyin.tv.util.Store;

/** 页面与主框架之间的桥。 */
public interface ShellHost {
    void toast(String msg);

    void openLogin();

    /** 关注页点直播间：切到直播 tab 并直接播这个房间。 */
    default void openLive(LiveRoom room) {}

    void openRelay();

    void openShareEntry(Store.ShareEntry e);

    void playRecent(int index);

    void refreshDanmakuSettings();

    void refreshPlaybackSettings();

    /** 默认清晰度变了：当前这条按新档重选流并接着播。 */
    default void applyQualitySetting() {}

    /** 播放流的取数规则变了（例如是否收图文）：把已拉的列表作废，下次重新拉。 */
    default void refreshFeedSources() {}

    void onTabStep(int dir);

    boolean isFullscreen();

    void onToggleFullscreen();

    default void onChromeVisibilityChanged(boolean visible) {}

    /** 触屏版右侧面板开合：主框架把顶部菜单收进左侧。 */
    default void onSidePanelChanged(boolean open) {}
}
