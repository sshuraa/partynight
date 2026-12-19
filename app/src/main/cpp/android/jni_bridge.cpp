// JNI entry points for dev.partynight.emulator.bridge.NativeBridge.
// A handle (jlong) is a pointer to an EmulatorRuntime. Only one may exist at a time because
// libretro cores are process-wide singletons.

#include <android/native_window_jni.h>
#include <jni.h>

#include <mutex>
#include <string>

#include "../core/log.h"
#include "emulator_runtime.h"

using pn::EmulatorRuntime;

namespace {

std::mutex gLock;
EmulatorRuntime* gActive = nullptr;
JavaVM* gVm = nullptr;

/**
 * Bridges FrameSync to a Kotlin object implementing dev.partynight.emulator.bridge.FrameSync.
 * Called on the emulation thread, which attaches to the JVM on first use and detaches on exit.
 */
class JniFrameSync : public pn::FrameSync {
public:
    JniFrameSync(JNIEnv* env, jobject target) {
        target_ = env->NewGlobalRef(target);
        jclass cls = env->GetObjectClass(target);
        onFrame_ = env->GetMethodID(cls, "onFrame", "(JJ[J)I");
        onStateCaptured_ = env->GetMethodID(cls, "onStateCaptured", "(J[B)V");
        env->DeleteLocalRef(cls);
        pads_ = static_cast<jlongArray>(env->NewGlobalRef(env->NewLongArray(4)));
    }

    ~JniFrameSync() override {
        JNIEnv* env = nullptr;
        if (gVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
            env->DeleteGlobalRef(target_);
            env->DeleteGlobalRef(pads_);
        }
    }

    bool valid() const { return onFrame_ && onStateCaptured_; }

    int onFrame(uint64_t frame, uint64_t ramHash, uint64_t pads[4]) override {
        JNIEnv* e = env();
        if (!e) return Wait;
        jint result = e->CallIntMethod(target_, onFrame_, static_cast<jlong>(frame), static_cast<jlong>(ramHash), pads_);
        if (e->ExceptionCheck()) {
            e->ExceptionDescribe();
            e->ExceptionClear();
            return Wait;
        }
        if (result == Continue) e->GetLongArrayRegion(pads_, 0, 4, reinterpret_cast<jlong*>(pads));
        return result;
    }

    void onStateCaptured(uint64_t frame, const std::vector<uint8_t>& state) override {
        JNIEnv* e = env();
        if (!e) return;
        jbyteArray array = e->NewByteArray(static_cast<jsize>(state.size()));
        if (!array) { e->ExceptionClear(); return; } // out of memory
        e->SetByteArrayRegion(array, 0, static_cast<jsize>(state.size()), reinterpret_cast<const jbyte*>(state.data()));
        e->CallVoidMethod(target_, onStateCaptured_, static_cast<jlong>(frame), array);
        if (e->ExceptionCheck()) { e->ExceptionDescribe(); e->ExceptionClear(); }
        e->DeleteLocalRef(array);
    }

    void onThreadExit() override {
        if (attached_) gVm->DetachCurrentThread();
        attached_ = false;
        env_ = nullptr;
    }

private:
    JNIEnv* env() {
        if (env_) return env_;
        if (gVm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6) == JNI_EDETACHED) {
            JavaVMAttachArgs args{JNI_VERSION_1_6, "PartyNightEmu", nullptr};
            if (gVm->AttachCurrentThread(&env_, &args) != JNI_OK) { env_ = nullptr; return nullptr; }
            attached_ = true;
        }
        return env_;
    }

    jobject target_ = nullptr;
    jlongArray pads_ = nullptr;
    jmethodID onFrame_ = nullptr;
    jmethodID onStateCaptured_ = nullptr;
    JNIEnv* env_ = nullptr; // emulation thread only
    bool attached_ = false;
};

std::vector<uint8_t> toBytes(JNIEnv* env, jbyteArray array) {
    std::vector<uint8_t> out;
    if (!array) return out;
    out.resize(static_cast<size_t>(env->GetArrayLength(array)));
    env->GetByteArrayRegion(array, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte*>(out.data()));
    return out;
}

std::string toString(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

EmulatorRuntime* runtime(jlong handle) { return reinterpret_cast<EmulatorRuntime*>(handle); }

} // namespace

#define JNI_FN(name) Java_dev_partynight_emulator_bridge_NativeBridge_##name

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    gVm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL JNI_FN(create)(JNIEnv* env, jclass, jstring corePath, jstring romPath, jint romFd, jstring systemDir,
                                       jstring saveDir, jstring saveRamPath, jint layout, jobjectArray optionKeys,
                                       jobjectArray optionValues, jboolean preferVulkan) {
    std::lock_guard<std::mutex> lock(gLock);
    if (gActive) {
        PN_LOGW("Replacing a still-running emulator session");
        delete gActive; // stops and joins
        gActive = nullptr;
    }
    pn::RuntimeConfig cfg;
    cfg.corePath = toString(env, corePath);
    cfg.romPath = toString(env, romPath);
    cfg.romFd = romFd;
    cfg.systemDir = toString(env, systemDir);
    cfg.saveDir = toString(env, saveDir);
    cfg.saveRamPath = toString(env, saveRamPath);
    cfg.layout = static_cast<pn::InputLayout>(layout);
    cfg.preferVulkan = preferVulkan == JNI_TRUE;
    const jsize n = optionKeys ? env->GetArrayLength(optionKeys) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto k = static_cast<jstring>(env->GetObjectArrayElement(optionKeys, i));
        auto v = static_cast<jstring>(env->GetObjectArrayElement(optionValues, i));
        cfg.options.emplace_back(toString(env, k), toString(env, v));
        env->DeleteLocalRef(k);
        env->DeleteLocalRef(v);
    }
    gActive = new EmulatorRuntime(std::move(cfg));
    return reinterpret_cast<jlong>(gActive);
}

JNIEXPORT void JNICALL JNI_FN(start)(JNIEnv*, jclass, jlong h) { runtime(h)->start(); }

JNIEXPORT void JNICALL JNI_FN(setSurface)(JNIEnv* env, jclass, jlong h, jobject surface) {
    ANativeWindow* window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr; // +1 ref
    runtime(h)->setWindow(window);
}

JNIEXPORT void JNICALL JNI_FN(setPaused)(JNIEnv*, jclass, jlong h, jboolean paused) { runtime(h)->setPaused(paused); }

JNIEXPORT void JNICALL JNI_FN(setPad)(JNIEnv*, jclass, jlong h, jint port, jlong packed) {
    runtime(h)->setPad(static_cast<unsigned>(port), static_cast<uint64_t>(packed));
}

JNIEXPORT void JNICALL JNI_FN(reset)(JNIEnv*, jclass, jlong h) { runtime(h)->reset(); }

JNIEXPORT jboolean JNICALL JNI_FN(saveState)(JNIEnv* env, jclass, jlong h, jstring path) {
    return runtime(h)->saveState(toString(env, path)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(loadState)(JNIEnv* env, jclass, jlong h, jstring path) {
    return runtime(h)->loadState(toString(env, path)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(getStats)(JNIEnv* env, jclass, jlong h, jintArray out) {
    int32_t stats[EmulatorRuntime::kStatsSize];
    runtime(h)->stats(stats);
    env->SetIntArrayRegion(out, 0, std::min<jsize>(EmulatorRuntime::kStatsSize, env->GetArrayLength(out)), stats);
}

JNIEXPORT jstring JNICALL JNI_FN(takeMessage)(JNIEnv* env, jclass, jlong h) {
    std::string m = runtime(h)->takeMessage();
    return m.empty() ? nullptr : env->NewStringUTF(m.c_str());
}

JNIEXPORT jstring JNICALL JNI_FN(coreInfo)(JNIEnv* env, jclass, jlong h) {
    std::string info = runtime(h)->coreInfo();
    return info.empty() ? nullptr : env->NewStringUTF(info.c_str());
}

JNIEXPORT jboolean JNICALL JNI_FN(setFrameSync)(JNIEnv* env, jclass, jlong h, jobject sync) {
    auto bridge = std::make_unique<JniFrameSync>(env, sync);
    if (!bridge->valid()) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    runtime(h)->setFrameSync(std::move(bridge));
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL JNI_FN(readSaveRam)(JNIEnv* env, jclass, jlong h) {
    std::vector<uint8_t> data;
    if (!runtime(h)->readSaveRam(data)) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(data.size()));
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(data.size()), reinterpret_cast<const jbyte*>(data.data()));
    return out;
}

JNIEXPORT jboolean JNICALL JNI_FN(writeSaveRam)(JNIEnv* env, jclass, jlong h, jbyteArray data) {
    return runtime(h)->writeSaveRam(toBytes(env, data)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(loadStateAt)(JNIEnv* env, jclass, jlong h, jbyteArray state, jlong frame) {
    return runtime(h)->loadStateAt(toBytes(env, state), static_cast<uint64_t>(frame)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(destroy)(JNIEnv*, jclass, jlong h) {
    std::lock_guard<std::mutex> lock(gLock);
    EmulatorRuntime* r = runtime(h);
    if (r == gActive) gActive = nullptr;
    delete r; // stop(): flush save RAM, unload core, join thread
}

} // extern "C"
