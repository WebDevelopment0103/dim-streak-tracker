package com.freeform.pdfstudio.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.util.Base64
import android.util.LruCache
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.ui.drawVectorItemAndroid
import com.freeform.pdfstudio.ui.getItemBounds
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PdfSearchHit(val pageIdx: Int, val snippet: String)

class NativePdfEngine {
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderMutex = Mutex()
    private var pdfBoxInitialized = false

    // Bounded 42 MB GPU-safe bitmap LRU cache for rendered pages
    private val bitmapCache = object : LruCache<String, Bitmap>(42 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    var pageCount: Int = 0
        private set

    suspend fun openPdf(file: File): List<PageDraft> = withContext(Dispatchers.IO) {
        close()
        renderMutex.withLock {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(fd)
            pfd = fd
            renderer = r
            pageCount = r.pageCount
            val pages = ArrayList<PageDraft>(r.pageCount)
            if (r.pageCount > 0) {
                r.openPage(0).use { first ->
                    val w = first.width.toFloat().coerceAtLeast(100f)
                    val h = first.height.toFloat().coerceAtLeast(100f)
                    for (i in 1..r.pageCount) {
                        pages.add(PageDraft(pageNum = i, rotation = 0, baseW = w, baseH = h))
                    }
                }
            }
            pages
        }
    }

    fun getCachedPage(pageIdx: Int, rotation: Int, targetW: Int): Bitmap? {
        return bitmapCache.get("${pageIdx}_${rotation}_$targetW")
    }

    suspend fun renderPage(pageIdx: Int, rotation: Int, targetW: Int): Bitmap? = withContext(Dispatchers.Default) {
        val key = "${pageIdx}_${rotation}_$targetW"
        bitmapCache.get(key)?.let { if (!it.isRecycled) return@withContext it }
        renderMutex.withLock {
            bitmapCache.get(key)?.let { if (!it.isRecycled) return@withContext it }
            val r = renderer ?: return@withContext null
            if (pageIdx !in 0 until r.pageCount) return@withContext null
            r.openPage(pageIdx).use { page ->
                val rawW = if (rotation == 90 || rotation == 270) page.height else page.width
                val rawH = if (rotation == 90 || rotation == 270) page.width else page.height
                val outW = targetW.coerceIn(140, 1600)
                val outH = ((rawH.toFloat() / rawW.coerceAtLeast(1)) * outW).roundToInt().coerceAtLeast(1)

                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)

                val m = Matrix()
                val scale = outW.toFloat() / rawW.coerceAtLeast(1)
                when (rotation) {
                    90 -> {
                        m.postRotate(90f)
                        m.postTranslate(rawW.toFloat(), 0f)
                    }
                    180 -> {
                        m.postRotate(180f)
                        m.postTranslate(rawW.toFloat(), rawH.toFloat())
                    }
                    270 -> {
                        m.postRotate(270f)
                        m.postTranslate(0f, rawH.toFloat())
                    }
                }
                m.postScale(scale, scale)

                page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmapCache.put(key, bmp)
                bmp
            }
        }
    }

    suspend fun generateFirstPageThumbDataUrl(): String = withContext(Dispatchers.Default) {
        val bmp = renderPage(0, 0, 220) ?: return@withContext ""
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 72, baos)
        "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun ensurePdfBox(context: Context) {
        if (!pdfBoxInitialized) {
            PDFBoxResourceLoader.init(context.applicationContext)
            pdfBoxInitialized = true
        }
    }

    suspend fun searchTextInPdf(context: Context, file: File?, query: String): List<PdfSearchHit> =
        withContext(Dispatchers.IO) {
            val q = query.trim().lowercase()
            if (q.isEmpty() || file == null || !file.exists()) return@withContext emptyList()
            ensurePdfBox(context)
            val hits = mutableListOf<PdfSearchHit>()
            try {
                PDDocument.load(file).use { doc ->
                    val stripper = PDFTextStripper()
                    val total = doc.numberOfPages
                    for (p in 1..total) {
                        stripper.startPage = p
                        stripper.endPage = p
                        val text = stripper.getText(doc)
                        val lower = text.lowercase()
                        var idx = lower.indexOf(q)
                        while (idx >= 0) {
                            val s = max(0, idx - 24)
                            val e = min(text.length, idx + q.length + 32)
                            val snip = text.substring(s, e).replace('\n', ' ').trim()
                            hits.add(PdfSearchHit(p - 1, snip))
                            if (hits.size >= 150) return@use
                            idx = lower.indexOf(q, idx + q.length)
                        }
                    }
                }
            } catch (_: Throwable) {}
            hits
        }

    suspend fun extractPageText(context: Context, file: File?, pageIdx: Int): String =
        withContext(Dispatchers.IO) {
            if (file == null || !file.exists()) return@withContext ""
            ensurePdfBox(context)
            try {
                PDDocument.load(file).use { doc ->
                    val p = (pageIdx + 1).coerceIn(1, doc.numberOfPages.coerceAtLeast(1))
                    val stripper = PDFTextStripper().apply {
                        startPage = p
                        endPage = p
                    }
                    stripper.getText(doc).trim()
                }
            } catch (_: Throwable) {
                ""
            }
        }

    suspend fun exportAnnotatedPdf(
        sourceFile: File?,
        pages: List<PageDraft>,
        outStream: OutputStream
    ) = withContext(Dispatchers.IO) {
        val outDoc = PdfDocument()
        var tempPfd: ParcelFileDescriptor? = null
        var tempRenderer: PdfRenderer? = null
        try {
            if (sourceFile != null && sourceFile.exists()) {
                tempPfd = ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
                tempRenderer = PdfRenderer(tempPfd)
            }
            val scale = 2f
            for (i in pages.indices) {
                val p = pages[i]
                // Union bounds of PDF sheet [0..baseW, 0..baseH] and margin annotations (same as desktop)
                var minX = 0f
                var minY = 0f
                var maxX = p.baseW
                var maxY = p.baseH
                for (it in p.items) {
                    val b = getItemBounds(it)
                    minX = min(minX, b.minX)
                    minY = min(minY, b.minY)
                    maxX = max(maxX, b.maxX)
                    maxY = max(maxY, b.maxY)
                }
                val outW = ceil((maxX - minX).toDouble()).toInt().coerceAtLeast(100)
                val outH = ceil((maxY - minY).toDouble()).toInt().coerceAtLeast(100)
                val wPx = (outW * scale).roundToInt()
                val hPx = (outH * scale).roundToInt()

                val pageInfo = PdfDocument.PageInfo.Builder(wPx, hPx, i + 1).create()
                val pdfPage = outDoc.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.drawColor(Color.WHITE)

                val sheetW = (p.baseW * scale).roundToInt().coerceAtLeast(10)
                val sheetH = (p.baseH * scale).roundToInt().coerceAtLeast(10)
                val sheetLeft = (-minX * scale)
                val sheetTop = (-minY * scale)

                if (tempRenderer != null && i < tempRenderer.pageCount) {
                    tempRenderer.openPage(i).use { srcPage ->
                        val bmp = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        val m = Matrix()
                        val rawW = if (p.rotation == 90 || p.rotation == 270) srcPage.height else srcPage.width
                        val rawH = if (p.rotation == 90 || p.rotation == 270) srcPage.width else srcPage.height
                        when (p.rotation) {
                            90 -> { m.postRotate(90f); m.postTranslate(rawW.toFloat(), 0f) }
                            180 -> { m.postRotate(180f); m.postTranslate(rawW.toFloat(), rawH.toFloat()) }
                            270 -> { m.postRotate(270f); m.postTranslate(0f, rawH.toFloat()) }
                        }
                        m.postScale(sheetW.toFloat() / rawW.coerceAtLeast(1), sheetH.toFloat() / rawH.coerceAtLeast(1))
                        srcPage.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        canvas.drawBitmap(bmp, sheetLeft, sheetTop, null)
                        bmp.recycle()
                    }
                }

                canvas.save()
                canvas.scale(scale, scale)
                canvas.translate(-minX, -minY)
                for (item in p.items) {
                    drawVectorItemAndroid(canvas, item)
                }
                canvas.restore()
                outDoc.finishPage(pdfPage)
            }
            outDoc.writeTo(outStream)
        } finally {
            outDoc.close()
            try { tempRenderer?.close() } catch (_: Throwable) {}
            try { tempPfd?.close() } catch (_: Throwable) {}
        }
    }

    fun printDocument(context: Context, docTitle: String, pdfFileToPrint: File) {
        val pm = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(docTitle)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                    .build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                try {
                    pdfFileToPrint.inputStream().use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            input.copyTo(output)
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Throwable) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        pm.print(docTitle, adapter, PrintAttributes.Builder().build())
    }

    fun clearCache() {
        bitmapCache.evictAll()
    }

    fun close() {
        bitmapCache.evictAll()
        pageCount = 0
        try { renderer?.close() } catch (_: Throwable) {}
        try { pfd?.close() } catch (_: Throwable) {}
        renderer = null
        pfd = null
    }
}
