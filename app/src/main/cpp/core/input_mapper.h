#pragma once
// Translates the app's console-agnostic PadState into what a libretro core expects (RetroPad).
//
// PadState travels as one 64-bit value (same layout as the netplay wire format, see PadState.pack()):
//   bits  0-15 buttons (dev.partynight.protocol.Buttons)
//   bits 16-23 main stick X (int8, + = right)      bits 24-31 main stick Y (int8, + = up)
//   bits 32-39 C-stick X (int8)                    bits 40-47 C-stick Y (int8, + = up)
//   bits 48-55 analog L trigger (uint8)            bits 56-63 analog R trigger (uint8)
//
// Each core labels its inputs differently and maps console buttons to different RetroPad IDs
// (Mupen64Plus-Next puts N64 "A" on RetroPad B, for instance). The mapper starts from a per-console
// default table, then refines it from the labels the core reports via SET_INPUT_DESCRIPTORS.

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace pn {

// Must match dev.partynight.protocol.Buttons
enum Button : int {
    BTN_A = 0, BTN_B, BTN_Z, BTN_START,
    BTN_DPAD_UP, BTN_DPAD_DOWN, BTN_DPAD_LEFT, BTN_DPAD_RIGHT,
    BTN_L, BTN_R, BTN_C_UP, BTN_C_DOWN, BTN_C_LEFT, BTN_C_RIGHT,
    BTN_X, BTN_Y,
    BTN_COUNT
};

// Must match EmulatorBridge.LAYOUT_* in Kotlin
enum class InputLayout : int { Generic = 0, N64 = 1, GameCube = 2 };

struct RetroPadState {
    uint16_t joypad = 0;              // bitmask of RETRO_DEVICE_ID_JOYPAD_*
    int16_t lx = 0, ly = 0;           // left analog, libretro convention (+Y = down)
    int16_t rx = 0, ry = 0;           // right analog
    int16_t l2 = 0, r2 = 0;           // analog triggers, 0..0x7fff
};

struct InputDescriptor {
    unsigned port, device, index, id;
    std::string description;
};

struct PadState {
    uint16_t buttons;
    int8_t stickX, stickY, cX, cY;
    uint8_t trigL, trigR;

    static PadState unpack(uint64_t v);
    bool pressed(Button b) const { return (buttons >> b) & 1u; }
};

class InputMapper {
public:
    void setLayout(InputLayout layout);
    InputLayout layout() const { return layout_; }

    /** Refine the button table from core-provided labels. Returns how many buttons were remapped. */
    int applyDescriptors(const std::vector<InputDescriptor>& descriptors);

    RetroPadState map(uint64_t packed) const;

    /** RetroPad ID used for a console button, or -1 if unmapped (exposed for tests/logging). */
    int retroIdFor(Button b) const { return table_[b]; }

private:
    InputLayout layout_ = InputLayout::Generic;
    std::array<int, BTN_COUNT> table_{};
    /** N64: C buttons go through the right analog stick (Mupen's default), not face buttons. */
    bool cButtonsOnRightStick_ = true;
};

/** Lowercase, collapse separators: "D-Pad Up" -> "dpad up", "L Shoulder" -> "l shoulder". */
std::string normalizeLabel(const std::string& label);

} // namespace pn
