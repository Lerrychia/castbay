# App code is shrunk normally; what native code calls lives in :airplay and is kept by its
# consumer-rules.pro.

# WebRTC's native code resolves its Java bridge classes by original name, including
# classes that R8 cannot see as ordinary Java call sites. Keep that library namespace
# intact in minified release builds.
-keep class org.webrtc.** { *; }

# WebRTC's JNI_OnLoad resolves this class by its original name when loading
# libjingle_peerconnection_so. R8 otherwise removes it from minified release builds.
-keep class org.jni_zero.JniZero {
    private static java.lang.Object[] init();
}
