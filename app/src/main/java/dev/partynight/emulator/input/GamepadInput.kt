package dev.partynight.emulator.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import dev.partynight.protocol.Buttons
import dev.partynight.protocol.PadState
import dev.partynight.protocol.Platform
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Minimal Bluetooth/USB gamepad support so games are playable as soon as the bridge works.
 * Xbox, PlayStation, Switch Pro and 8BitDo pads all report standard Android keycodes and axes.
 *
 * The controls module replaces the fixed mapping with per-controller remapping and adds the touch
 * overlay; the output (a [PadState] per change) stays the same.
 *
 * Fed from MainActivity.dispatchKeyEvent / dispatchGenericMotionEvent. Events are only consumed
 * while a game is listening.
 */
class GamepadInput {
    @Volatile var listener: ((PadState) -> Unit)? = null
    @Volatile var platform: Platform = Platform.N64

    private var keys = 0          // buttons from key events
    private var hatButtons = 0    // D-pad reported as HAT axes
    private var axisButtons = 0   // buttons derived from analog (C buttons, Z, GC L/R clicks)
    private var stickX = 0f
    private var stickY = 0f
    private var rightX = 0f
    private var rightY = 0f
    private var triggerL = 0f
    private var triggerR = 0f

    fun onKeyEvent(event: KeyEvent): Boolean {
        val target = listener ?: return false
        if (!event.isFromGamepad()) return false
        val bit = mapKey(event.keyCode)
        if (bit == 0) return event.keyCode in SWALLOWED_KEYS
        when (event.action) {
            KeyEvent.ACTION_DOWN -> keys = keys or bit
            KeyEvent.ACTION_UP -> keys = keys and bit.inv()
            else -> return true
        }
        target(current())
        return true
    }

    fun onMotionEvent(event: MotionEvent): Boolean {
        val target = listener ?: return false
        if (event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK ||
            event.action != MotionEvent.ACTION_MOVE
        ) return false

        val (lx, ly) = radialDeadzone(event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y))
        val (rx, ry) = radialDeadzone(event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ))
        stickX = lx; stickY = -ly // Android +Y is down; PadState +Y is up
        rightX = rx; rightY = -ry
        triggerL = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        triggerR = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))

        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        hatButtons = (if (hatX < -0.5f) Buttons.DPAD_LEFT else 0) or (if (hatX > 0.5f) Buttons.DPAD_RIGHT else 0) or
            (if (hatY < -0.5f) Buttons.DPAD_UP else 0) or (if (hatY > 0.5f) Buttons.DPAD_DOWN else 0)

        axisButtons = when (platform) {
            // N64: right stick acts as the four C buttons; either analog trigger is Z.
            Platform.N64 -> (if (rightX > 0.5f) Buttons.C_RIGHT else 0) or (if (rightX < -0.5f) Buttons.C_LEFT else 0) or
                (if (rightY > 0.5f) Buttons.C_UP else 0) or (if (rightY < -0.5f) Buttons.C_DOWN else 0) or
                (if (triggerL > 0.5f || triggerR > 0.5f) Buttons.Z else 0)
            // GameCube: analog L/R "click" fully pressed.
            Platform.GAMECUBE -> (if (triggerL > 0.9f) Buttons.L else 0) or (if (triggerR > 0.9f) Buttons.R else 0)
        }
        target(current())
        return true
    }

    /** Clear held buttons, e.g. when the game screen closes. */
    fun reset() {
        keys = 0; hatButtons = 0; axisButtons = 0
        stickX = 0f; stickY = 0f; rightX = 0f; rightY = 0f; triggerL = 0f; triggerR = 0f
    }

    private fun current(): PadState {
        val gc = platform == Platform.GAMECUBE
        return PadState(
            buttons = keys or hatButtons or axisButtons,
            stickX = (stickX * 127).roundToInt(),
            stickY = (stickY * 127).roundToInt(),
            cStickX = if (gc) (rightX * 127).roundToInt() else 0,
            cStickY = if (gc) (rightY * 127).roundToInt() else 0,
            triggerL = if (gc) (triggerL * 255).roundToInt() else 0,
            triggerR = if (gc) (triggerR * 255).roundToInt() else 0,
        )
    }

    private fun mapKey(keyCode: Int): Int = when (platform) {
        Platform.N64 -> when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> Buttons.A
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X -> Buttons.B
            KeyEvent.KEYCODE_BUTTON_L1 -> Buttons.L
            KeyEvent.KEYCODE_BUTTON_R1 -> Buttons.R
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 -> Buttons.Z
            else -> commonKey(keyCode)
        }
        Platform.GAMECUBE -> when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> Buttons.A
            KeyEvent.KEYCODE_BUTTON_B -> Buttons.B
            KeyEvent.KEYCODE_BUTTON_X -> Buttons.X
            KeyEvent.KEYCODE_BUTTON_Y -> Buttons.Y
            KeyEvent.KEYCODE_BUTTON_R1 -> Buttons.Z
            KeyEvent.KEYCODE_BUTTON_L2 -> Buttons.L
            KeyEvent.KEYCODE_BUTTON_R2 -> Buttons.R
            else -> commonKey(keyCode)
        }
    }

    private fun commonKey(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_START -> Buttons.START
        KeyEvent.KEYCODE_DPAD_UP -> Buttons.DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Buttons.DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> Buttons.DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Buttons.DPAD_RIGHT
        else -> 0
    }

    private fun KeyEvent.isFromGamepad(): Boolean =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            (source and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD && keyCode in DPAD_KEYS)

    private fun radialDeadzone(x: Float, y: Float, deadzone: Float = 0.15f): Pair<Float, Float> {
        val magnitude = hypot(x, y)
        if (magnitude < deadzone) return 0f to 0f
        val scale = ((magnitude - deadzone) / (1f - deadzone)).coerceAtMost(1f) / magnitude
        return (x * scale).coerceIn(-1f, 1f) to (y * scale).coerceIn(-1f, 1f)
    }

    private companion object {
        val DPAD_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
        /** Pad buttons we don't map yet but shouldn't leak to the UI as "back"/"select" either. */
        val SWALLOWED_KEYS = setOf(KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR)
    }
}
