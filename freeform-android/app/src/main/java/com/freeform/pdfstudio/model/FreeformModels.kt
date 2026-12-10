package com.freeform.pdfstudio.model

import org.json.JSONArray
import org.json.JSONObject

data class PointPt(
    val x: Float,
    val y: Float
)

data class DrawItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: String, // "pen" | "highlighter" | "line" | "arrow" | "rect" | "roundRect" | "circle" | "poly" | "text" | "image"
    val color: String = "#111111",
    val width: Float = 4f,
    val alpha: Float = 1f,
    val filled: Boolean = false,
    val x1: Float = 0f,
    val y1: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val points: List<PointPt> = emptyList(),
    val text: String = "",
    val boxWidth: Float = 220f,
    val boxHeight: Float = 0f,
    val src: String = ""
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("type", type)
        o.put("color", color)
        o.put("width", width.toDouble())
        o.put("alpha", alpha.toDouble())
        if (filled) o.put("filled", true)
        if (points.isNotEmpty()) {
            val arr = JSONArray()
            for (p in points) {
                arr.put(JSONObject().apply {
                    put("x", p.x.toDouble())
                    put("y", p.y.toDouble())
                })
            }
            o.put("points", arr)
        }
        if (type != "pen" && type != "highlighter" && type != "poly") {
            o.put("x1", x1.toDouble())
            o.put("y1", y1.toDouble())
            if (type != "text") {
                o.put("x2", x2.toDouble())
                o.put("y2", y2.toDouble())
            }
        }
        if (type == "text") {
            o.put("x1", x1.toDouble())
            o.put("y1", y1.toDouble())
            o.put("text", text)
            o.put("boxWidth", boxWidth.toDouble())
            if (boxHeight > 0f) o.put("boxHeight", boxHeight.toDouble())
        }
        if (type == "image" && src.isNotEmpty()) {
            o.put("src", src)
        }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): DrawItem {
            val type = o.optString("type", "pen")
            val pts = mutableListOf<PointPt>()
            val arr = o.optJSONArray("points")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val po = arr.optJSONObject(i) ?: continue
                    pts.add(PointPt(po.optDouble("x", 0.0).toFloat(), po.optDouble("y", 0.0).toFloat()))
                }
            }
            return DrawItem(
                type = type,
                color = o.optString("color", "#111111"),
                width = o.optDouble("width", 4.0).toFloat(),
                alpha = o.optDouble("alpha", 1.0).toFloat(),
                filled = o.optBoolean("filled", false),
                x1 = o.optDouble("x1", 0.0).toFloat(),
                y1 = o.optDouble("y1", 0.0).toFloat(),
                x2 = o.optDouble("x2", 0.0).toFloat(),
                y2 = o.optDouble("y2", 0.0).toFloat(),
                points = pts,
                text = o.optString("text", ""),
                boxWidth = o.optDouble("boxWidth", 220.0).toFloat(),
                boxHeight = o.optDouble("boxHeight", 0.0).toFloat(),
                src = o.optString("src", "")
            )
        }

        fun listToJsonString(items: List<DrawItem>): String {
            val arr = JSONArray()
            for (it in items) arr.put(it.toJson())
            return arr.toString()
        }

        fun listFromJsonString(json: String?): MutableList<DrawItem> {
            if (json.isNullOrBlank()) return mutableListOf()
            return try {
                val arr = JSONArray(json)
                MutableList(arr.length()) { idx -> fromJson(arr.getJSONObject(idx)) }
            } catch (_: Throwable) {
                mutableListOf()
            }
        }
    }
}

data class PageDraft(
    val pageNum: Int,
    var rotation: Int = 0,
    var baseW: Float = 900f,
    var baseH: Float = 1200f,
    val items: MutableList<DrawItem> = mutableListOf()
)

data class DocMeta(
    val docKey: String,
    var title: String,
    val isBlank: Boolean,
    var numPages: Int = 1,
    var sizeBytes: Long = 0L,
    var category: String = "",
    var favorite: Boolean = false,
    var thumbDataUrl: String = "",
    var storagePath: String = "",
    var updatedAt: Long = System.currentTimeMillis()
)

data class SupabaseConfig(
    val url: String = "",
    val anonKey: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val userId: String = "",
    val userEmail: String = ""
) {
    val isConfigured: Boolean get() = url.isNotBlank() && anonKey.isNotBlank()
    val isSignedIn: Boolean get() = isConfigured && accessToken.isNotBlank() && userId.isNotBlank()
}

enum class EditorTool {
    MOVE, PEN, HIGHLIGHTER, SHAPE, TEXT, ERASER
}
