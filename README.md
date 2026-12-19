# Party Night

Play your own N64 and GameCube party-game dumps online with friends. Android, Kotlin, Jetpack Compose,
libretro cores, WebRTC netplay with room codes.

## Status

| Module | State |
|---|---|
| ROM library (folder picker, N64/GC/RVZ detection, cover grid) | built |
| Lobby: room codes, slots P1–P4, ping, netcode settings | built |
| Signaling server | built |
| Emulator bridge: libretro host, GLES3 and Vulkan video, Oboe audio, save RAM/states, basic gamepad | built |
| Emulator settings: video backend, resolution, shaders, performance overlay | built |
| Netplay engine: lockstep input sync, save sync, desync detection + automatic resync | built |
| Internet play: built-in online lobby (no server), free relay, direct/relayed indicator | built |
| GameCube: Dolphin core, ISO/GCM/RVZ/WIA/CISO, online play with synced memory cards | built |

## Requirements

* Android Studio with AGP 9.5 support, or the Gradle wrapper in this repo with JDK 17+
* Android SDK platform 37

**Terminal only, no Android Studio (Windows):** one script installs the command-line SDK, accepts the
licenses, installs the packages above, sets `ANDROID_HOME`/`JAVA_HOME` and writes `local.properties`:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\setup-android-sdk.ps1
```

Tip: keep the project outside OneDrive (e.g. `C:\dev\mario`). OneDrive syncing build folders causes
"file in use" errors, and the C++ build's long paths can hit Windows' 260-character limit.

## Emulator cores

The N64 and GameCube cores are GPL-licensed libretro builds, downloaded rather than committed:

```bash
./gradlew :app:fetchLibretroCores     # Mupen64Plus-Next + Dolphin, arm64, into app/src/main/jniLibs
```

Dolphin's data files (per-game fixes, fonts, shaders) are a small GameCube-only subset of Dolphin's
`Sys` folder, committed as `app/src/main/assets/dolphin/sys.zip` and unpacked on first launch.

They're arm64-only, so play on a real phone. The Android emulator (x86_64) can still run the UI, lobby and
the built-in **emulator self-test** (Library ⋮ → *Run emulator self-test*): moving squares per controller,
a tone on A, and quick save/load from the tap menu.

## Playing over the internet

Nothing to host: by default the **hosting phone runs the room** and the connection handshake travels
encrypted through free public MQTT brokers (Library ⋮ → *Lobby server* → *Built-in online lobby*).
Friends install the same APK, add their own copy of the game, and enter your room code.

Each player in the lobby shows **Direct** (phones talk straight to each other) or **Relayed**.

## Run it (local server, optional)

Only needed for *Lobby server → My own server*.

1. **Start the signaling server** (on your PC):
   ```bash
   ./gradlew :signaling-server:run
   ```
   It listens on `:8080`. Health check: `http://localhost:8080/health`.

2. **Point the app at it** in the app: Library ⋮ → *Lobby server…*
   * Real phones on the same Wi-Fi → your PC's IP from `ipconfig`, e.g. `192.168.0.10`
     (the app fills in `ws://…:8080/ws`). Allow Java through Windows Firewall when asked.
   * Over the internet → deploy the server and enter its domain (`wss://` is assumed)
   * The built-in default (`ws://10.0.2.2:8080/ws`, set in `gradle.properties`) only works
     inside the Android Studio emulator.

3. **Run the app** (`./gradlew :app:installDebug` or ▶ in Android Studio). Pick your ROM folder,
   tap a game → *Host online game*. On a second device or emulator → *Join game* → enter the code.

## Deploying the server for real internet play

```bash
./gradlew :signaling-server:installDist
PORT=8080 signaling-server/build/install/signaling-server/bin/signaling-server
```

Put it behind TLS (Caddy or nginx) for `wss://`. For friends on **mobile data**, also run a TURN server
(coturn) and set:

```bash
TURN_URLS="turn:turn.example.com:3478?transport=udp,turn:turn.example.com:3478?transport=tcp"
TURN_SECRET="same value as coturn's static-auth-secret"
```

## Tests

```bash
./gradlew :netplay-protocol:test :signaling-server:test :app:testDebugUnitTest
./app/src/test/native/run.sh      # libretro host vs. the test core (Linux/macOS/WSL, needs cc/c++)
```

## Debugging the emulator

`adb logcat -s PartyNightNative` shows core loading, the GL renderer, audio rates, the input labels a core
reports, and the core's own log lines.

## Legal

The app ships no games and no BIOS files. Use only games you own and dumped yourself.
The libretro cores this project will bundle are GPL-licensed.
The app's fonts, Lilita One and Nunito, are under the SIL Open Font License (texts in `app/src/main/assets/licenses`).
