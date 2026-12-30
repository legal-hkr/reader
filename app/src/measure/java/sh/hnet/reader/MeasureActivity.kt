package sh.hnet.reader

import android.content.ClipData
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.hnet.reader.djvu.DjvuFile
import sh.hnet.reader.djvu.PageDecoder
import sh.hnet.reader.djvu.PageLayers
import sh.hnet.reader.djvu.PagePainter
import sh.hnet.reader.document.DocumentFile
import sh.hnet.reader.ui.theme.ReaderTheme

/** How long pages of the chosen DjVu files take on this phone. A tool for its owner, not a part of the app, hence its texts in the code. */
class MeasureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val wide = resources.displayMetrics.widthPixels
        val high = resources.displayMetrics.heightPixels
        setContent {
            ReaderTheme {
                val context = LocalContext.current
                val clipboard = LocalClipboard.current
                val scope = rememberCoroutineScope()
                var report by remember { mutableStateOf("") }
                var works by remember { mutableStateOf(false) }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
                    if (files.isEmpty()) return@rememberLauncherForActivityResult
                    works = true
                    report = "${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ekran $wide × $high px\n"
                    scope.launch {
                        for (file in files) report += "\n" + withContext(Dispatchers.Default) { measure(context, file, wide, high) } + "\n"
                        works = false
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.verticalScroll(rememberScrollState()).safeDrawingPadding().padding(16.dp), Arrangement.spacedBy(16.dp)) {
                        Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !works) { Text("Wybierz pliki DjVu") }
                        Text(if (report.isEmpty()) "Można zaznaczyć kilka plików naraz." else report, style = MaterialTheme.typography.bodyMedium)
                        if (works) Text("Trwa pomiar…", style = MaterialTheme.typography.bodyMedium)
                        if (!works && report.isNotEmpty()) Button(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, report))) } }) { Text("Kopiuj wynik") }
                    }
                }
            }
        }
    }

    /** Milliseconds until a page is there at all, and until it is sharp. */
    private class Times(val page: Int, val first: Long, val sharp: Long, val megabytes: Long)

    private fun measure(context: Context, uri: Uri, wide: Int, high: Int): String {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Plik"
        val helpers = Executors.newFixedThreadPool(2)
        return try {
            DocumentFile(context.contentResolver.openFileDescriptor(uri, "r")!!).use { file ->
                val begin = System.nanoTime()
                val document = DjvuFile.read(file)
                val opened = millisSince(begin)
                val decoder = PageDecoder(document, helpers) { null }
                val painter = PagePainter()
                val times = (0 until PAGES).map { it * document.pageCount / PAGES }.distinct().map { time(decoder, painter, it, wide, high) }
                val sorted = times.sortedBy { it.sharp }
                buildString {
                    appendLine("$name (stron: ${document.pageCount})")
                    appendLine("Od otwarcia pliku: pierwszy obraz ${opened + times.first().first} ms, ostry ${opened + times.first().sharp} ms")
                    appendLine("Typowa strona: ${sorted[sorted.size / 2].let { "${it.first} / ${it.sharp}" }} ms")
                    appendLine("Najwolniejsza (s. ${sorted.last().page + 1}): ${sorted.last().let { "${it.first} / ${it.sharp}" }} ms")
                    append("Pamięć na stronę: do ${times.maxOf { it.megabytes }} MB")
                }
            }
        } catch (e: Exception) {
            "$name: $e"
        } finally {
            helpers.shutdown()
        }
    }

    /** As the page view will do it: a small picture from the first pieces of the page, then the tiles of what is on the screen from all of them. */
    private fun time(decoder: PageDecoder, painter: PagePainter, page: Int, wide: Int, screenHigh: Int): Times {
        val begin = System.nanoTime()
        val layers = decoder.decode(page)
        val high = wide * layers.info.shownHeight / layers.info.shownWidth
        show(painter, layers, wide / 4, high / 4, wide / 4, high / 4, 0, 0)
        val first = millisSince(begin)
        while (true) if (!layers.refine()) break
        for (top in 0 until minOf(high, screenHigh) step TILE) for (left in 0 until wide step TILE) show(painter, layers, minOf(TILE, wide - left), minOf(TILE, high - top), wide, high, left, top)
        return Times(page, first, millisSince(begin), layers.bytes shr 20)
    }

    private fun millisSince(begin: Long): Long = (System.nanoTime() - begin) / 1_000_000

    private val pixels = IntArray(TILE * TILE)

    private fun show(painter: PagePainter, layers: PageLayers, wide: Int, high: Int, pageWidth: Int, pageHeight: Int, left: Int, top: Int) {
        val into = if (wide * high <= pixels.size) pixels else IntArray(wide * high)
        painter.paint(layers, into, wide, high, pageWidth, pageHeight, left, top)
        Bitmap.createBitmap(into, 0, wide, wide, high, Bitmap.Config.ARGB_8888).recycle()
    }

    private companion object {
        const val PAGES = 12
        const val TILE = 768
    }
}
