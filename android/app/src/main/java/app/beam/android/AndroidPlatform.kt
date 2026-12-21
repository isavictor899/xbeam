package app.beam.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Size
import app.beam.core.Platform
import app.beam.core.Platform.MediaItem
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel

/**
 * Beam's device layer: MediaStore for the library and received files, SAF for the outbox,
 * SharedPreferences for settings. IDs: v:/i:/a:/d:<mediastore id>, o:<outbox id>.
 */
class AndroidPlatform(
    private val ctx: Context,
    val outbox: OutboxStore,
    private val listener: Listener,
) : Platform {

    interface Listener {
        fun onActivity(active: Boolean, count: Int, bps: Double, done: Long, total: Long, label: String)
        fun onReceived(item: MediaItem)
    }

    private val resolver = ctx.contentResolver
    val storage = StorageBrowser(ctx)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("beam_kv", Context.MODE_PRIVATE)

    private val kv = object : Platform.KeyValueStore {
        override fun get(key: String): String? = prefs.getString(key, null)
        override fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
        override fun remove(key: String) { prefs.edit().remove(key).apply() }
    }

    // ------------------------------------------------------------------ library

    private data class Col(val prefix: String, val uri: Uri, val kind: String)

    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val cols = listOf(
        Col("v", MediaStore.Video.Media.getContentUri(volume), "video"),
        Col("i", MediaStore.Images.Media.getContentUri(volume), "image"),
        Col("a", MediaStore.Audio.Media.getContentUri(volume), "audio"),
        // Downloads only returns files Beam created unless the user granted broad access: that's what we want.
        Col("d", MediaStore.Downloads.getContentUri(volume), "file"),
    )

    override fun list(kind: String): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        if (kind == "all" || kind == "outbox") out += outbox.items()
        if (kind != "outbox") {
            for (c in cols) {
                if (kind != "all" && kind != c.kind) continue
                try { out += query(c, null, null) } catch (e: Exception) { log("query ${c.kind}", e) }
            }
        }
        // a received non-media file shows up in Downloads; media kinds are de-duplicated by id prefix
        out.sortByDescending { it.addedAt }
        return out
    }

    private fun query(c: Col, selection: String?, args: Array<String>?): List<MediaItem> {
        val proj = mutableListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH,
        )
        // only ask each collection for columns it actually has
        if (c.kind == "video" || c.kind == "image") { proj += MediaStore.MediaColumns.WIDTH; proj += MediaStore.MediaColumns.HEIGHT }
        if (c.kind == "video" || c.kind == "audio") proj += MediaStore.MediaColumns.DURATION
        val sel = listOfNotNull("${MediaStore.MediaColumns.IS_PENDING}=0", selection).joinToString(" AND ") { "($it)" }
        val items = ArrayList<MediaItem>()
        resolver.query(c.uri, proj.toTypedArray(), sel, args, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val iName = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val iSize = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val iMime = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val iAdded = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val iRel = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val iW = cur.getColumnIndex(MediaStore.MediaColumns.WIDTH)
            val iH = cur.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
            val iDur = cur.getColumnIndex(MediaStore.MediaColumns.DURATION)
            while (cur.moveToNext()) {
                val name = cur.getString(iName) ?: continue
                val mime = cur.getString(iMime) ?: MediaItem.guessMime(name)
                val k = MediaItem.kindOf(mime, name)
                // Downloads also contains media Beam saved there before sorting existed; keep the true kind.
                if (c.kind == "file" && k != "file") continue
                items += MediaItem().apply {
                    id = "${c.prefix}:${cur.getLong(iId)}"
                    this.name = name
                    this.mime = mime
                    kind = if (c.kind == "file") "file" else c.kind
                    size = cur.getLong(iSize)
                    addedAt = cur.getLong(iAdded) * 1000
                    relPath = (cur.getString(iRel) ?: "").trimEnd('/')
                    width = if (iW >= 0) cur.getInt(iW) else 0
                    height = if (iH >= 0) cur.getInt(iH) else 0
                    durationMs = if (iDur >= 0) cur.getLong(iDur) else 0
                    source = "media"
                }
            }
        }
        return items
    }

    private fun uriOf(id: String): Uri {
        val prefix = id.substringBefore(':')
        if (prefix == "o") return outbox.uri(id) ?: throw IOException("Not in outbox")
        val col = cols.firstOrNull { it.prefix == prefix } ?: throw IOException("Bad id")
        return ContentUris.withAppendedId(col.uri, id.substringAfter(':').toLong())
    }

    override fun open(id: String): Platform.Source {
        if (id.startsWith("p:") || id.startsWith("a:")) {
            return try { storage.open(id) } catch (e: IllegalArgumentException) { throw IOException(e.message) }
        }
        val uri = uriOf(id)
        val pfd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("Can't open")
        val (name, mime, modified) = describe(id, uri)
        val stream = FileInputStream(pfd.fileDescriptor)
        val ch = stream.channel
        val size = pfd.statSize.takeIf { it >= 0 } ?: ch.size()
        return object : Platform.Source {
            override fun name() = name
            override fun mime() = mime
            override fun size() = size
            override fun modified() = modified
            override fun channel(): FileChannel = ch
            override fun close() {
                try { stream.close() } catch (_: IOException) {}
                try { pfd.close() } catch (_: IOException) {}
            }
        }
    }

    private fun describe(id: String, uri: Uri): Triple<String, String, Long> {
        if (id.startsWith("o:")) {
            val o = outbox.get(id)
            return Triple(o?.name ?: "file", o?.mime ?: "application/octet-stream", o?.addedAt ?: 0L)
        }
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0) ?: "file"
                return Triple(name, c.getString(1) ?: MediaItem.guessMime(name), c.getLong(2) * 1000)
            }
        }
        return Triple("file", "application/octet-stream", 0L)
    }

    private val thumbDir = java.io.File(ctx.cacheDir, "thumbs").apply { mkdirs() }

    /** Thumbnails are slow to make on a phone, so finished JPEGs are kept on disk between launches. */
    override fun thumbnail(id: String, width: Int, height: Int): ByteArray? {
        val key = "${sha1(id)}_${width}x$height.jpg"
        val cached = java.io.File(thumbDir, key)
        if (cached.isFile) return try { cached.readBytes() } catch (_: IOException) { null }
        val jpg = makeThumbnail(id, width, height) ?: return null
        try {
            cached.writeBytes(jpg)
            trimThumbCache()
        } catch (_: IOException) { }
        return jpg
    }

    private fun trimThumbCache() {
        val files = thumbDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total < 80L * 1024 * 1024) return
        for (f in files.sortedBy { it.lastModified() }) {
            total -= f.length()
            f.delete()
            if (total < 60L * 1024 * 1024) break
        }
    }

    private fun sha1(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }.take(24)

    private fun makeThumbnail(id: String, width: Int, height: Int): ByteArray? {
        var bmp: Bitmap? = null
        if (id.startsWith("p:") || id.startsWith("a:")) {
            bmp = storage.thumbnail(id, width, height) ?: return null
            return finishThumb(bmp!!, width, height)
        }
        val uri = try { uriOf(id) } catch (_: Exception) { return null }
        try {
            // ask a little bigger than needed so the centre crop stays sharp
            bmp = resolver.loadThumbnail(uri, Size(maxOf(width, height), maxOf(width, height)), null)
        } catch (_: Exception) {
            // documents and some videos: grab a frame ourselves
            try {
                MediaMetadataRetriever().apply {
                    setDataSource(ctx, uri)
                    bmp = getScaledFrameAtTime(3_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width * 2, height * 2)
                    release()
                }
            } catch (_: Exception) { }
        }
        val src = bmp ?: return null
        return finishThumb(src, width, height)
    }

    private fun finishThumb(src: Bitmap, width: Int, height: Int): ByteArray {
        val crop = centerCrop(src, width, height)
        val out = ByteArrayOutputStream()
        crop.compress(Bitmap.CompressFormat.JPEG, 80, out)
        if (crop !== src) crop.recycle()
        src.recycle()
        return out.toByteArray()
    }

    private fun centerCrop(b: Bitmap, w: Int, h: Int): Bitmap {
        val scale = maxOf(w.toFloat() / b.width, h.toFloat() / b.height)
        val sw = (w / scale).toInt().coerceIn(1, b.width)
        val sh = (h / scale).toInt().coerceIn(1, b.height)
        val x = (b.width - sw) / 2
        val y = (b.height - sh) / 2
        val cropped = Bitmap.createBitmap(b, x, y, sw, sh)
        val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
        if (scaled !== cropped && cropped !== b) cropped.recycle()
        return scaled
    }

    // ------------------------------------------------------------------ receiving

    /** Auto-sort: Movies/X Beam, Pictures/X Beam, Music/X Beam, Download/X Beam (+ the laptop's folder path). */
    private fun target(kind: String): Pair<Uri, String> = when (kind) {
        "video" -> MediaStore.Video.Media.getContentUri(volume) to Environment.DIRECTORY_MOVIES
        "image" -> MediaStore.Images.Media.getContentUri(volume) to Environment.DIRECTORY_PICTURES
        "audio" -> MediaStore.Audio.Media.getContentUri(volume) to Environment.DIRECTORY_MUSIC
        else -> MediaStore.Downloads.getContentUri(volume) to Environment.DIRECTORY_DOWNLOADS
    }

    override fun createIncoming(name: String, mime: String, relPath: String, size: Long): Platform.Incoming {
        val kind = MediaItem.kindOf(mime, name)
        val uri = try {
            insert(kind, name, mime, relPath)
        } catch (e: Exception) {
            // MediaStore rejects some exotic MIME types for media collections: fall back to Downloads
            log("insert $kind failed, using Downloads", e)
            insert("file", name, "application/octet-stream", relPath)
        }
        return incoming(uri, name)
    }

    private fun insert(kind: String, name: String, mime: String, relPath: String): Uri {
        val (collection, base) = target(kind)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$base/X Beam" + if (relPath.isEmpty()) "" else "/$relPath")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return resolver.insert(collection, values) ?: throw IOException("MediaStore refused the file")
    }

    private fun incoming(uri: Uri, name: String): Platform.Incoming {
        val pfd: ParcelFileDescriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Can't write")
        val stream = FileOutputStream(pfd.fileDescriptor)
        val ch = stream.channel
        return object : Platform.Incoming {
            override fun token() = uri.toString()
            override fun channel(): FileChannel = ch
            override fun commit(): MediaItem {
                try { ch.force(false) } catch (_: IOException) {}
                stream.close()
                pfd.close()
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                return itemFor(uri) ?: MediaItem().apply {
                    id = "d:${ContentUris.parseId(uri)}"; this.name = name; mime = MediaItem.guessMime(name)
                    kind = MediaItem.kindOf(mime, name); source = "media"; relPath = ""; addedAt = System.currentTimeMillis()
                }
            }
            override fun abort() {
                try { stream.close(); pfd.close() } catch (_: IOException) {}
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            }
        }
    }

    override fun reopenIncoming(token: String, name: String, mime: String, relPath: String, size: Long): Platform.Incoming? =
        if (token.startsWith("/")) storage.reopen(token, name)
        else try { incoming(Uri.parse(token), name) } catch (e: Exception) { null }

    // ------------------------------------------------------------------ whole storage + apps

    override fun listFolder(id: String?): Platform.Folder =
        try { storage.list(id) } catch (e: IllegalArgumentException) { throw IOException(e.message) }

    override fun walk(id: String): List<MediaItem> =
        try { storage.walk(id) } catch (e: IllegalArgumentException) { throw IOException(e.message) }

    override fun apps(): List<MediaItem> = try { storage.apps() } catch (e: Exception) { log("apps", e); emptyList() }

    override fun appIcon(pkg: String): ByteArray? = storage.iconPng(pkg)

    override fun createIncomingIn(folderId: String, name: String, mime: String, relPath: String, size: Long): Platform.Incoming =
        try { storage.createIncomingIn(folderId, name, relPath) } catch (e: IllegalArgumentException) { throw IOException(e.message) }

    /** Files tab "Send to laptop": files, whole folders (keeping structure) and apps. */
    override fun addToOutbox(ids: List<String>): Int {
        var n = 0
        for (id in ids) {
            try {
                if (id.startsWith("a:")) {
                    val parts = storage.walk(id)
                    val label = apps().firstOrNull { it.id == id }?.name ?: id.substring(2)
                    for (p in parts) {
                        val (f, name) = storage.resolve(p.id)
                        if (outbox.addFile(f, if (parts.size > 1) label else "", name)) n++
                    }
                } else {
                    for (it in storage.walk(id)) {
                        val (f, name) = storage.resolve(it.id)
                        if (outbox.addFile(f, it.relPath, name)) n++
                    }
                }
            } catch (e: Exception) { log("outbox add $id", e) }
        }
        outbox.saveNow()
        return n
    }

    private fun itemFor(uri: Uri): MediaItem? {
        val id = ContentUris.parseId(uri)
        val col = cols.firstOrNull { uri.toString().startsWith(it.uri.toString()) } ?: return null
        return try { query(col, "${MediaStore.MediaColumns._ID}=?", arrayOf(id.toString())).firstOrNull() } catch (_: Exception) { null }
    }

    // ------------------------------------------------------------------ misc

    override fun removeFromOutbox(id: String) = outbox.remove(id)

    override fun asset(path: String): ByteArray? =
        try { ctx.assets.open("web/$path").use { it.readBytes() } } catch (_: IOException) { null }

    override fun store(): Platform.KeyValueStore = kv

    override fun deviceName(): String =
        Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    override fun onClipboard(text: String) {
        main.post {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("From laptop", text))
        }
    }

    override fun onActivity(active: Boolean, count: Int, bytesPerSecond: Double, done: Long, total: Long, label: String) =
        listener.onActivity(active, count, bytesPerSecond, done, total, label)

    override fun onReceived(item: MediaItem) = listener.onReceived(item)

    override fun log(msg: String, t: Throwable?) { Log.w("XBeam", msg, t) }
}
