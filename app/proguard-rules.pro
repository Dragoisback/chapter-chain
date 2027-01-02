# The hydration waiter is called from page JavaScript by method name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# The copyable error log carries a stack trace, which is only useful with real names and line numbers.
# Unused code is still removed.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
