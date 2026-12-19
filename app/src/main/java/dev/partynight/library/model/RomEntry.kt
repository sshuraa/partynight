package dev.partynight.library.model

import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.Platform
import kotlinx.serialization.Serializable

@Serializable
enum class Region(val label: String) { USA("USA"), EUROPE("EUR"), JAPAN("JPN"), OTHER("—") }

/**
 * The games this app is tuned for. Anything else the scanner finds still shows up (and may work),
 * but these get canonical titles, cover art lookup, and per-game defaults.
 */
@Serializable
enum class KnownGame(
    val title: String,
    val platform: Platform,
    /** Exact No-Intro / Redump name used by libretro-thumbnails for box art. */
    val thumbnailName: String,
    /** Rollback needs small, fast save states: realistic on N64, not on GameCube. */
    val supportsRollback: Boolean,
    /** Mario Party 1 has the infamous stick-rotation minigames. */
    val benefitsFromSpinAssist: Boolean = false,
) {
    MARIO_PARTY_1("Mario Party", Platform.N64, "Mario Party (USA)", supportsRollback = true, benefitsFromSpinAssist = true),
    MARIO_PARTY_2("Mario Party 2", Platform.N64, "Mario Party 2 (USA)", supportsRollback = true),
    MARIO_PARTY_3("Mario Party 3", Platform.N64, "Mario Party 3 (USA)", supportsRollback = true),
    MARIO_PARTY_4("Mario Party 4", Platform.GAMECUBE, "Mario Party 4 (USA)", supportsRollback = false),
    MARIO_PARTY_5("Mario Party 5", Platform.GAMECUBE, "Mario Party 5 (USA)", supportsRollback = false),
    MARIO_PARTY_6("Mario Party 6", Platform.GAMECUBE, "Mario Party 6 (USA)", supportsRollback = false),
    MARIO_PARTY_7("Mario Party 7", Platform.GAMECUBE, "Mario Party 7 (USA)", supportsRollback = false),
}

@Serializable
enum class RomFormat(val extension: String, val platform: Platform) {
    Z64("z64", Platform.N64),   // big-endian (native)
    N64("n64", Platform.N64),   // little-endian 32-bit words
    V64("v64", Platform.N64),   // byte-swapped 16-bit
    ISO("iso", Platform.GAMECUBE),
    GCM("gcm", Platform.GAMECUBE),
    RVZ("rvz", Platform.GAMECUBE),
    WIA("wia", Platform.GAMECUBE),   // RVZ's older sibling, same container header
    CISO("ciso", Platform.GAMECUBE), // compact ISO: 32 KB block map, then plain disc data
    ;

    companion object {
        private val byExtension = entries.associateBy { it.extension }
        fun fromFileName(name: String): RomFormat? = byExtension[name.substringAfterLast('.', "").lowercase()]
    }
}

/** A ROM file found in the user's chosen folder. Persisted as JSON so the grid appears instantly on launch. */
@Serializable
data class RomEntry(
    /** content:// document URI (Storage Access Framework). Also used as the stable ID. */
    val uri: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val format: RomFormat,
    val title: String,
    val region: Region,
    val fingerprint: GameFingerprint,
    val knownGame: KnownGame? = null,
    /** User-supplied cover image found next to the ROM (content:// URI), if any. */
    val localCoverUri: String? = null,
) {
    val id: String get() = uri
    val platform: Platform get() = fingerprint.platform
}
