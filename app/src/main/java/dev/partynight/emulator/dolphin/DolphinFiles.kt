package dev.partynight.emulator.dolphin

import android.content.Context
import android.system.Os
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Everything the Dolphin (GameCube) core needs on disk, and the files players share online.
 *
 * Layout the libretro core expects (see DolphinLibretro/Boot.cpp):
 *  - `<system>/dolphin-emu/Sys`: Dolphin's data (per-game fixes, fonts, DSP ROM, shaders), shipped
 *    as `assets/dolphin/sys.zip` and unpacked on first use. Identical in every copy of the app,
 *    which matters online: per-game settings change how a game runs.
 *  - `<save>/User`: Dolphin's user folder. `Config/Dolphin.ini` is written before every boot;
 *    memory cards are "GCI folders" at `GC/<USA|EUR|JAP>/Card A` (one .gci file per save).
 *
 * Online, every console boots from a fresh session folder holding the host's memory card and the
 * same clock (games seed randomness from the clock at boot), so all games start identically.
 */
object DolphinFiles {
    private const val SYS_ASSET = "dolphin/sys.zip"
    private const val VERSION_ENTRY = "PARTYNIGHT_SYS_VERSION.txt"
    private const val BOOT_RTC_ENTRY = "rtc.txt"
    private const val BOOT_CARD_PREFIX = "card/"

    /** Limits for files received from a host: a full memory card is 16 MB at most. */
    private const val MAX_CARD_BYTES = 32L * 1024 * 1024
    private const val MAX_CARD_FILES = 512

    // ---------------------------------------------------------------------------------- Sys

    /** Unpacks Dolphin's Sys folder into [systemDir] if it's missing or from another app version. */
    fun ensureSys(context: Context, systemDir: File) {
        val sys = File(systemDir, "dolphin-emu/Sys")
        val marker = File(sys, VERSION_ENTRY)
        val wanted = context.assets.open(SYS_ASSET).use { stream ->
            ZipInputStream(stream).use { zip -> generateSequence { zip.nextEntry }.firstOrNull { it.name == VERSION_ENTRY }?.let { zip.readBytes().decodeToString() } }
        } ?: error("Dolphin data is missing from the app (assets/$SYS_ASSET)")
        if (marker.exists() && marker.readText() == wanted) return

        sys.deleteRecursively()
        sys.mkdirs()
        context.assets.open(SYS_ASSET).use { stream ->
            ZipInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory || entry.name == VERSION_ENTRY) continue
                    val out = safeChild(sys, entry.name) ?: continue
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        marker.writeText(wanted) // last, so an interrupted unpack is redone next time
    }

    // ------------------------------------------------------------------------- user folder

    /** Dolphin's region folder for a disc ID's region letter (Dolphin's "legacy" names). */
    fun regionDir(gameId: String): String = when (gameId.getOrNull(3)?.uppercaseChar()) {
        'E', 'N' -> "USA"
        'J', 'K', 'W', 'T', 'Q' -> "JAP"
        else -> "EUR"
    }

    fun cardDir(userDir: File, gameId: String) = File(userDir, "GC/${regionDir(gameId)}/Card A")

    /**
     * Writes Dolphin.ini before boot. Most settings come from core options; these two aren't core
     * options: a fixed clock for online play ([rtcSeconds], Unix time) and an empty slot B (no
     * microphone: Mario Party 6/7 mic minigames desync online, and without a mic they're skipped).
     */
    fun writeConfig(userDir: File, rtcSeconds: Long?) {
        val config = File(userDir, "Config").apply { mkdirs() }
        val ini = buildString {
            appendLine("[Core]")
            appendLine("SlotB = 255") // EXIDeviceType::None
            if (rtcSeconds != null) {
                appendLine("EnableCustomRTC = True")
                appendLine("CustomRTCValue = ${rtcSeconds.coerceIn(0, 0xFFFFFFFFL)}")
            } else {
                appendLine("EnableCustomRTC = False")
            }
            appendLine("[Analytics]")
            appendLine("Enabled = False")
            appendLine("PermissionAsked = True")
        }
        File(config, "Dolphin.ini").writeText(ini)
    }

    // ---------------------------------------------------------------------------- netplay

    /** A clean folder for one online game: everyone boots from identical files in here. */
    fun prepareNetplayFolder(context: Context, offlineSaveDir: File): File {
        val dir = File(context.filesDir, "netplay/gamecube")
        dir.deleteRecursively()
        val user = File(dir, "User").apply { mkdirs() }
        // Share the shader cache with offline play: it only affects stutter, never the game itself.
        val cache = File(offlineSaveDir, "User/Cache").apply { mkdirs() }
        runCatching { Os.symlink(cache.path, File(user, "Cache").path) }
        return dir
    }

    /** Host: the memory card for this game's region plus the shared clock, packed for joiners. */
    fun packBootFiles(cardDir: File, rtcSeconds: Long): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(BOOT_RTC_ENTRY))
            zip.write(rtcSeconds.toString().toByteArray())
            zip.closeEntry()
            cardDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { file ->
                zip.putNextEntry(ZipEntry(BOOT_CARD_PREFIX + file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /**
     * Joiner: writes the host's memory card into [cardDir] and returns the shared clock.
     * Rejects anything that isn't a plain file name or is unreasonably large.
     */
    fun unpackBootFiles(data: ByteArray, cardDir: File): Long {
        var rtc: Long? = null
        var total = 0L
        var count = 0
        cardDir.mkdirs()
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when {
                    entry.name == BOOT_RTC_ENTRY -> rtc = zip.readBytes().decodeToString().trim().toLongOrNull()
                    entry.name.startsWith(BOOT_CARD_PREFIX) -> {
                        val name = entry.name.removePrefix(BOOT_CARD_PREFIX)
                        require(isPlainFileName(name)) { "Unexpected file in the host's memory card: $name" }
                        require(++count <= MAX_CARD_FILES) { "The host's memory card has too many files" }
                        val bytes = zip.readBytes()
                        total += bytes.size
                        require(total <= MAX_CARD_BYTES) { "The host's memory card is too large" }
                        File(cardDir, name).writeBytes(bytes)
                    }
                }
            }
        }
        return rtc ?: error("The host didn't send the game clock")
    }

    /** Copies every save file from one card folder into another (overwriting same names). */
    fun copyCard(from: File, to: File) {
        to.mkdirs()
        from.listFiles()?.filter { it.isFile }?.forEach { it.copyTo(File(to, it.name), overwrite = true) }
    }

    // ---------------------------------------------------------------------------- helpers

    internal fun isPlainFileName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 255 && name != "." && name != ".." &&
            '/' !in name && '\\' !in name && name.none { it.code < 0x20 }

    private fun safeChild(root: File, relative: String): File? {
        val file = File(root, relative).canonicalFile
        return file.takeIf { it.path.startsWith(root.canonicalPath + File.separator) }
    }
}
