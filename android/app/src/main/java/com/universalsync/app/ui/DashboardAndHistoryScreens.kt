package com.universalsync.app.ui

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.ConnectionStatus
import com.universalsync.app.data.LocalClipboardItem
import com.universalsync.app.sync.ClipboardSyncManager
import kotlinx.coroutines.launch

@Composable
fun DashboardScreen(
    syncManager: ClipboardSyncManager,
    onOpenHistory: () -> Unit,
    onOpenPairing: () -> Unit,
    onOpenKeyboardSetup: () -> Unit,
    onOpenImage: (LocalClipboardItem) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by syncManager.connectionStatus.collectAsState()
    val devices by syncManager.devices.collectAsState()
    val items by syncManager.clipboardItems.collectAsState()
    val settings by syncManager.settings.collectAsState()
    val lastSyncMs by syncManager.lastSyncAtMs.collectAsState()
    val storageBytes by syncManager.storageUsageBytes.collectAsState()
    val pendingCount by syncManager.pendingUploadCount.collectAsState()
    val error by syncManager.activeError.collectAsState()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Universal Sync", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (pendingCount > 0) "$pendingCount pending offline" else "E2EE Real-time Sync",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(onClick = {
                    scope.launch {
                        syncManager.updateSettings(settings.copy(autoSyncEnabled = !settings.autoSyncEnabled))
                    }
                }) {
                    Icon(
                        imageVector = if (settings.autoSyncEnabled) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (settings.autoSyncEnabled) "Pause" else "Resume")
                }
            }
        }

        if (error != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = USColors.Danger.copy(alpha = 0.14f))) {
                    Text(
                        text = error!!,
                        color = USColors.Danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusStatCard(
                    title = "Status",
                    value = status.name.lowercase().replaceFirstChar { it.uppercase() },
                    dotColor = when (status) {
                        ConnectionStatus.ONLINE, ConnectionStatus.SYNCING -> USColors.Success
                        ConnectionStatus.PAUSED -> USColors.Warning
                        else -> USColors.Danger
                    },
                    modifier = Modifier.weight(1f),
                )
                StatusStatCard(
                    title = "Devices",
                    value = "${devices.count { it.isActive }} paired",
                    dotColor = USColors.Accent,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusStatCard(
                    title = "Last Sync",
                    value = lastSyncMs?.let {
                        DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                    } ?: "Waiting",
                    dotColor = Color(0xFF3B82F6),
                    modifier = Modifier.weight(1f),
                )
                StatusStatCard(
                    title = "Vault Storage",
                    value = Formatter.formatShortFileSize(context, storageBytes),
                    dotColor = Color(0xFFA855F7),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Quick Actions", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenPairing, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.QrCode, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pair", maxLines = 1)
                        }
                        OutlinedButton(onClick = onOpenKeyboardSetup, modifier = Modifier.weight(1f)) {
                            Text("Keyboard", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    syncManager.captureCurrentClipboard(explicitUserTrigger = true)
                                    syncManager.flushPendingQueue()
                                    syncManager.refreshHistoryFromServer()
                                    Toast.makeText(context, "Clipboard synced", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Sync", maxLines = 1)
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Recent Clipboard", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onOpenHistory) { Text("View All") }
            }
        }

        if (items.isEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("No synced items yet", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Copy text or an image using Universal Sync Keyboard or on your Mac.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(items.take(6), key = { it.id }) { item ->
                ClipboardCardRow(
                    item = item,
                    onCopy = {
                        scope.launch {
                            syncManager.copyItemToSystemClipboard(item)
                            Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onTogglePin = { scope.launch { syncManager.togglePin(item) } },
                    onToggleFavorite = { scope.launch { syncManager.toggleFavorite(item) } },
                    onDelete = { scope.launch { syncManager.deleteItem(item) } },
                    onPreviewImage = { onOpenImage(item) },
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun StatusStatCard(
    title: String,
    value: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun ClipboardHistoryScreen(
    syncManager: ClipboardSyncManager,
    onOpenImage: (LocalClipboardItem) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by syncManager.clipboardItems.collectAsState()
    val devices by syncManager.devices.collectAsState()
    val settings by syncManager.settings.collectAsState()

    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var selectedDeviceId by remember { mutableStateOf<String?>(null) }
    var bulkMode by remember { mutableStateOf(false) }
    var selectedBulkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmEmptyImages by remember { mutableStateOf(false) }
    var includePinnedImages by remember { mutableStateOf(false) }
    var isEmptyingImages by remember { mutableStateOf(false) }

    val pinnedImageCount = remember(items) { items.count { it.contentType == ClipboardContentType.IMAGE && it.isPinned } }

    val filtered = remember(items, search, filter, selectedDeviceId) {
        items.filter { item ->
            val typeOk = when (filter) {
                "Text" -> item.contentType != ClipboardContentType.IMAGE
                "Images" -> item.contentType == ClipboardContentType.IMAGE
                "Pinned" -> item.isPinned
                "Favorites" -> item.isFavorite
                else -> true
            }
            val deviceOk = selectedDeviceId == null || item.sourceDeviceId == selectedDeviceId
            val q = search.trim().lowercase()
            val searchOk = q.isEmpty() ||
                (item.fullText ?: item.textPreview).orEmpty().lowercase().contains(q) ||
                item.sourceDeviceName.lowercase().contains(q)
            typeOk && deviceOk && searchOk
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Clipboard History", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                val retentionLabel = if (settings.historyRetentionDays == 0) "Unlimited retention" else "${settings.historyRetentionDays}-day retention"
                Text(retentionLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row {
                if (bulkMode && selectedBulkIds.isNotEmpty()) {
                    TextButton(onClick = {
                        val ids = selectedBulkIds
                        selectedBulkIds = emptySet()
                        bulkMode = false
                        scope.launch { syncManager.bulkDeleteItems(ids) }
                    }) {
                        Text("Delete (${selectedBulkIds.size})", color = USColors.Danger)
                    }
                }
                TextButton(
                    onClick = {
                        bulkMode = !bulkMode
                        if (!bulkMode) selectedBulkIds = emptySet()
                    },
                    enabled = items.isNotEmpty(),
                ) {
                    Text(if (bulkMode) "Done" else "Select")
                }
                TextButton(onClick = { confirmClear = true }, enabled = items.isNotEmpty()) {
                    Text("Clear", color = USColors.Danger)
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search text, URLs, or device...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("All", "Text", "Images", "Pinned", "Favorites")) { tab ->
                FilterChip(
                    selected = filter == tab,
                    onClick = { filter = tab },
                    label = { Text(tab) },
                )
            }
            if (devices.size > 1) {
                item {
                    FilterChip(
                        selected = selectedDeviceId == null,
                        onClick = { selectedDeviceId = null },
                        label = { Text("All Devices") },
                    )
                }
                items(devices, key = { it.id }) { dev ->
                    FilterChip(
                        selected = selectedDeviceId == dev.id,
                        onClick = { selectedDeviceId = if (selectedDeviceId == dev.id) null else dev.id },
                        label = { Text(dev.deviceName) },
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (filter == "Images") {
            OutlinedButton(
                onClick = {
                    includePinnedImages = pinnedImageCount == 0
                    confirmEmptyImages = true
                },
                enabled = !isEmptyingImages,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isEmptyingImages) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Emptying Supabase Screenshots...")
                } else {
                    Text("Empty Stored Screenshots in Supabase", color = USColors.Danger)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No clipboard entries match this filter.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.id }) { item ->
                    ClipboardCardRow(
                        item = item,
                        selectionMode = bulkMode,
                        isSelected = selectedBulkIds.contains(item.id),
                        onToggleSelect = {
                            selectedBulkIds = if (selectedBulkIds.contains(item.id)) {
                                selectedBulkIds - item.id
                            } else {
                                selectedBulkIds + item.id
                            }
                        },
                        onCopy = {
                            scope.launch {
                                syncManager.copyItemToSystemClipboard(item)
                                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onTogglePin = { scope.launch { syncManager.togglePin(item) } },
                        onToggleFavorite = { scope.launch { syncManager.toggleFavorite(item) } },
                        onDelete = { scope.launch { syncManager.deleteItem(item) } },
                        onPreviewImage = { onOpenImage(item) },
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear Clipboard History?") },
            text = { Text("This deletes synced items across your paired devices.") },
            confirmButton = {
                Button(onClick = {
                    scope.launch { syncManager.clearHistory(includePinned = false) }
                    confirmClear = false
                }) { Text("Clear Unpinned") }
            },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch { syncManager.clearHistory(includePinned = true) }
                    confirmClear = false
                }) { Text("Clear All", color = USColors.Danger) }
            },
        )
    }

    if (confirmEmptyImages) {
        AlertDialog(
            onDismissRequest = { confirmEmptyImages = false },
            title = { Text("Empty Stored Screenshots?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "This permanently deletes stored screenshots and images from Supabase Storage and your synced clipboard history. Text, URL, and code items will remain untouched.",
                    )
                    if (pinnedImageCount > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { includePinnedImages = !includePinnedImages },
                        ) {
                            Checkbox(
                                checked = includePinnedImages,
                                onCheckedChange = { includePinnedImages = it },
                            )
                            Text(
                                "Also delete $pinnedImageCount pinned screenshot(s)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = USColors.Danger),
                    onClick = {
                        val deletePinned = if (pinnedImageCount == 0) true else includePinnedImages
                        confirmEmptyImages = false
                        isEmptyingImages = true
                        scope.launch {
                            val result = syncManager.clearStoredImages(includePinned = deletePinned)
                            isEmptyingImages = false
                            val msg = if (result != null) {
                                if (result.deletedCount == 0 && result.deletedStorageObjects == 0) {
                                    "Supabase screenshot storage is already empty."
                                } else {
                                    "Removed ${result.deletedCount} screenshot(s) from Supabase."
                                }
                            } else {
                                syncManager.activeError.value ?: "Failed to empty stored screenshots."
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text("Empty") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmptyImages = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
fun ClipboardCardRow(
    item: LocalClipboardItem,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onPreviewImage: () -> Unit,
) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                if (selectionMode) onToggleSelect()
                else if (item.contentType == ClipboardContentType.IMAGE) onPreviewImage()
                else onCopy()
            },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                IconButton(onClick = onToggleSelect) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = "Select",
                        tint = if (isSelected) USColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (item.contentType == ClipboardContentType.IMAGE) {
                val path = item.localThumbnailPath ?: item.localImagePath
                val bitmap = remember(path) { path?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() } }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "Thumbnail",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    TypeIconBox(Icons.Default.Image)
                }
            } else {
                val icon = when (item.contentType) {
                    ClipboardContentType.URL -> Icons.Default.Link
                    ClipboardContentType.CODE -> Icons.Default.Code
                    else -> Icons.Default.Description
                }
                TypeIconBox(icon)
            }

            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.textPreview ?: "Clipboard item",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val rel = DateUtils.getRelativeTimeSpanString(
                    item.createdAtEpochMs,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS,
                )
                val sizeStr = item.fileSize?.let { " · ${Formatter.formatShortFileSize(context, it)}" }.orEmpty()
                Text(
                    text = "${item.sourceDeviceName} · $rel$sizeStr · ${item.syncState}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, "Copy", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onTogglePin) {
                Icon(
                    imageVector = if (item.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                    contentDescription = "Pin",
                    tint = if (item.isPinned) USColors.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (item.isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = "Favorite",
                    tint = if (item.isFavorite) USColors.Warning else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, "Delete", tint = USColors.Danger, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun TypeIconBox(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Box(
        modifier = Modifier
            .size(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(USColors.AccentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = USColors.Accent, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun ImagePreviewScreen(
    item: LocalClipboardItem,
    syncManager: ClipboardSyncManager,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var imagePath by remember { mutableStateOf(item.localImagePath) }

    LaunchedEffect(item.id) {
        if (imagePath == null) {
            imagePath = syncManager.ensureFullImageDownloaded(item)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column {
                    Text("Encrypted Image", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "${item.sourceDeviceName} · ${item.mimeType ?: "image/png"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(onClick = {
                scope.launch {
                    syncManager.copyItemToSystemClipboard(item)
                    Toast.makeText(context, "Image copied to clipboard", Toast.LENGTH_SHORT).show()
                }
            }) {
                Text("Copy")
            }
        }

        Spacer(Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = remember(imagePath) {
                (imagePath ?: item.localThumbnailPath)?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
            }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Synced image",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                )
            } else {
                CircularProgressIndicator()
            }
        }
    }
}
