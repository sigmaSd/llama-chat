package io.github.sigmasd.llamachat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** A document's content for the model: its text when it has any, else its first pages as images. */
data class Doc(val name: String, val text: String, val pages: List<String>, val pageCount: Int)

object Attach {
    /** The longest side images are scaled down to: plenty for the vision projector, fewer tokens. */
    private const val MAX_SIDE = 1280
    private const val MAX_PDF_IMAGES = 4

    suspend fun image(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = MAX_SIDE.toFloat() / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize((info.size.width * scale).roundToInt(), (info.size.height * scale).roundToInt())
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        dataUrl(bitmap)
    }

    private val web by lazy { okhttp3.OkHttpClient.Builder().callTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build() }

    /**
     * A picture a page gave `llamachat.ask`, as a data URL scaled like an attached one: from a data URL, or
     * downloaded from a web address (one the page's own fetch couldn't read, for want of CORS).
     */
    suspend fun picture(given: String): String = withContext(Dispatchers.IO) {
        val bytes = when {
            given.startsWith("data:", ignoreCase = true) -> {
                val comma = given.indexOf(',')
                require(comma > 0 && given.substring(0, comma).endsWith(";base64", ignoreCase = true)) { "llamachat.ask: an image's data URL must be base64" }
                Base64.decode(given.substring(comma + 1), Base64.DEFAULT)
            }
            given.startsWith("http://", ignoreCase = true) || given.startsWith("https://", ignoreCase = true) ->
                web.newCall(okhttp3.Request.Builder().url(given).build()).execute().use {
                    require(it.isSuccessful) { "llamachat.ask: couldn't download the image $given (HTTP ${it.code})" }
                    it.body!!.bytes()
                }
            else -> throw IllegalArgumentException("llamachat.ask: couldn't read the image ${given.take(80)}")
        }
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalArgumentException("llamachat.ask: that isn't an image the phone can read (${given.take(40)}…)")
        dataUrl(bitmap)
    }

    fun dataUrl(bitmap: Bitmap): String {
        val scale = MAX_SIDE.toFloat() / max(bitmap.width, bitmap.height)
        val b = if (scale < 1) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun name(context: Context, uri: Uri): String =
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment ?: "document"

    /** A PDF's text, at most [max] characters of it, or its first pages as images when it has none. */
    suspend fun pdf(context: Context, uri: Uri, max: Int = MAX_DOC): Doc = withContext(Dispatchers.IO) {
        val name = name(context, uri)
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("can't open $name")
        PdfRenderer(fd).use { pdf ->
            val count = pdf.pageCount
            val text = StringBuilder()
            if (Build.VERSION.SDK_INT >= 35) {
                for (i in 0 until count) {
                    if (text.length > max) break
                    pdf.openPage(i).use { page ->
                        val t = page.textContents.joinToString("\n") { it.text }
                        if (t.isNotBlank()) text.append("[page ${i + 1}]\n").append(t.trim()).append("\n\n")
                    }
                }
            }
            if (Build.VERSION.SDK_INT < 35) {
                // Android 14 and older can't give a PDF's text: read it ourselves.
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (out.size() < 60_000_000) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                bytes?.let { PdfText.pages(it, max) }?.forEachIndexed { i, t ->
                    if (t.isNotBlank() && text.length < max) text.append("[page ${i + 1}]\n").append(t).append("\n\n")
                }
            }
            if (text.isNotBlank()) return@withContext Doc(name, text.toString().take(max), emptyList(), count)
            // No text layer (a scan, or one we can't read): let the model read the first pages.
            val pages = (0 until minOf(count, MAX_PDF_IMAGES)).map { i ->
                pdf.openPage(i).use { page ->
                    val scale = MAX_SIDE.toFloat() / max(page.width, page.height)
                    val bmp = Bitmap.createBitmap((page.width * scale).roundToInt(), (page.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    dataUrl(bmp)
                }
            }
            Doc(name, "", pages, count)
        }
    }
}
