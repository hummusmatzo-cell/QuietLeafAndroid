# Aggressive shrinking, obfuscation, and anti-reverse-engineering hardening for release builds
-repackageclasses 'ql'
-allowaccessmodification
-overloadaggressively
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod

# Strip debug/info/warning logs and Kotlin parameter name leaks
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}

# Entry points
-keep public class com.quietleaf.android.MainActivity {
    public <init>();
}
-keepclassmembers class com.quietleaf.android.ui.QuietLeafViewModel {
    public <init>(android.app.Application);
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Preserve persisted enums serialized via Enum.name / Enum.valueOf in DataStore
-keep enum com.quietleaf.android.model.** { *; }
-keep enum com.quietleaf.android.engine.** { *; }
