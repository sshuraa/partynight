package dev.partynight.library.cover

import android.net.Uri
import dev.partynight.library.model.RomEntry
import dev.partynight.protocol.Platform

/**
 * Where to get a cover for a ROM, in priority order:
 *  1. An image the user put next to the ROM with the same base name ("Mario Party 5.png"),
 *     or in any subfolder of the ROM folder (e.g. a "covers" folder).
 *  2. The libretro-thumbnails project (the same box-art source RetroArch uses), keyed by the
 *     No-Intro/Redump name. Known games use their canonical name; for other ROMs we try the file
 *     name, which works when files follow No-Intro naming.
 *  3. Null: the UI draws a generated placeholder tile.
 */
object CoverArt {
    private const val BASE = "https://raw.githubusercontent.com/libretro-thumbnails"

    fun candidateUrl(rom: RomEntry): String? {
        rom.localCoverUri?.let { return it }
        val name = rom.knownGame?.thumbnailName ?: rom.fileName.substringBeforeLast('.')
        val system = when (rom.platform) {
            Platform.N64 -> "Nintendo_-_Nintendo_64"
            Platform.GAMECUBE -> "Nintendo_-_GameCube"
        }
        // libretro-thumbnails replaces these characters with '_' in file names.
        val safeName = name.replace(Regex("""[&*/:`<>?\\|"]"""), "_")
        return "$BASE/$system/master/Named_Boxarts/${Uri.encode(safeName)}.png"
    }
}
