-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.schabi.newpipe.extractor.**
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-keep class com.grack.nanojson.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-dontwarn org.jspecify.annotations.**
-dontwarn java.beans.**
-keep class com.snapstream.lite.util.CompatUrlCodec { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
