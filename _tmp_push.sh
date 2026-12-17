#!/usr/bin/env bash
set -e
cd /d/douyin-tv
git add -A
git commit -q -m "小屏侧栏撑满全屏并恢复评论配图固定尺寸；子回复加载标居中；点赞图标缩小到与评论一致"
git push -q origin api19
git log --oneline -1