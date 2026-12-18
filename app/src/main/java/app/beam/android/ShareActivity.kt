package app.beam.android

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/** "Share → Beam to laptop" from any app: hands the files (or text) to the running service. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val uris = ArrayList<Uri>()
        when (i?.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris += it }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
            }
        }
        if (uris.isEmpty()) {
            val text = i?.getStringExtra(Intent.EXTRA_TEXT)
            if (!text.isNullOrBlank()) {
                BeamService.start(this, BeamService.ACTION_SHARE_TEXT) { it.putExtra(BeamService.EXTRA_TEXT, text) }
                Toast.makeText(this, "Sent to your laptop's X Beam clipboard", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show()
            }
            finish()
            return
        }
        // Pass the read grants on to the service so it can stream these files later.
        BeamService.start(this, BeamService.ACTION_SHARE) { svc ->
            val clip = ClipData.newRawUri("beam", uris[0])
            for (k in 1 until uris.size) clip.addItem(ClipData.Item(uris[k]))
            svc.clipData = clip
            svc.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val n = uris.size
        Toast.makeText(this, "$n ${if (n == 1) "file" else "files"} ready on your laptop", Toast.LENGTH_SHORT).show()
        finish()
    }
}
