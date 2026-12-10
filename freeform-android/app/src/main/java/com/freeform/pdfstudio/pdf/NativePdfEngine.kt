package com.freeform.pdfstudio.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.LruCache
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.ui.drawVectorItemAndroid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.roundToInt

class NativePdfEngine {
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val renderMutex = Mutex()
    private val blankThumbCache = mutableMapOf<String, Bitmap>()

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
                val outW = targetW.coerceIn(240, 1600)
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

    fun clearCache() {
        bitmapCache.evictAll()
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
                val wPx = (p.baseW * scale).roundToInt().coerceAtLeast(100)
                val hPx = (p.baseH * scale).roundToInt().coerceAtLeast(100)
                val pageInfo = PdfDocument.PageInfo.Builder(wPx, hPx, i + 1).create()
                val pdfPage = outDoc.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.drawColor(Color.WHITE)

                if (tempRenderer != null && i < tempRenderer.pageCount) {
                    tempRenderer.openPage(i).use { srcPage ->
                        val bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        val m = Matrix()
                        val rawW = if (p.rotation == 90 || p.rotation == 270) srcPage.height else srcPage.width
                        val rawH = if (p.rotation == 90 || p.rotation == 270) srcPage.width else srcPage.height
                        when (p.rotation) {
                            90 -> { m.postRotate(90f); m.postTranslate(rawW.toFloat(), 0f) }
                            180 -> { m.postRotate(180f); m.postTranslate(rawW.toFloat(), rawH.toFloat()) }
                            270 -> { m.postRotate(270f); m.postTranslate(0f, rawH.toFloat()) }
                        }
                        m.postScale(wPx.toFloat() / rawW.coerceAtLeast(1), hPx.toFloat() / rawH.coerceAtLeast(1))
                        srcPage.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        canvas.drawBitmap(bmp, 0f, 0f, null)
                        bmp.recycle()
                    }
                }

                canvas.save()
                canvas.scale(scale, scale)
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

    fun close() {
        bitmapCache.evictAll()
        blankThumbCache.clear()
        pageCount = 0
        try { renderer?.close() } catch (_: Throwable) {}
        try { pfd?.close() } catch (_: Throwable) {}
        renderer = null
        pfd = null
    }
}
