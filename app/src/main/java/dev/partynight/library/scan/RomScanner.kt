package dev.partynight.library.scan

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.partynight.library.model.RomEntry
import dev.partynight.library.model.RomFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext

sealed interface ScanEvent {
    data class Progress(val filesSeen: Int, val romsFound: Int, val currentName: String) : ScanEvent
    data class Finished(val roms: List<RomEntry>) : ScanEvent
}

/**
 * Walks a Storage Access Framework tree (the folder the user picked) and identifies ROMs.
 *
 * Uses DocumentsContract queries directly instead of DocumentFile: DocumentFile issues one
 * provider query per property per file, which is painfully slow on big folders.
 *
 * Rescans are incremental: files whose URI, size and timestamp match the previous scan are reused
 * without re-reading their headers.
 */
class RomScanner(private val resolver: ContentResolver) {

    private data class Child(val documentId: String, val name: String, val mime: String, val size: Long, val modified: Long)

    fun scan(treeUri: Uri, previous: Map<String, RomEntry>, maxDepth: Int = 4): Flow<ScanEvent> = flow {
        val romFiles = mutableListOf<Child>()
        val coverImages = HashMap<String, Uri>() // lowercase base name -> image URI
        var filesSeen = 0

        // 1) Walk the tree: collect candidate ROMs and any cover images (e.g. "Mario Party 3.png").
        val stack = ArrayDeque<Pair<String, Int>>()
        stack.addLast(DocumentsContract.getTreeDocumentId(treeUri) to 0)
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (dirId, depth) = stack.removeLast()
            for (child in listChildren(treeUri, dirId)) {
                filesSeen++
                when {
                    child.mime == Document.MIME_TYPE_DIR -> if (depth < maxDepth) stack.addLast(child.documentId to depth + 1)
                    RomFormat.fromFileName(child.name) != null -> romFiles += child
                    child.name.substringAfterLast('.').lowercase() in IMAGE_EXTENSIONS ->
                        coverImages[child.name.substringBeforeLast('.').lowercase()] =
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, child.documentId)
                }
            }
            emit(ScanEvent.Progress(filesSeen, romFiles.size, "Searching folders…"))
        }

        // 2) Identify each ROM from its header.
        val results = ArrayList<RomEntry>(romFiles.size)
        romFiles.forEachIndexed { index, file ->
            currentCoroutineContext().ensureActive()
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, file.documentId)
            val cover = coverImages[file.name.substringBeforeLast('.').lowercase()]?.toString()
            val cached = previous[uri.toString()]
            val entry = if (cached != null && cached.sizeBytes == file.size && cached.lastModified == file.modified) {
                cached.copy(localCoverUri = cover)
            } else {
                identify(uri, file, cover)
            }
            entry?.let(results::add)
            emit(ScanEvent.Progress(filesSeen, index + 1, file.name))
        }

        emit(ScanEvent.Finished(results))
    }.flowOn(Dispatchers.IO)

    private fun identify(uri: Uri, file: Child, coverUri: String?): RomEntry? {
        val format = RomFormat.fromFileName(file.name) ?: return null
        val head = try {
            resolver.openInputStream(uri)?.use { it.readUpTo(RomHeaderParser.headerBytes(format)) }
        } catch (_: Exception) {
            null // unreadable file (permission revoked, cloud placeholder, ...): skip it
        } ?: return null

        val parsed = RomHeaderParser.parse(file.name, format, head) ?: return null
        return RomEntry(
            uri = uri.toString(),
            fileName = file.name,
            sizeBytes = file.size,
            lastModified = file.modified,
            format = format,
            title = parsed.title,
            region = parsed.region,
            fingerprint = parsed.fingerprint,
            knownGame = parsed.knownGame,
            localCoverUri = coverUri,
        )
    }

    private fun listChildren(treeUri: Uri, parentId: String): List<Child> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val out = mutableListOf<Child>()
        try {
            resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    out += Child(
                        documentId = c.getString(0),
                        name = c.getString(1) ?: continue,
                        mime = c.getString(2) ?: "",
                        size = if (c.isNull(3)) 0 else c.getLong(3),
                        modified = if (c.isNull(4)) 0 else c.getLong(4),
                    )
                }
            }
        } catch (_: Exception) {
            // Some providers throw for inaccessible subfolders; just skip them.
        }
        return out
    }

    /** InputStream.readNBytes() needs API 33; this works everywhere. */
    private fun InputStream.readUpTo(n: Int): ByteArray {
        val buf = ByteArray(n)
        var total = 0
        while (total < n) {
            val read = read(buf, total, n - total)
            if (read <= 0) break
            total += read
        }
        return if (total == n) buf else buf.copyOf(total)
    }

    private companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
        val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
    }
}
