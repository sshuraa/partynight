package dev.partynight

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.partynight.ui.navigation.PartyNightNavHost
import dev.partynight.ui.theme.PartyNightTheme

class MainActivity : ComponentActivity() {
    private val container get() = (application as PartyNightApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PartyNightTheme {
                PartyNightNavHost(container)
            }
        }
    }

    // Gamepads: buttons arrive as key events, sticks/triggers as generic motion events.
    // Only consumed while a game is running; otherwise they navigate the UI as usual.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        container.gamepad.onKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        container.gamepad.onMotionEvent(event) || super.dispatchGenericMotionEvent(event)
}
