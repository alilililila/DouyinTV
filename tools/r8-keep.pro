# R8 保守裁剪规则（只删死代码，不改名、不激进优化）
#
# 原则：系统按名字启动的组件、拿不到 consumer 规则的库（Media3 及其 androidx 依赖）整包保留，
# 只让 R8 去删「根本走不到」的代码——主要收益来自 guava / kotlin-stdlib 里没人调用的部分。
# 暂不开混淆：电视上用户只能拍照报错，保号更容易定位；确认稳定后再考虑开混淆拿剩下那点体积。

# 清单里声明、系统按类名实例化的组件
-keep class com.android.douyin.tv.App { *; }
-keep class com.android.douyin.tv.MainActivity { *; }
-keep class com.android.douyin.tv.LoginActivity { *; }
-keep class com.android.douyin.tv.ProfileActivity { *; }
-keep class com.android.douyin.tv.ShareActivity { *; }

# 播放器：Media3 的 AAR proguard.txt 拿不到，整包保留（播放链路一条都不能赌）
-keep class androidx.media3.** { *; }

# Media3 的 androidx 依赖同样整包保留
-keep class androidx.core.** { *; }
-keep class androidx.annotation.** { *; }
-keep class androidx.collection.** { *; }
-keep class androidx.concurrent.** { *; }
-keep class androidx.arch.core.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.versionedparcelable.** { *; }
-keep class androidx.exifinterface.** { *; }
-keep class org.jetbrains.** { *; }
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }

# 保号 + 关优化：这一版只要「删死代码」，不要内联/类合并这类重写。
# R8 默认会把「只 new 一次、实例不外泄」的类整个内联掉（实测 ShareDialog、QRCodeWriter 都被吃掉了），
# 虽然理论上等价，但电视上出问题很难查，先不赌。
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# 库里的可选依赖（javax.annotation、jsr305 等）我们不带，别为缺类报错刷屏
-dontwarn **
-ignorewarnings