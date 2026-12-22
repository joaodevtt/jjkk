# Preserva metodos chamados pelo JavaScript via @JavascriptInterface
-keepclassmembers class com.aura.escritoria.MainActivity$AndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
