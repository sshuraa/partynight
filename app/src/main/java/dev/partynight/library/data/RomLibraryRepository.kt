package dev.partynight.library.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.partynight.library.model.RomEntry
import dev.partynight.library.scan.RomScanner
import dev.partynight.library.scan.ScanEvent
import dev.partynight.protocol.GameFingerprint
import dev.partynight.settings.UserSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

sealed interface ScanState {
    data object Idle : ScanState
    data class Scanning(val filesSeen: Int, val romsFound: Int, val current: String) : ScanState
    data class Failed(val message: String) : ScanState
}

/**
 * Single source of truth for the game library. Survives screen changes (app-scoped) and caches
 * results to disk so the grid shows instantly on the next launch while a rescan runs.
 */
class RomLibraryRepository(
    context: Context,
    private val scanner: RomScanner,
    private val settings: UserSettingsStore,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val cacheFile = File(appContext.filesDir, "library.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(RomEntry.serializer())

    private val _roms = MutableStateFlow<List<RomEntry>>(emptyList())
    val roms: StateFlow<List<RomEntry>> = _roms.asStateFlow()

    private val _scanState = MutableStateFlow<ScanState>(ScanState.Idle)
    val scanState: StateFlow<ScanState> = _scanState.asStateFlow()

    private var scanJob: Job? = null

    init {
        scope.launch {
            _roms.value = loadCache()
            if (hasUsableFolder()) rescan()
        }
    }

    /** Called with the URI returned by the system folder picker. */
    fun setFolder(treeUri: Uri) {
        // Keep read access across reboots; otherwise the URI dies with the process.
        appContext.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        scope.launch {
            settings.setRomFolder(treeUri.toString())
            _roms.value = emptyList()
            rescan()
        }
    }

    fun rescan() {
        scanJob?.cancel()
        scanJob = scope.launch {
            val folder = settings.romFolderUri.first()?.let(Uri::parse)
            if (folder == null || !hasPermission(folder)) {
                _scanState.value = ScanState.Failed("Choose your ROM folder to get started")
                return@launch
            }
            _scanState.value = ScanState.Scanning(0, 0, "Starting…")
            try {
                val previous = _roms.value.associateBy { it.uri }
                scanner.scan(folder, previous).collect { event ->
                    when (event) {
                        is ScanEvent.Progress ->
                            _scanState.value = ScanState.Scanning(event.filesSeen, event.romsFound, event.currentName)
                        is ScanEvent.Finished -> {
                            val sorted = event.roms.sortedWith(LIBRARY_ORDER)
                            _roms.value = sorted
                            saveCache(sorted)
                            _scanState.value = ScanState.Idle
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _scanState.value = ScanState.Failed("Scan failed: ${e.message}")
            }
        }
    }

    fun findById(id: String): RomEntry? = _roms.value.firstOrNull { it.id == id }

    /** Used when joining a room: do we own the exact same dump the host is running? */
    fun findByFingerprint(fingerprint: GameFingerprint): RomEntry? =
        _roms.value.firstOrNull { it.fingerprint.matches(fingerprint) }

    suspend fun hasUsableFolder(): Boolean =
        settings.romFolderUri.first()?.let { hasPermission(Uri.parse(it)) } == true

    private fun hasPermission(uri: Uri): Boolean =
        appContext.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private suspend fun loadCache(): List<RomEntry> = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(listSerializer, cacheFile.readText()) }.getOrDefault(emptyList())
    }

    private suspend fun saveCache(list: List<RomEntry>) = withContext(Dispatchers.IO) {
        runCatching {
            val tmp = File(cacheFile.parentFile, "library.json.tmp")
            tmp.writeText(json.encodeToString(listSerializer, list))
            tmp.renameTo(cacheFile)
        }
    }

    private companion object {
        /** Mario Party 1–7 first, in series order, then everything else alphabetically. */
        val LIBRARY_ORDER = compareBy<RomEntry>({ it.knownGame?.ordinal ?: Int.MAX_VALUE }, { it.title.lowercase() })
    }
}
