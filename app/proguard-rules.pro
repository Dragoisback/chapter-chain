# The hydration waiter is called from page JavaScript by method name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
