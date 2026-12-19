package dev.partynight.library.scan

import dev.partynight.library.model.KnownGame
import dev.partynight.library.model.Region
import dev.partynight.library.model.RomFormat
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.Platform
import java.nio.charset.Charset

/**
 * Identifies a game from the first few hundred bytes of the file. Pure Kotlin (no Android types)
 * so it can be unit-tested on the JVM.
 *
 * N64 header (big-endian): 0x00 magic 80 37 12 40 · 0x10 CRC1 · 0x14 CRC2 · 0x20 name[20]
 *   · 0x3B game code[4] (e.g. "NMWE") · 0x3F version.
 * GameCube disc header: 0x00 game ID[6] · 0x06 disc no. · 0x07 version · 0x1C magic C2 33 9F 3D
 *   · 0x20 title (NUL-terminated).
 * RVZ/WIA: "RVZ\x01"/"WIA\x01" magic, then a 0x48-byte header-1; header-2 starts with four u32s
 *   followed by an uncompressed copy of the disc header, i.e. the disc header sits at 0x58.
 */
object RomHeaderParser {
    /** Bytes the scanner should read from the start of each file. */
    const val HEADER_BYTES = 0x200

    /** CISO files start with a 32 KB block map; the disc itself (and its header) follows. */
    private const val CISO_DATA_OFFSET = 0x8000

    /** How much of a file [parse] needs to see. */
    fun headerBytes(format: RomFormat): Int = when (format) {
        RomFormat.CISO -> CISO_DATA_OFFSET + HEADER_BYTES
        else -> HEADER_BYTES
    }

    data class Parsed(
        val title: String,
        val region: Region,
        val fingerprint: GameFingerprint,
        val knownGame: KnownGame?,
    )

    private val shiftJis: Charset = Charset.forName("Shift_JIS")
    private const val GC_MAGIC = 0xC2339F3D.toInt()
    private const val WIA_DISC_HEADER_OFFSET = 0x58

    fun parse(fileName: String, format: RomFormat, head: ByteArray): Parsed? = when (format.platform) {
        Platform.N64 -> parseN64(fileName, head)
        Platform.GAMECUBE -> parseGameCube(fileName, format, head)
    }

    // ------------------------------------------------------------------------------------- N64

    private fun parseN64(fileName: String, raw: ByteArray): Parsed? {
        if (raw.size < 0x40) return null
        // Detect byte order from the magic, regardless of the file extension (people rename files).
        val h = when (raw.u32(0)) {
            0x80371240.toInt() -> raw.copyOf(0x40)
            0x37804012 -> raw.copyOf(0x40).also { swap16(it) }
            0x40123780 -> raw.copyOf(0x40).also { swap32(it) }
            else -> return null
        }

        val internalName = String(h, 0x20, 20, shiftJis).trimEnd('\u0000', ' ').trim()
        val gameCode = String(h, 0x3B, 4, Charsets.US_ASCII)
        val version = h[0x3F].toInt() and 0xFF
        val crc = "%08X%08X".format(h.u32(0x10), h.u32(0x14))

        val known = identifyN64(internalName) ?: identifyByFileName(fileName, Platform.N64)
        val title = known?.title ?: prettify(internalName).ifEmpty { fileName.substringBeforeLast('.') }

        return Parsed(
            title = title,
            region = regionFromCode(gameCode.getOrNull(3)),
            fingerprint = GameFingerprint(Platform.N64, gameCode.filter { it.isLetterOrDigit() }, version, crc, title),
            knownGame = known,
        )
    }

    private fun identifyN64(internalName: String): KnownGame? =
        when (internalName.uppercase().filter { it.isLetterOrDigit() }) {
            "MARIOPARTY" -> KnownGame.MARIO_PARTY_1
            "MARIOPARTY2" -> KnownGame.MARIO_PARTY_2
            "MARIOPARTY3" -> KnownGame.MARIO_PARTY_3
            else -> null
        }

    // -------------------------------------------------------------------------------- GameCube

    private fun parseGameCube(fileName: String, format: RomFormat, raw: ByteArray): Parsed? {
        val base = when (format) {
            RomFormat.CISO -> {
                val magic = raw.copyOfRange(0, 4.coerceAtMost(raw.size))
                if (!magic.contentEquals("CISO".toByteArray(Charsets.US_ASCII))) return null
                CISO_DATA_OFFSET
            }
            RomFormat.RVZ, RomFormat.WIA -> {
                val magic = raw.copyOfRange(0, 4.coerceAtMost(raw.size))
                val isWia = magic.contentEquals(byteArrayOf('R'.code.toByte(), 'V'.code.toByte(), 'Z'.code.toByte(), 1)) ||
                    magic.contentEquals(byteArrayOf('W'.code.toByte(), 'I'.code.toByte(), 'A'.code.toByte(), 1))
                if (!isWia) return null
                WIA_DISC_HEADER_OFFSET
            }
            else -> 0
        }
        if (raw.size < base + 0x80) return null
        if (raw.u32(base + 0x1C) != GC_MAGIC) return null // not a GameCube disc (e.g. a Wii or PC ISO)

        val gameId = String(raw, base, 6, Charsets.US_ASCII)
        if (!gameId.all { it.isLetterOrDigit() }) return null
        val discNumber = raw[base + 6].toInt() and 0xFF
        val version = raw[base + 7].toInt() and 0xFF

        val titleEnd = (base + 0x20 until raw.size).firstOrNull { raw[it] == 0.toByte() } ?: raw.size
        val charset = if (gameId[3] == 'J') shiftJis else Charsets.ISO_8859_1
        val headerTitle = String(raw, base + 0x20, titleEnd - (base + 0x20), charset).trim()

        val known = identifyGameCube(gameId) ?: identifyByFileName(fileName, Platform.GAMECUBE)
        val title = known?.title ?: headerTitle.ifEmpty { fileName.substringBeforeLast('.') }

        return Parsed(
            title = title,
            region = regionFromCode(gameId[3]),
            fingerprint = GameFingerprint(Platform.GAMECUBE, gameId, version, "disc$discNumber", title),
            knownGame = known,
        )
    }

    private fun identifyGameCube(gameId: String): KnownGame? = when (gameId.take(3)) {
        "GMP" -> KnownGame.MARIO_PARTY_4
        "GP5" -> KnownGame.MARIO_PARTY_5
        "GP6" -> KnownGame.MARIO_PARTY_6
        "GP7" -> KnownGame.MARIO_PARTY_7
        else -> null
    }

    // ---------------------------------------------------------------------------------- helpers

    /** Fallback for hacks/translations with altered headers: "Mario Party 3 (USA).z64". */
    private fun identifyByFileName(fileName: String, platform: Platform): KnownGame? {
        val normalized = fileName.lowercase().replace(Regex("[^a-z0-9]"), "")
        if (!normalized.startsWith("marioparty")) return null
        val number = normalized.removePrefix("marioparty").takeWhile { it.isDigit() }.toIntOrNull() ?: 1
        return KnownGame.entries.firstOrNull { it.platform == platform && it.ordinal + 1 == number }
    }

    private fun regionFromCode(c: Char?): Region = when (c) {
        'E' -> Region.USA
        'P', 'D', 'F', 'S', 'I', 'U', 'X', 'Y' -> Region.EUROPE
        'J' -> Region.JAPAN
        else -> Region.OTHER
    }

    /** "SUPER MARIO 64" -> "Super Mario 64" */
    private fun prettify(name: String): String =
        name.split(' ').filter { it.isNotBlank() }.joinToString(" ") { word ->
            if (word.any { it.isDigit() }) word else word.lowercase().replaceFirstChar { it.uppercase() }
        }

    private fun ByteArray.u32(offset: Int): Int =
        ((this[offset].toInt() and 0xFF) shl 24) or ((this[offset + 1].toInt() and 0xFF) shl 16) or
            ((this[offset + 2].toInt() and 0xFF) shl 8) or (this[offset + 3].toInt() and 0xFF)

    private fun swap16(b: ByteArray) {
        for (i in 0 until b.size - 1 step 2) { val t = b[i]; b[i] = b[i + 1]; b[i + 1] = t }
    }

    private fun swap32(b: ByteArray) {
        for (i in 0 until b.size - 3 step 4) {
            var t = b[i]; b[i] = b[i + 3]; b[i + 3] = t
            t = b[i + 1]; b[i + 1] = b[i + 2]; b[i + 2] = t
        }
    }
}
