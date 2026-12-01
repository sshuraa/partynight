pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "PartyNight"

include(":app")               // Android app (Compose UI, ROM library, lobby, later: emulator host)
include(":netplay-protocol")  // Pure-Kotlin wire protocol shared by the app and the server
include(":signaling-server")  // Tiny Ktor WebSocket server: room codes + WebRTC signaling
