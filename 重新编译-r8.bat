@echo off
chcp 65001 >nul
set JAVA_HOME=D:\Android\jdk17\jdk-17.0.21.1+2
set ANDROID_SDK_ROOT=D:\Android\sdk
set ANDROID_HOME=D:\Android\sdk
echo 构建 R8 保守裁剪测试包（versionCode 2399，-dontoptimize -dontobfuscate）...
"D:\Android\git\bin\bash.exe" -lc "cd /d/douyin-tv && JAVAC_BIN=/d/Android/jdk8/jdk1.8.0_514/bin/javac.exe sh build-r8.sh"
echo.
echo 产物: build\DouyinTV-26.12.26-r8.apk
pause