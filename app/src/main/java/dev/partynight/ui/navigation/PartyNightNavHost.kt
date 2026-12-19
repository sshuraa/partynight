package dev.partynight.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.partynight.AppContainer
import dev.partynight.emulator.ui.EmulatorScreen
import dev.partynight.emulator.ui.EmulatorViewModel
import dev.partynight.emulator.ui.TEST_CORE_ROM_ID
import dev.partynight.library.ui.LibraryScreen
import dev.partynight.library.ui.LibraryViewModel
import dev.partynight.netplay.ui.LobbyScreen
import dev.partynight.netplay.ui.LobbyViewModel
import dev.partynight.settings.ui.SettingsScreen
import dev.partynight.settings.ui.SettingsViewModel
import kotlinx.serialization.Serializable

@Serializable
data object LibraryRoute

@Serializable
data object SettingsRoute

/** hostRomId != null -> host a room for that ROM; null -> join form. */
@Serializable
data class LobbyRoute(val hostRomId: String? = null)

/** netplaySlot == 0 -> local play; 1..4 -> online as that controller port. */
@Serializable
data class EmulatorRoute(val romId: String, val netplaySlot: Int = 0)

@Composable
fun PartyNightNavHost(container: AppContainer) {
    val nav = rememberNavController()

    NavHost(navController = nav, startDestination = LibraryRoute) {
        composable<LibraryRoute> {
            val vm = viewModel { LibraryViewModel(container.library, container.settings) }
            LibraryScreen(
                viewModel = vm,
                onPlaySolo = { rom -> nav.navigate(EmulatorRoute(rom.id)) },
                onHost = { rom -> nav.navigate(LobbyRoute(hostRomId = rom.id)) },
                onJoin = { nav.navigate(LobbyRoute()) },
                onOpenSettings = { nav.navigate(SettingsRoute) },
            )
        }

        composable<SettingsRoute> {
            val vm = viewModel { SettingsViewModel(container.library, container.settings, container::testRelay) }
            SettingsScreen(
                viewModel = vm,
                onBack = { nav.popBackStack() },
                onSelfTest = { nav.navigate(EmulatorRoute(TEST_CORE_ROM_ID)) },
            )
        }

        composable<LobbyRoute> { entry ->
            val route = entry.toRoute<LobbyRoute>()
            val vm = viewModel {
                LobbyViewModel(container.lobby, container.library, container.settings, route.hostRomId)
            }
            LobbyScreen(
                viewModel = vm,
                onGameStarted = { rom, slot ->
                    nav.navigate(EmulatorRoute(rom.id, netplaySlot = slot)) {
                        popUpTo<LibraryRoute>() // Back from the game returns to the library, not the lobby
                    }
                },
                onExit = { nav.popBackStack() },
            )
        }

        composable<EmulatorRoute> { entry ->
            val route = entry.toRoute<EmulatorRoute>()
            val context = LocalContext.current.applicationContext
            val vm = viewModel {
                EmulatorViewModel(
                    appContext = context,
                    library = container.library,
                    gamepad = container.gamepad,
                    backgroundScope = container.appScope,
                    romId = route.romId,
                    localPort = 0,
                    netplay = if (route.netplaySlot > 0) container.lobby.currentGame else null,
                    netplayMissing = route.netplaySlot > 0 && container.lobby.currentGame == null,
                    chat = if (route.netplaySlot > 0) container.lobby.chat else null,
                    onSendChat = if (route.netplaySlot > 0) container.lobby::sendChat else null,
                    emulatorSettings = container.settings.emulator,
                )
            }
            EmulatorScreen(
                viewModel = vm,
                netplaySlot = route.netplaySlot,
                onQuit = {
                    if (route.netplaySlot != 0) container.lobby.leave()
                    nav.popBackStack()
                },
            )
        }
    }
}
