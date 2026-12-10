package com.freeform.pdfstudio.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import android.util.LruCache
import com.freeform.pdfstudio.model.DrawItem
import com.freeform.pdfstudio.model.PointPt
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class ItemBounds(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float)

private val imageBitmapCache = object : LruCache<Int, Bitmap>(16 * 1024) {
    override fun sizeOf(key: Int, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

fun decodeDataUrlBitmap(src: String): Bitmap? {
    if (src.isBlank()) return null
    val key = src.hashCode()
    imageBitmapCache.get(key)?.let { if (!it.isRecycled) return it }
    val b64 = src.substringAfter("base64,", src)
    return runCatching {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
            imageBitmapCache.put(key, it)
        }
    }.getOrNull()
}

fun parseColorSafe(hex: String, alphaFraction: Float = 1f): Int {
    val base = try {
        Color.parseColor(hex)
    } catch (_: Throwable) {
        Color.BLACK
    }
    val a = ((Color.alpha(base) * alphaFraction).toInt()).coerceIn(0, 255)
    return Color.argb(a, Color.red(base), Color.green(base), Color.blue(base))
}

fun wrapTextLines(paint: Paint, item: DrawItem): List<String> {
    paint.textSize = item.width
    paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    val raw = item.text.split("\n")
    if (item.boxWidth < 40f) return raw
    val out = mutableListOf<String>()
    for (line in raw) {
        var cur = ""
        for (word in line.split(Regex("\\s+"))) {
            val test = if (cur.isEmpty()) word else "$cur $word"
            if (paint.measureText(test) > item.boxWidth && cur.isNotEmpty()) {
                out.add(cur)
                cur = word
            } else {
                cur = test
            }
        }
        out.add(cur)
    }
    return out
}

fun getItemBounds(item: DrawItem): ItemBounds {
    if ((item.type == "pen" || item.type == "highlighter" || item.type == "poly") && item.points.isNotEmpty()) {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in item.points) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        val pad = item.width / 2f + 6f
        return ItemBounds(minX - pad, minY - pad, maxX + pad, maxY + pad)
    }
    if (item.type == "text") {
        val paint = Paint().apply {
            textSize = item.width
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val lines = wrapTextLines(paint, item)
        var maxW = 0f
        for (ln in lines) maxW = max(maxW, paint.measureText(ln))
        if (item.boxWidth > maxW) maxW = item.boxWidth
        val lh = item.width * 1.28f
        val textH = item.width + (lines.size - 1).coerceAtLeast(0) * lh + 8f
        val h = max(textH, item.boxHeight)
        return ItemBounds(
            minX = item.x1 - 6f,
            minY = item.y1 - item.width,
            maxX = item.x1 + max(48f, maxW) + 6f,
            maxY = (item.y1 - item.width) + h
        )
    }
    val pad = if (item.type == "image") 0f else (item.width / 2f + 6f)
    return ItemBounds(
        min(item.x1, item.x2) - pad,
        min(item.y1, item.y2) - pad,
        max(item.x1, item.x2) + pad,
        max(item.y1, item.y2) + pad
    )
}

fun pointLineDist(p: PointPt, a: PointPt, b: PointPt): Float {
    val l2 = (b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)
    if (l2 == 0f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
    val t = (((p.x - a.x) * (b.x - a.x) + (p.y - a.y) * (b.y - a.y)) / l2).coerceIn(0f, 1f)
    return hypot((p.x - (a.x + t * (b.x - a.x))).toDouble(), (p.y - (a.y + t * (b.y - a.y))).toDouble()).toFloat()
}

fun hitTestDrawItem(item: DrawItem, pt: PointPt, radius: Float): Boolean {
    if ((item.type == "pen" || item.type == "highlighter") && item.points.isNotEmpty()) {
        val tol = radius + item.width / 2f
        for (i in item.points.indices) {
            if (hypot((item.points[i].x - pt.x).toDouble(), (item.points[i].y - pt.y).toDouble()) <= tol) return true
            if (i > 0 && pointLineDist(pt, item.points[i - 1], item.points[i]) <= tol) return true
        }
        return false
    }
    if (item.type == "line" || item.type == "arrow") {
        return pointLineDist(pt, PointPt(item.x1, item.y1), PointPt(item.x2, item.y2)) <= radius + item.width / 2f
    }
    val b = getItemBounds(item)
    return pt.x in (b.minX - radius)..(b.maxX + radius) && pt.y in (b.minY - radius)..(b.maxY + radius)
}

fun drawVectorItemAndroid(canvas: Canvas, item: DrawItem) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = parseColorSafe(item.color, item.alpha)
        strokeWidth = item.width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        style = Paint.Style.STROKE
    }

    when (item.type) {
        "pen", "highlighter" -> {
            val pts = item.points
            if (pts.isEmpty()) return
            if (pts.size == 1) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(pts[0].x, pts[0].y, item.width / 2f, paint)
            } else {
                val path = Path()
                path.moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size - 1) {
                    val mx = (pts[i].x + pts[i + 1].x) / 2f
                    val my = (pts[i].y + pts[i + 1].y) / 2f
                    path.quadTo(pts[i].x, pts[i].y, mx, my)
                }
                path.lineTo(pts.last().x, pts.last().y)
                canvas.drawPath(path, paint)
            }
        }
        "line" -> canvas.drawLine(item.x1, item.y1, item.x2, item.y2, paint)
        "arrow" -> {
            canvas.drawLine(item.x1, item.y1, item.x2, item.y2, paint)
            val ang = atan2((item.y2 - item.y1).toDouble(), (item.x2 - item.x1).toDouble())
            val hl = max(14f, item.width * 3.2f)
            canvas.drawLine(
                item.x2, item.y2,
                item.x2 - (hl * cos(ang - Math.PI / 6)).toFloat(),
                item.y2 - (hl * sin(ang - Math.PI / 6)).toFloat(),
                paint
            )
            canvas.drawLine(
                item.x2, item.y2,
                item.x2 - (hl * cos(ang + Math.PI / 6)).toFloat(),
                item.y2 - (hl * sin(ang + Math.PI / 6)).toFloat(),
                paint
            )
        }
        "rect", "roundRect" -> {
            val rect = RectF(min(item.x1, item.x2), min(item.y1, item.y2), max(item.x1, item.x2), max(item.y1, item.y2))
            if (item.filled) {
                paint.style = Paint.Style.FILL
                paint.color = parseColorSafe(item.color, 0.25f)
                if (item.type == "roundRect") canvas.drawRoundRect(rect, 14f, 14f, paint) else canvas.drawRect(rect, paint)
                paint.style = Paint.Style.STROKE
                paint.color = parseColorSafe(item.color, item.alpha)
            }
            if (item.type == "roundRect") canvas.drawRoundRect(rect, 14f, 14f, paint) else canvas.drawRect(rect, paint)
        }
        "circle" -> {
            val rect = RectF(min(item.x1, item.x2), min(item.y1, item.y2), max(item.x1, item.x2), max(item.y1, item.y2))
            if (item.filled) {
                paint.style = Paint.Style.FILL
                paint.color = parseColorSafe(item.color, 0.25f)
                canvas.drawOval(rect, paint)
                paint.style = Paint.Style.STROKE
                paint.color = parseColorSafe(item.color, item.alpha)
            }
            canvas.drawOval(rect, paint)
        }
        "triangle" -> {
            val topX = (item.x1 + item.x2) / 2f
            val path = Path().apply {
                moveTo(topX, min(item.y1, item.y2))
                lineTo(max(item.x1, item.x2), max(item.y1, item.y2))
                lineTo(min(item.x1, item.x2), max(item.y1, item.y2))
                close()
            }
            if (item.filled) {
                paint.style = Paint.Style.FILL
                paint.color = parseColorSafe(item.color, 0.25f)
                canvas.drawPath(path, paint)
                paint.style = Paint.Style.STROKE
                paint.color = parseColorSafe(item.color, item.alpha)
            }
            canvas.drawPath(path, paint)
        }
        "poly" -> {
            if (item.points.size >= 3) {
                val path = Path()
                path.moveTo(item.points[0].x, item.points[0].y)
                for (i in 1 until item.points.size) path.lineTo(item.points[i].x, item.points[i].y)
                path.close()
                if (item.filled) {
                    paint.style = Paint.Style.FILL
                    paint.color = parseColorSafe(item.color, 0.25f)
                    canvas.drawPath(path, paint)
                    paint.style = Paint.Style.STROKE
                    paint.color = parseColorSafe(item.color, item.alpha)
                }
                canvas.drawPath(path, paint)
            }
        }
        "text" -> {
            paint.style = Paint.Style.FILL
            val lines = wrapTextLines(paint, item)
            val lh = item.width * 1.28f
            for (i in lines.indices) canvas.drawText(lines[i], item.x1, item.y1 + i * lh, paint)
        }
        "image" -> {
            val bmp = decodeDataUrlBitmap(item.src) ?: return
            val dst = RectF(min(item.x1, item.x2), min(item.y1, item.y2), max(item.x1, item.x2), max(item.y1, item.y2))
            canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
}

private fun rdpSimplify(pts: List<PointPt>, eps: Float): List<PointPt> {
    if (pts.size < 3) return pts
    var dmax = 0f
    var idx = 0
    val end = pts.lastIndex
    for (i in 1 until end) {
        val d = pointLineDist(pts[i], pts[0], pts[end])
        if (d > dmax) { dmax = d; idx = i }
    }
    return if (dmax > eps) {
        rdpSimplify(pts.subList(0, idx + 1), eps).dropLast(1) + rdpSimplify(pts.subList(idx, pts.size), eps)
    } else {
        listOf(pts.first(), pts.last())
    }
}

fun detectSmartShapeNative(pts: List<PointPt>, color: String, width: Float, alpha: Float): DrawItem? {
    if (pts.size < 6) return null
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var len = 0f
    for (i in pts.indices) {
        val p = pts[i]
        if (p.x < minX) minX = p.x
        if (p.y < minY) minY = p.y
        if (p.x > maxX) maxX = p.x
        if (p.y > maxY) maxY = p.y
        if (i > 0) len += hypot((p.x - pts[i - 1].x).toDouble(), (p.y - pts[i - 1].y).toDouble()).toFloat()
    }
    val w = maxX - minX
    val h = maxY - minY
    val diag = hypot(w.toDouble(), h.toDouble()).toFloat()
    if (diag < 22f || len < 24f) return null

    val s = pts.first()
    val e = pts.last()
    val se = hypot((e.x - s.x).toDouble(), (e.y - s.y).toDouble()).toFloat()
    var maxDev = 0f
    for (p in pts) maxDev = max(maxDev, pointLineDist(p, s, e))
    if (se > diag * 0.72f && maxDev < max(10f, se * 0.09f)) {
        return DrawItem(type = "line", color = color, width = width, alpha = alpha, x1 = s.x, y1 = s.y, x2 = e.x, y2 = e.y)
    }
    if (se >= diag * 0.34f) return null

    // Circle / Ellipse check
    if (w > 16f && h > 16f) {
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val rx = (w / 2f).coerceAtLeast(1f)
        val ry = (h / 2f).coerceAtLeast(1f)
        var err = 0.0
        for (p in pts) err += abs(hypot(((p.x - cx) / rx).toDouble(), ((p.y - cy) / ry).toDouble()) - 1.0)
        if (err / pts.size < 0.16) {
            return if (min(rx, ry) / max(rx, ry) > 0.82f) {
                val r = (rx + ry) / 2f
                DrawItem(type = "circle", color = color, width = width, alpha = alpha, x1 = cx - r, y1 = cy - r, x2 = cx + r, y2 = cy + r)
            } else {
                DrawItem(type = "circle", color = color, width = width, alpha = alpha, x1 = minX, y1 = minY, x2 = maxX, y2 = maxY)
            }
        }
    }

    // Triangle / Rectangle simplification (same algorithm as desktop pdf-editor.html)
    val simplified = rdpSimplify(pts + listOf(pts.first()), diag * 0.065f).toMutableList()
    if (simplified.size > 1 && hypot((simplified.first().x - simplified.last().x).toDouble(), (simplified.first().y - simplified.last().y).toDouble()) < diag * 0.12) {
        simplified.removeAt(simplified.lastIndex)
    }
    if (simplified.size == 3) {
        return DrawItem(type = "poly", color = color, width = width, alpha = alpha, points = simplified)
    }
    if (simplified.size == 4) {
        var rectErr = 0f
        for (p in pts) {
            val dx = min(abs(p.x - minX), abs(p.x - maxX))
            val dy = min(abs(p.y - minY), abs(p.y - maxY))
            rectErr += min(dx, dy)
        }
        return if (rectErr / pts.size < diag * 0.06f) {
            DrawItem(type = "rect", color = color, width = width, alpha = alpha, x1 = minX, y1 = minY, x2 = maxX, y2 = maxY)
        } else {
            DrawItem(type = "poly", color = color, width = width, alpha = alpha, points = simplified)
        }
    }
    return null
}

fun translateDrawItem(item: DrawItem, dx: Float, dy: Float): DrawItem {
    return item.copy(
        x1 = item.x1 + dx,
        y1 = item.y1 + dy,
        x2 = item.x2 + dx,
        y2 = item.y2 + dy,
        points = item.points.map { PointPt(it.x + dx, it.y + dy) }
    )
}

fun rotateItem90CW(item: DrawItem, oldH: Float): DrawItem {
    val newPts = item.points.map { PointPt(oldH - it.y, it.x) }
    val nx1 = oldH - item.y1
    val ny1 = item.x1
    val nx2 = oldH - item.y2
    val ny2 = item.x2
    return item.copy(
        points = newPts,
        x1 = nx1,
        y1 = ny1,
        x2 = nx2,
        y2 = ny2
    )
}
