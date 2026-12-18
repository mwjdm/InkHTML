# Keep Gson model classes and JavascriptInterface methods
-keep class com.inkhtml.app.model.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
