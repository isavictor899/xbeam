package app.beam.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import app.beam.core.Json
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface

/** Local addresses, Wi-Fi band, Beam's private hotspot and QR codes. */
class Net(private val ctx: Context) {

    private val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var hotspot: Map<String, Any?> = emptyMap()

    /** IPv4 addresses a laptop can reach (Wi-Fi, hotspot, ethernet/USB tether). Mobile data excluded. */
    fun addresses(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                if (listOf("rmnet", "ccmni", "ccinet", "v4-", "dummy", "tun", "ppp", "clat", "ipsec").any { n.startsWith(it) }) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) out += ni.name to a.hostAddress!!
                }
            }
        } catch (_: Exception) { }
        // hotspot interfaces first: that's the direct link
        return out.sortedBy { (name, _) -> if (isApName(name)) 0 else if (name.startsWith("wlan")) 1 else 2 }
    }

    private fun isApName(n: String) = n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n == "wlan1" || n == "wlan2"

    private fun bandOf(freqMhz: Int) = when {
        freqMhz <= 0 -> "unknown"
        freqMhz < 3000 -> "2.4 GHz"
        freqMhz < 5925 -> "5 GHz"
        else -> "6 GHz"
    }

    @Suppress("DEPRECATION")
    fun info(): String {
        val addrs = addresses()
        val conn = wifi.connectionInfo
        val connected = conn != null && conn.networkId != -1 || (conn?.frequency ?: 0) > 0
        var ssid = conn?.ssid?.trim('"')
        if (ssid == null || ssid == WifiManager.UNKNOWN_SSID || ssid == "<unknown ssid>") ssid = null
        val hs = hotspot.toMutableMap()
        if (reservation != null) hs["address"] = addrs.firstOrNull { isApName(it.first) }?.second ?: addrs.firstOrNull()?.second
        return Json.write(Json.obj(
            "addresses", addrs.map { it.second }.distinct(),
            "wifi", Json.obj("connected", connected, "ssid", ssid, "band", if (connected) bandOf(conn?.frequency ?: 0) else null,
                "linkMbps", if (connected) conn?.linkSpeed else null),
            "hotspot", hs,
        ))
    }

    // ------------------------------------------------------------------ hotspot

    fun startHotspot(done: (String) -> Unit) {
        if (reservation != null) { done(Json.write(hotspot)); return }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    hotspot = describe(r)
                    // give the AP interface a moment to get its address
                    Handler(Looper.getMainLooper()).postDelayed({
                        val m = hotspot.toMutableMap()
                        m["address"] = addresses().firstOrNull { isApName(it.first) }?.second
                        hotspot = m
                        done(Json.write(m))
                    }, 700)
                }
                override fun onStopped() {
                    reservation = null
                    hotspot = emptyMap()
                }
                override fun onFailed(reason: Int) {
                    val why = when (reason) {
                        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "Hotspots are blocked on this phone (work profile or carrier policy)."
                        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "Turn off your normal hotspot first, then try again."
                        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "No free Wi-Fi channel. Try again in a moment."
                        else -> "The phone couldn't start a hotspot (code $reason)."
                    }
                    done(Json.write(Json.obj("active", false, "error", why)))
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: SecurityException) {
            done(Json.write(Json.obj("active", false, "error", "X Beam needs the Nearby devices / location permission to open a hotspot.")))
        } catch (e: Exception) {
            done(Json.write(Json.obj("active", false, "error", e.message ?: "Couldn't start the hotspot.")))
        }
    }

    @Suppress("DEPRECATION")
    private fun describe(r: WifiManager.LocalOnlyHotspotReservation): Map<String, Any?> {
        var ssid: String? = null
        var pass: String? = null
        var band = "Wi-Fi"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c: SoftApConfiguration? = r.softApConfiguration
            if (c != null) {
                ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) c.wifiSsid?.toString()?.trim('"') else c.ssid
                pass = c.passphrase
                // getBand() isn't public on every Android version; read it if the phone allows.
                val b = try { c.javaClass.getMethod("getBand").invoke(c) as Int } catch (_: Throwable) { 0 }
                band = when {
                    b and 4 != 0 -> "6 GHz"
                    b and 2 != 0 -> "5 GHz"
                    b and 1 != 0 -> "2.4 GHz"
                    else -> "Wi-Fi"
                }
            }
        } else {
            r.wifiConfiguration?.let { ssid = it.SSID?.trim('"'); pass = it.preSharedKey?.trim('"') }
        }
        return Json.obj("active", true, "ssid", ssid, "password", pass, "band", band)
    }

    fun stopHotspot() {
        reservation?.close()
        reservation = null
        hotspot = emptyMap()
    }

    // ------------------------------------------------------------------ QR

    /** QR code as PNG bytes (for the Flutter UI). */
    fun qrPng(text: String, size: Int): ByteArray? = try {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        val w = m.width
        val px = IntArray(w * w) { i -> if (m.get(i % w, i / w)) Color.BLACK else Color.WHITE }
        val small = Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888)
        val scale = maxOf(1, size / w)
        val big = Bitmap.createScaledBitmap(small, w * scale, w * scale, false)
        val out = ByteArrayOutputStream()
        big.compress(Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray()
    } catch (_: Exception) { null }

    fun qr(text: String, size: Int): String? = try {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        val w = m.width
        val px = IntArray(w * w) { i -> if (m.get(i % w, i / w)) Color.BLACK else Color.WHITE }
        val small = Bitmap.createBitmap(px, w, w, Bitmap.Config.ARGB_8888)
        val scale = maxOf(1, size / w)
        val big = Bitmap.createScaledBitmap(small, w * scale, w * scale, false)
        val out = ByteArrayOutputStream()
        big.compress(Bitmap.CompressFormat.PNG, 100, out)
        "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) { null }
}
