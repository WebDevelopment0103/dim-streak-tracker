package com.freeform.pdfstudio

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.pdf.NativePdfEngine
import com.freeform.pdfstudio.ui.LibraryScreen
import com.freeform.pdfstudio.ui.WorkspaceScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    private val appScope = kotlinx.coroutines.MainScope()

    private val openPdfLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            appScope.launch { importAndOpenPdfUri(uri) }
        }
    }

    private val exportPdfLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) {
            appScope.launch { performExportToUri(uri) }
        }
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
            intent?.data?.let { uri ->
                if (intent.action == android.content.Intent.ACTION_VIEW) {
                    importAndOpenPdfUri(uri)
                }
            }
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val meta = activeMeta
                BackHandler(enabled = meta != null) {
                    appScope.launch { closeWorkspace(force = false) }
                }
                if (meta == null) {
                    LibraryScreen(
                        docs = docsState,
                        categories = categoriesState,
                        sbConfig = sbCfgState,
                        isOnline = syncEngine.isOnline(),
                        isSyncing = isSyncingState,
                        onPickPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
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
                        onSignOut = {
                            store.clearSupabaseSession()
                            sbCfgState = store.getSupabaseConfig()
                        },
                        onSyncNow = { appScope.launch { runTwoWaySync(silent = false) } }
                    )
                } else {
                    WorkspaceScreen(
                        title = meta.title,
                        isBlankMode = meta.isBlank,
                        isOnline = syncEngine.isOnline(),
                        pdfEngine = pdfEngine,
                        pages = activePages,
                        hasUnsavedOffline = hasUnsavedOffline,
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

    private suspend fun openPdfFileWithMeta(file: java.io.File, baseMeta: DocMeta) {
        val loadedPages = pdfEngine.openPdf(file)
        activePages.clear()
        activePages.addAll(loadedPages)
        store.loadDraft(baseMeta.docKey)?.second?.let { saved ->
            for (i in 0 until minOf(activePages.size, saved.size)) {
                activePages[i].rotation = saved[i].rotation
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
        dirtyPages.clear()
        hasUnsavedOffline = false
        val dirty = activePages.indices.filter { activePages[it].items.isNotEmpty() || activePages[it].rotation != 0 }
        syncEngine.syncDocAndDirtyPages(updated, activePages, dirty)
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
        saveActiveDocNow()
        pdfEngine.close()
        activeMeta = null
        activePages.clear()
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
