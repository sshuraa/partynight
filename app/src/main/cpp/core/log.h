#pragma once
// Tiny logging shim: logcat on Android, stderr on desktop (used by the host-side unit tests).

#include <cstdio>

#if defined(__ANDROID__)
#include <android/log.h>
#define PN_TAG "PartyNightNative"
#define PN_LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, PN_TAG, __VA_ARGS__)
#define PN_LOGI(...) __android_log_print(ANDROID_LOG_INFO, PN_TAG, __VA_ARGS__)
#define PN_LOGW(...) __android_log_print(ANDROID_LOG_WARN, PN_TAG, __VA_ARGS__)
#define PN_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, PN_TAG, __VA_ARGS__)
#else
#define PN_LOG_STDERR(level, ...) do { std::fprintf(stderr, "[%s] ", level); std::fprintf(stderr, __VA_ARGS__); std::fprintf(stderr, "\n"); } while (0)
#define PN_LOGD(...) do { if (pn_verbose_logging) PN_LOG_STDERR("D", __VA_ARGS__); } while (0)
#define PN_LOGI(...) do { if (pn_verbose_logging) PN_LOG_STDERR("I", __VA_ARGS__); } while (0)
#define PN_LOGW(...) PN_LOG_STDERR("W", __VA_ARGS__)
#define PN_LOGE(...) PN_LOG_STDERR("E", __VA_ARGS__)
extern bool pn_verbose_logging;
#endif
