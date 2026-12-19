/*
 * Party Night bridge test core: a minimal libretro core for verifying the frontend without a ROM.
 *
 *  - Video: 320x240 XRGB8888. Four player squares move with each port's left stick and light up
 *    while buttons are held; a row of 16 "LEDs" per player shows the raw RetroPad bitmask.
 *  - Audio: 48 kHz stereo. Holding A on any port plays a tone (pitch depends on the port).
 *  - Save RAM: 64 bytes holding a boot counter (verifies .srm persistence).
 *  - Save states: full state incl. a PRNG (verifies deterministic serialize/unserialize).
 *  - Option "pntest_tone" (on|off) via the legacy SET_VARIABLES API.
 *
 * Public domain / CC0. Not part of any shipped game experience.
 */
#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#include "../libretro/libretro.h"

#define WIDTH 320
#define HEIGHT 240
#define SAMPLE_RATE 48000
#define FPS 60
#define SAMPLES_PER_FRAME (SAMPLE_RATE / FPS)
#define BOX 24

static retro_environment_t env_cb;
static retro_video_refresh_t video_cb;
static retro_audio_sample_batch_t audio_batch_cb;
static retro_input_poll_t input_poll_cb;
static retro_input_state_t input_state_cb;
static retro_log_printf_t log_cb;

static uint32_t framebuffer[WIDTH * HEIGHT];
static int16_t audio_buf[SAMPLES_PER_FRAME * 2];
static uint8_t save_ram[64];
static bool tone_enabled = true;

struct state {
    uint32_t magic;
    uint32_t frame;
    int32_t pos[4][2];
    uint32_t rng;
    double phase;
};
static struct state st;

static const uint32_t player_colors[4] = {0xFF5A5F, 0x3D8BFF, 0x3DDC84, 0xFFD23F};

static uint32_t rng_next(void) {
    st.rng ^= st.rng << 13;
    st.rng ^= st.rng >> 17;
    st.rng ^= st.rng << 5;
    return st.rng;
}

static void reset_state(void) {
    memset(&st, 0, sizeof(st));
    st.magic = 0x504E5453; /* "PNTS" */
    st.rng = 0x12345678u;
    for (int p = 0; p < 4; p++) {
        st.pos[p][0] = 60 + p * 64;
        st.pos[p][1] = HEIGHT / 2 - BOX / 2;
    }
}

static void read_options(void) {
    struct retro_variable var = {"pntest_tone", NULL};
    if (env_cb(RETRO_ENVIRONMENT_GET_VARIABLE, &var) && var.value) tone_enabled = strcmp(var.value, "off") != 0;
}

RETRO_API unsigned retro_api_version(void) { return RETRO_API_VERSION; }

RETRO_API void retro_set_environment(retro_environment_t cb) {
    env_cb = cb;
    static const struct retro_variable vars[] = {
        {"pntest_tone", "Beep when A is held; on|off"},
        {NULL, NULL},
    };
    cb(RETRO_ENVIRONMENT_SET_VARIABLES, (void*)vars);
    bool no_game = true;
    cb(RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME, &no_game);
    struct retro_log_callback logging;
    log_cb = cb(RETRO_ENVIRONMENT_GET_LOG_INTERFACE, &logging) ? logging.log : NULL;
}

RETRO_API void retro_set_video_refresh(retro_video_refresh_t cb) { video_cb = cb; }
RETRO_API void retro_set_audio_sample(retro_audio_sample_t cb) { (void)cb; }
RETRO_API void retro_set_audio_sample_batch(retro_audio_sample_batch_t cb) { audio_batch_cb = cb; }
RETRO_API void retro_set_input_poll(retro_input_poll_t cb) { input_poll_cb = cb; }
RETRO_API void retro_set_input_state(retro_input_state_t cb) { input_state_cb = cb; }
RETRO_API void retro_set_controller_port_device(unsigned port, unsigned device) { (void)port; (void)device; }

RETRO_API void retro_init(void) { reset_state(); }
RETRO_API void retro_deinit(void) {}

RETRO_API void retro_get_system_info(struct retro_system_info* info) {
    memset(info, 0, sizeof(*info));
    info->library_name = "Party Night Test Core";
    info->library_version = "1.0";
    info->valid_extensions = "pntest";
    info->need_fullpath = false;
}

RETRO_API void retro_get_system_av_info(struct retro_system_av_info* info) {
    memset(info, 0, sizeof(*info));
    info->geometry.base_width = WIDTH;
    info->geometry.base_height = HEIGHT;
    info->geometry.max_width = WIDTH;
    info->geometry.max_height = HEIGHT;
    info->geometry.aspect_ratio = 4.0f / 3.0f;
    info->timing.fps = FPS;
    info->timing.sample_rate = SAMPLE_RATE;
}

RETRO_API bool retro_load_game(const struct retro_game_info* game) {
    (void)game;
    enum retro_pixel_format fmt = RETRO_PIXEL_FORMAT_XRGB8888;
    if (!env_cb(RETRO_ENVIRONMENT_SET_PIXEL_FORMAT, &fmt)) return false;

    static const struct retro_input_descriptor desc[] = {
#define PORT_DESC(p) \
        {p, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_A, "A Button"}, \
        {p, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_B, "B Button"}, \
        {p, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_START, "Start"}, \
        {p, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X, "Stick X"}, \
        {p, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y, "Stick Y"},
        PORT_DESC(0) PORT_DESC(1) PORT_DESC(2) PORT_DESC(3)
#undef PORT_DESC
        {0, 0, 0, 0, NULL},
    };
    env_cb(RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS, (void*)desc);

    read_options();
    reset_state();
    /* Boot counter lives in save RAM; the frontend loads the .srm before the first frame. */
    return true;
}

RETRO_API bool retro_load_game_special(unsigned type, const struct retro_game_info* info, size_t num) {
    (void)type; (void)info; (void)num;
    return false;
}

RETRO_API void retro_unload_game(void) {}
RETRO_API unsigned retro_get_region(void) { return RETRO_REGION_NTSC; }
RETRO_API void retro_reset(void) { reset_state(); }

static void fill_rect(int x, int y, int w, int h, uint32_t color) {
    for (int yy = y; yy < y + h; yy++) {
        if (yy < 0 || yy >= HEIGHT) continue;
        for (int xx = x; xx < x + w; xx++) {
            if (xx >= 0 && xx < WIDTH) framebuffer[yy * WIDTH + xx] = color;
        }
    }
}

RETRO_API void retro_run(void) {
    bool updated = false;
    if (env_cb(RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE, &updated) && updated) read_options();

    if (st.frame == 0) save_ram[0]++; /* count "boots" once per session start */

    input_poll_cb();
    uint16_t masks[4];
    bool any_a = false;
    int tone_port = 0;
    for (int p = 0; p < 4; p++) {
        masks[p] = (uint16_t)input_state_cb(p, RETRO_DEVICE_JOYPAD, 0, RETRO_DEVICE_ID_JOYPAD_MASK);
        int ax = input_state_cb(p, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_X);
        int ay = input_state_cb(p, RETRO_DEVICE_ANALOG, RETRO_DEVICE_INDEX_ANALOG_LEFT, RETRO_DEVICE_ID_ANALOG_Y);
        st.pos[p][0] += ax / 4096;
        st.pos[p][1] += ay / 4096;
        if (st.pos[p][0] < 0) st.pos[p][0] = 0;
        if (st.pos[p][0] > WIDTH - BOX) st.pos[p][0] = WIDTH - BOX;
        if (st.pos[p][1] < 16) st.pos[p][1] = 16;
        if (st.pos[p][1] > HEIGHT - BOX - 40) st.pos[p][1] = HEIGHT - BOX - 40;
        if (masks[p] & (1u << RETRO_DEVICE_ID_JOYPAD_A)) { any_a = true; tone_port = p; }
    }

    /* Background: slow color cycle plus PRNG "stars" (makes state determinism visible). */
    uint32_t t = st.frame;
    uint32_t bg = ((20 + (t / 4) % 30) << 16) | ((16 + (t / 6) % 20) << 8) | (40 + (t / 3) % 40);
    for (int i = 0; i < WIDTH * HEIGHT; i++) framebuffer[i] = bg;
    for (int i = 0; i < 24; i++) {
        uint32_t r = rng_next();
        framebuffer[(r % (WIDTH * HEIGHT))] = 0xFFFFFF;
    }

    for (int p = 0; p < 4; p++) {
        bool active = masks[p] != 0;
        int x = st.pos[p][0], y = st.pos[p][1];
        if (active) fill_rect(x - 3, y - 3, BOX + 6, BOX + 6, 0xFFFFFF);
        fill_rect(x, y, BOX, BOX, player_colors[p]);
        /* 16 LEDs for the RetroPad bitmask */
        for (int b = 0; b < 16; b++) {
            uint32_t c = (masks[p] >> b) & 1u ? player_colors[p] : 0x303040;
            fill_rect(8 + p * 78 + (b % 8) * 9, HEIGHT - 30 + (b / 8) * 10, 7, 7, c);
        }
    }
    /* Frame counter bar along the top */
    fill_rect(0, 0, (int)(st.frame % WIDTH), 4, 0xFFC83D);

    video_cb(framebuffer, WIDTH, HEIGHT, WIDTH * sizeof(uint32_t));

    /* Audio */
    double freq = 330.0 * (1.0 + tone_port * 0.25);
    for (int i = 0; i < SAMPLES_PER_FRAME; i++) {
        int16_t s = 0;
        if (any_a && tone_enabled) {
            s = (int16_t)(sin(st.phase) * 5000.0);
            st.phase += 2.0 * M_PI * freq / SAMPLE_RATE;
            if (st.phase > 2.0 * M_PI) st.phase -= 2.0 * M_PI;
        }
        audio_buf[i * 2] = s;
        audio_buf[i * 2 + 1] = s;
    }
    audio_batch_cb(audio_buf, SAMPLES_PER_FRAME);

    st.frame++;
}

/* Asks for 64 KB more than it uses, like Dolphin's headroom, so the host's trimming is exercised. */
#define STATE_HEADROOM (64 * 1024)
RETRO_API size_t retro_serialize_size(void) { return sizeof(struct state) + STATE_HEADROOM; }

RETRO_API bool retro_serialize(void* data, size_t size) {
    if (size < sizeof(st)) return false;
    memcpy(data, &st, sizeof(st));
    return true;
}

RETRO_API bool retro_unserialize(const void* data, size_t size) {
    if (size < sizeof(st) + STATE_HEADROOM) return false; /* like strict cores: wants the full buffer */
    struct state tmp;
    memcpy(&tmp, data, sizeof(tmp));
    if (tmp.magic != 0x504E5453) return false;
    st = tmp;
    return true;
}

RETRO_API void retro_cheat_reset(void) {}
RETRO_API void retro_cheat_set(unsigned index, bool enabled, const char* code) { (void)index; (void)enabled; (void)code; }

RETRO_API void* retro_get_memory_data(unsigned id) { return id == RETRO_MEMORY_SAVE_RAM ? save_ram : NULL; }
RETRO_API size_t retro_get_memory_size(unsigned id) { return id == RETRO_MEMORY_SAVE_RAM ? sizeof(save_ram) : 0; }
