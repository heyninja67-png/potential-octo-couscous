# Keep the launcher Activity and Android callbacks stable in the optimized release APK.
-keep class com.tikio.livearena.MainActivity { *; }

# Preserve useful crash line numbers for WebView/Android diagnostics.
-keepattributes SourceFile,LineNumberTable
