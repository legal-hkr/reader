package sh.hnet.reader.ui.reading

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat

/**
 * A file shared to the app: handed on to [ReaderActivity] as one that is opened, and gone before anything shows. The system tells documents apart by their address, and a share carries it where the system doesn't look, so all shared files would end up in one entry of Recents (PLAN D2).
 */
class OpenSharedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (uri != null) {
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, intent.type).setClass(this, ReaderActivity::class.java)
            try {
                startActivity(Intent(open).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            } catch (_: SecurityException) {
                // Shared without the access to it: the reading screen says it can't be opened
                startActivity(open)
            }
        }
        finish()
    }
}
