#include "input_mapper.h"

#include <algorithm>
#include <cctype>
#include <unordered_map>

#include "../libretro/libretro.h"

namespace pn {

PadState PadState::unpack(uint64_t v) {
    PadState p{};
    p.buttons = static_cast<uint16_t>(v & 0xFFFF);
    p.stickX = static_cast<int8_t>((v >> 16) & 0xFF);
    p.stickY = static_cast<int8_t>((v >> 24) & 0xFF);
    p.cX = static_cast<int8_t>((v >> 32) & 0xFF);
    p.cY = static_cast<int8_t>((v >> 40) & 0xFF);
    p.trigL = static_cast<uint8_t>((v >> 48) & 0xFF);
    p.trigR = static_cast<uint8_t>((v >> 56) & 0xFF);
    return p;
}

std::string normalizeLabel(const std::string& label) {
    std::string out;
    out.reserve(label.size());
    bool lastSpace = true;
    for (char c : label) {
        if (c == '-' || c == '_') continue;             // "D-Pad" -> "dpad", "C-Up" -> "cup"
        if (std::isspace(static_cast<unsigned char>(c))) {
            if (!lastSpace) out.push_back(' ');
            lastSpace = true;
            continue;
        }
        out.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));
        lastSpace = false;
    }
    while (!out.empty() && out.back() == ' ') out.pop_back();
    return out;
}

void InputMapper::setLayout(InputLayout layout) {
    layout_ = layout;
    table_.fill(-1);

    // D-pad and Start are the same everywhere.
    table_[BTN_DPAD_UP] = RETRO_DEVICE_ID_JOYPAD_UP;
    table_[BTN_DPAD_DOWN] = RETRO_DEVICE_ID_JOYPAD_DOWN;
    table_[BTN_DPAD_LEFT] = RETRO_DEVICE_ID_JOYPAD_LEFT;
    table_[BTN_DPAD_RIGHT] = RETRO_DEVICE_ID_JOYPAD_RIGHT;
    table_[BTN_START] = RETRO_DEVICE_ID_JOYPAD_START;

    switch (layout) {
        case InputLayout::N64:
            // Mupen64Plus-Next defaults: A->RetroPad B, B->RetroPad Y, Z->L2, L/R shoulders,
            // C buttons on the right analog stick.
            table_[BTN_A] = RETRO_DEVICE_ID_JOYPAD_B;
            table_[BTN_B] = RETRO_DEVICE_ID_JOYPAD_Y;
            table_[BTN_Z] = RETRO_DEVICE_ID_JOYPAD_L2;
            table_[BTN_L] = RETRO_DEVICE_ID_JOYPAD_L;
            table_[BTN_R] = RETRO_DEVICE_ID_JOYPAD_R;
            cButtonsOnRightStick_ = true;
            break;
        case InputLayout::GameCube:
            // Provisional; refined from the core's descriptors at load time.
            table_[BTN_A] = RETRO_DEVICE_ID_JOYPAD_A;
            table_[BTN_B] = RETRO_DEVICE_ID_JOYPAD_B;
            table_[BTN_X] = RETRO_DEVICE_ID_JOYPAD_X;
            table_[BTN_Y] = RETRO_DEVICE_ID_JOYPAD_Y;
            table_[BTN_Z] = RETRO_DEVICE_ID_JOYPAD_R;
            table_[BTN_L] = RETRO_DEVICE_ID_JOYPAD_L2;
            table_[BTN_R] = RETRO_DEVICE_ID_JOYPAD_R2;
            cButtonsOnRightStick_ = false; // the real C-stick drives the right analog
            break;
        case InputLayout::Generic:
            table_[BTN_A] = RETRO_DEVICE_ID_JOYPAD_A;
            table_[BTN_B] = RETRO_DEVICE_ID_JOYPAD_B;
            table_[BTN_X] = RETRO_DEVICE_ID_JOYPAD_X;
            table_[BTN_Y] = RETRO_DEVICE_ID_JOYPAD_Y;
            table_[BTN_Z] = RETRO_DEVICE_ID_JOYPAD_L2;
            table_[BTN_L] = RETRO_DEVICE_ID_JOYPAD_L;
            table_[BTN_R] = RETRO_DEVICE_ID_JOYPAD_R;
            cButtonsOnRightStick_ = true;
            break;
    }
}

int InputMapper::applyDescriptors(const std::vector<InputDescriptor>& descriptors) {
    static const std::unordered_map<std::string, Button> kLabels = {
        {"a", BTN_A}, {"a button", BTN_A},
        {"b", BTN_B}, {"b button", BTN_B},
        {"x", BTN_X}, {"x button", BTN_X},
        {"y", BTN_Y}, {"y button", BTN_Y},
        {"z", BTN_Z}, {"z button", BTN_Z}, {"z trigger", BTN_Z},
        {"l", BTN_L}, {"l button", BTN_L}, {"l trigger", BTN_L}, {"l shoulder", BTN_L},
        {"r", BTN_R}, {"r button", BTN_R}, {"r trigger", BTN_R}, {"r shoulder", BTN_R},
        {"start", BTN_START}, {"start button", BTN_START},
        {"dpad up", BTN_DPAD_UP}, {"dpad down", BTN_DPAD_DOWN},
        {"dpad left", BTN_DPAD_LEFT}, {"dpad right", BTN_DPAD_RIGHT},
        {"cup", BTN_C_UP}, {"cdown", BTN_C_DOWN}, {"cleft", BTN_C_LEFT}, {"cright", BTN_C_RIGHT},
    };

    int changed = 0;
    for (const auto& d : descriptors) {
        if (d.port != 0 || d.device != RETRO_DEVICE_JOYPAD || d.id > RETRO_DEVICE_ID_JOYPAD_R3) continue;
        auto it = kLabels.find(normalizeLabel(d.description));
        if (it == kLabels.end()) continue;
        Button b = it->second;
        bool isC = b == BTN_C_UP || b == BTN_C_DOWN || b == BTN_C_LEFT || b == BTN_C_RIGHT;
        // Mupen lists C-buttons as face buttons that only act as C while "C Buttons Mode" is held.
        // The right stick is the modifier-free path, so keep using it.
        if (isC && cButtonsOnRightStick_) continue;
        if (table_[b] != static_cast<int>(d.id)) {
            table_[b] = static_cast<int>(d.id);
            changed++;
        }
    }
    return changed;
}

static int16_t scaleAxis(int8_t v) {
    // -128..127 -> -32768..32767 (127 maps to full deflection)
    int s = v >= 0 ? (v * 0x7FFF) / 127 : v * 256;
    return static_cast<int16_t>(std::clamp(s, -0x8000, 0x7FFF));
}

RetroPadState InputMapper::map(uint64_t packed) const {
    const PadState p = PadState::unpack(packed);
    RetroPadState r;

    for (int b = 0; b < BTN_COUNT; ++b) {
        if (!p.pressed(static_cast<Button>(b))) continue;
        int id = table_[b];
        if (id >= 0) r.joypad |= static_cast<uint16_t>(1u << id);
    }

    r.lx = scaleAxis(p.stickX);
    r.ly = static_cast<int16_t>(-std::max<int>(scaleAxis(p.stickY), -0x7FFF)); // our +Y is up; libretro +Y is down

    if (cButtonsOnRightStick_) {
        if (p.pressed(BTN_C_RIGHT)) r.rx = 0x7FFF;
        if (p.pressed(BTN_C_LEFT)) r.rx = -0x7FFF;
        if (p.pressed(BTN_C_DOWN)) r.ry = 0x7FFF;
        if (p.pressed(BTN_C_UP)) r.ry = -0x7FFF;
        if (r.rx == 0 && r.ry == 0) { // fall back to an analog C-stick if the source has one
            r.rx = scaleAxis(p.cX);
            r.ry = static_cast<int16_t>(-std::max<int>(scaleAxis(p.cY), -0x7FFF));
        }
    } else {
        r.rx = scaleAxis(p.cX);
        r.ry = static_cast<int16_t>(-std::max<int>(scaleAxis(p.cY), -0x7FFF));
    }

    // Analog triggers: use the analog value, or full press if the digital button is down.
    auto trigger = [&](uint8_t analog, Button digital) -> int16_t {
        int v = (analog * 0x7FFF) / 255;
        if (p.pressed(digital)) v = 0x7FFF;
        return static_cast<int16_t>(v);
    };
    r.l2 = trigger(p.trigL, BTN_L);
    r.r2 = trigger(p.trigR, BTN_R);
    if (r.l2 > 0x6000 && layout_ == InputLayout::GameCube && table_[BTN_L] >= 0) r.joypad |= 1u << table_[BTN_L];
    if (r.r2 > 0x6000 && layout_ == InputLayout::GameCube && table_[BTN_R] >= 0) r.joypad |= 1u << table_[BTN_R];
    return r;
}

} // namespace pn
