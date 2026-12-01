# WebRTC uses JNI callbacks into these classes.
-keep class org.webrtc.** { *; }

# kotlinx.serialization: keep generated serializers for protocol messages.
-keepclassmembers class dev.partynight.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# libretro JNI bridge: native symbols are looked up by class + method name.
-keep class dev.partynight.emulator.bridge.NativeBridge { native <methods>; }
# Called from C++ by name (JniFrameSync in jni_bridge.cpp).
-keep interface dev.partynight.emulator.bridge.FrameSync { *; }
