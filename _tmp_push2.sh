#!/usr/bin/env bash
cd /d/douyin-tv
rm -f _tmp_push.sh
git add -A
git commit -q -m "修复触摸版顶部菜单随侧栏错位：顶栏始终全局居中；双指隐藏菜单同步收起顶栏；满屏侧栏给顶栏留位；创作者简介字号与底部一致；右侧按钮 33dp"
git log --oneline -1
git push origin api19 && echo PUSH_OK