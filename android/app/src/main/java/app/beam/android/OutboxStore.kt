package app.beam.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.beam.core.Json
import app.beam.core.Platform.MediaItem
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Files the phone offers to the laptop. Nothing is copied: we keep the content URI and stream it
 * when the laptop asks. Picker URIs are persisted; share-sheet URIs live as long as the service.
 */
class OutboxStore(private val ctx: Context) {

    data class Entry(
        val id: String, val uri: Uri, val name: String, val size: Long, val mime: String,
        val relPath: String, val addedAt: Long, val persistent: Boolean,
    )

    private val prefs = ctx.getSharedPreferences("beam_outbox", Context.MODE_PRIVATE)
    private val entries = CopyOnWriteArrayList<Entry>()
    private val trees = HashMap<String, String>() // entry id -> tree uri (for persistence checks)

    init {
        try {
            val list = Json.parse(prefs.getString("items", "[]")) as? List<*> ?: emptyList<Any>()
            val granted = ctx.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
            for (o in list) {
                val m = o as? Map<*, *> ?: continue
                val uri = Uri.parse(m["uri"] as? String ?: continue)
                val tree = m["tree"] as? String
                // keep only entries we still have permission for (plain files: still exist)
                val isFile = uri.scheme == "file"
                if (isFile && !java.io.File(uri.path ?: "").exists()) continue
                if (!isFile && uri.toString() !in granted && (tree == null || tree !in granted)) continue
                val id = m["id"] as? String ?: continue
                if (tree != null) trees[id] = tree
                entries += Entry(
                    id, uri, m["name"] as? String ?: "file", (m["size"] as? Number)?.toLong() ?: 0,
                    m["mime"] as? String ?: "application/octet-stream", m["relPath"] as? String ?: "",
                    (m["addedAt"] as? Number)?.toLong() ?: 0, true,
                )
            }
        } catch (_: Exception) { }
    }

    private fun save() {
        val list = entries.filter { it.persistent }.map {
            Json.obj("id", it.id, "uri", it.uri.toString(), "name", it.name, "size", it.size, "mime", it.mime,
                "relPath", it.relPath, "addedAt", it.addedAt, "tree", trees[it.id])
        }
        prefs.edit().putString("items", Json.write(list)).apply()
    }

    fun items(): List<MediaItem> = entries.map { e ->
        MediaItem().apply {
            id = e.id; name = e.name; size = e.size; mime = e.mime; kind = MediaItem.kindOf(e.mime, e.name)
            relPath = e.relPath; addedAt = e.addedAt; source = "outbox"
        }
    }

    fun get(id: String) = entries.firstOrNull { it.id == id }
    fun uri(id: String) = get(id)?.uri
    fun count() = entries.size

    fun remove(id: String): Boolean {
        val e = get(id) ?: return false
        entries.remove(e)
        trees.remove(id)
        save()
        return true
    }

    /** From the system file picker (ACTION_OPEN_DOCUMENT). */
    fun addPicked(uris: List<Uri>): Int {
        var n = 0
        for (u in uris) {
            try {
                ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) { }
            if (add(u, "", persistent = true) != null) n++
        }
        save()
        return n
    }

    /** From "Share → Beam". The grant lasts while Beam's service runs. */
    fun addShared(uris: List<Uri>): Int {
        var n = 0
        for (u in uris) {
            val persist = try {
                ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); true
            } catch (_: Exception) { false }
            if (add(u, "", persist) != null) n++
        }
        save()
        return n
    }

    /** A whole folder (ACTION_OPEN_DOCUMENT_TREE), keeping its structure for the laptop. */
    fun addTree(tree: Uri): Int {
        try {
            ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) { }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = queryName(DocumentsContract.buildDocumentUriUsingTree(tree, rootId)) ?: "Folder"
        var n = 0
        fun walk(docId: String, path: String, depth: Int) {
            if (depth > 8 || n > 2000) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            ctx.contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            ), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, "$path/$name", depth + 1)
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val e = Entry(newId(), uri, name, c.getLong(3), mime.ifEmpty { MediaItem.guessMime(name) },
                            path, System.currentTimeMillis(), true)
                        entries += e
                        trees[e.id] = tree.toString()
                        n++
                    }
                }
            }
        }
        walk(rootId, rootName, 0)
        save()
        return n
    }

    /** A plain file browsed in the Files tab (or an app's APK). */
    fun addFile(file: java.io.File, relPath: String, displayName: String = file.name): Boolean {
        val uri = Uri.fromFile(file)
        if (entries.any { it.uri == uri } || !file.isFile) return false
        entries += Entry(newId(), uri, displayName, file.length(), MediaItem.guessMime(displayName), relPath, System.currentTimeMillis(), true)
        return true
    }

    fun saveNow() = save()

    private fun add(uri: Uri, relPath: String, persistent: Boolean): Entry? {
        if (entries.any { it.uri == uri }) return null
        var name = "file"
        var size = -1L
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: name
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            if (size < 0) size = ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0
        } catch (_: Exception) {
            return null
        }
        val mime = ctx.contentResolver.getType(uri) ?: MediaItem.guessMime(name)
        val e = Entry(newId(), uri, name, size, mime, relPath, System.currentTimeMillis(), persistent)
        entries += e
        return e
    }

    private fun queryName(uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun newId() = "o:" + UUID.randomUUID().toString().replace("-", "").take(16)
}
