package com.unoone.agent.phonecontrol.document

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.unoone.agent.core.document.DocKind
import com.unoone.agent.core.document.DocxTemplateProcessor
import com.unoone.agent.core.document.ExtractedDoc
import com.unoone.agent.core.document.HtmlTextExtractor
import com.unoone.agent.core.document.PlainTextExtractor
import com.unoone.agent.core.document.XlsxTextExtractor
import com.unoone.agent.core.model.Result
import com.unoone.agent.phonecontrol.OcrControl
import com.unoone.agent.core.document.BoundedDocumentInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * C8: real document loading + text extraction for the "load a PDF/page/Excel/form for the AI to read
 * and work on" capability. No heavy new native libraries:
 *  - PDF: platform [PdfRenderer] renders each page to a bitmap, then the bundled ML Kit recognizer
 *    ([OcrControl.recognizeText]) reads it — works for any PDF, scanned or text-layer, fully offline.
 *  - Image: decode + ML Kit OCR (same path).
 *  - .xlsx / HTML / CSV / plain text: pure-JVM extractors in `core.document` (JVM-tested).
 *
 * Legacy binary .xls is honestly reported unsupported rather than faked. Output is capped to fit the
 * brain's context window; [ExtractedDoc.truncated] says so out loud. The whole load runs on
 * Dispatchers.IO — PdfRenderer + OCR are blocking.
 */
class DocumentLoader(private val context: Context) {

    private val ocrControl: OcrControl by lazy { OcrControl(context) }

    companion object {
        /** Maximum PDF pages OCR'd per load (bounded RAM + time on-device). */
        private const val MAX_PDF_PAGES = 8
        /** Render PDF pages to ~this width for OCR (smaller = faster, bounded bitmap memory). */
        private const val PDF_RENDER_TARGET_WIDTH = 1100
    }

    suspend fun load(uri: Uri, mimeType: String?, displayName: String? = null): Result<ExtractedDoc> = withContext(Dispatchers.IO) {
        val jobContext = currentCoroutineContext()
        val checkCancelled = { jobContext.ensureActive() }
        try {
            val name = displayName ?: queryDisplayName(uri) ?: "document"
            val kind = classify(mimeType, name)
            val resolver = context.contentResolver
            val (text, pages, truncated) = when (kind) {
                DocKind.PDF -> {
                    // Bounded private staging also handles non-seekable document providers.
                    val temp = File.createTempFile("document-", ".pdf", context.cacheDir)
                    try {
                        resolver.openInputStream(uri)?.use { input ->
                            temp.outputStream().use { out ->
                                val buffer = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    checkCancelled()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    require(total <= BoundedDocumentInput.MAX_PDF_BYTES) { "PDF exceeds 32 MB input limit" }
                                    out.write(buffer, 0, n)
                                }
                            }
                        } ?: throw IOException("Could not open PDF")
                        ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { extractPdf(it) }
                    } finally { temp.delete() }
                }
                DocKind.IMAGE -> {
                    resolver.openInputStream(uri)?.use { extractImage(it) }
                        ?: throw java.io.IOException("Could not open the image")
                }
                DocKind.XLSX -> {
                    resolver.openInputStream(uri)?.use { textResult(XlsxTextExtractor.extract(it, PlainTextExtractor.DEFAULT_MAX_CHARS + 2, checkCancelled)) }
                        ?: throw java.io.IOException("Could not open the spreadsheet")
                }
                DocKind.DOCX -> {
                    resolver.openInputStream(uri)?.use { stream ->
                        DocxTemplateProcessor.extractBounded(BoundedDocumentInput.read(stream, BoundedDocumentInput.MAX_OFFICE_BYTES, checkCancelled), checkCancelled = checkCancelled).let { Triple(it.text, 0, it.truncated) }
                    } ?: throw java.io.IOException("Could not open the DOCX file")
                }
                DocKind.HTML -> {
                    resolver.openInputStream(uri)?.use { stream ->
                        textResult(HtmlTextExtractor.extract(BoundedDocumentInput.read(stream, BoundedDocumentInput.MAX_HTML_BYTES, checkCancelled).toString(Charsets.UTF_8), PlainTextExtractor.DEFAULT_MAX_CHARS + 2))
                    } ?: throw java.io.IOException("Could not open the HTML file")
                }
                DocKind.CSV, DocKind.TEXT -> {
                    resolver.openInputStream(uri)?.use { PlainTextExtractor.extractBounded(it, checkCancelled = checkCancelled).let { result -> Triple(result.text, 0, result.truncated) } }
                        ?: throw java.io.IOException("Could not open the text file")
                }
                DocKind.UNSUPPORTED -> throw UnsupportedOperationException(
                    "Unsupported file type. Use PDF, DOCX, image, Excel (.xlsx), HTML, CSV, or plain text."
                )
            }
            Result.Success(ExtractedDoc(name = name, text = text, kind = kind, pagesOrSheets = pages, truncated = truncated))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to read the document", e)
        }
    }

    private fun textResult(text: String): Triple<String, Int, Boolean> = Triple(
        PlainTextExtractor.cap(text, PlainTextExtractor.DEFAULT_MAX_CHARS), 0,
        text.length > PlainTextExtractor.DEFAULT_MAX_CHARS)

    private fun recognized(result: Result<String>): String = when (result) {
        is Result.Success -> result.data.trim()
        is Result.Error -> {
            (result.cause as? CancellationException)?.let { throw it }
            throw IOException("OCR failed; document extraction is incomplete", result.cause)
        }
    }

    /** Releases the OCR recognizer. Call when the loader is no longer needed (e.g. ViewModel onCleared). */
    fun release() {
        runCatching { ocrControl.release() }
    }

    private suspend fun extractPdf(pfd: ParcelFileDescriptor): Triple<String, Int, Boolean> =
        withContext(Dispatchers.IO) {
            val renderer = PdfRenderer(pfd)
            try {
                val sb = StringBuilder()
                var pages = 0
                val count = minOf(renderer.pageCount, MAX_PDF_PAGES)
                for (i in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    if (sb.length >= PlainTextExtractor.DEFAULT_MAX_CHARS) break
                    renderer.openPage(i).use { page ->
                        val scale = minOf(PDF_RENDER_TARGET_WIDTH.toFloat() / page.width.coerceAtLeast(1), PDF_RENDER_TARGET_WIDTH.toFloat() / page.height.coerceAtLeast(1), 1f)
                        val w = (page.width * scale).toInt().coerceAtLeast(1)
                        val h = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val t = try {
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            currentCoroutineContext().ensureActive()
                            recognized(ocrControl.recognizeText(bmp))
                        } finally { bmp.recycle() }
                        currentCoroutineContext().ensureActive()
                        if (t.isNotBlank()) sb.append(t.take(PlainTextExtractor.DEFAULT_MAX_CHARS + 1 - sb.length)).append("\n\n")
                        pages++
                    }
                }
                val truncated = sb.length > PlainTextExtractor.DEFAULT_MAX_CHARS || pages < renderer.pageCount
                Triple(PlainTextExtractor.cap(sb.toString(), PlainTextExtractor.DEFAULT_MAX_CHARS), pages, truncated)
            } finally {
                renderer.close()
            }
        }

    private suspend fun extractImage(stream: java.io.InputStream): Triple<String, Int, Boolean> =
        withContext(Dispatchers.IO) {
            val jobContext = currentCoroutineContext()
            val bytes = BoundedDocumentInput.read(stream, BoundedDocumentInput.MAX_OFFICE_BYTES) { jobContext.ensureActive() }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            require(options.outWidth > 0 && options.outHeight > 0) { "Image cannot be decoded" }
            options.inSampleSize = 1
            while ((options.outWidth.toLong() / options.inSampleSize) * (options.outHeight / options.inSampleSize) > 4_000_000) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw IOException("Image cannot be decoded")
            val text = try { recognized(ocrControl.recognizeText(bmp)) } finally { bmp.recycle() }
            jobContext.ensureActive()
            textResult(text)
        }

    private fun classify(mimeType: String?, name: String): DocKind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            mimeType == "application/pdf" || ext == "pdf" -> DocKind.PDF
            mimeType?.startsWith("image/") == true ||
                ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "tiff") -> DocKind.IMAGE
            mimeType == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" || ext == "xlsx" -> DocKind.XLSX
            mimeType == DocumentFillEngine.DOCX_MIME || ext == "docx" -> DocKind.DOCX
            mimeType == "text/html" || ext == "html" || ext == "htm" -> DocKind.HTML
            mimeType == "text/csv" || ext == "csv" -> DocKind.CSV
            mimeType?.startsWith("text/") == true || ext in setOf("txt", "md", "log", "json", "xml") -> DocKind.TEXT
            else -> DocKind.UNSUPPORTED
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
