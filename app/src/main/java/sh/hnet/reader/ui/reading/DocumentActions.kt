package sh.hnet.reader.ui.reading

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import sh.hnet.reader.document.DOCUMENT_TYPE

/** What another app is asked to do with the document. */
enum class DocumentAction { SHARE, OPEN }

/** Whether any app but this one opens documents (the manifest's queries let the app see them). */
fun Context.hasOtherReaders(): Boolean = packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType("content://".toUri(), DOCUMENT_TYPE), 0).any { it.activityInfo.packageName != packageName }

/** Hands the document at [uri] to the app the user chooses, with the right to read it. Throws a [SecurityException] when that right can't be passed on. */
fun Context.hand(uri: Uri, action: DocumentAction) {
    val intent = when (action) {
        DocumentAction.SHARE -> Intent(Intent.ACTION_SEND).setType(DOCUMENT_TYPE).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(null, uri) }
        DocumentAction.OPEN -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, DOCUMENT_TYPE)
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Not back to this app, where the document already is
    val own = arrayOf(ComponentName(this, ReaderActivity::class.java), ComponentName(this, OpenSharedActivity::class.java))
    startActivity(Intent.createChooser(intent, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own))
}
