# ==============================================================================
# R8 / ProGuard rules for Live Message (release build)
#
# Policy: keep as little as possible. Everything that is not listed here is
# shrunk, optimized and OBFUSCATED (class, method and field names are renamed),
# including all of this app's own packages (com.example.*).
#
# The app uses no reflection, no JSON/serialization libraries and no native
# code, so none of its own classes need to be kept by name.
# ==============================================================================

# ------------------------------------------------------------------------------
# 1. Flatten package structure
# Move every obfuscated class into the root package so that the original
# package layout (com.example.model / ui / video ...) is not visible either.
# ------------------------------------------------------------------------------
-repackageclasses ''
-allowaccessmodification

# ------------------------------------------------------------------------------
# 2. Debug information
# No "-keepattributes SourceFile,LineNumberTable" here, so R8 drops Kotlin file
# names and line numbers from the release build. Stack traces will show
# "Unknown Source".
#
# Safety net: if a dependency's consumer rules happen to keep the SourceFile
# attribute, the real file names are replaced by the constant "SourceFile".
# ------------------------------------------------------------------------------
-renamesourcefileattribute SourceFile

# ------------------------------------------------------------------------------
# 3. Entry points
# - MainActivity is declared in AndroidManifest.xml. AGP generates the keep rule
#   for it automatically, so nothing is needed here (its name cannot be
#   obfuscated because the manifest refers to it by name).
# - FileProvider and other AndroidX components ship their own consumer rules.
# ------------------------------------------------------------------------------

# ------------------------------------------------------------------------------
# 4. ViewModel
# AndroidViewModel is created through its (Application) constructor by
# reflection inside the lifecycle library. Keep only the constructors of
# ViewModel subclasses; the class and method names are still obfuscated.
# ------------------------------------------------------------------------------
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}

# ------------------------------------------------------------------------------
# 5. Release optimization: strip debug logging
# Removes android.util.Log.v / Log.d calls from the release bytecode.
# ------------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# ------------------------------------------------------------------------------
# 6. Release optimization: strip Kotlin null-check messages
# Kotlin inserts checks such as Intrinsics.checkNotNullParameter(value, "name")
# whose string argument is the original parameter / variable name. Removing the
# calls also removes those readable names from the release build.
# ------------------------------------------------------------------------------
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(java.lang.Object);
    public static void checkNotNull(java.lang.Object, java.lang.String);
    public static void checkExpressionValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullExpressionValue(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String);
    public static void checkReturnedValueIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String);
    public static void checkFieldIsNotNull(java.lang.Object, java.lang.String, java.lang.String);
    public static void checkParameterIsNotNull(java.lang.Object, java.lang.String);
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
}
