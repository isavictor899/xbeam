package app.beam.android

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import io.flutter.embedding.android.FlutterFragmentActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Hosts the Flutter UI. The UI talks to X Beam's local server over HTTP (same API as the laptop);
 * this channel only covers what a web API can't: pickers, hotspot, QR, clipboard, permissions.
 */
class MainActivity : FlutterFragmentActivity() {

    private val main = Handler(Looper.getMainLooper())
    private var channel: MethodChannel? = null
    private var pendingPick: MethodChannel.Result? = null
    private var pendingTree: MethodChannel.Result? = null
    private var pendingPerm: ((Boolean) -> Unit)? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val res = pendingPick ?: return@registerForActivityResult
        pendingPick = null
        val svc = BeamService.instance
        if (svc == null || uris.isEmpty()) { res.success(mapOf("added" to 0)); return@registerForActivityResult }
        Thread {
            val n = svc.platform.outbox.addPicked(uris)
            svc.server.notifyLibraryChanged("outbox")
            main.post { res.success(mapOf("added" to n)) }
        }.start()
    }

    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        val res = pendingTree ?: return@registerForActivityResult
        pendingTree = null
        val svc = BeamService.instance
        if (svc == null || uri == null) { res.success(mapOf("added" to 0)); return@registerForActivityResult }
        Thread {
            val n = try { svc.platform.outbox.addTree(uri) } catch (e: Exception) { -1 }
            svc.server.notifyLibraryChanged("outbox")
            main.post {
                if (n < 0) res.success(mapOf("added" to 0, "error" to "Couldn't read that folder"))
                else res.success(mapOf("added" to n))
            }
        }.start()
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val cb = pendingPerm
        pendingPerm = null
        cb?.invoke(r.values.all { it })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BeamService.onStopped = { main.post { finishAndRemoveTask() } }
        BeamService.start(this)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        channel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "xbeam/native").apply {
            setMethodCallHandler { call, result -> handle(call, result) }
        }
        intent?.getStringExtra("route")?.let { route -> main.postDelayed({ event("route", route) }, 600) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("route")?.let { event("route", it) }
    }

    override fun onDestroy() {
        BeamService.onStopped = null
        super.onDestroy()
    }

    private fun event(name: String, data: Any?) {
        main.post { channel?.invokeMethod("event", mapOf("name" to name, "data" to data)) }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        val svc = BeamService.instance
        when (call.method) {
            "port" -> result.success(svc?.port ?: 0)
            "token" -> result.success(svc?.server?.ownerToken() ?: "")
            "deviceName" -> result.success(svc?.platform?.deviceName() ?: "This phone")
            "network" -> result.success(svc?.net?.info() ?: "{}")
            "qr" -> {
                val text = call.argument<String>("text") ?: ""
                val size = call.argument<Int>("size") ?: 400
                result.success(svc?.net?.qrPng(text, size))
            }
            "clipboardText" -> {
                val cm = getSystemService(ClipboardManager::class.java)
                val clip = cm.primaryClip
                result.success(if (clip == null || clip.itemCount == 0) "" else clip.getItemAt(0).coerceToText(this)?.toString() ?: "")
            }
            "setClipboard" -> {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("X Beam", call.argument<String>("text") ?: ""))
                result.success(true)
            }
            "keepScreenOn" -> {
                if (call.argument<Boolean>("on") == true) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                result.success(true)
            }
            "stopServer" -> {
                result.success(true)
                if (svc != null) svc.shutdown() else finishAndRemoveTask()
            }
            "pickFiles" -> {
                pendingPick?.success(mapOf("added" to 0))
                pendingPick = result
                try { pickFiles.launch(arrayOf("*/*")) } catch (e: Exception) {
                    pendingPick = null
                    result.success(mapOf("added" to 0, "error" to "No file picker on this phone"))
                }
            }
            "pickFolder" -> {
                pendingTree?.success(mapOf("added" to 0))
                pendingTree = result
                try { pickTree.launch(null) } catch (e: Exception) {
                    pendingTree = null
                    result.success(mapOf("added" to 0, "error" to "No folder picker on this phone"))
                }
            }
            "startHotspot" -> withHotspotPermission { ok ->
                if (!ok) { result.success("{\"active\":false,\"error\":\"X Beam needs the Nearby devices permission to open a hotspot.\"}"); return@withHotspotPermission }
                val net = BeamService.instance?.net
                if (net == null) { result.success("{\"active\":false,\"error\":\"X Beam isn't running\"}"); return@withHotspotPermission }
                var answered = false
                net.startHotspot { json ->
                    main.post {
                        if (!answered) { answered = true; result.success(json) }
                        event("network", null)
                    }
                }
            }
            "stopHotspot" -> {
                svc?.net?.stopHotspot()
                result.success(true)
                event("network", null)
            }
            "requestMedia" -> requestMedia { ok -> result.success(ok) }
            "allFilesStatus" -> result.success(svc?.platform?.storage?.allowed() ?: false)
            "requestAllFiles" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Android 11+: the user flips "Allow access to manage all files" in Settings, then comes back
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                    result.success(true)
                } else {
                    pendingPerm = { ok -> result.success(ok) }
                    permissions.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                }
            }
            "getPref" -> result.success(getSharedPreferences("xbeam_ui", MODE_PRIVATE).getString(call.argument<String>("key") ?: "", null))
            "setPref" -> {
                getSharedPreferences("xbeam_ui", MODE_PRIVATE).edit().putString(call.argument<String>("key") ?: "", call.argument<String>("value")).apply()
                result.success(true)
            }
            else -> result.notImplemented()
        }
    }

    private fun requestMedia(done: (Boolean) -> Unit) {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            want += Manifest.permission.POST_NOTIFICATIONS
            want += Manifest.permission.READ_MEDIA_VIDEO
            want += Manifest.permission.READ_MEDIA_IMAGES
            want += Manifest.permission.READ_MEDIA_AUDIO
        } else want += Manifest.permission.READ_EXTERNAL_STORAGE
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { done(false); return } // false = nothing changed
        pendingPerm = { done(true) }
        permissions.launch(missing.toTypedArray())
    }

    private fun withHotspotPermission(then: (Boolean) -> Unit) {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) { then(true); return }
        pendingPerm = then
        permissions.launch(arrayOf(p))
    }
}
