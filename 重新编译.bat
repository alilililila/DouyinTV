@echo off
chcp 65001 >nul
set JAVA_HOME=D:\Android\jdk17\jdk-17.0.21.1+2
set ANDROID_SDK_ROOT=D:\Android\sdk
set ANDROID_HOME=D:\Android\sdk
echo 构建 Android 6.0 (API 23) 包：Media3 播放器 + min-api 23...
"D:\Android\git\bin\bash.exe" -lc "cd /d/douyin-tv && EXO_DIR=$PWD/libs/media3 EXO_FETCHER=FetchMedia3 MIN_API=23 JAVAC_PLATFORM=/d/Android/sdk/platforms/android-23/android.jar JAVAC_BIN=/d/Android/jdk8/jdk1.8.0_514/bin/javac.exe sh build.sh"
echo.
echo 产物: build\DouyinTV-26.12.25.apk
pause