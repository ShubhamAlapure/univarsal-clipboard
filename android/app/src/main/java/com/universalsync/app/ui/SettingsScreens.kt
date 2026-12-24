package com.universalsync.app.ui

import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.universalsync.app.BuildConfig
import com.universalsync.app.data.ClipboardContentType
import com.universalsync.app.data.ThemePreference
import com.universalsync.app.data.UserSettings
import com.universalsync.app.sync.ClipboardSyncManager
import kotlinx.coroutines.launch

@Composable
fun SyncSettingsScreen(
    syncManager: ClipboardSyncManager,
    onOpenPrivacy: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenKeyboardSetup: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by syncManager.settings.collectAsState()
    val config by syncManager.configuration.collectAsState()
    val items by syncManager.clipboardItems.collectAsState()
    val storageBytes by syncManager.storageUsageBytes.collectAsState()
    var showServerDialog by remember { mutableStateOf(false) }
    var showEmptyImagesDialog by remember { mutableStateOf(false) }
    var isEmptyingImages by remember { mutableStateOf(false) }
    var includePinnedImages by remember { mutableStateOf(false) }
    var emptyImagesFeedback by remember { mutableStateOf<String?>(null) }
    var emptyImagesError by remember { mutableStateOf<String?>(null) }

    val imageCount = remember(items) { items.count { it.contentType == ClipboardContentType.IMAGE } }
    val pinnedImageCount = remember(items) { items.count { it.contentType == ClipboardContentType.IMAGE && it.isPinned } }

    fun save(transform: (UserSettings) -> UserSettings) {
        scope.launch { syncManager.updateSettings(transform(settings)) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Clipboard Synchronization", fontWeight = FontWeight.SemiBold)
                SettingSwitchRow("Automatic Synchronization", settings.autoSyncEnabled) { v ->
                    save { it.copy(autoSyncEnabled = v) }
                }
                SettingSwitchRow("Synchronize Text, URLs & Code", settings.textSyncEnabled) { v ->
                    save { it.copy(textSyncEnabled = v) }
                }
                SettingSwitchRow("Synchronize Images & Screenshots", settings.imageSyncEnabled) { v ->
                    save { it.copy(imageSyncEnabled = v) }
                }
                SettingSwitchRow("Wi-Fi Only for Image Transfers", settings.wifiOnlyImages) { v ->
                    save { it.copy(wifiOnlyImages = v) }
                }
                SettingSwitchRow("Allow Mobile Data Synchronization", settings.mobileDataAllowed) { v ->
                    save { it.copy(mobileDataAllowed = v) }
                }
                SettingSwitchRow("Foreground Sync Mode (Notification)", settings.foregroundServiceEnabled) { v ->
                    save { it.copy(foregroundServiceEnabled = v) }
                }
                SettingSwitchRow("Sync & Pairing Notifications", settings.notificationsEnabled) { v ->
                    save { it.copy(notificationsEnabled = v) }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Clipboard History Retention", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1 to "1d", 7 to "7d", 30 to "30d", 0 to "Unlimited").forEach { (days, label) ->
                        FilterChip(
                            selected = settings.historyRetentionDays == days,
                            onClick = { save { it.copy(historyRetentionDays = days) } },
                            label = { Text(label) },
                        )
                    }
                }

                Text("Theme", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemePreference.entries.forEach { theme ->
                        FilterChip(
                            selected = settings.theme == theme,
                            onClick = { save { it.copy(theme = theme) } },
                            label = { Text(theme.wireValue.replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Supabase Screenshot Storage", fontWeight = FontWeight.SemiBold)
                    Text(
                        Formatter.formatShortFileSize(context, storageBytes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "Empty encrypted screenshots and images stored in Supabase Storage ($imageCount in history) so your storage quota does not fill up. Text, URL, and code items will be kept.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        emptyImagesFeedback = null
                        emptyImagesError = null
                        includePinnedImages = pinnedImageCount == 0
                        showEmptyImagesDialog = true
                    },
                    enabled = !isEmptyingImages,
                    colors = ButtonDefaults.buttonColors(containerColor = USColors.Danger),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isEmptyingImages) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Emptying...")
                    } else {
                        Text("Empty Stored Screenshots")
                    }
                }
                if (emptyImagesFeedback != null) {
                    Text(
                        emptyImagesFeedback!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (emptyImagesError != null) {
                    Text(
                        emptyImagesError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = USColors.Danger,
                    )
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Android Background & Battery Notice", fontWeight = FontWeight.SemiBold)
                Text(
                    "Android 10+ prevents background apps from reading the system clipboard unless they are in the foreground or act as the active Input Method (IME). For reliable cross-device sync, use Universal Sync Keyboard and optionally exclude Universal Sync from OEM battery optimization.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open Battery Optimization Settings")
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Shortcuts", fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = onOpenKeyboardSetup, modifier = Modifier.fillMaxWidth()) {
                    Text("Keyboard Setup & Height")
                }
                OutlinedButton(onClick = onOpenDevices, modifier = Modifier.fillMaxWidth()) {
                    Text("Paired Devices")
                }
                OutlinedButton(onClick = onOpenPrivacy, modifier = Modifier.fillMaxWidth()) {
                    Text("Privacy & E2EE Keys")
                }
                OutlinedButton(onClick = onOpenAccount, modifier = Modifier.fillMaxWidth()) {
                    Text("Account & About")
                }
                OutlinedButton(onClick = { showServerDialog = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Backend & Supabase Endpoint")
                }
            }
        }
    }

    if (showServerDialog) {
        ServerConfigDialog(
            current = config,
            onDismiss = { showServerDialog = false },
            onSave = {
                syncManager.saveConfiguration(it)
                showServerDialog = false
            },
        )
    }

    if (showEmptyImagesDialog) {
        AlertDialog(
            onDismissRequest = { showEmptyImagesDialog = false },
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
                        showEmptyImagesDialog = false
                        isEmptyingImages = true
                        scope.launch {
                            val result = syncManager.clearStoredImages(includePinned = deletePinned)
                            isEmptyingImages = false
                            if (result != null) {
                                val msg = if (result.deletedCount == 0 && result.deletedStorageObjects == 0) {
                                    "Supabase screenshot storage is already empty."
                                } else {
                                    "Removed ${result.deletedCount} screenshot(s) (${result.deletedStorageObjects} storage file(s))."
                                }
                                emptyImagesFeedback = msg
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } else {
                                emptyImagesError = syncManager.activeError.value ?: "Failed to empty stored screenshots."
                            }
                        }
                    },
                ) { Text("Empty") }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyImagesDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
fun PrivacySettingsScreen(
    syncManager: ClipboardSyncManager,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val settings by syncManager.settings.collectAsState()
    val consented by syncManager.hasConsentedSync.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Privacy & Security", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = onBack) { Text("Done") }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingSwitchRow("Clipboard Sync Consent", consented) {
                    syncManager.setClipboardConsent(it)
                }
                SettingSwitchRow("Skip Sensitive / Password Manager Clips", settings.sensitiveContentFilter) { v ->
                    scope.launch { syncManager.updateSettings(settings.copy(sensitiveContentFilter = v)) }
                }
                Text(
                    "Universal Sync honors Android 13+ EXTRA_IS_SENSITIVE flags and skips obvious API tokens or private key blocks. Always pause sync before copying sensitive secrets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("End-to-End Encryption Details", fontWeight = FontWeight.SemiBold)
                Text("Cipher: AES-256-GCM + HKDF-SHA-256", style = MaterialTheme.typography.bodySmall)
                Text("Pairing Key Agreement: X25519", style = MaterialTheme.typography.bodySmall)
                Text("Key Storage: Android Keystore Master Wrap", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Vault Fingerprint: ${syncManager.keyFingerprint()}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
fun AccountSettingsScreen(
    syncManager: ClipboardSyncManager,
    onBack: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val profile by syncManager.userProfile.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Account & About", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = onBack) { Text("Done") }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Signed In Account", fontWeight = FontWeight.SemiBold)
                Text(profile?.displayName ?: "Universal Sync User", style = MaterialTheme.typography.titleMedium)
                Text(profile?.email ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            syncManager.signOut()
                            onSignedOut()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sign Out")
                }
                Button(
                    onClick = { confirmDelete = true },
                    colors = ButtonDefaults.buttonColors(containerColor = USColors.Danger),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Delete Account")
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("About Universal Sync", fontWeight = FontWeight.SemiBold)
                Text("Package: ${BuildConfig.APPLICATION_ID}", style = MaterialTheme.typography.bodySmall)
                Text("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall)
                Text("One Clipboard. All Your Devices.", style = MaterialTheme.typography.bodySmall, color = USColors.Accent)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete Account Permanently?") },
            text = { Text("All paired devices, clipboard items, and encrypted blobs will be erased.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = USColors.Danger),
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            syncManager.deleteAccount()
                            onSignedOut()
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
