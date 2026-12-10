package com.freeform.pdfstudio.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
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
        for (ln in lines) {
            maxW = max(maxW, paint.measureText(ln))
        }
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
    val pad = item.width / 2f + 6f
    return ItemBounds(
        min(item.x1, item.x2) - pad,
        min(item.y1, item.y2) - pad,
        max(item.x1, item.x2) + pad,
        max(item.y1, item.y2) + pad
    )
}

fun hitTestDrawItem(item: DrawItem, pt: PointPt, radius: Float): Boolean {
    if ((item.type == "pen" || item.type == "highlighter") && item.points.isNotEmpty()) {
        val tol = radius + item.width / 2f
        for (p in item.points) {
            if (hypot((p.x - pt.x).toDouble(), (p.y - pt.y).toDouble()) <= tol) return true
        }
        return false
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
                canvas.drawRoundRect(rect, 10f, 10f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = parseColorSafe(item.color, item.alpha)
            }
            if (item.type == "roundRect") canvas.drawRoundRect(rect, 14f, 14f, paint)
            else canvas.drawRect(rect, paint)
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
        "poly" -> {
            if (item.points.size >= 3) {
                val path = Path()
                path.moveTo(item.points[0].x, item.points[0].y)
                for (i in 1 until item.points.size) path.lineTo(item.points[i].x, item.points[i].y)
                path.close()
                canvas.drawPath(path, paint)
            }
        }
        "text" -> {
            paint.style = Paint.Style.FILL
            val lines = wrapTextLines(paint, item)
            val lh = item.width * 1.28f
            for (i in lines.indices) {
                canvas.drawText(lines[i], item.x1, item.y1 + i * lh, paint)
            }
        }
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
    val l2 = (e.x - s.x) * (e.x - s.x) + (e.y - s.y) * (e.y - s.y)
    var maxDev = 0f
    for (p in pts) {
        val t = if (l2 > 0f) (((p.x - s.x) * (e.x - s.x) + (p.y - s.y) * (e.y - s.y)) / l2).coerceIn(0f, 1f) else 0f
        val d = hypot((p.x - (s.x + t * (e.x - s.x))).toDouble(), (p.y - (s.y + t * (e.y - s.y))).toDouble()).toFloat()
        if (d > maxDev) maxDev = d
    }
    if (se > diag * 0.72f && maxDev < max(10f, se * 0.09f)) {
        return DrawItem(type = "line", color = color, width = width, alpha = alpha, x1 = s.x, y1 = s.y, x2 = e.x, y2 = e.y)
    }
    if (se < diag * 0.34f && w > 16f && h > 16f) {
        val cx = (minX + maxX) / 2f
        val cy = (minY + maxY) / 2f
        val rx = (w / 2f).coerceAtLeast(1f)
        val ry = (h / 2f).coerceAtLeast(1f)
        var err = 0.0
        for (p in pts) {
            err += abs(hypot(((p.x - cx) / rx).toDouble(), ((p.y - cy) / ry).toDouble()) - 1.0)
        }
        if (err / pts.size < 0.17) {
            return DrawItem(type = "circle", color = color, width = width, alpha = alpha, x1 = minX, y1 = minY, x2 = maxX, y2 = maxY)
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
