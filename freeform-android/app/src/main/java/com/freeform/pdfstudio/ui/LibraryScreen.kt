package com.freeform.pdfstudio.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freeform.pdfstudio.model.DocMeta
import com.freeform.pdfstudio.model.SupabaseConfig

@Composable
fun LibraryScreen(
    docs: List<DocMeta>,
    categories: List<String>,
    sbConfig: SupabaseConfig,
    isOnline: Boolean,
    isSyncing: Boolean,
    onPickPdf: () -> Unit,
    onOpenUrlPdf: (String) -> Unit,
    onCreateBlank: () -> Unit,
    onOpenDoc: (DocMeta) -> Unit,
    onToggleFavorite: (DocMeta) -> Unit,
    onRenameDoc: (DocMeta, String) -> Unit,
    onSetCategory: (DocMeta, String) -> Unit,
    onDeleteDoc: (DocMeta) -> Unit,
    onAddCategory: (String) -> Unit,
    onSaveSbConfig: (String, String) -> Unit,
    onDisconnectSb: () -> Unit,
    onAuthEmail: (String, String, Boolean) -> Unit,
    onAuthGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf("all") }
    var showSbModal by remember { mutableStateOf(false) }
    var showAddCatDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var cardMenuDoc by remember { mutableStateOf<DocMeta?>(null) }

    // Always recompute directly from immutable snapshot list so startup/sync updates appear immediately
    val q = search.trim().lowercase()
    val filteredDocs = docs.filter { d ->
        if (q.isNotEmpty() && !d.title.lowercase().contains(q) && !d.category.lowercase().contains(q)) {
            false
        } else when (activeFilter) {
            "fav" -> d.favorite
            "recent" -> (System.currentTimeMillis() - d.updatedAt) <= 7L * 86400_000L
            "all" -> true
            else -> d.category == activeFilter
        }
    }.let { if (activeFilter == "recent") it.take(12) else it }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0C11))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Desktop-Parity Studio Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF10121A))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFEEF2FF)))),
                    contentAlignment = Alignment.Center
                ) {
                    Text("✎", fontSize = 18.sp, color = Color(0xFF0A84FF), fontWeight = FontWeight.ExtraBold)
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Freeform PDF Studio",
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Son açılanlar, kateqoriyalar və qələm qeydləri",
                        color = Color(0xFF9499AD),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val badgeColor = when {
                    !isOnline -> Color(0xFFFCD34D)
                    sbConfig.isSignedIn -> Color(0xFF6EE7B7)
                    sbConfig.isConfigured -> Color(0xFF93C5FD)
                    else -> Color(0xFFE2E8F0)
                }
                val badgeText = when {
                    !isOnline -> "Offline"
                    isSyncing -> "Sinxron..."
                    sbConfig.isSignedIn -> "Supabase ✓"
                    sbConfig.isConfigured -> "Daxil ol"
                    else -> "Bulud Qoş"
                }
                Surface(
                    onClick = { showSbModal = true },
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF181B26),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            // Search Field + Sync Refresh Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Kitabxanada axtar...", fontSize = 13.sp, color = Color(0xFF9499AD)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF9499AD)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color(0xFF161924),
                        unfocusedContainerColor = Color(0xFF161924),
                        focusedBorderColor = Color(0xFF3B82F6),
                        unfocusedBorderColor = Color(0x22FFFFFF),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier.weight(1f)
                )
                if (sbConfig.isSignedIn) {
                    Surface(
                        onClick = onSyncNow,
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF161924),
                        border = BorderStroke(1.dp, Color(0x22FFFFFF)),
                        modifier = Modifier.size(50.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Refresh, contentDescription = "Sinxronlaşdır", tint = Color(0xFF93C5FD))
                        }
                    }
                }
            }

            // Desktop-Parity Quick Actions Row (PDF Aç, Linkdən Aç, Yeni Boş Lövhə)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Button(
                    onClick = onPickPdf,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                    modifier = Modifier.weight(1f).height(42.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("PDF Aç", fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { showUrlDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0xFF161924),
                        contentColor = Color.White
                    ),
                    modifier = Modifier.weight(0.95f).height(42.dp)
                ) {
                    Text("Linkdən", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = onCreateBlank,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    border = BorderStroke(1.dp, Color(0x553B82F6)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0xFF161924),
                        contentColor = Color(0xFF93C5FD)
                    ),
                    modifier = Modifier.weight(1.05f).height(42.dp)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Boş Lövhə", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1)
                }
            }

            // Category Filter Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val chips = listOf("all" to "Hamısı", "recent" to "Son açılanlar", "fav" to "Sevimlilər") +
                    categories.map { it to it }
                for ((id, label) in chips) {
                    val selected = activeFilter == id
                    FilterChip(
                        selected = selected,
                        onClick = { activeFilter = id },
                        label = { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                        shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF3B82F6),
                            selectedLabelColor = Color.White,
                            containerColor = Color(0xFF161924),
                            labelColor = Color(0xFF9499AD)
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = Color(0x22FFFFFF)
                        )
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = { showAddCatDialog = true },
                    label = { Text("+ Kateqoriya", fontSize = 12.sp) },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color(0xFF161924),
                        labelColor = Color(0xFFCBD5E1)
                    )
                )
            }
        }

        // 2-Column Document Grid
        if (filteredDocs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (docs.isEmpty()) "Hələ açılmış sənəd yoxdur.\nYuxarıdan PDF seçin və ya Freeform lövhə yaradın."
                    else "Bu filtrə uyğun sənəd tapılmadı.",
                    color = Color(0xFF9499AD),
                    fontSize = 14.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filteredDocs, key = { it.docKey }) { doc ->
                    DocCardItem(
                        doc = doc,
                        onClick = { onOpenDoc(doc) },
                        onFav = { onToggleFavorite(doc) },
                        onMore = { cardMenuDoc = doc }
                    )
                }
            }
        }
    }

    if (showUrlDialog) {
        var urlTxt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            containerColor = Color(0xFF161924),
            title = { Text("Linkdən PDF Aç", color = Color.White, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = urlTxt,
                    onValueChange = { urlTxt = it },
                    placeholder = { Text("https://.../file.pdf", color = Color(0xFF9499AD)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
            },
            confirmButton = {
                Button(onClick = {
                    val u = urlTxt.trim()
                    showUrlDialog = false
                    if (u.isNotEmpty()) onOpenUrlPdf(u)
                }) { Text("Aç") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("Ləğv et") }
            }
        )
    }

    if (showAddCatDialog) {
        var catName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddCatDialog = false },
            containerColor = Color(0xFF161924),
            title = { Text("Yeni Kateqoriya", color = Color.White, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = catName,
                    onValueChange = { catName = it },
                    placeholder = { Text("məs. Fizika, Tarix", color = Color(0xFF9499AD)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (catName.isNotBlank()) {
                        onAddCategory(catName.trim())
                        activeFilter = catName.trim()
                    }
                    showAddCatDialog = false
                }) { Text("Əlavə et") }
            },
            dismissButton = {
                TextButton(onClick = { showAddCatDialog = false }) { Text("Ləğv et") }
            }
        )
    }

    cardMenuDoc?.let { doc ->
        var renameTxt by remember(doc.docKey) { mutableStateOf(doc.title) }
        AlertDialog(
            onDismissRequest = { cardMenuDoc = null },
            containerColor = Color(0xFF161924),
            title = { Text("Sənəd Ayarları", color = Color.White, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = renameTxt,
                        onValueChange = { renameTxt = it },
                        label = { Text("Ad", fontSize = 12.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                    )
                    Button(
                        onClick = {
                            if (renameTxt.isNotBlank()) onRenameDoc(doc, renameTxt.trim())
                            cardMenuDoc = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Adı Saxla", fontSize = 12.5.sp) }

                    Text("Kateqoriya:", color = Color(0xFF9499AD), fontSize = 12.sp)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (c in listOf("") + categories) {
                            FilterChip(
                                selected = doc.category == c,
                                onClick = {
                                    onSetCategory(doc, c)
                                    cardMenuDoc = null
                                },
                                label = { Text(c.ifEmpty { "Yoxdur" }, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteDoc(doc)
                    cardMenuDoc = null
                }) {
                    Text("Sil", color = Color(0xFFEF4444))
                }
            },
            dismissButton = {
                TextButton(onClick = { cardMenuDoc = null }) { Text("Bağla") }
            }
        )
    }

    if (showSbModal) {
        SupabaseDialog(
            cfg = sbConfig,
            onDismiss = { showSbModal = false },
            onSaveConfig = onSaveSbConfig,
            onDisconnect = onDisconnectSb,
            onAuthEmail = onAuthEmail,
            onAuthGoogle = onAuthGoogle,
            onSignOut = onSignOut,
            onSyncNow = onSyncNow
        )
    }
}

private fun formatRelTimeAz(ts: Long): String {
    if (ts <= 0L) return ""
    val diffMin = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
    if (diffMin < 1L) return "İndi"
    if (diffMin < 60L) return "$diffMin dəq əvvəl"
    val diffHr = diffMin / 60L
    if (diffHr < 24L) return "$diffHr saat əvvəl"
    val diffDay = diffHr / 24L
    if (diffDay == 1L) return "Dünən"
    return "$diffDay gün əvvəl"
}

@Composable
private fun DocCardItem(
    doc: DocMeta,
    onClick: () -> Unit,
    onFav: () -> Unit,
    onMore: () -> Unit
) {
    val thumbBmp = remember(doc.thumbDataUrl) {
        val b64 = doc.thumbDataUrl.substringAfter("base64,", "")
        if (b64.isEmpty()) null
        else runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF141722),
        border = BorderStroke(1.dp, Color(0x1EFFFFFF)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.8f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (doc.isBlank) Color(0xFFF8FAFC) else Color.White)
            ) {
                if (thumbBmp != null) {
                    Image(
                        bitmap = thumbBmp,
                        contentDescription = doc.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = if (doc.isBlank) "Lövhə" else "PDF",
                        color = Color(0xFF64748B),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }

                IconButton(
                    onClick = onFav,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(28.dp)
                        .background(Color(0xAA0F1118), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = "Sevimli",
                        tint = if (doc.favorite) Color(0xFFFBBF24) else Color(0xFFCBD5E1),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = doc.title,
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onMore, modifier = Modifier.size(26.dp)) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "Ayarlar",
                        tint = Color(0xFF9499AD),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "${doc.numPages} səh • ${formatRelTimeAz(doc.updatedAt)}",
                    color = Color(0xFF9499AD),
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (doc.category.isNotBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0x283B82F6)
                    ) {
                        Text(
                            text = doc.category,
                            color = Color(0xFF93C5FD),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SupabaseDialog(
    cfg: SupabaseConfig,
    onDismiss: () -> Unit,
    onSaveConfig: (String, String) -> Unit,
    onDisconnect: () -> Unit,
    onAuthEmail: (String, String, Boolean) -> Unit,
    onAuthGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit
) {
    var urlIn by remember(cfg.url) { mutableStateOf(cfg.url) }
    var keyIn by remember(cfg.anonKey) { mutableStateOf(cfg.anonKey) }
    var emailIn by remember { mutableStateOf("") }
    var passIn by remember { mutableStateOf("") }
    var showSql by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141722),
        title = { Text("Supabase Bulud Sinxronu", color = Color.White, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = urlIn,
                    onValueChange = { urlIn = it },
                    label = { Text("Supabase URL", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                OutlinedTextField(
                    value = keyIn,
                    onValueChange = { keyIn = it },
                    label = { Text("Publishable / Anon Key", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveConfig(urlIn, keyIn) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Saxla", fontSize = 12.sp) }
                    OutlinedButton(onClick = onDisconnect) { Text("Ayır", fontSize = 12.sp) }
                }

                if (cfg.isConfigured) {
                    HorizontalDivider(color = Color(0x22FFFFFF))
                    if (cfg.isSignedIn) {
                        Text("Hesab: ${cfg.userEmail}", color = Color(0xFF6EE7B7), fontSize = 12.5.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onSyncNow, modifier = Modifier.weight(1f)) {
                                Text("İndi Sinxronlaşdır", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = onSignOut) { Text("Çıxış", fontSize = 12.sp) }
                        }
                    } else {
                        OutlinedTextField(
                            value = emailIn,
                            onValueChange = { emailIn = it },
                            label = { Text("Email", fontSize = 12.sp) },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                        )
                        OutlinedTextField(
                            value = passIn,
                            onValueChange = { passIn = it },
                            label = { Text("Şifrə (min 6 simvol)", fontSize = 12.sp) },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onAuthEmail(emailIn, passIn, false) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Daxil ol", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = { onAuthEmail(emailIn, passIn, true) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Qeydiyyat", fontSize = 12.sp) }
                        }
                        OutlinedButton(
                            onClick = onAuthGoogle,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Google ilə Daxil Ol", fontSize = 12.sp) }
                    }
                }

                TextButton(onClick = { showSql = !showSql }) {
                    Text(if (showSql) "SQL kodunu gizlət" else "SQL Kodunu Göstər / Kopyala", fontSize = 12.sp)
                }
                if (showSql) {
                    Button(onClick = {
                        clipboard.setText(AnnotatedString(SUPABASE_SETUP_SQL))
                    }) {
                        Text("SQL Kodunu Kopyala", fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Bağla") }
        }
    )
}

private const val SUPABASE_SETUP_SQL = """create table if not exists public.freeform_docs (
  id text primary key,
  user_id uuid references auth.users not null,
  doc_key text not null,
  title text,
  is_blank boolean default false,
  num_pages int default 1,
  category text default '',
  favorite boolean default false,
  thumb_data_url text default '',
  storage_path text default '',
  updated_at bigint not null
);
create table if not exists public.freeform_pages (
  id text primary key,
  user_id uuid references auth.users not null,
  doc_key text not null,
  page_num int not null,
  rotation int default 0,
  base_w real default 900,
  base_h real default 1200,
  items_json text default '[]',
  updated_at bigint not null
);
grant usage on schema public to anon, authenticated;
grant all on table public.freeform_docs to authenticated, service_role;
grant all on table public.freeform_pages to authenticated, service_role;
alter table public.freeform_docs enable row level security;
alter table public.freeform_pages enable row level security;
drop policy if exists "own_docs" on public.freeform_docs;
create policy "own_docs" on public.freeform_docs for all to authenticated using (auth.uid() = user_id) with check (auth.uid() = user_id);
drop policy if exists "own_pages" on public.freeform_pages;
create policy "own_pages" on public.freeform_pages for all to authenticated using (auth.uid() = user_id) with check (auth.uid() = user_id);
insert into storage.buckets (id, name, public) values ('freeform-pdfs', 'freeform-pdfs', false) on conflict do nothing;
do $$ begin
  drop policy if exists "own_pdf_files" on storage.objects;
  create policy "own_pdf_files" on storage.objects for all to authenticated using (bucket_id = 'freeform-pdfs' and auth.uid()::text = (storage.foldername(name))[1]) with check (bucket_id = 'freeform-pdfs' and auth.uid()::text = (storage.foldername(name))[1]);
exception when insufficient_privilege then null;
end $$;"""
