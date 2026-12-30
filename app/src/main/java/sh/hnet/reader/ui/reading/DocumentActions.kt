package sh.hnet.reader.ui.reading

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import sh.hnet.reader.document.DocumentFormat

/** What another app is asked to do with the document. */
enum class DocumentAction { SHARE, OPEN }

/** Whether any app but this one opens documents of this [format] (the manifest's queries let the app see them). A DjVu counts as a picture, but an app for any pictures can't show it. */
fun Context.hasOtherReaders(format: DocumentFormat): Boolean = packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType("content://".toUri(), format.type), PackageManager.GET_RESOLVED_FILTER).any { app ->
    app.activityInfo.packageName != packageName && (format != DocumentFormat.DJVU || app.filter?.typesIterator()?.asSequence()?.all { it == "image" || it == "image/*" } != true)
}

/** Hands the document of this [format] at [uri] to the app the user chooses, with the right to read it. Throws a [SecurityException] when that right can't be passed on. */
fun Context.hand(uri: Uri, format: DocumentFormat, action: DocumentAction) {
    val intent = when (action) {
        DocumentAction.SHARE -> Intent(Intent.ACTION_SEND).setType(format.type).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(null, uri) }
        DocumentAction.OPEN -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, format.type)
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Not back to this app, where the document already is
    val own = arrayOf(ComponentName(this, ReaderActivity::class.java), ComponentName(this, OpenSharedActivity::class.java))
    startActivity(Intent.createChooser(intent, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own))
}

/** Hands [text] to the app the user chooses. */
fun Context.shareText(text: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

/** Something another app does with a text: it translates it, looks it up. */
class TextAction(val label: String, val app: ComponentName)

private fun processText() = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")

/** What other apps offer to do with a selected text, in the system's order (the manifest's queries let the app see them). */
fun Context.textActions(): List<TextAction> = packageManager.queryIntentActivities(processText(), 0)
    .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported && (it.activityInfo.permission == null || checkSelfPermission(it.activityInfo.permission) == PackageManager.PERMISSION_GRANTED) }
    .map { TextAction(it.loadLabel(packageManager).toString(), ComponentName(it.activityInfo.packageName, it.activityInfo.name)) }

/** Hands [text] to another app's [action]. It can't be changed there: a document isn't edited. Throws when the app has gone or doesn't let itself be started. */
fun Context.hand(text: String, action: TextAction) = startActivity(processText().setComponent(action.app).putExtra(Intent.EXTRA_PROCESS_TEXT, text).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true))
