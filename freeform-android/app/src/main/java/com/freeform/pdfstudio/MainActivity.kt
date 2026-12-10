package com.freeform.pdfstudio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import com.freeform.pdfstudio.data.LocalLibraryStore
import com.freeform.pdfstudio.data.SupabaseSyncEngine
import com.freeform.pdfstudio.model.DocMeta
import com.freeform.pdfstudio.model.DrawItem
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.pdf.NativePdfEngine
import com.freeform.pdfstudio.pdf.PdfSearchHit
import com.freeform.pdfstudio.ui.LibraryScreen
import com.freeform.pdfstudio.ui.WorkspaceScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var store: LocalLibraryStore
    private lateinit var syncEngine: SupabaseSyncEngine
    private val pdfEngine = NativePdfEngine()

    private val docsState = mutableStateListOf<DocMeta>()
    private val categoriesState = mutableStateListOf<String>()
    private var sbCfgState by mutableStateOf(com.freeform.pdfstudio.model.SupabaseConfig())
    private var isSyncingState by mutableStateOf(false)

    private var activeMeta by mutableStateOf<DocMeta?>(null)
    private val activePages = mutableStateListOf<PageDraft>()
    private var hasUnsavedOffline by mutableStateOf(false)
    private val dirtyPages = mutableSetOf<Int>()
    private var autoSaveJob: Job? = null
    private var lastResumeSyncAt = 0L

    private var searchHitsState by mutableStateOf<List<PdfSearchHit>>(emptyList())
    private var isSearchingState by mutableStateOf(false)
    private var searchJob: Job? = null
    private var pendingImageTargetPage = 0

    private val appScope = kotlinx.coroutines.MainScope()

    private val openPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) appScope.launch { importAndOpenPdfUri(uri) }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) appScope.launch { insertImageFromUri(uri, pendingImageTargetPage) }
    }

    private val exportPdfLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) appScope.launch { performExportToUri(uri) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        store = LocalLibraryStore(applicationContext)
        syncEngine = SupabaseSyncEngine(applicationContext, store)

        sbCfgState = store.getSupabaseConfig()
        categoriesState.addAll(store.getCategories())

        appScope.launch {
            reloadLibrary()
            if (sbCfgState.isSignedIn && syncEngine.isOnline()) {
                runTwoWaySync(silent = true)
            }
            handleIncomingIntent(intent)
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val meta = activeMeta
                BackHandler(enabled = meta != null) {
                    appScope.launch { closeWorkspace(force = false) }
                }
                if (meta == null) {
                    // Pass immutable .toList() snapshot so Compose ALWAYS detects updates immediately!
                    LibraryScreen(
                        docs = docsState.toList(),
                        categories = categoriesState.toList(),
                        sbConfig = sbCfgState,
                        isOnline = syncEngine.isOnline(),
                        isSyncing = isSyncingState,
                        onPickPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                        onOpenUrlPdf = { url -> appScope.launch { openPdfFromExternalUrl(url) } },
                        onCreateBlank = { appScope.launch { createAndOpenBlankBoard() } },
                        onOpenDoc = { doc -> appScope.launch { openSavedDoc(doc) } },
                        onToggleFavorite = { doc ->
                            appScope.launch {
                                val updated = doc.copy(favorite = !doc.favorite, updatedAt = System.currentTimeMillis())
                                store.upsertDoc(updated)
                                reloadLibrary()
                                syncEngine.syncDocAndDirtyPages(updated, emptyList(), emptyList())
                            }
                        },
                        onRenameDoc = { doc, newName ->
                            appScope.launch {
                                val updated = doc.copy(title = newName, updatedAt = System.currentTimeMillis())
                                store.upsertDoc(updated)
                                reloadLibrary()
                                syncEngine.syncDocAndDirtyPages(updated, emptyList(), emptyList())
                            }
                        },
                        onSetCategory = { doc, cat ->
                            appScope.launch {
                                val updated = doc.copy(category = cat, updatedAt = System.currentTimeMillis())
                                store.upsertDoc(updated)
                                reloadLibrary()
                                syncEngine.syncDocAndDirtyPages(updated, emptyList(), emptyList())
                            }
                        },
                        onDeleteDoc = { doc ->
                            appScope.launch {
                                store.deleteDoc(doc.docKey)
                                reloadLibrary()
                                syncEngine.deleteRemoteDoc(doc.docKey)
                            }
                        },
                        onAddCategory = { cat ->
                            store.addCategory(cat)
                            categoriesState.clear()
                            categoriesState.addAll(store.getCategories())
                        },
                        onSaveSbConfig = { rawUrl, rawKey ->
                            val cleanUrl = syncEngine.normalizeOrigin(rawUrl)
                            val cleanKey = rawKey.trim()
                            if (cleanUrl.isBlank() || cleanKey.isBlank()) {
                                showToast("URL və Key daxil edin")
                            } else {
                                sbCfgState = sbCfgState.copy(url = cleanUrl, anonKey = cleanKey)
                                store.saveSupabaseConfig(sbCfgState)
                                showToast("Supabase qoşuldu — indi daxil olun")
                            }
                        },
                        onDisconnectSb = {
                            store.clearSupabaseAll()
                            sbCfgState = store.getSupabaseConfig()
                            showToast("Supabase ayrıldı")
                        },
                        onAuthEmail = { email, pass, isSignUp ->
                            appScope.launch {
                                val res = syncEngine.signInEmail(email, pass, isSignUp)
                                res.onSuccess { cfg ->
                                    sbCfgState = cfg
                                    showToast("Daxil olundu!")
                                    runTwoWaySync(silent = false)
                                }.onFailure { err ->
                                    showToast("Xəta: ${err.message}")
                                }
                            }
                        },
                        onAuthGoogle = {
                            val url = syncEngine.buildGoogleOAuthUrl()
                            if (url != null) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        },
                        onSignOut = {
                            store.clearSupabaseSession()
                            sbCfgState = store.getSupabaseConfig()
                        },
                        onSyncNow = { appScope.launch { runTwoWaySync(silent = false) } }
                    )
                } else {
                    WorkspaceScreen(
                        title = meta.title,
                        docSizeBytes = meta.sizeBytes,
                        isBlankMode = meta.isBlank,
                        isOnline = syncEngine.isOnline(),
                        pdfEngine = pdfEngine,
                        pages = activePages,
                        hasUnsavedOffline = hasUnsavedOffline,
                        searchHits = searchHitsState,
                        isSearching = isSearchingState,
                        onSearchQuery = { q -> runPdfSearch(q) },
                        onCopyPageText = { idx -> appScope.launch { copyCurrentPageText(idx) } },
                        onPickImage = { idx ->
                            pendingImageTargetPage = idx
                            pickImageLauncher.launch("image/*")
                        },
                        onPrintPdf = { appScope.launch { printCurrentDoc() } },
                        onMarkDirty = { idx -> scheduleAutoSave(idx) },
                        onExportPdf = {
                            val cleanTitle = meta.title.removeSuffix(".pdf")
                            exportPdfLauncher.launch("annotated_$cleanTitle.pdf")
                        },
                        onBack = { force -> appScope.launch { closeWorkspace(force) } }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        appScope.launch { handleIncomingIntent(intent) }
    }

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        if (activeMeta == null && sbCfgState.isSignedIn && syncEngine.isOnline() && (now - lastResumeSyncAt) > 12_000L) {
            lastResumeSyncAt = now
            appScope.launch { runTwoWaySync(silent = true) }
        }
    }

    private suspend fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "freeformpdf" && data.host == "auth") {
            val res = syncEngine.completeOAuthFromUri(data)
            res.onSuccess { cfg ->
                sbCfgState = cfg
                showToast("Google ilə daxil olundu!")
                runTwoWaySync(silent = false)
            }.onFailure { err ->
                showToast("Google giriş xətası: ${err.message}")
            }
        } else if (intent.action == Intent.ACTION_VIEW) {
            importAndOpenPdfUri(data)
        }
    }

    private suspend fun reloadLibrary() {
        val all = store.loadAllDocs()
        docsState.clear()
        docsState.addAll(all)
    }

    private suspend fun runTwoWaySync(silent: Boolean) {
        if (isSyncingState) return
        isSyncingState = true
        val res = syncEngine.twoWaySync()
        isSyncingState = false
        reloadLibrary()
        res.onSuccess {
            if (!silent) showToast("Bütün fayllar sinxronlaşdı")
        }.onFailure { err ->
            if (!silent) showToast("Sinxron xətası: ${err.message}")
        }
    }

    private suspend fun openPdfFromExternalUrl(url: String) {
        showToast("Linkdən endirilir...")
        try {
            val pair = syncEngine.downloadExternalPdfUrl(url) ?: return
            val (title, bytes) = pair
            val docKey = "pdf_${title.trim()}_${bytes.size}"
            val file = store.getPdfFile(docKey)
            bytes.inputStream().use { store.copyStreamToPdfFile(docKey, it) }
            val meta = docsState.find { it.docKey == docKey } ?: DocMeta(
                docKey = docKey, title = title, isBlank = false, sizeBytes = bytes.size.toLong()
            )
            openPdfFileWithMeta(file, meta)
        } catch (e: Throwable) {
            showToast("Link açılmadı: ${e.message}")
        }
    }

    private fun resolveUriFileName(uri: Uri): String {
        var name = "document.pdf"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        return name
    }

    private suspend fun importAndOpenPdfUri(uri: Uri) {
        try {
            val title = resolveUriFileName(uri)
            val tempKey = "tmp_${System.currentTimeMillis()}"
            val tempFile = contentResolver.openInputStream(uri)?.use { stream ->
                store.copyStreamToPdfFile(tempKey, stream)
            } ?: return
            val size = tempFile.length()
            val docKey = "pdf_${title.trim()}_$size"
            val finalFile = store.getPdfFile(docKey)
            if (finalFile != tempFile) {
                if (!finalFile.exists()) tempFile.renameTo(finalFile) else tempFile.delete()
            }
            val meta = docsState.find { it.docKey == docKey } ?: DocMeta(
                docKey = docKey, title = title, isBlank = false, sizeBytes = size
            )
            openPdfFileWithMeta(finalFile, meta)
        } catch (e: Throwable) {
            showToast("PDF açılmadı: ${e.message}")
        }
    }

    private suspend fun openSavedDoc(doc: DocMeta) {
        if (doc.isBlank) {
            openBlankBoardWithMeta(doc)
            return
        }
        var pdfFile = store.getPdfFile(doc.docKey)
        if (!pdfFile.exists() && doc.storagePath.isNotBlank() && syncEngine.isOnline()) {
            showToast("PDF buluddan endirilir...")
            pdfFile = syncEngine.downloadPdf(doc.storagePath, doc.docKey) ?: pdfFile
        }
        if (!pdfFile.exists()) {
            showToast("Bu PDF cihazda yoxdur — interneti yoxlayın")
            return
        }
        openPdfFileWithMeta(pdfFile, doc)
    }

    private suspend fun openPdfFileWithMeta(file: File, baseMeta: DocMeta) {
        val loadedPages = pdfEngine.openPdf(file)
        activePages.clear()
        activePages.addAll(loadedPages)
        store.loadDraft(baseMeta.docKey)?.second?.let { saved ->
            for (i in 0 until minOf(activePages.size, saved.size)) {
                activePages[i].rotation = saved[i].rotation
                if (saved[i].rotation == 90 || saved[i].rotation == 270) {
                    val w = activePages[i].baseW; activePages[i].baseW = activePages[i].baseH; activePages[i].baseH = w
                }
                activePages[i].items.addAll(saved[i].items)
            }
        }
        syncEngine.pullRemotePages(baseMeta.docKey, activePages, false)
        val thumb = baseMeta.thumbDataUrl.ifBlank { pdfEngine.generateFirstPageThumbDataUrl() }
        val updated = baseMeta.copy(
            numPages = activePages.size,
            sizeBytes = file.length(),
            thumbDataUrl = thumb,
            updatedAt = System.currentTimeMillis()
        )
        store.upsertDoc(updated)
        activeMeta = updated
        searchHitsState = emptyList()
        dirtyPages.clear()
        hasUnsavedOffline = false
        val dirty = activePages.indices.filter { activePages[it].items.isNotEmpty() || activePages[it].rotation != 0 }
        syncEngine.syncDocAndDirtyPages(updated, activePages, dirty)
    }

    private suspend fun createAndOpenBlankBoard() {
        val count = docsState.count { it.isBlank } + 1
        val meta = DocMeta(
            docKey = "blank_${System.currentTimeMillis()}_${(1000..9999).random()}",
            title = "Freeform Lövhə $count",
            isBlank = true,
            numPages = 1
        )
        openBlankBoardWithMeta(meta)
    }

    private suspend fun openBlankBoardWithMeta(baseMeta: DocMeta) {
        pdfEngine.close()
        activePages.clear()
        val saved = store.loadDraft(baseMeta.docKey)?.second
        if (saved != null && saved.isNotEmpty()) activePages.addAll(saved)
        else activePages.add(PageDraft(pageNum = 1, baseW = 900f, baseH = 1200f))
        syncEngine.pullRemotePages(baseMeta.docKey, activePages, true)
        val updated = baseMeta.copy(numPages = activePages.size, updatedAt = System.currentTimeMillis())
        store.upsertDoc(updated)
        activeMeta = updated
        searchHitsState = emptyList()
        dirtyPages.clear()
        hasUnsavedOffline = false
        val dirty = activePages.indices.filter { activePages[it].items.isNotEmpty() || activePages[it].rotation != 0 }
        syncEngine.syncDocAndDirtyPages(updated, activePages, dirty)
    }

    private fun runPdfSearch(query: String) {
        searchJob?.cancel()
        val meta = activeMeta ?: return
        if (meta.isBlank || query.trim().isEmpty()) {
            searchHitsState = emptyList()
            isSearchingState = false
            return
        }
        searchJob = appScope.launch {
            delay(250)
            isSearchingState = true
            val f = store.getPdfFile(meta.docKey)
            searchHitsState = pdfEngine.searchTextInPdf(applicationContext, f, query)
            isSearchingState = false
        }
    }

    private suspend fun copyCurrentPageText(pageIdx: Int) {
        val meta = activeMeta ?: return
        if (meta.isBlank) return
        val txt = pdfEngine.extractPageText(applicationContext, store.getPdfFile(meta.docKey), pageIdx)
        if (txt.isBlank()) {
            showToast("Bu səhifədə seçilə bilən mətn tapılmadı")
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PDF Page Text", txt))
        showToast("Səhifə mətni kopyalandı!")
    }

    private suspend fun insertImageFromUri(uri: Uri, pageIdx: Int) {
        if (pageIdx !in activePages.indices) return
        try {
            val rawBmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return
            val maxSide = 900f
            val scale = minOf(1f, maxSide / maxOf(rawBmp.width, rawBmp.height))
            val w = (rawBmp.width * scale).toInt().coerceAtLeast(1)
            val h = (rawBmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(rawBmp, w, h, true)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

            val p = activePages[pageIdx]
            val targetW = minOf(320f, p.baseW * 0.55f)
            val targetH = targetW * (h.toFloat() / w.toFloat())
            val cx = p.baseW / 2f
            val cy = p.baseH / 2f
            p.items.add(
                DrawItem(
                    type = "image",
                    src = dataUrl,
                    x1 = cx - targetW / 2f,
                    y1 = cy - targetH / 2f,
                    x2 = cx + targetW / 2f,
                    y2 = cy + targetH / 2f
                )
            )
            scheduleAutoSave(pageIdx)
            // Trigger recomposition cleanly
            val cur = activePages[pageIdx]
            activePages[pageIdx] = cur.copy()
            showToast("Şəkil əlavə olundu")
        } catch (e: Throwable) {
            showToast("Şəkil xətası: ${e.message}")
        }
    }

    private suspend fun printCurrentDoc() {
        val meta = activeMeta ?: return
        showToast("Çap üçün hazırlanır...")
        try {
            val tempPrint = File(cacheDir, "print_temp.pdf")
            val src = if (meta.isBlank) null else store.getPdfFile(meta.docKey)
            tempPrint.outputStream().use { out -> pdfEngine.exportAnnotatedPdf(src, activePages, out) }
            pdfEngine.printDocument(this, meta.title, tempPrint)
        } catch (e: Throwable) {
            showToast("Çap xətası: ${e.message}")
        }
    }

    private fun scheduleAutoSave(pageIdx: Int) {
        dirtyPages.add(pageIdx)
        hasUnsavedOffline = true
        autoSaveJob?.cancel()
        autoSaveJob = appScope.launch {
            delay(650)
            saveActiveDocNow()
        }
    }

    private suspend fun saveActiveDocNow() {
        val meta = activeMeta ?: return
        val dirty = dirtyPages.toList()
        dirtyPages.clear()
        val now = System.currentTimeMillis()
        val updated = meta.copy(numPages = activePages.size, updatedAt = now)
        store.saveDraft(meta.docKey, activePages, now)
        store.upsertDoc(updated)
        activeMeta = updated
        val err = syncEngine.syncDocAndDirtyPages(updated, activePages, dirty)
        if (err == null && syncEngine.isOnline()) hasUnsavedOffline = false
    }

    private suspend fun performExportToUri(uri: Uri) {
        val meta = activeMeta ?: return
        showToast("PDF hazırlanır...")
        try {
            val src = if (meta.isBlank) null else store.getPdfFile(meta.docKey)
            contentResolver.openOutputStream(uri)?.use { out ->
                pdfEngine.exportAnnotatedPdf(src, activePages, out)
            }
            hasUnsavedOffline = false
            showToast("PDF yadda saxlanıldı!")
        } catch (e: Throwable) {
            showToast("Export xətası: ${e.message}")
        }
    }

    private suspend fun closeWorkspace(force: Boolean) {
        autoSaveJob?.cancel()
        searchJob?.cancel()
        saveActiveDocNow()
        pdfEngine.close()
        activeMeta = null
        activePages.clear()
        searchHitsState = emptyList()
        reloadLibrary()
    }

    private fun showToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        pdfEngine.close()
        super.onDestroy()
    }
}
