#!/bin/sh
# Standalone APK build: aapt2 + javac + d8 + zipalign + apksigner (no Gradle)
# 本分支只出 Android 6.0（API 23）包：上游 Media3 播放内核 + min-api 23；
# Android 4.4 老盒子请用 api19 分支。
# 打包用 R8 替代 D8：只删走不到的代码（-dontoptimize -dontobfuscate），dex 约 10.2MB -> 6.9MB。
set -e
# 2 vCPU / 3.6 GiB 机器：固定小堆 + 串行 GC，限制构建进程内存。
# 虚拟地址空间给 3 GiB：D8 要映射整套 Media3 classpath，2 GiB 会在 dex 阶段 malloc 失败。
ulimit -v 3145728 2>/dev/null || true
JOPTS="-Xmx384m -Xms64m -XX:MaxMetaspaceSize=160m -XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC"
R8OPTS="-Xmx1200m -Xms128m -XX:MaxMetaspaceSize=256m -XX:CompressedClassSpaceSize=64m -XX:ReservedCodeCacheSize=128m -XX:MaxDirectMemorySize=128m -XX:+UseSerialGC"
ROOT="$(cd "$(dirname "$0")" && pwd)"
OS="$(uname -s 2>/dev/null || echo Windows)"
case "$OS" in
    MINGW*|MSYS*|CYGWIN*|Windows*)
        SDK="${ANDROID_SDK_ROOT:-C:/Android/sdk}"
        JDK="${JAVA_HOME:-C:/SoftWare/JDK/jdk-17.0.21+9}/bin"
        EXE=".exe"
        SEP=";"
        wpath() { cygpath -w "$1"; }
        ;;
    *)
        SDK="${ANDROID_SDK_ROOT:-/root/toolchains/android/Sdk}"
        if [ -d "/usr/lib/jvm/java-17-openjdk-amd64/bin" ]; then
            JDK="/usr/lib/jvm/java-17-openjdk-amd64/bin"
        else
            JDK="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}/bin"
        fi
        EXE=""
        SEP=":"
        wpath() { printf "%s\n" "$1"; }
        ;;
esac
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
# javac/D8 的平台 jar 用 android-23：编译期就能挡住 6.0 上不存在的 API。
JAVAC_PLATFORM="${JAVAC_PLATFORM:-$SDK/platforms/android-23/android.jar}"
# javac 用 JDK8：JDK17 会把 java.util.concurrent 的协变返回类型编成设备上没有的签名，运行期 NoSuchMethodError。
JAVAC_BIN="${JAVAC_BIN:-$JDK/javac$EXE}"
OUT="$ROOT/build"
VERSION_CODE="${DOUYIN_VERSION_CODE:-2411}"
VERSION_NAME="${DOUYIN_VERSION_NAME:-26.12.26}"
# 出变体包用：DOUYIN_PACKAGE=tv.danmaku.bili sh build.sh。默认正式包名。
# 源码包路径与 R 类固定为 com.android.douyin.tv，manifest 里组件已写全限定名，改包名不影响它们。
PACKAGE_NAME="${DOUYIN_PACKAGE:-com.android.douyin.tv}"
DEPS="$ROOT/libs/media3"
MIN_API=23

# Windows 上偶尔有进程（杀毒/索引）临时占着 build 目录句柄导致删不掉，
# 只要目录已经是空的就继续，避免整次构建被打断。
rm -rf "$OUT" 2>/dev/null || { [ -z "$(ls -A "$OUT" 2>/dev/null)" ] || exit 1; }
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

if [ ! -d "$DEPS/jars" ] || [ -z "$(ls -A "$DEPS/jars" 2>/dev/null)" ]; then
    echo "Fetching Media3 dependencies..."
    mkdir -p "$OUT/tools"
    "$JDK/javac$EXE" -encoding UTF-8 -d "$OUT/tools" "$(wpath "$ROOT/tools/FetchMedia3.java")"
    "$JDK/java$EXE" $JOPTS -cp "$(wpath "$OUT/tools")" FetchMedia3 "$(wpath "$DEPS/jars")"
fi


"$BT/aapt2$EXE" compile --dir "$ROOT/res" -o "$OUT/res.zip"
"$BT/aapt2$EXE" link \
    -o "$OUT/unsigned.apk" \
    -I "$PLATFORM" \
    --manifest "$ROOT/AndroidManifest.xml" \
    --min-sdk-version "$MIN_API" \
    --target-sdk-version 28 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    --replace-version \
    --rename-manifest-package "$PACKAGE_NAME" \
    -R "$OUT/res.zip" \
    --custom-package com.android.douyin.tv \
    --java "$OUT/gen" \
    --auto-add-overlay

CP="$(wpath "$JAVAC_PLATFORM")$SEP$(wpath "$ROOT/libs/zxing-core-3.5.3.jar")"
for jar in "$DEPS/jars/"*.jar; do
    CP="$CP$SEP$(wpath "$jar")"
done

find "$ROOT/src" "$OUT/gen" -name "*.java" | while read -r f; do wpath "$f"; done > "$OUT/sources.txt"
"$JAVAC_BIN" -J-Xmx384m -J-XX:MaxMetaspaceSize=192m -J-XX:CompressedClassSpaceSize=96m \
    -encoding UTF-8 -source 8 -target 8 \
    -cp "$CP" \
    -d "$OUT/classes" @"$(wpath "$OUT/sources.txt")"

# R8：应用代码和全部依赖当整体做可达性裁剪，再转 dex。
# 规则见 tools/r8-keep.pro：只删走不到的代码，不内联/不合并/不改名。
# （R8 不接受 class 目录作程序输入，先把应用类打成 jar）
"$JDK/jar$EXE" cf "$OUT/app_classes.jar" -C "$OUT/classes" .
wpath "$OUT/app_classes.jar" > "$OUT/r8-inputs.txt"
wpath "$ROOT/libs/zxing-core-3.5.3.jar" >> "$OUT/r8-inputs.txt"
for jar in "$DEPS/jars/"*.jar; do wpath "$jar"; done >> "$OUT/r8-inputs.txt"
echo "R8 shrink + dex..."
"$JDK/java$EXE" $R8OPTS -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 \
    --release --min-api "$MIN_API" \
    --lib "$(wpath "$PLATFORM")" \
    --pg-conf "$(wpath "$ROOT/tools/r8-keep.pro")" \
    --output "$(wpath "$OUT/dex")" \
    @"$(wpath "$OUT/r8-inputs.txt")"

(cd "$OUT/dex" && "$JDK/jar$EXE" uf "$OUT/unsigned.apk" classes*.dex)
"$BT/zipalign$EXE" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$ROOT/debug.keystore" ]; then
    "$JDK/keytool$EXE" -genkeypair -keystore "$ROOT/debug.keystore" \
        -alias androiddebugkey -storepass android -keypass android \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=DouyinTV Debug,O=DouyinTV,C=CN" >/dev/null 2>&1
fi

APK_VERSIONED="$OUT/DouyinTV-$VERSION_NAME.apk"
"$JDK/java$EXE" $JOPTS -jar "$BT/lib/apksigner.jar" sign \
    --ks "${DOUYIN_KEYSTORE:-$ROOT/debug.keystore}" \
    --ks-pass "${DOUYIN_STORE_PASS:-pass:android}" \
    --key-pass "${DOUYIN_KEY_PASS:-pass:android}" \
    --out "$APK_VERSIONED" "$OUT/aligned.apk"

cp "$APK_VERSIONED" "$OUT/DouyinTV.apk"
"$BT/zipalign$EXE" -c -p 4 "$APK_VERSIONED"
echo "OK: $APK_VERSIONED"
ls -l "$APK_VERSIONED"