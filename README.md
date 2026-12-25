<div align="center">

<img src="docs/assets/app-icon.png" width="128" height="128" alt="抖音TV">

# 抖音TV

**用遥控器或手指，在大屏上刷抖音、看直播。**

抖音第三方 **Android TV / 平板 / 老盒子客户端**，基于 [Amor5207/douyin-tv](https://github.com/Amor5207/douyin-tv) 修改

[![Version](https://img.shields.io/badge/version-26.12.26-2ea44f?style=flat-square)](../../releases)
[![Android](https://img.shields.io/badge/Android-6.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white)](#系统要求与安装)
[![Arch](https://img.shields.io/badge/arch-ARMv7%20%7C%20ARM64%20%7C%20x86%20%7C%20x86__64-16a34a?style=flat-square)](../../releases)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue?style=flat-square)](LICENSE)

[下载 26.12.26](../../releases) · [界面预览](#界面预览) · [本分支改了什么](#本分支改了什么) · [构建项目](#构建项目)

<br>

<img src="docs/screenshots/tv-play.jpg" width="880" alt="抖音TV 推荐播放">

</div>

## 简介

功能和上游一致：推荐流、直播、搜索、登录、评论、弹幕、扫码分享、连播切换都在。在此之上补了几处平时用得多的地方：

- **合集**：播放页右侧栏可以展开当前作品的合集，一直往下拉会自动续页，不用退出重进。
- **图文**：默认不混进播放流，需要时到「我的 → 设置 → 播放」打开「播放流显示图文」；图文支持左右切图，动态图会动。
- **触摸手势**：单击暂停/继续，长按倍速，左右滑动快进快退，双指放大画面时全部菜单自动隐藏。
- **平板侧边视图**：横屏时视频在左、侧栏在右，侧栏可收缩展开（触摸版带 150ms 动画，电视遥控版不加侧栏，也不加载这些逻辑）。
- **大屏 4K**：播放内核走上游的 Media3，4K 片源改用 SurfaceView 硬件层直出、不参与双解码器预热，默认档只在「屏幕大于 1080P + 有 4K 硬解」时才上 4K；真跑不动会自动降回 1080P 并在本次会话里记住。
- **低版本与多设备**：本分支最低 **Android 6.0（API 23）**；想要 Android 4.4 的老盒子包请切到 `api19` 分支。触摸设备与纯遥控设备走两套交互，互不拖累。

**默认清晰度是「最高画质」**，会自动按屏幕与硬解能力挑档；想固定到 1080P / 720P 到「我的 → 设置 → 播放 → 视频清晰度」里改，改完当前视频立即换流并接着播，不用重启。

## 本分支改了什么

- 大量代码以 vibe coding（AI 辅助编码）的方式重写与重构，风格与上游差别较大，整体更精简，也顺手压掉了不少重复请求。
- 增加了触摸手势，图文和合集的支持。
- 删掉了一批用不到的功能，例如**多账号切换**；需要这些功能请直接下载上游 [Amor5207/douyin-tv](https://github.com/Amor5207/douyin-tv)。
- 未登录也能直接进「我的」「关注」，不再强制弹登录页。

---

## 界面预览

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/tv-play.jpg" alt="电视遥控版全屏播放与实时弹幕"></td>
    <td width="50%"><img src="docs/screenshots/tv-comments.jpg" alt="图文作品与右侧评论栏"></td>
  </tr>
  <tr>
    <td align="center"><sub>电视遥控版：全屏播放、实时弹幕与顶部胶囊导航</sub></td>
    <td align="center"><sub>触摸版：图文作品，画面收进左侧、右侧展开评论</sub></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/screenshots/tv-collection.jpg" alt="右侧合集栏"></td>
    <td width="50%"><img src="docs/screenshots/tv-creator.jpg" alt="右侧创作者栏"></td>
  </tr>
  <tr>
    <td align="center"><sub>右侧合集栏：分集列表，拉到最底自动续页</sub></td>
    <td align="center"><sub>右侧创作者栏：作者资料与作品网格</sub></td>
  </tr>
</table>

---

## 版本信息

| 项目 | 数值 |
| --- | --- |
| 当前版本 | `26.12.26` |
| 内部版本号 | `2303` |
| Android 包名 | `com.android.douyin.tv` |

---

## 系统要求与安装

| 项目 | 要求 |
| --- | --- |
| 系统版本 | Android 6.0（API 23）及以上 |
| 适用设备 | 智能电视、投影仪、Android TV 盒子、Android 6.0+ 平板 |
| 解码能力 | 支持 H.264 / H.265 硬件解码（4K 需要 2160p 硬解） |
| 架构兼容 | 纯 Java 实现，32 位 / 64 位 ARM 与 x86 全架构通用 |

1. 从 [Releases](../../releases) 下载 `DouyinTV-26.12.26-android6.0-api23.apk`（Android 6.0 起可装；纯 Java，无 .so，arm64-v8a / armeabi-v7a 都能装）。Android 4.4 老设备请用 `api19` 分支的 `DouyinTV-26.12.20-android4.4-api19.apk`。
2. 通过 U 盘、局域网传输或 ADB 安装到电视、盒子或平板。
3. 打开应用后用手机抖音 App 扫码登录即可开始刷视频、看直播（不登录也能看，只是「我的」「关注」没内容）。

---

## 反馈与日志

应用会自动记录诊断日志，遇到起播慢、卡住、闪退或登录问题时请附上日志：

```bash
sh tools/adb-debug.sh
```

Windows 使用 `tools\adb-debug.bat`。详细说明见 [docs/DEBUG.md](docs/DEBUG.md)。

---

## 构建项目

无需 Gradle，直接用 Android SDK 命令行工具链（Android SDK Platform 35 + Build-Tools 35.0.0）。本分支是 **Android 6.0（minSdk 23）+ 上游 Media3 播放内核**：Media3 依赖由 `tools/FetchMedia3.java` 首次构建时自动下载，`libs/media3/jars` 里的 okhttp/okio 已经随仓库提供。

**Android 6.0+（本分支，minSdk 23）**：

```shell
export ANDROID_SDK_ROOT=/path/to/android-sdk
JAVAC_PLATFORM=$ANDROID_SDK_ROOT/platforms/android-23/android.jar \
    JAVAC_BIN=$JAVA8_HOME/bin/javac sh build.sh
```

Windows 直接双击 `重新编译.bat`（已按本机路径配好 SDK 与 JDK8）。

**R8 保守裁剪试验包**：`重新编译-r8.bat`（对应 `build-r8.sh` + `tools/r8-keep.pro`）用 R8 替代 D8，
把应用代码和依赖当一个整体做死代码裁剪，dex 约 10.4MB → 6.9MB、APK 约 4.4MB → 3.0MB。
规则里 `-dontoptimize -dontobfuscate`：只删走不到的代码，不内联、不合并、不改名；Media3 与 androidx 整包保留。
两者产出的包签名一致，可互相覆盖安装（R8 包 versionCode 2399）。

> `JAVAC_BIN` 用 JDK 8 的 javac、`JAVAC_PLATFORM` 指到 `android-23/android.jar`，编译期就按 API 23 校验应用层 API。

**Android 4.4（minSdk 19）**：本分支只出 Android 6.0 包，4.4 老盒子的源码与构建方式都在 `api19` 分支上。

自定义版本号或签名密钥用环境变量覆盖：

```shell
DOUYIN_VERSION_NAME=26.12.26 DOUYIN_VERSION_CODE=2303 sh build.sh
```

---

## 项目结构

| 目录 | 说明 |
| --- | --- |
| `src/com/android/douyin/tv/` | 应用入口、主界面、扫码登录、作者主页、全屏播放与中转页面 |
| `src/com/android/douyin/tv/net/` | 抖音接口请求、登录态管理、请求签名与直播弹幕客户端 |
| `src/com/android/douyin/tv/model/` | 视频、直播间、用户与评论数据模型及清晰度选流策略 |
| `src/com/android/douyin/tv/ui/` | 大屏原生播放页、触摸版交互、弹幕层、个人中心与弹窗组件 |
| `src/com/android/douyin/tv/update/` | 应用内自更新检查、下载与校验流程（默认关闭，`UpdateConfig.BASE` 为空即停用） |
| `src/com/android/douyin/tv/util/` | 本地缓存、图片与二维码生成、主题与偏好存储、局域网中转服务 |
| `libs/` | 播放内核依赖（`media3` 由 FetchMedia3 拉取 + okhttp/okio）与 zxing 二维码库 |
| `tools/` | 依赖自动拉取脚本 `FetchMedia3.java` 与 adb 调试脚本 |
| `docs/` | 调试说明（`DEBUG.md`）与界面截图 |

---

## 使用声明

本项目仅供个人学习与研究使用，与抖音及其关联公司无关，未获其任何授权或背书。项目本身不提供、不存储、不分发任何视频或直播内容，所有媒体资源与内容版权归原权利人所有。登录凭证仅保存在使用者本地设备，可随时退出或清除。

## 致谢与协议

上游项目 [Amor5207/douyin-tv](https://github.com/Amor5207/douyin-tv) 提供了大屏交互骨架、接口签名与播放内核设计，感谢原作者的开源；上游仍在持续更新，本分支会择优合并有用的改动。

本项目沿用上游的 [GNU General Public License v3.0](LICENSE) 协议开源，修改与分发请遵循 GPL-3.0，并保留原项目版权与来源说明。
