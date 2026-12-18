package app.beam.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.quicksettings.TileService
import android.content.ComponentName
import app.beam.core.BeamServer
import app.beam.share.R
import app.beam.core.Platform.MediaItem
import kotlin.math.roundToInt

/**
 * Keeps Beam's server alive while the phone is sharing. Holds Wi-Fi/CPU locks only while bytes are
 * moving, so the radio never drops into power save mid-transfer.
 */
class BeamService : Service(), AndroidPlatform.Listener {

    companion object {
        const val ACTION_START = "app.beam.START"
        const val ACTION_STOP = "app.beam.STOP"
        const val ACTION_SHARE = "app.beam.SHARE"
        const val ACTION_SHARE_TEXT = "app.beam.SHARE_TEXT"
        const val EXTRA_TEXT = "text"
        private const val CH_STATUS = "beam_status"
        private const val CH_RECEIVED = "beam_received"
        private const val NOTIF_ID = 7

        @Volatile var instance: BeamService? = null
            private set

        /** Listeners in the UI (MainActivity) hear about stop so they can close. */
        var onStopped: (() -> Unit)? = null

        fun start(ctx: Context, action: String = ACTION_START, configure: (Intent) -> Unit = {}) {
            val i = Intent(ctx, BeamService::class.java).setAction(action)
            configure(i)
            ctx.startForegroundService(i)
        }
    }

    lateinit var server: BeamServer
        private set
    lateinit var platform: AndroidPlatform
        private set
    lateinit var net: Net
        private set
    var port = 0
        private set

    private lateinit var nm: NotificationManager
    private var wifiLock: WifiManager.WifiLock? = null
    private var lowLatencyLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotify = 0L
    private var receivedCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Sharing status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows while X Beam is sharing, with live transfer progress"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_RECEIVED, "Received files", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When a file from your laptop finishes arriving"
        })
        startInForeground(statusNotification("Starting…", null))
        net = Net(this)
        platform = AndroidPlatform(this, OutboxStore(this), this)
        server = BeamServer(platform)
        port = try { server.start() } catch (e: Exception) { platform.log("server start", e); 0 }
        instance = this
        refreshTile()
        nm.notify(NOTIF_ID, statusNotification(idleText(), null))
    }

    private fun startInForeground(n: Notification) {
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_SHARE -> {
                val uris = ArrayList<Uri>()
                intent.clipData?.let { cd -> for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let { uris += it } }
                intent.data?.let { if (it !in uris) uris += it }
                val n = platform.outbox.addShared(uris)
                if (n > 0) {
                    server.notifyLibraryChanged("outbox")
                    nm.notify(NOTIF_ID, statusNotification("$n ${if (n == 1) "file" else "files"} ready for your laptop", null))
                }
            }
            ACTION_SHARE_TEXT -> intent.getStringExtra(EXTRA_TEXT)?.let { server.pushClipboard(it) }
        }
        return START_NOT_STICKY
    }

    fun shutdown() {
        try { server.stop() } catch (_: Exception) {}
        try { net.stopHotspot() } catch (_: Exception) {}
        releaseLocks()
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        refreshTile()
        onStopped?.invoke()
    }

    override fun onDestroy() {
        if (instance != null) {
            try { server.stop() } catch (_: Exception) {}
            releaseLocks()
            instance = null
            refreshTile()
        }
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 caps dataSync services at 6 h/day: stop cleanly instead of crashing.
        shutdown()
    }

    private fun refreshTile() {
        try { TileService.requestListeningState(this, ComponentName(this, BeamTileService::class.java)) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ live activity

    override fun onActivity(active: Boolean, count: Int, bps: Double, done: Long, total: Long, label: String) {
        if (active) acquireLocks() else releaseLocks()
        val now = System.currentTimeMillis()
        if (active && now - lastNotify < 1000) return
        lastNotify = now
        if (active) {
            val pct = if (total > 0) (done * 100.0 / total).roundToInt() else 0
            nm.notify(NOTIF_ID, statusNotification("$label · ${fmtSpeed(bps)}", pct))
        } else nm.notify(NOTIF_ID, statusNotification(idleText(), null))
    }

    override fun onReceived(item: MediaItem) {
        receivedCount++
        try {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 30, 60, 30), -1))
        } catch (_: Exception) {}
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra("route", "library?kind=received"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(1000 + (receivedCount % 50), Notification.Builder(this, CH_RECEIVED)
            .setSmallIcon(R.drawable.ic_beam)
            .setContentTitle("Received from laptop")
            .setContentText("${item.name} · ${item.relPath}")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setColor(0xFFC8FF00.toInt())
            .build())
    }

    private fun acquireLocks() {
        if (wakeLock?.isHeld == true) return
        try {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "beam:transfer").apply { setReferenceCounted(false); acquire() }
            lowLatencyLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "beam:lowlatency").apply { setReferenceCounted(false); acquire() }
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "beam:transfer").apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        } catch (e: Exception) { platform.log("locks", e) }
    }

    private fun releaseLocks() {
        try { wifiLock?.release() } catch (_: Exception) {}
        try { lowLatencyLock?.release() } catch (_: Exception) {}
        try { wakeLock?.release() } catch (_: Exception) {}
        wifiLock = null; lowLatencyLock = null; wakeLock = null
    }

    // ------------------------------------------------------------------ notification

    fun url(): String? {
        val a = net.addresses().firstOrNull()?.second ?: return null
        return "http://$a:$port"
    }

    private fun idleText(): String {
        val u = url()
        return if (u == null) "Join Wi-Fi or start the X Beam hotspot" else "Open ${u.removePrefix("http://")} on your laptop"
    }

    private fun statusNotification(text: String, progress: Int?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, BeamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH_STATUS)
            .setSmallIcon(R.drawable.ic_beam)
            .setContentTitle(if (progress != null) "Beaming" else "X Beam is sharing")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFC8FF00.toInt())
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .apply {
                if (progress != null) setProgress(100, progress, false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .build()
    }

    private fun fmtSpeed(bps: Double): String {
        val mb = bps / (1024 * 1024)
        return if (mb >= 1) "%.1f MB/s".format(mb) else "%.0f KB/s".format(bps / 1024)
    }
}
