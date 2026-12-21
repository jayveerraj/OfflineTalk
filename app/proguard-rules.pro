# Release builds write nothing to the system log.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}

# WebRTC's native code calls into its Java classes by name.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
# Its JNI helper classes are looked up by name from native code too.
-keep class org.jni_zero.** { *; }
-dontwarn org.jni_zero.**
