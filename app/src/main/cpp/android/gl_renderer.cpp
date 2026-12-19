#include "gl_renderer.h"

#include <EGL/eglext.h>
#include <dlfcn.h>

#include <algorithm>

#include "../core/log.h"

namespace pn {

namespace {

const char* kVertexShader = R"(#version 300 es
uniform vec2 uUvScale;
uniform float uFlip;
out vec2 vUv;
void main() {
    // Full-screen triangle strip from gl_VertexID: (-1,-1) (1,-1) (-1,1) (1,1)
    vec2 p = vec2(float((gl_VertexID & 1) << 1) - 1.0, float(gl_VertexID & 2) - 1.0);
    vec2 uv = p * 0.5 + 0.5;
    if (uFlip > 0.5) uv.y = 1.0 - uv.y;
    vUv = uv * uUvScale;
    gl_Position = vec4(p, 0.0, 1.0);
})";

const char* kFragmentShader = R"(#version 300 es
precision mediump float;
uniform sampler2D uTex;
uniform int uSwizzle;
in vec2 vUv;
out vec4 fragColor;
void main() {
    vec4 c = texture(uTex, vUv);
    // XRGB8888 arrives as B,G,R,X bytes; uploading as RGBA puts blue in .r
    fragColor = vec4(uSwizzle == 1 ? c.bgr : c.rgb, 1.0);
})";

GLuint compile(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512];
        glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        PN_LOGE("Shader compile failed: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

} // namespace

bool GlRenderer::init(std::string* error) {
    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display_ == EGL_NO_DISPLAY || !eglInitialize(display_, nullptr, nullptr)) {
        *error = "EGL initialization failed";
        return false;
    }
    const EGLint configAttribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
#ifdef __ANDROID__
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
#else
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, // desktop tests run headless
#endif
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
        EGL_NONE,
    };
    EGLint count = 0;
    if (!eglChooseConfig(display_, configAttribs, &config_, 1, &count) || count == 0) {
        *error = "No OpenGL ES 3 capable EGL config on this device";
        return false;
    }
    const EGLint contextAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, contextAttribs);
    if (context_ == EGL_NO_CONTEXT) {
        *error = "Couldn't create an OpenGL ES 3 context";
        return false;
    }
    presentContext_ = eglCreateContext(display_, config_, context_, contextAttribs);
    if (presentContext_ == EGL_NO_CONTEXT) {
        *error = "Couldn't create a shared OpenGL ES 3 context";
        return false;
    }
    const EGLint pbufferAttribs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    pbuffer_ = eglCreatePbufferSurface(display_, config_, pbufferAttribs);
    // Presentation objects belong to our context (VAOs aren't shared between contexts).
    if (pbuffer_ == EGL_NO_SURFACE || !eglMakeCurrent(display_, pbuffer_, pbuffer_, presentContext_)) {
        *error = "Couldn't make the GL context current";
        return false;
    }
    PN_LOGI("GL: %s / %s", glGetString(GL_RENDERER), glGetString(GL_VERSION));
    if (!createProgram()) {
        *error = "Couldn't compile the presentation shader";
        return false;
    }
    if (!makeCoreCurrent()) {
        *error = "Couldn't make the GL context current";
        return false;
    }
    return true;
}

bool GlRenderer::makeCoreCurrent() { return eglMakeCurrent(display_, pbuffer_, pbuffer_, context_) == EGL_TRUE; }

bool GlRenderer::createProgram() {
    GLuint vs = compile(GL_VERTEX_SHADER, kVertexShader);
    GLuint fs = compile(GL_FRAGMENT_SHADER, kFragmentShader);
    if (!vs || !fs) return false;
    program_ = glCreateProgram();
    glAttachShader(program_, vs);
    glAttachShader(program_, fs);
    glLinkProgram(program_);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(program_, GL_LINK_STATUS, &ok);
    if (!ok) return false;
    uUvScale_ = glGetUniformLocation(program_, "uUvScale");
    uFlip_ = glGetUniformLocation(program_, "uFlip");
    uSwizzle_ = glGetUniformLocation(program_, "uSwizzle");
    uTex_ = glGetUniformLocation(program_, "uTex");
    glGenVertexArrays(1, &vao_); // GLES3 requires a bound VAO even with no attributes
    return true;
}

void GlRenderer::destroy() {
    if (display_ == EGL_NO_DISPLAY) return;
    setWindow(nullptr);
    if (presentContext_ != EGL_NO_CONTEXT && eglMakeCurrent(display_, pbuffer_, pbuffer_, presentContext_)) {
        if (program_) glDeleteProgram(program_);
        if (vao_) glDeleteVertexArrays(1, &vao_);
    }
    if (makeCoreCurrent() && swTexture_) glDeleteTextures(1, &swTexture_);
    swTexture_ = program_ = vao_ = 0;
    eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (pbuffer_ != EGL_NO_SURFACE) eglDestroySurface(display_, pbuffer_);
    if (presentContext_ != EGL_NO_CONTEXT) eglDestroyContext(display_, presentContext_);
    if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
    eglTerminate(display_);
    display_ = EGL_NO_DISPLAY;
    context_ = presentContext_ = EGL_NO_CONTEXT;
    pbuffer_ = EGL_NO_SURFACE;
}

void GlRenderer::setWindow(ANativeWindow* window) {
    if (windowSurface_ != EGL_NO_SURFACE) {
        makeCoreCurrent(); // the window surface is never current outside present(), but be sure
        eglDestroySurface(display_, windowSurface_);
        windowSurface_ = EGL_NO_SURFACE;
    }
    if (window_) ANativeWindow_release(window_);
    window_ = window;
    if (!window_) return;

    windowSurface_ = eglCreateWindowSurface(display_, config_, reinterpret_cast<EGLNativeWindowType>(window_), nullptr);
    if (windowSurface_ == EGL_NO_SURFACE) {
        PN_LOGE("eglCreateWindowSurface failed: 0x%x", eglGetError());
        return;
    }
    if (eglMakeCurrent(display_, windowSurface_, windowSurface_, presentContext_)) {
        eglSwapInterval(display_, 0); // audio paces emulation; don't also block on vsync
    }
    makeCoreCurrent();
    newFrame_ = haveFrame_; // redraw the last frame on the new surface
}

bool GlRenderer::setOffscreenWindow(unsigned width, unsigned height) {
    setWindow(nullptr);
    const EGLint attribs[] = {EGL_WIDTH, static_cast<EGLint>(width), EGL_HEIGHT, static_cast<EGLint>(height), EGL_NONE};
    windowSurface_ = eglCreatePbufferSurface(display_, config_, attribs);
    newFrame_ = haveFrame_;
    return windowSurface_ != EGL_NO_SURFACE;
}

bool GlRenderer::readWindowPixel(unsigned x, unsigned y, uint32_t* rgba) {
    if (windowSurface_ == EGL_NO_SURFACE || !eglMakeCurrent(display_, windowSurface_, windowSurface_, presentContext_)) return false;
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glReadPixels(static_cast<GLint>(x), static_cast<GLint>(y), 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    const bool ok = glGetError() == GL_NO_ERROR;
    makeCoreCurrent();
    return ok;
}

bool GlRenderer::acceptHwRender(const retro_hw_render_callback& request) {
    const bool gles = request.context_type == RETRO_HW_CONTEXT_OPENGLES2 ||
                      request.context_type == RETRO_HW_CONTEXT_OPENGLES3 ||
                      (request.context_type == RETRO_HW_CONTEXT_OPENGLES_VERSION && request.version_major <= 3);
    if (!gles) return false; // desktop GL / Vulkan: refuse so the core can fall back
    hwDepth_ = request.depth;
    hwStencil_ = request.stencil;
    hwBottomLeft_ = request.bottom_left_origin;
    return true;
}

retro_proc_address_t GlRenderer::procAddress(const char* sym) {
    auto fn = reinterpret_cast<retro_proc_address_t>(eglGetProcAddress(sym));
    if (fn) return fn;
    static void* gles = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
    return gles ? reinterpret_cast<retro_proc_address_t>(dlsym(gles, sym)) : nullptr;
}

bool GlRenderer::beginHw(CoreHost& host, std::string* error) {
    glGenFramebuffers(1, &fbo_);
    glGenTextures(1, &fboColor_);
    if (hwDepth_) glGenRenderbuffers(1, &fboDepth_);
    allocateFboStorage(std::max(maxW_, 640u), std::max(maxH_, 480u));
    glBindFramebuffer(GL_FRAMEBUFFER, fbo_);
    const GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        *error = "Couldn't create the render target for the core";
        return false;
    }
    hwActive_ = true;
    host.notifyContextReset(); // core creates its GL resources now
    return true;
}

void GlRenderer::allocateFboStorage(unsigned w, unsigned h) {
    // Mid-game this runs in the core's context while the core keeps its own bindings cached:
    // put back everything we change. (Before context_reset the core has no state yet.)
    GLint texture = 0, drawFb = 0, readFb = 0, renderbuffer = 0, unpack = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawFb);
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &readFb);
    glGetIntegerv(GL_RENDERBUFFER_BINDING, &renderbuffer);
    glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
    const bool firstTime = !hwActive_;

    fboW_ = w;
    fboH_ = h;
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0); // a bound PBO would turn the null data pointer into an offset
    glBindTexture(GL_TEXTURE_2D, fboColor_);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo_);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, fboColor_, 0);
    if (fboDepth_) {
        glBindRenderbuffer(GL_RENDERBUFFER, fboDepth_);
        glRenderbufferStorage(GL_RENDERBUFFER, hwStencil_ ? GL_DEPTH24_STENCIL8 : GL_DEPTH_COMPONENT24, w, h);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, hwStencil_ ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT,
                                  GL_RENDERBUFFER, fboDepth_);
    }
    if (firstTime) {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(texture));
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, static_cast<GLuint>(drawFb));
    glBindFramebuffer(GL_READ_FRAMEBUFFER, static_cast<GLuint>(readFb));
    glBindRenderbuffer(GL_RENDERBUFFER, static_cast<GLuint>(renderbuffer));
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, static_cast<GLuint>(unpack));
}

void GlRenderer::endHw(CoreHost& host) {
    if (!hwActive_) return;
    host.notifyContextDestroy();
    if (fbo_) glDeleteFramebuffers(1, &fbo_);
    if (fboColor_) glDeleteTextures(1, &fboColor_);
    if (fboDepth_) glDeleteRenderbuffers(1, &fboDepth_);
    fbo_ = fboColor_ = fboDepth_ = 0;
    hwActive_ = false;
}

void GlRenderer::onGeometryChanged(const retro_game_geometry& g) {
    maxW_ = std::max(maxW_, g.max_width);
    maxH_ = std::max(maxH_, g.max_height);
    aspect_ = g.aspect_ratio > 0.0f ? g.aspect_ratio
                                    : static_cast<float>(g.base_width) / std::max(1u, g.base_height);
    // A core may raise its internal resolution mid-game; grow the FBO, keeping its GL name.
    if (hwActive_ && (maxW_ > fboW_ || maxH_ > fboH_)) allocateFboStorage(std::max(maxW_, fboW_), std::max(maxH_, fboH_));
}

void GlRenderer::ensureSoftwareTexture(unsigned w, unsigned h) {
    if (swTexture_ && w <= swTexW_ && h <= swTexH_) return;
    swTexW_ = std::max({w, swTexW_, maxW_});
    swTexH_ = std::max({h, swTexH_, maxH_});
    if (!swTexture_) glGenTextures(1, &swTexture_);
    glBindTexture(GL_TEXTURE_2D, swTexture_);
    if (format_ == RETRO_PIXEL_FORMAT_XRGB8888) {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, swTexW_, swTexH_, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    } else {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB565, swTexW_, swTexH_, 0, GL_RGB, GL_UNSIGNED_SHORT_5_6_5, nullptr);
    }
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
}

void GlRenderer::onVideoFrame(const void* data, unsigned w, unsigned h, size_t pitch) {
    if (!data) { // dupe: core says "same as last frame"
        newFrame_ = haveFrame_;
        return;
    }
    frameW_ = w;
    frameH_ = h;
    haveFrame_ = newFrame_ = true;
    if (data == RETRO_HW_FRAME_BUFFER_VALID) {
        frameIsHw_ = true;
        return;
    }

    frameIsHw_ = false;
    ensureSoftwareTexture(w, h);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    glBindTexture(GL_TEXTURE_2D, swTexture_);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    switch (format_) {
        case RETRO_PIXEL_FORMAT_XRGB8888:
            glPixelStorei(GL_UNPACK_ROW_LENGTH, static_cast<GLint>(pitch / 4));
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, data);
            break;
        case RETRO_PIXEL_FORMAT_RGB565:
            glPixelStorei(GL_UNPACK_ROW_LENGTH, static_cast<GLint>(pitch / 2));
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGB, GL_UNSIGNED_SHORT_5_6_5, data);
            break;
        default: { // 0RGB1555 -> RGB565 on the CPU (rare; GLES has no matching upload format)
            convert_.resize(static_cast<size_t>(w) * h);
            for (unsigned y = 0; y < h; ++y) {
                auto* row = reinterpret_cast<const uint16_t*>(static_cast<const uint8_t*>(data) + y * pitch);
                for (unsigned x = 0; x < w; ++x) {
                    uint16_t p = row[x];
                    uint16_t r = (p >> 10) & 0x1F, g = (p >> 5) & 0x1F, b = p & 0x1F;
                    convert_[y * w + x] = static_cast<uint16_t>((r << 11) | (((g << 1) | (g >> 4)) << 5) | b);
                }
            }
            glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGB, GL_UNSIGNED_SHORT_5_6_5, convert_.data());
            break;
        }
    }
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
}

bool GlRenderer::present() {
    if (windowSurface_ == EGL_NO_SURFACE || !newFrame_ || frameW_ == 0 || frameH_ == 0) return false;
    newFrame_ = false;

    // Everything the core (or our upload) queued must finish before we sample the frame. A fence in
    // the core context that our context waits on keeps that on the GPU (no CPU stall).
    GLsync ready = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    glFlush();
    if (!eglMakeCurrent(display_, windowSurface_, windowSurface_, presentContext_)) {
        PN_LOGW("Couldn't switch to the presentation context: 0x%x", eglGetError());
        if (ready) glDeleteSync(ready);
        return false;
    }
    if (ready) glWaitSync(ready, 0, GL_TIMEOUT_IGNORED);

    EGLint sw = 0, sh = 0;
    eglQuerySurface(display_, windowSurface_, EGL_WIDTH, &sw);
    eglQuerySurface(display_, windowSurface_, EGL_HEIGHT, &sh);

    // Our own context: only our state lives here, but set it all anyway (cheap and robust).
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_BLEND);
    glDisable(GL_CULL_FACE);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glViewport(0, 0, sw, sh);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);

    // Letterbox to the game's aspect ratio.
    float target = aspect_ > 0 ? aspect_ : static_cast<float>(frameW_) / frameH_;
    int vw = sw, vh = static_cast<int>(sw / target);
    if (vh > sh) { vh = sh; vw = static_cast<int>(sh * target); }
    glViewport((sw - vw) / 2, (sh - vh) / 2, vw, vh);

    glUseProgram(program_);
    glBindVertexArray(vao_);
    glActiveTexture(GL_TEXTURE0);
    glBindSampler(0, 0);
    if (frameIsHw_) {
        glBindTexture(GL_TEXTURE_2D, fboColor_);
        glUniform2f(uUvScale_, static_cast<float>(frameW_) / fboW_, static_cast<float>(frameH_) / fboH_);
        glUniform1f(uFlip_, hwBottomLeft_ ? 0.0f : 1.0f);
        glUniform1i(uSwizzle_, 0);
    } else {
        glBindTexture(GL_TEXTURE_2D, swTexture_);
        glUniform2f(uUvScale_, static_cast<float>(frameW_) / swTexW_, static_cast<float>(frameH_) / swTexH_);
        glUniform1f(uFlip_, 1.0f); // software frames are top-down
        glUniform1i(uSwizzle_, format_ == RETRO_PIXEL_FORMAT_XRGB8888 ? 1 : 0);
    }
    glUniform1i(uTex_, 0);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    glBindTexture(GL_TEXTURE_2D, 0);

    const bool shown = eglSwapBuffers(display_, windowSurface_) == EGL_TRUE;
    if (!shown) PN_LOGW("eglSwapBuffers failed: 0x%x", eglGetError());
    if (ready) glDeleteSync(ready);
    makeCoreCurrent(); // back to the core's context for the next frame
    return shown;
}

} // namespace pn
