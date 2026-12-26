# R8 保守裁剪规则（Android 4.4 分支：只删死代码，不改名、不内联、不合并）
#
# 这个分支的反射点只有一处性质：Compat / Aweme / VideoPage 里都是对**框架类**做 getMethod，
# 不涉及按名字找我们自己的类，所以 keep 只需要覆盖「系统按名字启动的组件」和「拿不到 consumer 规则的库」。
# ExoPlayer2 与 androidx 整包保留；guava 允许裁剪（主要收益来源）。

# 清单里声明、系统按类名实例化的组件
-keep class com.android.douyin.tv.App { *; }
-keep class com.android.douyin.tv.MainActivity { *; }
-keep class com.android.douyin.tv.LoginActivity { *; }
-keep class com.android.douyin.tv.ProfileActivity { *; }
-keep class com.android.douyin.tv.ShareActivity { *; }

# 播放器：ExoPlayer 2.18.7 的 consumer 规则拿不到，整包保留（含 ext-okhttp 子包）
-keep class com.google.android.exoplayer2.** { *; }

# 它的 androidx 依赖同样整包保留
-keep class androidx.** { *; }

# 保号 + 关优化：只删走不到的代码，不做内联/类合并（4.4 上出了问题更难查）
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# 4.4 的 android.jar 里没有 java.util.function 等新 API，库里的引用当成缺类放行
-dontwarn **
-ignorewarnings