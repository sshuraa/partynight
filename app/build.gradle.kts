plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

import java.net.URI
import java.util.zip.ZipInputStream

val signalingUrl: String = providers.gradleProperty("partynight.signalingUrl")
    .getOrElse("ws://10.0.2.2:8080/ws")

// The TURN relay login is entered in the app (Library ⋮ → Lobby server), not built in.

android {
    namespace = "dev.partynight"
    compileSdk {
        // Compose 1.13 / Navigation 2.10 require the API 37 minor release (37.1+).
        version = release(37) { minorApiLevel = 2 }
    }

    // NDK + CMake build the libretro bridge (src/main/cpp). Android Studio installs both on sync.
    ndkVersion = "30.0.16248370"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    defaultConfig {
        applicationId = "dev.partynight"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "SIGNALING_URL", "\"$signalingUrl\"")

        // Libretro cores (Mupen64Plus-Next, Dolphin) are only practical on 64-bit ARM.
        // x86_64 is kept so the UI and lobby can be tested in the emulator.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }

        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_shared") } // required by Oboe's Prefab package
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
        prefab = true // native dependencies (Oboe) from AARs
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // Extract .so files to nativeLibraryDir so cores can be dlopen()ed by path and checked with File.exists().
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/INDEX.LIST", "/META-INF/io.netty.versions.properties")
    }
}

dependencies {
    implementation(project(":netplay-protocol"))

    // AndroidX + Compose
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    debugImplementation(libs.compose.ui.tooling)

    // Kotlin
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Cover art
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // Native audio for the emulator bridge
    implementation(libs.oboe)

    // Netplay: WebSocket signaling + WebRTC data channels
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.websockets)
    implementation(libs.stream.webrtc)

    testImplementation(libs.junit)
}

// -----------------------------------------------------------------------------------------------
// Libretro cores: ./gradlew :app:fetchLibretroCores
// Downloads the latest arm64 Android builds from the libretro buildbot into src/main/jniLibs so they
// get packaged with the app. They're GPL-licensed binaries, so they're git-ignored, not committed.
// -----------------------------------------------------------------------------------------------
tasks.register("fetchLibretroCores") {
    group = "party night"
    description = "Downloads Mupen64Plus-Next (N64) and Dolphin (GameCube) libretro cores for arm64."
    val outDir = layout.projectDirectory.dir("src/main/jniLibs/arm64-v8a").asFile
    val cores = mapOf(
        "mupen64plus_next_gles3_libretro_android.so" to "libmupen64plus_next.so",
        "dolphin_libretro_android.so" to "libdolphin.so",
    )
    doLast {
        outDir.mkdirs()
        cores.forEach { (remote, local) ->
            val url = URI("https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/$remote.zip").toURL()
            logger.lifecycle("Downloading $remote -> $local")
            var found = false
            url.openStream().use { stream ->
                ZipInputStream(stream).use { zip ->
                    generateSequence { zip.nextEntry }.filter { it.name.endsWith(".so") }.firstOrNull()?.let {
                        outDir.resolve(local).outputStream().use { out -> zip.copyTo(out) }
                        found = true
                    }
                }
            }
            check(found) { "No .so found in $remote.zip" }
        }
        logger.lifecycle("Cores saved to $outDir. Rebuild and reinstall the app.")
    }
}
