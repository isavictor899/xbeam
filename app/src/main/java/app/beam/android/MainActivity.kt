package app.beam.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject

/** Hosts the same cinematic web UI the laptop sees, plus a bridge to native pickers, hotspot and QR. */
class MainActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private val main = Handler(Looper.getMainLooper())
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var pendingPick: String? = null
    private var pendingTree: String? = null
    private var pendingPerm: ((Boolean) -> Unit)? = null
    private var loaded = false

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val id = pendingPick ?: return@registerForActivityResult
        pendingPick = null
        val svc = BeamService.instance
        if (svc == null || uris.isEmpty()) { resolve(id, "{\"added\":0}"); return@registerForActivityResult }
        Thread {
            val n = svc.platform.outbox.addPicked(uris)
            svc.server.notifyLibraryChanged("outbox")
            resolve(id, "{\"added\":$n}")
        }.start()
    }

    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        val id = pendingTree ?: return@registerForActivityResult
        pendingTree = null
        val svc = BeamService.instance
        if (svc == null || uri == null) { resolve(id, "{\"added\":0}"); return@registerForActivityResult }
        Thread {
            val n = try { svc.platform.outbox.addTree(uri) } catch (e: Exception) { -1 }
            svc.server.notifyLibraryChanged("outbox")
            resolve(id, if (n < 0) "{\"error\":\"Couldn't read that folder\"}" else "{\"added\":$n}")
        }.start()
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val cb = pendingPerm
        pendingPerm = null
        cb?.invoke(res.values.all { it })
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // Android 15 draws edge-to-edge: keep the UI clear of the status and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            // rasterise slightly off-screen content too, so scrolling and tab switches don't flash
            settings.offscreenPreRaster = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addJavascriptInterface(Bridge(), "BeamNative")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    val u = req.url
                    if (u.host == "127.0.0.1") return false
                    // anything else opens in the real browser, never inside the bridged WebView
                    try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    fullscreenView = view
                    fullscreenCallback = callback
                    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                override fun onHideCustomView() = exitFullscreen()
            }
        }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenView != null) { exitFullscreen(); return }
                web.evaluateJavascript("window.__beamBack ? window.__beamBack() : false") { r ->
                    if (r != "true") moveTaskToBack(true) // keep sharing in the background
                }
            }
        })

        BeamService.onStopped = { main.post { finishAndRemoveTask() } }
        BeamService.start(this)
        waitForServer(System.currentTimeMillis(), intent.getStringExtra("route"))
        askStartupPermissions()
    }

    private fun waitForServer(t0: Long, route: String?) {
        val svc = BeamService.instance
        if (svc != null && svc.port > 0) {
            web.loadUrl("http://127.0.0.1:${svc.port}/#/${route ?: "home"}")
            loaded = true
            return
        }
        if (System.currentTimeMillis() - t0 > 6000) {
            web.loadData("<body style='background:#000;color:#fff;font:16px sans-serif;padding:40px'>X Beam couldn't start its server. Close the app and try again.</body>", "text/html", "utf-8")
            return
        }
        main.postDelayed({ waitForServer(t0, route) }, 60)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val route = intent.getStringExtra("route") ?: return
        if (loaded) web.evaluateJavascript("location.hash = ${JSONObject.quote("#/$route")}", null)
    }

    override fun onDestroy() {
        if (BeamService.onStopped != null) BeamService.onStopped = null
        web.destroy()
        super.onDestroy()
    }

    private fun exitFullscreen() {
        fullscreenView?.let { root.removeView(it) }
        fullscreenView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    private fun askStartupPermissions() {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            want += Manifest.permission.POST_NOTIFICATIONS
            want += Manifest.permission.READ_MEDIA_VIDEO
            want += Manifest.permission.READ_MEDIA_IMAGES
            want += Manifest.permission.READ_MEDIA_AUDIO
        } else {
            want += Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return
        pendingPerm = { _ -> if (loaded) web.evaluateJavascript("location.reload()", null) }
        permissions.launch(missing.toTypedArray())
    }

    private fun withHotspotPermission(then: (Boolean) -> Unit) {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) { then(true); return }
        pendingPerm = then
        permissions.launch(arrayOf(p))
    }

    private fun resolve(id: String, json: String) {
        main.post {
            web.evaluateJavascript("window.__beamResolve(${JSONObject.quote(id)}, ${JSONObject.quote(json)})", null)
        }
    }

    private fun event(name: String, json: String) {
        main.post { web.evaluateJavascript("window.__beamEvent && window.__beamEvent(${JSONObject.quote(name)}, ${JSONObject.quote(json)})", null) }
    }

    /** Everything here runs on WebView's bridge thread; UI work hops to the main thread. */
    inner class Bridge {
        @JavascriptInterface fun token(): String = BeamService.instance?.server?.ownerToken() ?: ""

        @JavascriptInterface fun deviceName(): String = BeamService.instance?.platform?.deviceName() ?: "This phone"

        @JavascriptInterface fun network(): String = BeamService.instance?.net?.info() ?: "{}"

        @JavascriptInterface fun qr(text: String, size: Int): String? = BeamService.instance?.net?.qr(text, size)

        @JavascriptInterface fun clipboardText(): String {
            val cm = getSystemService(ClipboardManager::class.java)
            val clip = cm.primaryClip ?: return ""
            if (clip.itemCount == 0) return ""
            return clip.getItemAt(0).coerceToText(this@MainActivity)?.toString() ?: ""
        }

        @JavascriptInterface fun setClipboard(text: String) {
            main.post { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("X Beam", text)) }
        }

        @JavascriptInterface fun keepScreenOn(on: Boolean) {
            main.post {
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        @JavascriptInterface fun vibrate(ms: Int) {
            main.post { web.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM) }
        }

        @JavascriptInterface fun stopServer() {
            main.post {
                Toast.makeText(this@MainActivity, "X Beam stopped sharing", Toast.LENGTH_SHORT).show()
                BeamService.instance?.shutdown() ?: finishAndRemoveTask()
            }
        }

        @JavascriptInterface fun pickFiles(id: String) {
            main.post {
                pendingPick = id
                try { this@MainActivity.pickFiles.launch(arrayOf("*/*")) } catch (e: Exception) { resolve(id, "{\"error\":\"No file picker on this phone\"}") }
            }
        }

        @JavascriptInterface fun pickFolder(id: String) {
            main.post {
                pendingTree = id
                try { pickTree.launch(null) } catch (e: Exception) { resolve(id, "{\"error\":\"No folder picker on this phone\"}") }
            }
        }

        @JavascriptInterface fun startHotspot(id: String) {
            main.post {
                withHotspotPermission { ok ->
                    if (!ok) { resolve(id, "{\"active\":false,\"error\":\"X Beam needs the Nearby devices permission to open a hotspot.\"}"); return@withHotspotPermission }
                    val net = BeamService.instance?.net
                    if (net == null) { resolve(id, "{\"active\":false,\"error\":\"X Beam isn't running\"}"); return@withHotspotPermission }
                    net.startHotspot { json ->
                        resolve(id, json)
                        event("network", "{}")
                    }
                }
            }
        }

        @JavascriptInterface fun stopHotspot(id: String) {
            main.post {
                BeamService.instance?.net?.stopHotspot()
                resolve(id, "{}")
                event("network", "{}")
            }
        }
    }
}
