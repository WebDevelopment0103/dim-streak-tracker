package com.freeform.pdfstudio.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freeform.pdfstudio.model.DrawItem
import com.freeform.pdfstudio.model.EditorTool
import com.freeform.pdfstudio.model.PageDraft
import com.freeform.pdfstudio.model.PointPt
import com.freeform.pdfstudio.pdf.NativePdfEngine
import com.freeform.pdfstudio.pdf.PdfSearchHit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class UndoEntry(val pageIdx: Int, val snapshot: List<DrawItem>)

@Composable
fun WorkspaceScreen(
    title: String,
    docSizeBytes: Long,
    isBlankMode: Boolean,
    isOnline: Boolean,
    pdfEngine: NativePdfEngine,
    pages: SnapshotStateList<PageDraft>,
    hasUnsavedOffline: Boolean,
    searchHits: List<PdfSearchHit>,
    isSearching: Boolean,
    onSearchQuery: (String) -> Unit,
    onCopyPageText: (Int) -> Unit,
    onPickImage: (Int) -> Unit,
    onPrintPdf: () -> Unit,
    onMarkDirty: (Int) -> Unit,
    onExportPdf: () -> Unit,
    onBack: (force: Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var activeTool by remember { mutableStateOf(EditorTool.MOVE) }
    var currentColor by remember { mutableStateOf("#111111") }
    var currentWidth by remember { mutableFloatStateOf(4f) }
    var currentTextSize by remember { mutableFloatStateOf(22f) }
    var selectedShape by remember { mutableStateOf("line") }
    var shapeFilled by remember { mutableStateOf(false) }
    var smartShapeEnabled by remember { mutableStateOf(true) }

    var showStyleTray by remember { mutableStateOf(false) }
    var showShapeTray by remember { mutableStateOf(false) }
    var showTextTray by remember { mutableStateOf(false) }
    var showMoreTray by remember { mutableStateOf(false) }
    var showDrawer by remember { mutableStateOf(false) }
    var showFindBar by remember { mutableStateOf(false) }
    var showDocInfo by remember { mutableStateOf(false) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var showOfflineDialog by remember { mutableStateOf(false) }
    var twoPageMode by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }

    var findText by remember { mutableStateOf("") }
    var activeHitIdx by remember { mutableIntStateOf(0) }

    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffsetX by remember { mutableFloatStateOf(0f) }
    var selectedPageIdx by remember { mutableIntStateOf(-1) }
    var selectedItemIdx by remember { mutableIntStateOf(-1) }
    var isDraggingObject by remember { mutableStateOf(false) }

    // Direct in-box inline text editor state
    var editingTextPage by remember { mutableIntStateOf(-1) }
    var editingTextIndex by remember { mutableIntStateOf(-1) }
    var editingTextValue by remember { mutableStateOf("") }

    var renderTick by remember { mutableIntStateOf(0) }
    val undoStack = remember { mutableStateListOf<UndoEntry>() }
    val redoStack = remember { mutableStateListOf<UndoEntry>() }

    val currentPageNum by remember {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, pages.size.coerceAtLeast(1)) }
    }

    LaunchedEffect(searchHits) {
        activeHitIdx = 0
        if (searchHits.isNotEmpty()) {
            listState.animateScrollToItem(searchHits[0].pageIdx.coerceIn(pages.indices))
        }
    }

    fun pushUndo(pageIdx: Int) {
        if (pageIdx !in pages.indices) return
        undoStack.add(UndoEntry(pageIdx, pages[pageIdx].items.map { it.copy(points = it.points.toList()) }))
        if (undoStack.size > 35) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun performUndo() {
        if (undoStack.isEmpty()) return
        val last = undoStack.removeAt(undoStack.lastIndex)
        if (last.pageIdx in pages.indices) {
            redoStack.add(UndoEntry(last.pageIdx, pages[last.pageIdx].items.map { it.copy(points = it.points.toList()) }))
            pages[last.pageIdx].items.clear()
            pages[last.pageIdx].items.addAll(last.snapshot)
            renderTick++
            onMarkDirty(last.pageIdx)
        }
    }

    fun performRedo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        if (next.pageIdx in pages.indices) {
            undoStack.add(UndoEntry(next.pageIdx, pages[next.pageIdx].items.map { it.copy(points = it.points.toList()) }))
            pages[next.pageIdx].items.clear()
            pages[next.pageIdx].items.addAll(next.snapshot)
            renderTick++
            onMarkDirty(next.pageIdx)
        }
    }

    fun commitInlineText() {
        if (editingTextPage in pages.indices && editingTextIndex in pages[editingTextPage].items.indices) {
            val items = pages[editingTextPage].items
            if (editingTextValue.isBlank()) {
                items.removeAt(editingTextIndex)
            } else {
                items[editingTextIndex] = items[editingTextIndex].copy(text = editingTextValue)
            }
            onMarkDirty(editingTextPage)
            renderTick++
        }
        editingTextPage = -1
        editingTextIndex = -1
        editingTextValue = ""
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D0E14))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar (hidden in Fullscreen)
            if (!isFullscreen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .background(Color(0xFF12141E))
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(
                            onClick = {
                                commitInlineText()
                                if (!isOnline && hasUnsavedOffline && pages.any { it.items.isNotEmpty() }) {
                                    showOfflineDialog = true
                                } else {
                                    onBack(false)
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF1C1F2B)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.ArrowBack, contentDescription = "Geri", tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("Geri", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Surface(
                            onClick = { showDrawer = true },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF1C1F2B)
                        ) {
                            Text("☰", color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
                        }
                        Surface(
                            onClick = { showJumpDialog = true },
                            shape = RoundedCornerShape(9.dp),
                            color = Color(0xFF181B26)
                        ) {
                            Text(
                                text = "$currentPageNum / ${pages.size}",
                                color = Color(0xFFCBD5E1),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = { performUndo() }, enabled = undoStack.isNotEmpty(), modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "Geri al", tint = if (undoStack.isNotEmpty()) Color.White else Color(0x44FFFFFF), modifier = Modifier.size(17.dp))
                        }
                        IconButton(
                            onClick = { zoomScale = (zoomScale - 0.25f).coerceAtLeast(1f); if (zoomScale == 1f) panOffsetX = 0f },
                            modifier = Modifier.size(28.dp)
                        ) { Text("-", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                        Text(
                            text = "${(zoomScale * 100).roundToInt()}%",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { zoomScale = 1f; panOffsetX = 0f }
                        )
                        IconButton(
                            onClick = { zoomScale = (zoomScale + 0.25f).coerceAtMost(3f) },
                            modifier = Modifier.size(28.dp)
                        ) { Text("+", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                        Button(
                            onClick = { commitInlineText(); onExportPdf() },
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                            modifier = Modifier.height(31.dp)
                        ) {
                            Text("Yüklə", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Chrome Find Bar (when open)
            if (showFindBar) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF171A26))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = findText,
                        onValueChange = {
                            findText = it
                            onSearchQuery(it)
                        },
                        placeholder = { Text("PDF-də axtar...", fontSize = 12.sp, color = Color(0xFF9499AD)) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (isSearching) "..." else if (searchHits.isEmpty()) "0/0" else "${activeHitIdx + 1}/${searchHits.size}",
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = {
                            if (searchHits.isNotEmpty()) {
                                activeHitIdx = (activeHitIdx - 1 + searchHits.size) % searchHits.size
                                scope.launch { listState.animateScrollToItem(searchHits[activeHitIdx].pageIdx) }
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) { Text("▲", color = Color.White, fontSize = 12.sp) }
                    IconButton(
                        onClick = {
                            if (searchHits.isNotEmpty()) {
                                activeHitIdx = (activeHitIdx + 1) % searchHits.size
                                scope.launch { listState.animateScrollToItem(searchHits[activeHitIdx].pageIdx) }
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) { Text("▼", color = Color.White, fontSize = 12.sp) }
                    IconButton(onClick = { showFindBar = false; findText = ""; onSearchQuery("") }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Bağla", tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Document Viewport (Single or Two-Page Spread + Hardware GPU Zoom)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    zoomScale = (zoomScale * zoom).coerceIn(1f, 3.2f)
                                    if (zoomScale > 1.02f) panOffsetX += pan.x else panOffsetX = 0f
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
            ) {
                if (twoPageMode && !isBlankMode) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        userScrollEnabled = activeTool == EditorTool.MOVE && !isDraggingObject,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffsetX
                            }
                    ) {
                        gridItemsIndexed(pages, key = { idx, p -> "${idx}_${p.pageNum}_${p.rotation}" }) { idx, page ->
                            NativePageBoard(
                                pageIdx = idx,
                                page = page,
                                totalPages = pages.size,
                                isBlankMode = false,
                                pdfEngine = pdfEngine,
                                activeTool = activeTool,
                                currentColor = currentColor,
                                currentWidth = currentWidth,
                                currentTextSize = currentTextSize,
                                selectedShape = selectedShape,
                                shapeFilled = shapeFilled,
                                smartShapeEnabled = smartShapeEnabled,
                                selectedItemIdx = if (selectedPageIdx == idx) selectedItemIdx else -1,
                                editingItemIdx = if (editingTextPage == idx) editingTextIndex else -1,
                                editingTextValue = editingTextValue,
                                onEditingTextChange = { editingTextValue = it },
                                onCommitInlineText = { commitInlineText() },
                                renderTick = renderTick,
                                onPushUndo = { pushUndo(idx) },
                                onSelectItem = { itemI ->
                                    selectedPageIdx = idx
                                    selectedItemIdx = itemI
                                    val sel = pages.getOrNull(idx)?.items?.getOrNull(itemI)
                                    if (sel != null && sel.type == "text") {
                                        currentTextSize = sel.width
                                        currentColor = sel.color
                                        showTextTray = true
                                    }
                                },
                                onDragObjectState = { isDraggingObject = it },
                                onOpenInlineText = { itemI, initText ->
                                    commitInlineText()
                                    editingTextPage = idx
                                    editingTextIndex = itemI
                                    editingTextValue = initText
                                    selectedPageIdx = idx
                                    selectedItemIdx = itemI
                                },
                                onChanged = {
                                    renderTick++
                                    onMarkDirty(idx)
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = activeTool == EditorTool.MOVE && !isDraggingObject,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffsetX
                            }
                    ) {
                        itemsIndexed(pages, key = { idx, p -> "${idx}_${p.pageNum}_${p.rotation}" }) { idx, page ->
                            NativePageBoard(
                                pageIdx = idx,
                                page = page,
                                totalPages = pages.size,
                                isBlankMode = isBlankMode,
                                pdfEngine = pdfEngine,
                                activeTool = activeTool,
                                currentColor = currentColor,
                                currentWidth = currentWidth,
                                currentTextSize = currentTextSize,
                                selectedShape = selectedShape,
                                shapeFilled = shapeFilled,
                                smartShapeEnabled = smartShapeEnabled,
                                selectedItemIdx = if (selectedPageIdx == idx) selectedItemIdx else -1,
                                editingItemIdx = if (editingTextPage == idx) editingTextIndex else -1,
                                editingTextValue = editingTextValue,
                                onEditingTextChange = { editingTextValue = it },
                                onCommitInlineText = { commitInlineText() },
                                renderTick = renderTick,
                                onPushUndo = { pushUndo(idx) },
                                onSelectItem = { itemI ->
                                    selectedPageIdx = idx
                                    selectedItemIdx = itemI
                                    val sel = pages.getOrNull(idx)?.items?.getOrNull(itemI)
                                    if (sel != null && sel.type == "text") {
                                        currentTextSize = sel.width
                                        currentColor = sel.color
                                        showTextTray = true
                                    }
                                },
                                onDragObjectState = { isDraggingObject = it },
                                onOpenInlineText = { itemI, initText ->
                                    commitInlineText()
                                    editingTextPage = idx
                                    editingTextIndex = itemI
                                    editingTextValue = initText
                                    selectedPageIdx = idx
                                    selectedItemIdx = itemI
                                },
                                onChanged = {
                                    renderTick++
                                    onMarkDirty(idx)
                                }
                            )
                        }
                    }
                }
            }

            // Bottom Trays & Dock (hidden in Fullscreen)
            if (!isFullscreen) {
                Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF12141E))) {
                    if (showStyleTray) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF181B27))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (hex in listOf("#111111", "#FFFFFF", "#EF4444", "#F97316", "#EAB308", "#22C55E", "#0A84FF", "#A855F7")) {
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(Color(parseColorSafe(hex)))
                                            .border(
                                                width = if (currentColor == hex) 2.5.dp else 1.dp,
                                                color = if (currentColor == hex) Color(0xFF3B82F6) else Color(0x44FFFFFF),
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                currentColor = hex
                                                if (selectedPageIdx in pages.indices && selectedItemIdx in pages[selectedPageIdx].items.indices) {
                                                    val it = pages[selectedPageIdx].items[selectedItemIdx]
                                                    pages[selectedPageIdx].items[selectedItemIdx] = it.copy(color = hex)
                                                    renderTick++; onMarkDirty(selectedPageIdx)
                                                }
                                            }
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (w in listOf(2f, 4f, 8f, 16f)) {
                                    FilterChip(
                                        selected = currentWidth == w,
                                        onClick = { currentWidth = w },
                                        label = { Text("${w.toInt()}px", fontSize = 11.sp) }
                                    )
                                }
                                Slider(
                                    value = currentWidth,
                                    onValueChange = { currentWidth = it },
                                    valueRange = 1f..36f,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    if (showShapeTray) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF181B27))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for ((id, lbl) in listOf(
                                "line" to "Xətt", "arrow" to "Ox", "rect" to "Düzbucaqlı",
                                "roundRect" to "Yumru", "circle" to "Çevrə", "triangle" to "Üçbucaq"
                            )) {
                                FilterChip(
                                    selected = selectedShape == id,
                                    onClick = { selectedShape = id; activeTool = EditorTool.SHAPE; showShapeTray = false },
                                    label = { Text(lbl, fontSize = 11.5.sp) }
                                )
                            }
                            FilterChip(
                                selected = shapeFilled,
                                onClick = { shapeFilled = !shapeFilled },
                                label = { Text("Dolu", fontSize = 11.5.sp) }
                            )
                            FilterChip(
                                selected = smartShapeEnabled,
                                onClick = { smartShapeEnabled = !smartShapeEnabled },
                                label = { Text("✨ Smart", fontSize = 11.5.sp) }
                            )
                        }
                    }

                    if (showTextTray) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF181B27))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for (sz in listOf(16f, 22f, 30f, 42f)) {
                                FilterChip(
                                    selected = currentTextSize == sz,
                                    onClick = {
                                        currentTextSize = sz
                                        if (selectedPageIdx in pages.indices && selectedItemIdx in pages[selectedPageIdx].items.indices) {
                                            val it = pages[selectedPageIdx].items[selectedItemIdx]
                                            if (it.type == "text") {
                                                pages[selectedPageIdx].items[selectedItemIdx] = it.copy(width = sz)
                                                renderTick++; onMarkDirty(selectedPageIdx)
                                            }
                                        }
                                    },
                                    label = { Text("${sz.toInt()}px", fontSize = 11.5.sp) }
                                )
                            }
                            Slider(
                                value = currentTextSize,
                                onValueChange = { sz ->
                                    currentTextSize = sz
                                    if (selectedPageIdx in pages.indices && selectedItemIdx in pages[selectedPageIdx].items.indices) {
                                        val it = pages[selectedPageIdx].items[selectedItemIdx]
                                        if (it.type == "text") {
                                            pages[selectedPageIdx].items[selectedItemIdx] = it.copy(width = sz)
                                            renderTick++; onMarkDirty(selectedPageIdx)
                                        }
                                    }
                                },
                                valueRange = 12f..64f,
                                modifier = Modifier.width(120.dp)
                            )
                        }
                    }

                    if (showMoreTray) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF181B27))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!isBlankMode) {
                                OutlinedButton(onClick = { showFindBar = !showFindBar; showMoreTray = false }) {
                                    Text("🔍 Axtar", fontSize = 12.sp, color = Color.White)
                                }
                                OutlinedButton(onClick = {
                                    onCopyPageText((currentPageNum - 1).coerceIn(pages.indices))
                                    showMoreTray = false
                                }) { Text("📋 Mətn Kopyala", fontSize = 12.sp, color = Color.White) }
                            }
                            OutlinedButton(onClick = {
                                onPickImage((currentPageNum - 1).coerceIn(pages.indices))
                                showMoreTray = false
                            }) { Text("📷 Şəkil Əlavə Et", fontSize = 12.sp, color = Color.White) }
                            OutlinedButton(onClick = {
                                twoPageMode = !twoPageMode; showMoreTray = false
                            }) { Text(if (twoPageMode) "📄 Tək Səhifə" else "📖 2 Səhifə", fontSize = 12.sp, color = Color.White) }
                            OutlinedButton(onClick = {
                                isFullscreen = true; showMoreTray = false
                            }) { Text("⛶ Tam Ekran", fontSize = 12.sp, color = Color.White) }
                            OutlinedButton(onClick = {
                                val idx = (currentPageNum - 1).coerceIn(pages.indices)
                                val p = pages[idx]
                                val oldH = p.baseH
                                val rotatedItems = p.items.map { rotateItem90CW(it, oldH) }.toMutableList()
                                pages[idx] = PageDraft(
                                    pageNum = p.pageNum,
                                    rotation = (p.rotation + 90) % 360,
                                    baseW = p.baseH,
                                    baseH = p.baseW,
                                    items = rotatedItems
                                )
                                renderTick++
                                onMarkDirty(idx)
                                showMoreTray = false
                            }) { Text("↻ 90° Fırlat", fontSize = 12.sp, color = Color.White) }
                            if (isBlankMode) {
                                OutlinedButton(onClick = {
                                    val nextNum = pages.size + 1
                                    pages.add(PageDraft(pageNum = nextNum, baseW = 900f, baseH = 1200f))
                                    onMarkDirty(nextNum - 1)
                                    showMoreTray = false
                                    scope.launch { listState.animateScrollToItem(nextNum - 1) }
                                }) { Text("+ Səhifə", fontSize = 12.sp, color = Color.White) }
                            }
                            OutlinedButton(onClick = { performRedo(); showMoreTray = false }, enabled = redoStack.isNotEmpty()) {
                                Text("↪ İrəli (Redo)", fontSize = 12.sp, color = Color.White)
                            }
                            OutlinedButton(onClick = { onPrintPdf(); showMoreTray = false }) {
                                Text("🖨 Çap Et", fontSize = 12.sp, color = Color.White)
                            }
                            OutlinedButton(onClick = { showDocInfo = true; showMoreTray = false }) {
                                Text("ℹ️ Məlumat", fontSize = 12.sp, color = Color.White)
                            }
                            OutlinedButton(onClick = {
                                val idx = (currentPageNum - 1).coerceIn(pages.indices)
                                if (pages[idx].items.isNotEmpty()) {
                                    pushUndo(idx)
                                    pages[idx].items.clear()
                                    renderTick++
                                    onMarkDirty(idx)
                                }
                                showMoreTray = false
                            }) { Text("🗑 Səhifəni Təmizlə", fontSize = 12.sp, color = Color(0xFFFCA5A5)) }
                        }
                    }

                    // Bottom Tool Dock
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val tools = listOf(
                            Triple(EditorTool.MOVE, "Gəz/Seç", "✋"),
                            Triple(EditorTool.PEN, "Qələm", "✏️"),
                            Triple(EditorTool.HIGHLIGHTER, "Marker", "🖍️"),
                            Triple(EditorTool.SHAPE, "Fiqur", "⬜"),
                            Triple(EditorTool.TEXT, "Mətn", "T"),
                            Triple(EditorTool.ERASER, "Pozan", "🧹")
                        )
                        for ((tool, label, iconTxt) in tools) {
                            val selected = activeTool == tool
                            val bg = when {
                                selected && tool == EditorTool.ERASER -> Color(0xFFEF4444)
                                selected -> Color(0xFF3B82F6)
                                else -> Color.Transparent
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(bg)
                                    .clickable {
                                        if (tool != EditorTool.TEXT) commitInlineText()
                                        if (tool != EditorTool.MOVE) { selectedPageIdx = -1; selectedItemIdx = -1 }
                                        activeTool = tool
                                        showStyleTray = false
                                        showMoreTray = false
                                        showShapeTray = (tool == EditorTool.SHAPE)
                                        showTextTray = (tool == EditorTool.TEXT)
                                        if (tool == EditorTool.HIGHLIGHTER && currentWidth < 12f) currentWidth = 16f
                                        else if (tool == EditorTool.PEN && currentWidth > 12f) currentWidth = 4f
                                    }
                                    .padding(vertical = 5.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(iconTxt, fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                Text(label, fontSize = 9.5.sp, color = if (selected) Color.White else Color(0xFFCBD5E1))
                            }
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    showShapeTray = false; showMoreTray = false; showTextTray = false
                                    showStyleTray = !showStyleTray
                                }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(Color(parseColorSafe(currentColor)))
                                    .border(1.5.dp, Color.White, CircleShape)
                            )
                            Text("Rəng", fontSize = 9.5.sp, color = Color(0xFFCBD5E1))
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    showStyleTray = false; showShapeTray = false; showTextTray = false
                                    showMoreTray = !showMoreTray
                                }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("•••", fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.Bold)
                            Text("Digər", fontSize = 9.5.sp, color = Color(0xFFCBD5E1))
                        }
                    }
                }
            }
        }

        // Fullscreen Exit Pill
        if (isFullscreen) {
            Surface(
                onClick = { isFullscreen = false },
                shape = CircleShape,
                color = Color(0xCC141722),
                border = BorderStroke(1.dp, Color(0x44FFFFFF)),
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)
            ) {
                Text("Tam Ekrandan Çıx", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
            }
        }
    }

    // Page Jump Dialog
    if (showJumpDialog) {
        var pageIn by remember { mutableStateOf(currentPageNum.toString()) }
        AlertDialog(
            onDismissRequest = { showJumpDialog = false },
            containerColor = Color(0xFF161924),
            title = { Text("Səhifəyə Keç (1–${pages.size})", color = Color.White, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = pageIn,
                    onValueChange = { pageIn = it.filter { c -> c.isDigit() } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
            },
            confirmButton = {
                Button(onClick = {
                    val target = ((pageIn.toIntOrNull() ?: 1) - 1).coerceIn(pages.indices)
                    showJumpDialog = false
                    scope.launch { listState.scrollToItem(target) }
                }) { Text("Keç") }
            },
            dismissButton = { TextButton(onClick = { showJumpDialog = false }) { Text("Bağla") } }
        )
    }

    // Thumbnails Drawer Dialog
    if (showDrawer) {
        AlertDialog(
            onDismissRequest = { showDrawer = false },
            containerColor = Color(0xFF141722),
            title = { Text("Səhifələr (${pages.size})", color = Color.White, fontSize = 16.sp) },
            text = {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(380.dp)
                ) {
                    gridItemsIndexed(pages) { i, p ->
                        var thumb by remember(i) { mutableStateOf(pdfEngine.getCachedPage(i, p.rotation, 160)) }
                        LaunchedEffect(i, isBlankMode) {
                            if (!isBlankMode && thumb == null) thumb = pdfEngine.renderPage(i, p.rotation, 160)
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (i == currentPageNum - 1) Color(0x443B82F6) else Color(0xFF1B1E2B))
                                .clickable {
                                    showDrawer = false
                                    scope.launch { listState.scrollToItem(i) }
                                }
                                .padding(4.dp)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().aspectRatio(0.75f).background(Color.White),
                                contentAlignment = Alignment.Center
                            ) {
                                val b = thumb
                                if (b != null && !b.isRecycled) {
                                    Image(bitmap = b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                                } else {
                                    Text("${p.pageNum}", color = Color(0xFF64748B), fontWeight = FontWeight.Bold)
                                }
                            }
                            Text("${p.pageNum}", color = Color.White, fontSize = 11.sp)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDrawer = false }) { Text("Bağla") } }
        )
    }

    // Document Info Dialog
    if (showDocInfo) {
        val p0 = pages.firstOrNull()
        AlertDialog(
            onDismissRequest = { showDocInfo = false },
            containerColor = Color(0xFF141722),
            title = { Text("Sənəd Məlumatı", color = Color.White, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Ad: $title", color = Color.White, fontSize = 13.sp)
                    Text("Səhifə sayı: ${pages.size}", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    Text("Fayl ölçüsü: ${if (docSizeBytes > 0) String.format("%.2f MB", docSizeBytes / (1024f * 1024f)) else "Lövhə"}", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    if (p0 != null) Text("Səhifə ölçüsü: ${p0.baseW.roundToInt()} × ${p0.baseH.roundToInt()} pt", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(onClick = { showDocInfo = false }) { Text("Bağla") } }
        )
    }

    if (showOfflineDialog) {
        AlertDialog(
            onDismissRequest = { showOfflineDialog = false },
            containerColor = Color(0xFF161924),
            title = { Text("Offline Rejim Xəbərdarlığı", color = Color(0xFFFBBF24)) },
            text = {
                Text(
                    "Hazırda internet bağlantısı yoxdur — son dəyişikliklər buluda göndərilməyib. Çıxmazdan əvvəl PDF kimi yükləməyiniz tövsiyə olunur.",
                    color = Color(0xFFCBD5E1),
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { showOfflineDialog = false; onExportPdf() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B), contentColor = Color.Black)
                ) { Text("PDF Yüklə") }
            },
            dismissButton = {
                TextButton(onClick = { showOfflineDialog = false; onBack(true) }) { Text("Lokal Saxla və Çıx") }
            }
        )
    }
}

@Composable
private fun NativePageBoard(
    pageIdx: Int,
    page: PageDraft,
    totalPages: Int,
    isBlankMode: Boolean,
    pdfEngine: NativePdfEngine,
    activeTool: EditorTool,
    currentColor: String,
    currentWidth: Float,
    currentTextSize: Float,
    selectedShape: String,
    shapeFilled: Boolean,
    smartShapeEnabled: Boolean,
    selectedItemIdx: Int,
    editingItemIdx: Int,
    editingTextValue: String,
    onEditingTextChange: (String) -> Unit,
    onCommitInlineText: () -> Unit,
    renderTick: Int,
    onPushUndo: () -> Unit,
    onSelectItem: (Int) -> Unit,
    onDragObjectState: (Boolean) -> Unit,
    onOpenInlineText: (Int, String) -> Unit,
    onChanged: () -> Unit
) {
    // Freeform margins around PDF sheet (same coordinate system: PDF sheet starts at (0,0), margins are [-marginX..baseW+marginX])
    val marginX = if (isBlankMode) 0f else 64f
    val marginY = if (isBlankMode) 0f else 24f
    val boardLogicalW = page.baseW + marginX * 2f
    val boardLogicalH = page.baseH + marginY * 2f

    var boardSizePx by remember { mutableStateOf(IntSize(900, 1200)) }
    var pageBmp by remember(pageIdx, page.rotation) {
        mutableStateOf(
            if (isBlankMode) null
            else pdfEngine.getCachedPage(pageIdx, page.rotation, boardSizePx.width.coerceAtLeast(720))
        )
    }

    LaunchedEffect(pageIdx, page.rotation, isBlankMode, boardSizePx.width) {
        if (!isBlankMode && boardSizePx.width > 0) {
            val rendered = pdfEngine.renderPage(pageIdx, page.rotation, boardSizePx.width.coerceIn(540, 1300))
            if (rendered != null) pageBmp = rendered
        }
    }

    var liveStroke by remember { mutableStateOf<DrawItem?>(null) }
    var snappedStroke by remember { mutableStateOf<DrawItem?>(null) }
    var liveTick by remember { mutableIntStateOf(0) }
    var lastTapTime by remember { mutableLongStateOf(0L) }
    var lastTapItem by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()

    val aspect = (boardLogicalW / boardLogicalH.coerceAtLeast(1f)).coerceIn(0.35f, 2.5f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isBlankMode) Color.White else Color(0xFF141620))
            .border(if (isBlankMode) 0.dp else 1.dp, if (isBlankMode) Color.Transparent else Color(0x18FFFFFF), RoundedCornerShape(10.dp))
            .onSizeChanged { boardSizePx = it }
            .pointerInput(activeTool, currentColor, currentWidth, currentTextSize, selectedShape, shapeFilled, smartShapeEnabled, selectedItemIdx) {
                if (activeTool == EditorTool.MOVE) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val sx = boardSizePx.width.coerceAtLeast(1) / boardLogicalW
                        val sy = boardSizePx.height.coerceAtLeast(1) / boardLogicalH
                        val pt = PointPt(down.position.x / sx - marginX, down.position.y / sy - marginY)

                        var handleHit: String? = null
                        if (selectedItemIdx in page.items.indices) {
                            val sel = page.items[selectedItemIdx]
                            if (sel.type == "text" || sel.x2 != 0f || sel.y2 != 0f) {
                                val b = getItemBounds(sel)
                                val mx = (b.minX + b.maxX) / 2f
                                val my = (b.minY + b.maxY) / 2f
                                val handles = listOf(
                                    "tl" to PointPt(b.minX, b.minY), "tc" to PointPt(mx, b.minY), "tr" to PointPt(b.maxX, b.minY),
                                    "ml" to PointPt(b.minX, my), "mr" to PointPt(b.maxX, my),
                                    "bl" to PointPt(b.minX, b.maxY), "bc" to PointPt(mx, b.maxY), "br" to PointPt(b.maxX, b.maxY)
                                )
                                for ((hid, hp) in handles) {
                                    if (hypot((pt.x - hp.x).toDouble(), (pt.y - hp.y).toDouble()) <= 26f) {
                                        handleHit = hid
                                        break
                                    }
                                }
                            }
                        }

                        var hitIdx = -1
                        if (handleHit == null) {
                            for (i in page.items.indices.reversed()) {
                                if (hitTestDrawItem(page.items[i], pt, 16f)) { hitIdx = i; break }
                            }
                        }

                        if (handleHit == null && hitIdx < 0) {
                            onSelectItem(-1)
                            return@awaitEachGesture
                        }

                        // Double tap on text item opens inline editor directly!
                        val now = System.currentTimeMillis()
                        if (handleHit == null && hitIdx >= 0 && page.items[hitIdx].type == "text" && lastTapItem == hitIdx && (now - lastTapTime) < 350L) {
                            lastTapTime = 0L
                            lastTapItem = -1
                            down.consume()
                            onOpenInlineText(hitIdx, page.items[hitIdx].text)
                            return@awaitEachGesture
                        }
                        lastTapTime = now
                        lastTapItem = hitIdx

                        onDragObjectState(true)
                        onPushUndo()
                        if (hitIdx >= 0) onSelectItem(hitIdx)
                        val targetIdx = if (handleHit != null) selectedItemIdx else hitIdx
                        var prevPt = pt
                        val origItem = page.items.getOrNull(targetIdx)
                        val origBounds = origItem?.let { getItemBounds(it) }

                        down.consume()
                        try {
                            do {
                                val ev = awaitPointerEvent()
                                if (ev.changes.count { it.pressed } >= 2) break
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) { ch.consume(); break }
                                val curPt = PointPt(ch.position.x / sx - marginX, ch.position.y / sy - marginY)
                                if (targetIdx in page.items.indices) {
                                    val cur = page.items[targetIdx]
                                    if (handleHit != null && origItem != null && origBounds != null) {
                                        val dx = curPt.x - pt.x
                                        val dy = curPt.y - pt.y
                                        if (cur.type == "text") {
                                            // Resize text box WITHOUT changing font size (same as desktop!)
                                            val nw = if (handleHit.contains("r")) max(60f, origItem.boxWidth + dx) else if (handleHit.contains("l")) max(60f, origItem.boxWidth - dx) else cur.boxWidth
                                            val nx = if (handleHit.contains("l")) origItem.x1 + (origItem.boxWidth - nw) else cur.x1
                                            val origH = max(24f, origBounds.maxY - origBounds.minY)
                                            val nh = if (handleHit.contains("b")) max(24f, origH + dy) else if (handleHit.contains("t")) max(24f, origH - dy) else cur.boxHeight
                                            val ny = if (handleHit.contains("t")) origItem.y1 + (origH - nh) else cur.y1
                                            page.items[targetIdx] = cur.copy(x1 = nx, y1 = ny, boxWidth = nw, boxHeight = nh)
                                        } else {
                                            var nx1 = origItem.x1; var ny1 = origItem.y1; var nx2 = origItem.x2; var ny2 = origItem.y2
                                            if (handleHit.contains("l")) nx1 += dx
                                            if (handleHit.contains("r")) nx2 += dx
                                            if (handleHit.contains("t")) ny1 += dy
                                            if (handleHit.contains("b")) ny2 += dy
                                            if (cur.type == "image" && handleHit in listOf("tl", "tr", "bl", "br")) {
                                                val asp = max(0.1f, (origItem.x2 - origItem.x1) / max(1f, origItem.y2 - origItem.y1))
                                                val h = (nx2 - nx1) / asp
                                                if (handleHit.contains("t")) ny1 = ny2 - h else ny2 = ny1 + h
                                            }
                                            page.items[targetIdx] = cur.copy(x1 = nx1, y1 = ny1, x2 = nx2, y2 = ny2)
                                        }
                                    } else {
                                        page.items[targetIdx] = translateDrawItem(cur, curPt.x - prevPt.x, curPt.y - prevPt.y)
                                        prevPt = curPt
                                    }
                                    liveTick++
                                }
                                ch.consume()
                            } while (true)
                        } finally {
                            onDragObjectState(false)
                            onChanged()
                        }
                    }
                    return@pointerInput
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val sx = boardSizePx.width.coerceAtLeast(1) / boardLogicalW
                    val sy = boardSizePx.height.coerceAtLeast(1) / boardLogicalH
                    val startPt = PointPt(down.position.x / sx - marginX, down.position.y / sy - marginY)

                    if (activeTool == EditorTool.TEXT) {
                        down.consume()
                        var existing = -1
                        for (i in page.items.indices.reversed()) {
                            if (page.items[i].type == "text" && hitTestDrawItem(page.items[i], startPt, 12f)) {
                                existing = i; break
                            }
                        }
                        if (existing >= 0) {
                            onOpenInlineText(existing, page.items[existing].text)
                        } else {
                            onPushUndo()
                            val newItem = DrawItem(type = "text", color = currentColor, width = currentTextSize, alpha = 1f, x1 = startPt.x, y1 = startPt.y, boxWidth = 220f, text = "")
                            page.items.add(newItem)
                            onOpenInlineText(page.items.lastIndex, "")
                        }
                        return@awaitEachGesture
                    }

                    if (activeTool == EditorTool.ERASER) {
                        onPushUndo()
                        down.consume()
                        fun eraseAt(p: PointPt) {
                            for (i in page.items.indices.reversed()) {
                                if (hitTestDrawItem(page.items[i], p, max(16f, currentWidth * 1.6f))) {
                                    page.items.removeAt(i)
                                    liveTick++
                                    break
                                }
                            }
                        }
                        eraseAt(startPt)
                        do {
                            val ev = awaitPointerEvent()
                            if (ev.changes.count { it.pressed } >= 2) break
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) { ch.consume(); break }
                            eraseAt(PointPt(ch.position.x / sx - marginX, ch.position.y / sy - marginY))
                            ch.consume()
                        } while (true)
                        onChanged()
                        return@awaitEachGesture
                    }

                    onPushUndo()
                    val pts = mutableListOf(startPt)
                    var curStroke = if (activeTool == EditorTool.SHAPE) {
                        DrawItem(type = selectedShape, color = currentColor, width = currentWidth, alpha = 1f, filled = shapeFilled, x1 = startPt.x, y1 = startPt.y, x2 = startPt.x, y2 = startPt.y)
                    } else {
                        DrawItem(
                            type = if (activeTool == EditorTool.HIGHLIGHTER) "highlighter" else "pen",
                            color = currentColor,
                            width = currentWidth,
                            alpha = if (activeTool == EditorTool.HIGHLIGHTER) 0.35f else 1f,
                            points = pts
                        )
                    }
                    liveStroke = curStroke
                    snappedStroke = null
                    var smartJob = scope.launch { }
                    down.consume()

                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.count { it.pressed } >= 2) {
                            liveStroke = null; snappedStroke = null; smartJob.cancel()
                            return@awaitEachGesture
                        }
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) { ch.consume(); break }
                        val p = PointPt(ch.position.x / sx - marginX, ch.position.y / sy - marginY)
                        if (activeTool == EditorTool.SHAPE) {
                            curStroke = curStroke.copy(x2 = p.x, y2 = p.y)
                            liveStroke = curStroke
                            liveTick++
                        } else if (snappedStroke == null) {
                            val last = pts.last()
                            if (hypot((p.x - last.x).toDouble(), (p.y - last.y).toDouble()) >= 1.5) {
                                pts.add(p)
                                liveTick++
                                if (smartShapeEnabled && activeTool == EditorTool.PEN) {
                                    smartJob.cancel()
                                    val snap = pts.toList()
                                    smartJob = scope.launch {
                                        delay(460)
                                        val detected = detectSmartShapeNative(snap, currentColor, currentWidth, 1f)
                                        if (detected != null && liveStroke != null) {
                                            snappedStroke = detected
                                            liveTick++
                                        }
                                    }
                                }
                            }
                        }
                        ch.consume()
                    } while (true)

                    smartJob.cancel()
                    page.items.add(snappedStroke ?: curStroke)
                    liveStroke = null
                    snappedStroke = null
                    onChanged()
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val unused1 = renderTick
            val unused2 = liveTick
            val sx = size.width / boardLogicalW.coerceAtLeast(1f)
            val sy = size.height / boardLogicalH.coerceAtLeast(1f)
            val sheetLeftPx = marginX * sx
            val sheetTopPx = marginY * sy
            val sheetWPx = page.baseW * sx
            val sheetHPx = page.baseH * sy

            // 1. White sheet background + PDF Bitmap inside Freeform margins
            val bmp: Bitmap? = pageBmp
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                if (!isBlankMode) {
                    val sheetPaint = AndroidPaint().apply { color = AndroidColor.WHITE }
                    nc.drawRect(sheetLeftPx, sheetTopPx, sheetLeftPx + sheetWPx, sheetTopPx + sheetHPx, sheetPaint)
                }
                if (bmp != null && !bmp.isRecycled) {
                    val dst = android.graphics.RectF(sheetLeftPx, sheetTopPx, sheetLeftPx + sheetWPx, sheetTopPx + sheetHPx)
                    nc.drawBitmap(bmp, null, dst, null)
                } else if (isBlankMode) {
                    val step = sx * 24f
                    if (step >= 6f) {
                        val dotPaint = AndroidPaint().apply { color = AndroidColor.argb(28, 0, 0, 0) }
                        var gx = step
                        while (gx < size.width) {
                            var gy = step
                            while (gy < size.height) {
                                nc.drawCircle(gx, gy, 1.3f, dotPaint)
                                gy += step
                            }
                            gx += step
                        }
                    }
                }

                // 2. Vector annotations & active ink across BOTH PDF sheet & margins!
                nc.save()
                nc.scale(sx, sy)
                nc.translate(marginX, marginY)
                for (i in page.items.indices) {
                    if (i == editingItemIdx) continue
                    drawVectorItemAndroid(nc, page.items[i])
                }
                (snappedStroke ?: liveStroke)?.let { drawVectorItemAndroid(nc, it) }

                if (selectedItemIdx in page.items.indices && selectedItemIdx != editingItemIdx) {
                    val sel = page.items[selectedItemIdx]
                    val b = getItemBounds(sel)
                    val selPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                        color = AndroidColor.parseColor("#0A84FF")
                        strokeWidth = 2.2f
                        style = AndroidPaint.Style.STROKE
                    }
                    nc.drawRect(b.minX, b.minY, b.maxX, b.maxY, selPaint)
                    if (sel.type == "text" || sel.x2 != 0f || sel.y2 != 0f) {
                        val mx = (b.minX + b.maxX) / 2f
                        val my = (b.minY + b.maxY) / 2f
                        val fillP = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                            color = AndroidColor.parseColor("#0A84FF")
                            style = AndroidPaint.Style.FILL
                        }
                        val stP = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                            color = AndroidColor.WHITE
                            strokeWidth = 2f
                            style = AndroidPaint.Style.STROKE
                        }
                        for ((hx, hy) in listOf(
                            b.minX to b.minY, mx to b.minY, b.maxX to b.minY,
                            b.minX to my, b.maxX to my,
                            b.minX to b.maxY, mx to b.maxY, b.maxX to b.maxY
                        )) {
                            nc.drawCircle(hx, hy, 6.5f, fillP)
                            nc.drawCircle(hx, hy, 6.5f, stP)
                        }
                    }
                }
                nc.restore()
            }
        }

        // Page Number Pill
        Surface(
            color = Color(0xAA0F1118),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
        ) {
            Text(
                text = "${page.pageNum} / $totalPages",
                color = Color(0xFFE2E8F0),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // Direct In-Box Text Editor overlay
        if (editingItemIdx in page.items.indices) {
            val item = page.items[editingItemIdx]
            val sx = boardSizePx.width.coerceAtLeast(1) / boardLogicalW
            val sy = boardSizePx.height.coerceAtLeast(1) / boardLogicalH
            val offX = ((marginX + item.x1) * sx).roundToInt()
            val offY = ((marginY + item.y1 - item.width) * sy).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset(offX, offY) }
                    .widthIn(min = 140.dp, max = 280.dp)
                    .border(1.5.dp, Color(0xFF0A84FF), RoundedCornerShape(4.dp))
                    .background(Color(0x110A84FF))
                    .padding(4.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicTextField(
                        value = editingTextValue,
                        onValueChange = onEditingTextChange,
                        textStyle = TextStyle(
                            color = Color(parseColorSafe(item.color)),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        cursorBrush = SolidColor(Color(0xFF0A84FF)),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            onClick = onCommitInlineText,
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF0A84FF)
                        ) {
                            Text("OK", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                    }
                }
            }
        }
    }
}
