# R8 rules of the release build (docs/NATIVE-APPS-SPEC.md 12.1 A16). Keep only what reflection or a serialization path needs.
#
# What needs nothing here, and why:
#  * Manifest components (the accessibility service, the tile, the two foreground services, the activity, the FileProvider) are kept by the
#    rules AGP generates from the merged manifest.
#  * The app and :core use no reflection, no ServiceLoader of their own and no @Serializable class: the JSON they read (shared/data, settings,
#    workflows) is parsed into JsonElement trees by hand. Their resources are read by path with ClassLoader.getResourceAsStream, which R8 does not rename.
#  * OkHttp, Okio, kotlinx.serialization.json, kotlinx.coroutines and Compose ship their own consumer rules in their artifacts.
#
# So the only rules are these.

# Logging ban (spec 7.2 A15): a call to android.util.Log, println or print is removed from the release build whatever the source says.
# The source scan (LoggingBanTest) already refuses such a call in release sources; this is the second layer, for a library or a mistake.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}
-assumenosideeffects class java.io.PrintStream {
    public void println(...);
    public void print(...);
}
-assumenosideeffects class kotlin.io.ConsoleKt {
    public static void println(...);
    public static void print(...);
}

# A stack trace in a release build names no source file.
-renamesourcefileattribute ""
