// A libretro GLES core that caches its GL state the way Dolphin does: it binds the frontend's
// framebuffer, sets its viewport, scissor and clear colour once in context_reset, and from then on
// only calls glClear each frame. If the frontend changes any of that state in the core's context,
// the next frame goes wrong (it flickered in the app). pn_test_state_violations() counts frames where
// the state wasn't as the core left it; pn_test_color() is what every frame should show.
#include <GLES3/gl3.h>

#include <cstring>

#include "../../main/cpp/libretro/libretro.h"

namespace {
constexpr unsigned kW = 320, kH = 240;
retro_environment_t env;
retro_video_refresh_t video;
retro_hw_render_callback hw{};
GLuint fb = 0;
int violations = 0;
bool ready = false;

void contextReset() {
    fb = static_cast<GLuint>(hw.get_current_framebuffer());
    glBindFramebuffer(GL_FRAMEBUFFER, fb);
    glViewport(0, 0, kW, kH);
    glEnable(GL_SCISSOR_TEST);
    glScissor(0, 0, kW, kH);
    glClearColor(0.2f, 0.6f, 1.0f, 1.0f);
    glBindTexture(GL_TEXTURE_2D, 0);
    ready = true;
}
void contextDestroy() { ready = false; }

bool stateIntact() {
    GLint binding = -1, vp[4] = {}, tex = -1;
    GLfloat clear[4] = {};
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, &binding);
    glGetIntegerv(GL_VIEWPORT, vp);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &tex);
    glGetFloatv(GL_COLOR_CLEAR_VALUE, clear);
    return static_cast<GLuint>(binding) == fb && vp[2] == (GLint)kW && vp[3] == (GLint)kH && glIsEnabled(GL_SCISSOR_TEST) &&
           tex == 0 && clear[0] > 0.19f && clear[0] < 0.21f && clear[2] > 0.99f;
}
} // namespace

extern "C" {
RETRO_API int pn_test_state_violations() { return violations; }
RETRO_API uint32_t pn_test_color() { return 51u | (153u << 8) | (255u << 16) | (255u << 24); }

RETRO_API unsigned retro_api_version(void) { return RETRO_API_VERSION; }
RETRO_API void retro_set_environment(retro_environment_t cb) { env = cb; }
RETRO_API void retro_set_video_refresh(retro_video_refresh_t cb) { video = cb; }
RETRO_API void retro_set_audio_sample(retro_audio_sample_t) {}
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t) {}
RETRO_API void retro_set_input_poll(retro_input_poll_t) {}
RETRO_API void retro_set_input_state(retro_input_state_t) {}
RETRO_API void retro_init(void) {}
RETRO_API void retro_deinit(void) {}
RETRO_API void retro_get_system_info(retro_system_info* info) {
    std::memset(info, 0, sizeof(*info));
    info->library_name = "gl_test_core";
    info->library_version = "1";
    info->valid_extensions = "";
}
RETRO_API void retro_get_system_av_info(retro_system_av_info* info) {
    std::memset(info, 0, sizeof(*info));
    info->geometry = {kW, kH, kW, kH, 4.0f / 3.0f};
    info->timing = {50.0, 48000.0};
}
RETRO_API void retro_set_controller_port_device(unsigned, unsigned) {}
RETRO_API void retro_reset(void) {}
RETRO_API bool retro_load_game(const retro_game_info*) {
    hw = {};
    hw.context_type = RETRO_HW_CONTEXT_OPENGLES3;
    hw.context_reset = contextReset;
    hw.context_destroy = contextDestroy;
    hw.bottom_left_origin = true;
    return env(RETRO_ENVIRONMENT_SET_HW_RENDER, &hw);
}
RETRO_API bool retro_load_game_special(unsigned, const retro_game_info*, size_t) { return false; }
RETRO_API void retro_unload_game(void) {}
RETRO_API unsigned retro_get_region(void) { return RETRO_REGION_PAL; }
RETRO_API void retro_run(void) {
    if (!ready) return;
    if (!stateIntact()) ++violations;
    glClear(GL_COLOR_BUFFER_BIT); // relies on everything cached above
    video(RETRO_HW_FRAME_BUFFER_VALID, kW, kH, 0);
}
RETRO_API size_t retro_serialize_size(void) { return 0; }
RETRO_API bool retro_serialize(void*, size_t) { return false; }
RETRO_API bool retro_unserialize(const void*, size_t) { return false; }
RETRO_API void retro_cheat_reset(void) {}
RETRO_API void retro_cheat_set(unsigned, bool, const char*) {}
RETRO_API void* retro_get_memory_data(unsigned) { return nullptr; }
RETRO_API size_t retro_get_memory_size(unsigned) { return 0; }
}
