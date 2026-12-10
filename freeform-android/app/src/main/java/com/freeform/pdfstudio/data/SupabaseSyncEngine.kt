package com.freeform.pdfstudio.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.freeform.pdfstudio.model.DocMeta
import com.freeform.pdfstudio.model.DrawItem
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.model.SupabaseConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class SupabaseSyncEngine(
    private val context: Context,
    private val store: LocalLibraryStore
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val syncMutex = Mutex()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val pdfMedia = "application/pdf".toMediaType()

    fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun normalizeOrigin(rawUrl: String): String {
        var s = rawUrl.trim()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return try {
            val u = URI(s)
            val port = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$port"
        } catch (_: Throwable) {
            s.trimEnd('/')
        }
    }

    suspend fun signInEmail(email: String, password: String, isSignUp: Boolean): Result<SupabaseConfig> =
        withContext(Dispatchers.IO) {
            val cfg = store.getSupabaseConfig()
            if (!cfg.isConfigured) return@withContext Result.failure(IllegalStateException("URL və Key daxil edilməyib"))
            val endpoint = if (isSignUp) "/auth/v1/signup" else "/auth/v1/token?grant_type=password"
            val bodyJson = JSONObject().apply {
                put("email", email.trim())
                put("password", password)
            }.toString()
            val req = Request.Builder()
                .url("${cfg.url}$endpoint")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Content-Type", "application/json")
                .post(bodyJson.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { res ->
                val txt = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val errObj = runCatching { JSONObject(txt) }.getOrNull()
                    val msg = errObj?.optString("msg").orEmpty()
                        .ifEmpty { errObj?.optString("error_description").orEmpty() }
                        .ifEmpty { errObj?.optString("message").orEmpty() }
                        .ifEmpty { "HTTP ${res.code}" }
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val obj = JSONObject(txt)
                val access = obj.optString("access_token", "")
                val refresh = obj.optString("refresh_token", "")
                val userObj = obj.optJSONObject("user")
                val uid = userObj?.optString("id", "").orEmpty()
                val mail = userObj?.optString("email", email.trim()).orEmpty()
                if (access.isEmpty() || uid.isEmpty()) {
                    return@withContext Result.failure(IllegalStateException("Email təsdiqi tələb olunur (Supabase-də Confirm email söndürün)"))
                }
                val updated = cfg.copy(
                    accessToken = access,
                    refreshToken = refresh,
                    userId = uid,
                    userEmail = mail
                )
                store.saveSupabaseConfig(updated)
                Result.success(updated)
            }
        }

    private suspend fun ensureFreshToken(): SupabaseConfig? = withContext(Dispatchers.IO) {
        val cfg = store.getSupabaseConfig()
        if (!cfg.isSignedIn) return@withContext null
        // Probe lightweight user endpoint or refresh if needed
        val req = Request.Builder()
            .url("${cfg.url}/auth/v1/user")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Authorization", "Bearer ${cfg.accessToken}")
            .get()
            .build()
        try {
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) return@withContext cfg
            }
        } catch (_: Throwable) {
            return@withContext cfg
        }
        if (cfg.refreshToken.isBlank()) return@withContext null
        val refBody = JSONObject().put("refresh_token", cfg.refreshToken).toString()
        val refReq = Request.Builder()
            .url("${cfg.url}/auth/v1/token?grant_type=refresh_token")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Content-Type", "application/json")
            .post(refBody.toRequestBody(jsonMedia))
            .build()
        return@withContext try {
            client.newCall(refReq).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                val obj = JSONObject(res.body?.string().orEmpty())
                val newCfg = cfg.copy(
                    accessToken = obj.optString("access_token", cfg.accessToken),
                    refreshToken = obj.optString("refresh_token", cfg.refreshToken)
                )
                store.saveSupabaseConfig(newCfg)
                newCfg
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun buildGoogleOAuthUrl(): String? {
        val cfg = store.getSupabaseConfig()
        if (!cfg.isConfigured) return null
        val redirect = URLEncoder.encode("freeformpdf://auth", "UTF-8")
        return "${cfg.url}/auth/v1/authorize?provider=google&redirect_to=$redirect"
    }

    suspend fun completeOAuthFromUri(uri: android.net.Uri): Result<SupabaseConfig> = withContext(Dispatchers.IO) {
        val cfg = store.getSupabaseConfig()
        if (!cfg.isConfigured) return@withContext Result.failure(IllegalStateException("Supabase sazlanmayıb"))
        val fragment = uri.fragment.orEmpty().ifEmpty { uri.encodedQuery.orEmpty() }
        val params = fragment.split("&").mapNotNull {
            val idx = it.indexOf('=')
            if (idx > 0) java.net.URLDecoder.decode(it.substring(0, idx), "UTF-8") to java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8")
            else null
        }.toMap()
        val access = params["access_token"].orEmpty()
        val refresh = params["refresh_token"].orEmpty()
        if (access.isBlank()) {
            return@withContext Result.failure(IllegalStateException(params["error_description"] ?: "Google giriş tamamlanmadı"))
        }
        val req = Request.Builder()
            .url("${cfg.url}/auth/v1/user")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Authorization", "Bearer $access")
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@withContext Result.failure(IllegalStateException("HTTP ${res.code}"))
            val obj = JSONObject(res.body?.string().orEmpty())
            val uid = obj.optString("id", "")
            val mail = obj.optString("email", "")
            if (uid.isBlank()) return@withContext Result.failure(IllegalStateException("İstifadəçi ID tapılmadı"))
            val updated = cfg.copy(accessToken = access, refreshToken = refresh, userId = uid, userEmail = mail)
            store.saveSupabaseConfig(updated)
            Result.success(updated)
        }
    }

    suspend fun downloadExternalPdfUrl(pdfUrl: String): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
        val clean = pdfUrl.trim()
        if (clean.isEmpty()) return@withContext null
        val req = Request.Builder().url(clean).get().build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code}")
            val bytes = res.body?.bytes() ?: return@withContext null
            val rawName = clean.substringAfterLast('/').substringBefore('?').ifBlank { "document.pdf" }
            val title = if (rawName.lowercase().endsWith(".pdf")) rawName else "$rawName.pdf"
            title to bytes
        }
    }

    suspend fun uploadPdfIfNeeded(docKey: String, file: File): String = withContext(Dispatchers.IO) {
        val cfg = ensureFreshToken() ?: return@withContext ""
        if (!file.exists() || !isOnline()) return@withContext ""
        val safeName = docKey.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(120)
        val storagePath = "${cfg.userId}/$safeName.pdf"
        val req = Request.Builder()
            .url("${cfg.url}/storage/v1/object/freeform-pdfs/$storagePath")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Authorization", "Bearer ${cfg.accessToken}")
            .addHeader("x-upsert", "true")
            .addHeader("Content-Type", "application/pdf")
            .post(file.asRequestBody(pdfMedia))
            .build()
        return@withContext try {
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) storagePath else ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    suspend fun downloadPdf(storagePath: String, docKey: String): File? = withContext(Dispatchers.IO) {
        val cfg = ensureFreshToken() ?: return@withContext null
        if (storagePath.isBlank() || !isOnline()) return@withContext null
        val req = Request.Builder()
            .url("${cfg.url}/storage/v1/object/freeform-pdfs/$storagePath")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Authorization", "Bearer ${cfg.accessToken}")
            .get()
            .build()
        return@withContext try {
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                val stream = res.body?.byteStream() ?: return@withContext null
                store.copyStreamToPdfFile(docKey, stream)
            }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun syncDocAndDirtyPages(
        meta: DocMeta,
        pages: List<PageDraft>,
        dirtyIndices: Collection<Int>
    ): String? = withContext(Dispatchers.IO) {
        if (!isOnline()) {
            store.queueOfflineSync(meta.docKey)
            return@withContext null
        }
        val cfg = ensureFreshToken() ?: return@withContext null
        if (!meta.isBlank && meta.storagePath.isBlank()) {
            val f = store.getPdfFile(meta.docKey)
            if (f.exists()) {
                val uploadedPath = uploadPdfIfNeeded(meta.docKey, f)
                if (uploadedPath.isNotBlank()) {
                    meta.storagePath = uploadedPath
                    store.upsertDoc(meta)
                }
            }
        }

        val docRow = JSONObject().apply {
            put("id", "${cfg.userId}_${meta.docKey}")
            put("user_id", cfg.userId)
            put("doc_key", meta.docKey)
            put("title", meta.title)
            put("is_blank", meta.isBlank)
            put("num_pages", meta.numPages)
            put("category", meta.category)
            put("favorite", meta.favorite)
            put("thumb_data_url", meta.thumbDataUrl)
            put("storage_path", meta.storagePath)
            put("updated_at", meta.updatedAt)
        }
        val docReq = Request.Builder()
            .url("${cfg.url}/rest/v1/freeform_docs?on_conflict=id")
            .addHeader("apikey", cfg.anonKey)
            .addHeader("Authorization", "Bearer ${cfg.accessToken}")
            .addHeader("Prefer", "resolution=merge-duplicates")
            .addHeader("Content-Type", "application/json")
            .post(docRow.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(docReq).execute().use { res ->
            if (!res.isSuccessful) {
                store.queueOfflineSync(meta.docKey)
                return@withContext "Supabase docs xətası (${res.code}): ${res.body?.string().orEmpty().take(90)}"
            }
        }

        val idxList = dirtyIndices.distinct().filter { it in pages.indices }
        if (idxList.isNotEmpty()) {
            val rows = JSONArray()
            for (i in idxList) {
                val p = pages[i]
                rows.put(JSONObject().apply {
                    put("id", "${cfg.userId}_${meta.docKey}_p${p.pageNum}")
                    put("user_id", cfg.userId)
                    put("doc_key", meta.docKey)
                    put("page_num", p.pageNum)
                    put("rotation", p.rotation)
                    put("base_w", p.baseW.toDouble())
                    put("base_h", p.baseH.toDouble())
                    put("items_json", DrawItem.listToJsonString(p.items))
                    put("updated_at", meta.updatedAt)
                })
            }
            val pReq = Request.Builder()
                .url("${cfg.url}/rest/v1/freeform_pages?on_conflict=id")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Authorization", "Bearer ${cfg.accessToken}")
                .addHeader("Prefer", "resolution=merge-duplicates")
                .addHeader("Content-Type", "application/json")
                .post(rows.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(pReq).execute().use { res ->
                if (!res.isSuccessful) {
                    return@withContext "Supabase pages xətası (${res.code})"
                }
            }
        }
        null
    }

    suspend fun pullRemotePages(docKey: String, pages: MutableList<PageDraft>, isBlank: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (!isOnline()) return@withContext false
            val cfg = ensureFreshToken() ?: return@withContext false
            val localTs = store.loadDraft(docKey)?.first ?: 0L
            val encKey = URLEncoder.encode(docKey, "UTF-8")
            val req = Request.Builder()
                .url("${cfg.url}/rest/v1/freeform_pages?select=*&user_id=eq.${cfg.userId}&doc_key=eq.$encKey")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Authorization", "Bearer ${cfg.accessToken}")
                .get()
                .build()
            return@withContext try {
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext false
                    val arr = JSONArray(res.body?.string().orEmpty())
                    var changed = false
                    for (i in 0 until arr.length()) {
                        val r = arr.getJSONObject(i)
                        val idx = r.optInt("page_num", 1) - 1
                        if (isBlank && idx >= pages.size) {
                            while (pages.size <= idx) {
                                pages.add(PageDraft(pages.size + 1, 0, r.optDouble("base_w", 900.0).toFloat(), r.optDouble("base_h", 1200.0).toFloat()))
                            }
                        }
                        if (idx !in pages.indices) continue
                        val p = pages[idx]
                        val items = DrawItem.listFromJsonString(r.optString("items_json", "[]"))
                        val remoteTs = r.optLong("updated_at", 0L)
                        if (remoteTs > localTs || (items.isNotEmpty() && p.items.isEmpty()) || r.optInt("rotation", 0) != p.rotation) {
                            p.rotation = r.optInt("rotation", 0)
                            p.items.clear()
                            p.items.addAll(items)
                            changed = true
                        }
                    }
                    changed
                }
            } catch (_: Throwable) {
                false
            }
        }

    suspend fun deleteRemoteDoc(docKey: String) = withContext(Dispatchers.IO) {
        if (!isOnline()) return@withContext
        val cfg = ensureFreshToken() ?: return@withContext
        val encKey = URLEncoder.encode(docKey, "UTF-8")
        try {
            val pReq = Request.Builder()
                .url("${cfg.url}/rest/v1/freeform_pages?user_id=eq.${cfg.userId}&doc_key=eq.$encKey")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Authorization", "Bearer ${cfg.accessToken}")
                .delete()
                .build()
            client.newCall(pReq).execute().close()
            val dReq = Request.Builder()
                .url("${cfg.url}/rest/v1/freeform_docs?user_id=eq.${cfg.userId}&doc_key=eq.$encKey")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Authorization", "Bearer ${cfg.accessToken}")
                .delete()
                .build()
            client.newCall(dReq).execute().close()
        } catch (_: Throwable) {}
    }

    suspend fun twoWaySync(): Result<Int> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isOnline()) return@withContext Result.failure(IllegalStateException("İnternet yoxdur"))
            val cfg = ensureFreshToken() ?: return@withContext Result.failure(IllegalStateException("Hesab aktiv deyil"))

            // 1. Fetch remote doc timestamps first
            val remReq = Request.Builder()
                .url("${cfg.url}/rest/v1/freeform_docs?select=*&user_id=eq.${cfg.userId}&order=updated_at.desc&limit=50")
                .addHeader("apikey", cfg.anonKey)
                .addHeader("Authorization", "Bearer ${cfg.accessToken}")
                .get()
                .build()
            val remJson: JSONArray
            client.newCall(remReq).execute().use { res ->
                val txt = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${res.code}: ${txt.take(120)}"))
                }
                remJson = JSONArray(txt)
            }

            val remoteMap = mutableMapOf<String, JSONObject>()
            for (i in 0 until remJson.length()) {
                val r = remJson.getJSONObject(i)
                remoteMap[r.getString("doc_key")] = r
            }

            // 2. Push local docs that are new or newer (including queued offline docs)
            val queued = store.popOfflineQueue()
            val localDocs = store.loadAllDocs()
            for (doc in localDocs) {
                val rem = remoteMap[doc.docKey]
                val remTs = rem?.optLong("updated_at", 0L) ?: 0L
                val remPath = rem?.optString("storage_path", "").orEmpty()
                val needPush = queued.contains(doc.docKey) || rem == null || doc.updatedAt > remTs || (!doc.isBlank && remPath.isBlank())
                if (needPush) {
                    val draft = store.loadDraft(doc.docKey)
                    val pages = draft?.second ?: emptyList()
                    val dirty = pages.indices.filter { pages[it].items.isNotEmpty() || pages[it].rotation != 0 }
                    val err = syncDocAndDirtyPages(doc, pages, dirty)
                    if (err != null) return@withContext Result.failure(IllegalStateException(err))
                }
            }

            // 3. Pull newer/missing remote docs into local library
            val updatedLocal = store.loadAllDocs()
            var syncedCount = 0
            for (i in 0 until remJson.length()) {
                val r = remJson.getJSONObject(i)
                val dk = r.getString("doc_key")
                val loc = updatedLocal.find { it.docKey == dk }
                val rt = r.optLong("updated_at", 0L)
                val lt = loc?.updatedAt ?: 0L
                val rPath = r.optString("storage_path", "")
                if (loc == null || rt >= lt || (rPath.isNotBlank() && loc.storagePath.isBlank())) {
                    store.upsertDoc(
                        DocMeta(
                            docKey = dk,
                            title = r.optString("title", loc?.title ?: "Sənəd"),
                            isBlank = r.optBoolean("is_blank", false),
                            numPages = r.optInt("num_pages", loc?.numPages ?: 1),
                            sizeBytes = loc?.sizeBytes ?: 0L,
                            category = r.optString("category", loc?.category ?: ""),
                            favorite = r.optBoolean("favorite", false) || (loc?.favorite ?: false),
                            thumbDataUrl = r.optString("thumb_data_url", "").ifBlank { loc?.thumbDataUrl ?: "" },
                            storagePath = rPath.ifBlank { loc?.storagePath ?: "" },
                            updatedAt = maxOf(rt, lt)
                        )
                    )
                    syncedCount++
                }
            }
            Result.success(syncedCount)
        }
    }
}
