#pragma once
// Desktop stand-in for the NDK header so the renderers compile in the host tests (no windows there).
struct ANativeWindow;
inline void ANativeWindow_release(ANativeWindow*) {}
inline int ANativeWindow_getWidth(ANativeWindow*) { return 0; }
inline int ANativeWindow_getHeight(ANativeWindow*) { return 0; }
