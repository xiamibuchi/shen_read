# Android WebView invokes only the annotated app-owned conversion bridge.
-keepclassmembers class io.shenread.core.mobi.ConversionBridge {
    @android.webkit.JavascriptInterface <methods>;
}
