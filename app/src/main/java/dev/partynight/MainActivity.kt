package dev.partynight

import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.partynight.ui.navigation.PartyNightNavHost
import dev.partynight.ui.theme.PartyNightTheme
import dev.partynight.ui.theme.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    private val container get() = (application as PartyNightApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // One tiny preferences read, so the first frame is already in the chosen theme (no flash).
        val initialMode = runBlocking { runCatching { container.settings.themeMode.first() }.getOrDefault(ThemeMode.SYSTEM) }
        setContent {
            val mode by container.settings.themeMode.collectAsStateWithLifecycle(initialMode)
            val dark = mode.isDark()
            // Status/navigation bar icons follow the app's theme, not just the phone's.
            DisposableEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose {}
            }
            PartyNightTheme(darkTheme = dark) {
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
