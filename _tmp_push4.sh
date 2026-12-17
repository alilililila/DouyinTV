#!/usr/bin/env bash
cd /d/douyin-tv
rm -f _tmp_push3.sh _tmp_push.sh
git add -A
git commit -q -m "创作者侧栏恢复窄面板宽度，竖屏作品卡片随面板缩小对齐；资料缓存恢复10分钟"
git push origin api19 && echo PUSH_OK
git log --oneline -1