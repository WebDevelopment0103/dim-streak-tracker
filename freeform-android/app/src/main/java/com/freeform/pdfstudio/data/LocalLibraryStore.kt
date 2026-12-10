package com.freeform.pdfstudio.data

import android.content.Context
import com.freeform.pdfstudio.model.DocMeta
import com.freeform.pdfstudio.model.DrawItem
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.model.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

class LocalLibraryStore(private val context: Context) {
    private val rootDir = File(context.filesDir, "freeform_data").apply { mkdirs() }
    private val pdfsDir = File(rootDir, "pdfs").apply { mkdirs() }
    private val draftsDir = File(rootDir, "drafts").apply { mkdirs() }
    private val docsFile = File(rootDir, "docs.json")
    private val prefs = context.getSharedPreferences("freeform_prefs", Context.MODE_PRIVATE)

    fun getPdfFile(docKey: String): File {
        val safe = docKey.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120)
        return File(pdfsDir, "$safe.pdf")
    }

    private fun getDraftFile(docKey: String): File {
        val safe = docKey.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120)
        return File(draftsDir, "$safe.json")
    }

    suspend fun copyStreamToPdfFile(docKey: String, input: InputStream): File = withContext(Dispatchers.IO) {
        val out = getPdfFile(docKey)
        input.use { src ->
            out.outputStream().use { dst -> src.copyTo(dst) }
        }
        out
    }

    suspend fun loadAllDocs(): List<DocMeta> = withContext(Dispatchers.IO) {
        if (!docsFile.exists()) return@withContext emptyList()
        return@withContext try {
            val arr = JSONArray(docsFile.readText())
            val list = mutableListOf<DocMeta>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    DocMeta(
                        docKey = o.getString("docKey"),
                        title = o.optString("title", "Sənəd"),
                        isBlank = o.optBoolean("isBlank", false),
                        numPages = o.optInt("numPages", 1),
                        sizeBytes = o.optLong("sizeBytes", 0L),
                        category = o.optString("category", ""),
                        favorite = o.optBoolean("favorite", false),
                        thumbDataUrl = o.optString("thumbDataUrl", ""),
                        storagePath = o.optString("storagePath", ""),
                        updatedAt = o.optLong("updatedAt", 0L)
                    )
                )
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    suspend fun upsertDoc(meta: DocMeta) = withContext(Dispatchers.IO) {
        val current = loadAllDocs().toMutableList()
        val idx = current.indexOfFirst { it.docKey == meta.docKey }
        if (idx >= 0) current[idx] = meta else current.add(0, meta)
        saveDocsList(current.sortedByDescending { it.updatedAt })
    }

    suspend fun deleteDoc(docKey: String) = withContext(Dispatchers.IO) {
        val current = loadAllDocs().filterNot { it.docKey == docKey }
        saveDocsList(current)
        getDraftFile(docKey).delete()
        getPdfFile(docKey).delete()
    }

    private fun saveDocsList(list: List<DocMeta>) {
        val arr = JSONArray()
        for (m in list) {
            arr.put(JSONObject().apply {
                put("docKey", m.docKey)
                put("title", m.title)
                put("isBlank", m.isBlank)
                put("numPages", m.numPages)
                put("sizeBytes", m.sizeBytes)
                put("category", m.category)
                put("favorite", m.favorite)
                put("thumbDataUrl", m.thumbDataUrl)
                put("storagePath", m.storagePath)
                put("updatedAt", m.updatedAt)
            })
        }
        docsFile.writeText(arr.toString())
    }

    suspend fun loadDraft(docKey: String): Pair<Long, List<PageDraft>>? = withContext(Dispatchers.IO) {
        val f = getDraftFile(docKey)
        if (!f.exists()) return@withContext null
        return@withContext try {
            val root = JSONObject(f.readText())
            val ts = root.optLong("updatedAt", 0L)
            val arr = root.getJSONArray("pages")
            val pages = mutableListOf<PageDraft>()
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val itemsArr = p.optJSONArray("items")
                val items = mutableListOf<DrawItem>()
                if (itemsArr != null) {
                    for (j in 0 until itemsArr.length()) {
                        items.add(DrawItem.fromJson(itemsArr.getJSONObject(j)))
                    }
                }
                pages.add(
                    PageDraft(
                        pageNum = p.optInt("pageNum", i + 1),
                        rotation = p.optInt("rotation", 0),
                        baseW = p.optDouble("baseW", 900.0).toFloat(),
                        baseH = p.optDouble("baseH", 1200.0).toFloat(),
                        items = items
                    )
                )
            }
            ts to pages
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun saveDraft(docKey: String, pages: List<PageDraft>, updatedAt: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            val arr = JSONArray()
            for (p in pages) {
                val iArr = JSONArray()
                for (it in p.items) iArr.put(it.toJson())
                arr.put(JSONObject().apply {
                    put("pageNum", p.pageNum)
                    put("rotation", p.rotation)
                    put("baseW", p.baseW.toDouble())
                    put("baseH", p.baseH.toDouble())
                    put("items", iArr)
                })
            }
            val root = JSONObject().apply {
                put("docKey", docKey)
                put("updatedAt", updatedAt)
                put("pages", arr)
            }
            getDraftFile(docKey).writeText(root.toString())
        }

    fun getCategories(): List<String> {
        val raw = prefs.getString("categories_json", null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                val list = List(arr.length()) { arr.getString(it) }
                if (list.isNotEmpty()) return list
            } catch (_: Throwable) {}
        }
        return listOf("Dərs", "Sınaq", "İngilis dili", "Riyaziyyat")
    }

    fun addCategory(name: String) {
        val clean = name.trim().take(24)
        if (clean.isEmpty()) return
        val cur = getCategories().toMutableList()
        if (!cur.contains(clean)) {
            cur.add(clean)
            prefs.edit().putString("categories_json", JSONArray(cur).toString()).apply()
        }
    }

    fun getSupabaseConfig(): SupabaseConfig {
        return SupabaseConfig(
            url = prefs.getString("sb_url", "") ?: "",
            anonKey = prefs.getString("sb_key", "") ?: "",
            accessToken = prefs.getString("sb_access", "") ?: "",
            refreshToken = prefs.getString("sb_refresh", "") ?: "",
            userId = prefs.getString("sb_uid", "") ?: "",
            userEmail = prefs.getString("sb_email", "") ?: ""
        )
    }

    fun saveSupabaseConfig(cfg: SupabaseConfig) {
        prefs.edit()
            .putString("sb_url", cfg.url)
            .putString("sb_key", cfg.anonKey)
            .putString("sb_access", cfg.accessToken)
            .putString("sb_refresh", cfg.refreshToken)
            .putString("sb_uid", cfg.userId)
            .putString("sb_email", cfg.userEmail)
            .apply()
    }

    fun clearSupabaseSession() {
        prefs.edit()
            .remove("sb_access")
            .remove("sb_refresh")
            .remove("sb_uid")
            .remove("sb_email")
            .apply()
    }

    fun clearSupabaseAll() {
        prefs.edit()
            .remove("sb_url")
            .remove("sb_key")
            .remove("sb_access")
            .remove("sb_refresh")
            .remove("sb_uid")
            .remove("sb_email")
            .apply()
    }

    fun queueOfflineSync(docKey: String) {
        val set = (prefs.getStringSet("pending_sync", emptySet()) ?: emptySet()).toMutableSet()
        set.add(docKey)
        prefs.edit().putStringSet("pending_sync", set).apply()
    }

    fun popOfflineQueue(): Set<String> {
        val set = (prefs.getStringSet("pending_sync", emptySet()) ?: emptySet()).toSet()
        prefs.edit().remove("pending_sync").apply()
        return set
    }
}
