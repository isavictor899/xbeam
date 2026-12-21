package app.beam.android

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.util.Base64
import android.util.Size
import app.beam.core.Json
import app.beam.core.Platform
import app.beam.core.Platform.MediaItem
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * Whole-storage browsing ("p:<path>" ids), installed apps ("a:<package>", split parts "a:<package>#<n>"),
 * and receiving uploads straight into any folder. Needs "All files access" on Android 11+.
 */
class StorageBrowser(private val ctx: Context) {

    private val pm = ctx.packageManager

    // ------------------------------------------------------------------ permission + roots

    fun allowed(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun requireAllowed() {
        if (!allowed()) throw SecurityException("all-files")
    }

    private val primary: File get() = Environment.getExternalStorageDirectory()

    /** (label, directory) for internal storage and any SD card / USB drive. */
    fun roots(): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        out += "Internal storage" to primary
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sm = ctx.getSystemService(StorageManager::class.java)
                for (v in sm.storageVolumes) {
                    val d = v.directory ?: continue
                    if (v.isPrimary || d.absolutePath == primary.absolutePath) continue
                    out += (v.getDescription(ctx) ?: "SD card") to d
                }
            } else {
                // Android 10: derive volume roots from the app-specific dirs (…/Android/data/<pkg>/files)
                for (f in ctx.getExternalFilesDirs(null).filterNotNull()) {
                    val r = File(f.absolutePath.substringBefore("/Android/data"))
                    if (r.absolutePath != primary.absolutePath) out += "SD card" to r
                }
            }
        } catch (_: Exception) { }
        return out
    }

    private fun canonicalRoots() = roots().map { it.second.canonicalFile }

    fun idOf(f: File) = "p:" + Base64.encodeToString(f.absolutePath.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    /** Decodes a p: id and refuses anything outside the phone's storage volumes. */
    fun fileOf(id: String): File {
        require(id.startsWith("p:")) { "bad id" }
        val path = String(Base64.decode(id.substring(2), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
        val f = File(path).canonicalFile
        val ok = canonicalRoots().any { r -> f.path == r.path || f.path.startsWith(r.path + File.separator) }
        require(ok) { "outside storage" }
        return f
    }

    private fun rootFor(f: File): Pair<String, File> {
        val c = f.canonicalFile
        return roots().firstOrNull { (_, r) -> val rp = r.canonicalPath; c.path == rp || c.path.startsWith(rp + File.separator) } ?: roots().first()
    }

    // ------------------------------------------------------------------ listing

    fun list(id: String?): Platform.Folder {
        requireAllowed()
        val dir = if (id.isNullOrEmpty()) primary else fileOf(id)
        if (!dir.isDirectory) throw IOException("Folder not found")
        val (rootName, rootDir) = rootFor(dir)
        val atRoot = dir.canonicalPath == rootDir.canonicalPath
        val f = Platform.Folder()
        f.id = if (id.isNullOrEmpty()) "" else idOf(dir)
        f.name = if (atRoot) rootName else dir.name
        f.parentId = when {
            id.isNullOrEmpty() -> null
            atRoot -> ""
            dir.parentFile?.canonicalPath == primary.canonicalPath -> ""
            else -> idOf(dir.parentFile!!)
        }
        f.crumbs += Json.obj("id", if (rootDir.canonicalPath == primary.canonicalPath) "" else idOf(rootDir), "name", rootName)
        if (!atRoot) {
            val chain = ArrayList<File>()
            var x: File? = dir
            while (x != null && x.canonicalPath != rootDir.canonicalPath) { chain.add(0, x); x = x.parentFile }
            for (c in chain) f.crumbs += Json.obj("id", idOf(c), "name", c.name)
        }
        if (id.isNullOrEmpty()) {
            for ((label, icon, rel) in SHORTCUTS) {
                val d = File(primary, rel)
                if (d.isDirectory) f.shortcuts += Json.obj("id", idOf(d), "name", label, "icon", icon)
            }
            for ((label, d) in roots().drop(1)) f.shortcuts += Json.obj("id", idOf(d), "name", label, "icon", "sd")
        }
        try {
            val st = StatFs(rootDir.path)
            f.free = st.availableBytes
            f.total = st.totalBytes
        } catch (_: Exception) { }
        val kids = dir.listFiles() ?: emptyArray()
        kids.filter { !it.name.startsWith(".") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .forEach { k -> f.entries += itemFor(k) }
        return f
    }

    fun itemFor(k: File): MediaItem = MediaItem().apply {
        id = idOf(k)
        name = k.name
        addedAt = k.lastModified()
        source = "storage"
        relPath = ""
        if (k.isDirectory) {
            dir = true
            kind = "folder"
            mime = "inode/directory"
            count = k.list()?.count { !it.startsWith(".") } ?: 0
        } else {
            mime = MediaItem.guessMime(k.name)
            kind = MediaItem.kindOf(mime, name)
            size = k.length()
        }
    }

    /** Files under a folder (relPath includes the folder's own name), a single file, or an app's APK parts. */
    fun walk(id: String): List<MediaItem> {
        if (id.startsWith("a:")) return appParts(id.substring(2))
        requireAllowed()
        val base = fileOf(id)
        if (base.isFile) return listOf(itemFor(base))
        if (!base.isDirectory) throw IOException("Not found")
        val out = ArrayList<MediaItem>()
        val parent = base.parentFile ?: base
        fun go(d: File, depth: Int) {
            if (depth > 24 || out.size > 50_000) return
            for (k in d.listFiles() ?: return) {
                if (k.isDirectory) go(k, depth + 1)
                else out += itemFor(k).apply { relPath = k.parentFile!!.relativeTo(parent).path }
            }
        }
        go(base, 0)
        return out
    }

    fun open(id: String): Platform.Source {
        val (file, name) = when {
            id.startsWith("a:") -> appFile(id.substring(2))
            else -> { requireAllowed(); fileOf(id).let { it to it.name } }
        }
        if (!file.isFile) throw IOException("Not a file")
        val stream = FileInputStream(file)
        val ch = stream.channel
        val size = file.length()
        val modified = file.lastModified()
        val mime = MediaItem.guessMime(name)
        return object : Platform.Source {
            override fun name() = name
            override fun mime() = mime
            override fun size() = size
            override fun modified() = modified
            override fun channel(): FileChannel = ch
            override fun close() { try { stream.close() } catch (_: IOException) {} }
        }
    }

    fun thumbnail(id: String, w: Int, h: Int): Bitmap? {
        if (id.startsWith("a:")) return iconBitmap(id.substring(2).substringBefore('#'), maxOf(w, h))
        return try {
            val f = fileOf(id)
            val kind = MediaItem.kindOf(MediaItem.guessMime(f.name), f.name)
            val size = Size(maxOf(w, h), maxOf(w, h))
            when (kind) {
                "image" -> ThumbnailUtils.createImageThumbnail(f, size, null)
                "video" -> ThumbnailUtils.createVideoThumbnail(f, size, null)
                "audio" -> ThumbnailUtils.createAudioThumbnail(f, size, null)
                else -> null
            }
        } catch (_: Exception) { null }
    }

    // ------------------------------------------------------------------ apps

    private fun label(ai: ApplicationInfo) = try { pm.getApplicationLabel(ai).toString() } catch (_: Exception) { ai.packageName }

    @Suppress("DEPRECATION")
    fun apps(): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        for (ai in pm.getInstalledApplications(0)) {
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            if (system && !updated) continue // stock system apps can't be reinstalled from an APK anyway
            if (ai.packageName == ctx.packageName) continue
            val files = listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList())
            val pi = try { pm.getPackageInfo(ai.packageName, 0) } catch (_: Exception) { null }
            out += MediaItem().apply {
                id = "a:${ai.packageName}"
                pkg = ai.packageName
                name = label(ai)
                version = pi?.versionName ?: ""
                kind = "app"
                mime = "application/vnd.android.package-archive"
                source = "app"
                relPath = ""
                size = files.sumOf { File(it).length() }
                count = files.size
                addedAt = pi?.lastUpdateTime ?: 0
            }
        }
        out.sortBy { it.name.lowercase() }
        return out
    }

    @Suppress("DEPRECATION")
    private fun appInfo(pkg: String) = try { pm.getApplicationInfo(pkg, 0) } catch (e: PackageManager.NameNotFoundException) { throw IOException("App not installed") }

    /** Real file + display name for a p: or a: id (used by the outbox). */
    fun resolve(id: String): Pair<File, String> =
        if (id.startsWith("a:")) appFile(id.substring(2)) else { requireAllowed(); fileOf(id).let { it to it.name } }

    /** "a:<pkg>" = base APK named "<Label> <version>.apk"; "a:<pkg>#<n>" = split part n. */
    private fun appFile(spec: String): Pair<File, String> {
        val pkg = spec.substringBefore('#')
        val ai = appInfo(pkg)
        val part = spec.substringAfter('#', "")
        if (part.isNotEmpty()) {
            val f = File(ai.splitSourceDirs?.getOrNull(part.toInt()) ?: throw IOException("No such part"))
            return f to f.name
        }
        @Suppress("DEPRECATION")
        val v = try { pm.getPackageInfo(pkg, 0).versionName } catch (_: Exception) { null }
        val nice = (label(ai) + (if (v.isNullOrEmpty()) "" else " $v")).replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val hasSplits = (ai.splitSourceDirs?.size ?: 0) > 0
        return File(ai.sourceDir) to if (hasSplits) "base.apk" else "$nice.apk"
    }

    private fun appParts(pkg: String): List<MediaItem> {
        val ai = appInfo(pkg)
        val parts = ArrayList<MediaItem>()
        val base = File(ai.sourceDir)
        val splits = ai.splitSourceDirs ?: emptyArray()
        parts += MediaItem().apply { id = "a:$pkg"; name = if (splits.isEmpty()) appFile(pkg).second else "base.apk"; size = base.length(); relPath = "" }
        splits.forEachIndexed { i, p -> parts += MediaItem().apply { id = "a:$pkg#$i"; name = File(p).name; size = File(p).length(); relPath = "" } }
        return parts
    }

    fun iconBitmap(pkg: String, px: Int = 144): Bitmap? = try {
        val d = pm.getApplicationIcon(pkg)
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, px, px)
        d.draw(c)
        b
    } catch (_: Exception) { null }

    fun iconPng(pkg: String): ByteArray? {
        val b = iconBitmap(pkg) ?: return null
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.PNG, 100, out)
        b.recycle()
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ receiving into a folder

    fun createIncomingIn(folderId: String, name: String, relPath: String): Platform.Incoming {
        requireAllowed()
        val dir = if (folderId.isEmpty()) primary else fileOf(folderId)
        if (!dir.isDirectory) throw IOException("Folder not found")
        val target = if (relPath.isEmpty()) dir else File(dir, relPath)
        if (!target.canonicalPath.startsWith(dir.canonicalPath)) throw IOException("Bad path")
        if (!target.isDirectory && !target.mkdirs()) throw IOException("Can't create ${target.name}")
        val part = File(target, ".$name.xbeam-part")
        return incomingFile(part, name)
    }

    fun reopen(token: String, name: String): Platform.Incoming? {
        if (!token.startsWith("/")) return null
        val part = File(token)
        return if (part.isFile) try { incomingFile(part, name) } catch (_: Exception) { null } else null
    }

    private fun incomingFile(part: File, name: String): Platform.Incoming {
        val raf = RandomAccessFile(part, "rw")
        val ch = raf.channel
        return object : Platform.Incoming {
            override fun token(): String = part.absolutePath
            override fun channel(): FileChannel = ch
            override fun commit(): MediaItem {
                try { ch.force(false) } catch (_: IOException) {}
                raf.close()
                val dir = part.parentFile!!
                var dest = File(dir, name)
                var n = 1
                while (dest.exists()) {
                    val dot = name.lastIndexOf('.')
                    dest = File(dir, if (dot > 0) "${name.substring(0, dot)} (${n})${name.substring(dot)}" else "$name ($n)")
                    n++
                }
                if (!part.renameTo(dest)) throw IOException("Couldn't save ${dest.name}")
                // make it show up in Gallery / Files apps right away
                MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), null, null)
                return itemFor(dest).apply { relPath = dest.parentFile!!.relativeTo(primary).path }
            }
            override fun abort() {
                try { raf.close() } catch (_: IOException) {}
                part.delete()
            }
        }
    }

    companion object {
        /** (label, icon key, path under internal storage) — shown when they exist. */
        val SHORTCUTS = listOf(
            Triple("Download", "download", "Download"),
            Triple("Documents", "documents", "Documents"),
            Triple("Camera", "camera", "DCIM/Camera"),
            Triple("Pictures", "pictures", "Pictures"),
            Triple("Movies", "movies", "Movies"),
            Triple("Music", "music", "Music"),
            Triple("WhatsApp", "whatsapp", "Android/media/com.whatsapp/WhatsApp/Media"),
            Triple("Telegram", "telegram", "Telegram"),
        )
    }
}
