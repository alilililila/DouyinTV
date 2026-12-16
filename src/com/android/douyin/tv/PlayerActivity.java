package com.android.douyin.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.android.douyin.tv.model.Aweme;
import com.android.douyin.tv.ui.FeedView;
import com.android.douyin.tv.ui.Ui;
import com.android.douyin.tv.util.Async;
import com.android.douyin.tv.util.Store;
import com.android.douyin.tv.util.Theme;

import java.util.Collections;
import java.util.List;

/** 独立播放页：只留给「分享看视频」和「最近观看」两个入口，其余入口都走页内播放。 */
public class PlayerActivity extends Activity implements FeedView.Host {
    public static final String MODE = "mode";
    public static final String INDEX = "index";

    private static Aweme handoff;

    private FeedView feed;
    private TextView hint;
    private String mode;
    private int startIndex;

    public static void openShared(Context c, Store.ShareEntry entry) {
        openShared(c, entry, null);
    }

    public static void openShared(Context c, Store.ShareEntry entry, Aweme preloaded) {
        if (entry == null || entry.awemeId.isEmpty()) return;
        handoff = preloaded;
        c.startActivity(new Intent(c, PlayerActivity.class)
                .putExtra(MODE, "shared").putExtra("awemeId", entry.awemeId));
    }

    public static void openRecent(Context c, int index) {
        c.startActivity(new Intent(c, PlayerActivity.class)
                .putExtra(MODE, "recent").putExtra(INDEX, index));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!App.get().api().loggedIn()) {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
            return;
        }
        Theme.applyWindow(this);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        mode = getIntent().getStringExtra(MODE);
        if (mode == null) mode = "recent";
        startIndex = getIntent().getIntExtra(INDEX, 0);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        feed = new FeedView(this);
        feed.setHost(this);
        feed.setFocusable(true);
        root.addView(feed, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        hint = Ui.text(this, "", 18, 0xFFDDDDDD);
        hint.setGravity(Gravity.CENTER);
        hint.setBackgroundColor(0x99000000);
        hint.setVisibility(View.GONE);
        root.addView(hint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (Ui.hasTouch(this)) addTouchBackButton(root);
        setContentView(root);
        feed.requestFocus();
        load();
    }

    /** 触摸设备（车机/平板）没有返回键：左上角常驻一个返回按钮，样式与页内播放层共用 TopBack。 */
    private void addTouchBackButton(FrameLayout root) {
        FrameLayout box = com.android.douyin.tv.ui.widget.TopBack.create(this, this::finish);
        root.addView(box, com.android.douyin.tv.ui.widget.TopBack.place(this, 14, 12));
        root.bringChildToFront(box);
    }

    private void load() {
        if ("shared".equals(mode)) {
            String id = getIntent().getStringExtra("awemeId");
            Aweme selected = handoff;
            handoff = null;
            if (selected != null && selected.id.equals(id) && (selected.playable() || selected.images)) {
                feed.addItems(Collections.singletonList(selected));
                hideHint();
                return;
            }
            Async.run(() -> {
                Aweme remote = App.get().api().detail(id);
                if (remote != null) return remote;
                for (Aweme recent : App.get().store().recent()) {
                    if (recent.id.equals(id) && (recent.playable() || recent.images)) return recent;
                }
                return null;
            }, (a, error) -> {
                if (isFinishing() || isDestroyed()) return;
                if (a == null) {
                    finishWithError("视频暂时无法播放");
                    return;
                }
                if (!a.desc.isEmpty()) App.get().store().renameShare(a.id, a.desc);
                feed.addItems(Collections.singletonList(a));
                hideHint();
            });
            return;
        }
        Async.run(new Async.Fn<List<Aweme>>() {
            @Override public List<Aweme> run() throws Exception {
                return App.get().store().recent();
            }
        }, new Async.Cb<List<Aweme>>() {
            @Override public void done(List<Aweme> list, Exception error) {
                hideHint();
                if (list == null || list.isEmpty()) {
                    finishWithError("没有可播放的视频");
                    return;
                }
                int start = Math.min(startIndex, list.size() - 1);
                feed.showItems(list, start);
                feed.requestFocus();
                refreshCurrentDetail(list.get(start));
            }
        });
    }

    /** 刷新历史记录条目的最新服务端点赞状态，避免展示本地旧缓存。 */
    private void refreshCurrentDetail(final Aweme target) {
        if (target == null || target.id == null || target.id.isEmpty()) return;
        Async.run(() -> App.get().api().detail(target.id), (fresh, err) -> {
            if (isFinishing() || isDestroyed() || fresh == null) return;
            target.userDigged = fresh.userDigged;
            target.diggCount = fresh.diggCount;
            target.commentCount = fresh.commentCount;
            target.shareCount = fresh.shareCount;
            target.userCollected = fresh.userCollected;
            target.collectCount = fresh.collectCount;
            if (feed != null) feed.refreshCurrentMeta(target);
        });
    }

    private void hideHint() {
        hint.setVisibility(View.GONE);
    }

    private void finishWithError(String message) {
        hint.setText(message);
        hint.setVisibility(View.VISIBLE);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        hint.postDelayed(new Runnable() {
            @Override public void run() { finish(); }
        }, 1600);
    }

    @Override
    public void onOpenProfile(Aweme a) {
        if (a == null || a.authorSecUid == null || a.authorSecUid.isEmpty()) return;
        Intent i = new Intent(this, ProfileActivity.class);
        i.putExtra("secUid", a.authorSecUid);
        i.putExtra("name", a.authorName);
        startActivity(i);
    }

    @Override
    public void onShare(Aweme a) {
        if (a == null) return;
        com.android.douyin.tv.ui.widget.ShareDialog.show(this, a);
    }

    @Override
    public void onLoginRequired() {
        startActivity(new Intent(this, LoginActivity.class));
    }

    @Override
    public void onNearEnd() {
    }

    @Override
    public void onProgressSave(Aweme a, long positionMs) {
        if (a != null) App.get().store().addRecent(a);
    }

    @Override
    public void onTabStep(int dir) {
    }

    @Override
    public boolean supportsFullscreen() {
        return false;
    }

    @Override
    public boolean isFullscreen() {
        return false;
    }

    @Override
    public void onToggleFullscreen() {
    }

    @Override
    public void onPlaybackError(Aweme a) {
        if (a != null && "shared".equals(mode)) {
            finishWithError("该视频无法播放，已移除");
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (feed != null) feed.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (feed != null) feed.play();
    }

    @Override
    public void onBackPressed() {
        if (feed != null && feed.hasOpenComments()) {
            feed.backComments();
            return;
        }
        if (feed != null && feed.dismissChromeIfOpen()) return;
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (feed != null) feed.destroy();
    }
}
