# Minify is off; kept for completeness. The old-WebView bridge must keep its method names.
-keepclassmembers class app.loltab.browser.Tab$LegacyBridge {
	@android.webkit.JavascriptInterface <methods>;
}
