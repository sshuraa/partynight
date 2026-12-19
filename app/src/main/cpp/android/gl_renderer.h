#pragma once
// EGL + OpenGL ES 3 video output.
//
// Two EGL contexts share objects for the whole session, both used on the emulation thread:
//  - the core context, current on a 1x1 pbuffer: hardware-rendered cores (GLideN64 inside
//    Mupen64Plus-Next, Dolphin) draw into our FBO with it, and software frames are uploaded with it;
//  - the presentation context, current on the window only while present() draws the frame as a
//    letterboxed quad.
// Keeping presentation in its own context means we never touch the core's GL state. Dolphin caches
// its state (bound framebuffer, viewport, clear colour, ...) and asks for a "shared context" so the
// frontend leaves it alone; drawing with its context made frames flicker. A fence orders the two.
//
// The Android Surface can come and go (app backgrounded, rotation) without losing the core's
// context or objects.

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/native_window.h>

#include <atomic>
#include <string>
#include <vector>

#include "../core/core_host.h"

namespace pn {

class GlRenderer : public VideoSink {
public:
    bool init(std::string* error);
    void destroy();

    /** Takes ownership of one reference to window (may be null to detach). Emulation thread only. */
    void setWindow(ANativeWindow* window);
    bool hasWindow() const { return windowSurface_ != EGL_NO_SURFACE; }

    void setPixelFormat(retro_pixel_format format) { format_ = format; }
    /** Create the FBO and tell the core its context is ready (after retro_load_game). */
    bool beginHw(CoreHost& host, std::string* error);
    void endHw(CoreHost& host);

    /** Draw the latest frame to the window. Returns true if a frame was shown. */
    bool present();

    unsigned frameWidth() const { return frameW_; }

    // Desktop tests: a pbuffer of this size stands in for the window; read back what present() drew.
    bool setOffscreenWindow(unsigned width, unsigned height);
    bool readWindowPixel(unsigned x, unsigned y, uint32_t* rgba);
    unsigned frameHeight() const { return frameH_; }

    // VideoSink
    bool acceptHwRender(const retro_hw_render_callback& request) override;
    uintptr_t currentFramebuffer() override { return fbo_; }
    retro_proc_address_t procAddress(const char* sym) override;
    void onVideoFrame(const void* data, unsigned width, unsigned height, size_t pitch) override;
    void onGeometryChanged(const retro_game_geometry& geometry) override;

private:
    bool createProgram();
    bool makeCoreCurrent();
    void ensureSoftwareTexture(unsigned w, unsigned h);
    void allocateFboStorage(unsigned w, unsigned h);

    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLConfig config_ = nullptr;
    EGLContext context_ = EGL_NO_CONTEXT;        // the core's
    EGLContext presentContext_ = EGL_NO_CONTEXT; // ours, shares objects with context_
    EGLSurface pbuffer_ = EGL_NO_SURFACE;
    EGLSurface windowSurface_ = EGL_NO_SURFACE;
    ANativeWindow* window_ = nullptr;

    GLuint program_ = 0, vao_ = 0;
    GLint uUvScale_ = -1, uFlip_ = -1, uSwizzle_ = -1, uTex_ = -1;

    GLuint swTexture_ = 0;
    unsigned swTexW_ = 0, swTexH_ = 0;
    std::vector<uint16_t> convert_;

    GLuint fbo_ = 0, fboColor_ = 0, fboDepth_ = 0;
    unsigned fboW_ = 0, fboH_ = 0;
    bool hwDepth_ = false, hwStencil_ = false, hwBottomLeft_ = true, hwActive_ = false;

    retro_pixel_format format_ = RETRO_PIXEL_FORMAT_0RGB1555;
    unsigned maxW_ = 0, maxH_ = 0;
    float aspect_ = 4.0f / 3.0f;

    unsigned frameW_ = 0, frameH_ = 0;
    bool frameIsHw_ = false, haveFrame_ = false, newFrame_ = false;
};

} // namespace pn
