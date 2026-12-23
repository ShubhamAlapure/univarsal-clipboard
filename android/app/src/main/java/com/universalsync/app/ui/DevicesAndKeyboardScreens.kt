package com.universalsync.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.provider.Settings
import android.util.Size
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.LaptopMac
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.universalsync.app.data.DeviceInfo
import com.universalsync.app.sync.ClipboardSyncManager
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

@Composable
fun PairedDevicesScreen(syncManager: ClipboardSyncManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val devices by syncManager.devices.collectAsState()
    val currentDevice by syncManager.currentDevice.collectAsState()
    val activePairing by syncManager.activePairing.collectAsState()
    val isBusy by syncManager.isBusy.collectAsState()
    val activeError by syncManager.activeError.collectAsState()
    val hasVaultKey by syncManager.hasVaultKey.collectAsState()

    LaunchedEffect(Unit) {
        syncManager.refreshDevices()
    }

    var showCreateQrDialog by remember { mutableStateOf(false) }
    var showScanDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DeviceInfo?>(null) }
    var renameText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Text("Paired Devices", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Devices authorized to decrypt your Universal Sync clipboard",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        if (!hasVaultKey && devices.size > 1) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Text(
                    "Encryption key is not synced on this phone yet. Tap Scan / Enter (or Show QR) to pair with your Mac.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    scope.launch { syncManager.startPairing() }
                    showCreateQrDialog = true
                },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.QrCode, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Show QR")
            }
            OutlinedButton(
                onClick = { showScanDialog = true },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.QrCodeScanner, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Scan / Enter")
            }
            IconButton(onClick = { scope.launch { syncManager.refreshDevices() } }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh devices")
            }
        }

        Spacer(Modifier.height(14.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(devices, key = { it.id }) { dev ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (dev.platform == "macos") Icons.Default.LaptopMac else Icons.Default.PhoneAndroid,
                            contentDescription = null,
                            tint = USColors.Accent,
                            modifier = Modifier.size(30.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(dev.deviceName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (dev.id == currentDevice?.id) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "This Phone",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = USColors.Accent,
                                    )
                                }
                            }
                            Text(
                                "${dev.platform.uppercase()} · Key v${dev.keyVersion} · ${dev.connectionStatus.wireValue}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "Last seen: ${dev.lastSeenAt}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            renameTarget = dev
                            renameText = dev.deviceName
                        }) {
                            Icon(Icons.Default.Edit, "Rename")
                        }
                        if (dev.id != currentDevice?.id) {
                            IconButton(onClick = {
                                scope.launch { syncManager.revokeDevice(dev.id) }
                            }) {
                                Icon(Icons.Default.Delete, "Revoke", tint = USColors.Danger)
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (showCreateQrDialog) {
        AlertDialog(
            onDismissRequest = {
                syncManager.clearActivePairing()
                showCreateQrDialog = false
            },
            title = { Text("Pair Another Device") },
            text = {
                val pairing = activePairing
                if (pairing == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (isBusy) "Generating fresh single-use pairing token..."
                            else (activeError ?: "Unable to generate pairing token."),
                            color = if (!isBusy && !activeError.isNullOrBlank()) USColors.Danger else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                } else {
                    val qrBmp = remember(pairing.qrPayload) { generateQrBitmap(pairing.qrPayload, 520) }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        if (qrBmp != null) {
                            Image(
                                bitmap = qrBmp.asImageBitmap(),
                                contentDescription = "Pairing QR",
                                modifier = Modifier
                                    .size(210.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .padding(8.dp),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("Or enter short code on your Mac:", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            pairing.shortCode,
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = { scope.launch { syncManager.startPairing() } },
                ) { Text("New Code") }
            },
            dismissButton = {
                TextButton(onClick = {
                    syncManager.clearActivePairing()
                    showCreateQrDialog = false
                }) { Text("Close") }
            },
        )
    }

    if (showScanDialog) {
        QrScanAndJoinDialog(
            isBusy = isBusy,
            errorMessage = activeError,
            onDismiss = { if (!isBusy) showScanDialog = false },
            onCodeSubmit = { code ->
                scope.launch {
                    val ok = syncManager.joinPairing(code)
                    Toast.makeText(
                        context,
                        if (ok) "Paired successfully!" else (syncManager.activeError.value ?: "Pairing failed"),
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (ok) showScanDialog = false
                }
            },
        )
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Device") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Device Name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    val id = renameTarget?.id
                    val name = renameText.trim()
                    if (id != null && name.isNotEmpty()) {
                        scope.launch { syncManager.renameDevice(id, name) }
                    }
                    renameTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun QrScanAndJoinDialog(
    isBusy: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onCodeSubmit: (String) -> Unit,
) {
    val context = LocalContext.current
    var manualCode by remember { mutableStateOf("") }
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCameraPerm = it
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Scan Mac QR or Enter Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (hasCameraPerm) {
                    CameraQrScannerBox(
                        onCodeDetected = { detected ->
                            manualCode = detected
                            onCodeSubmit(detected)
                        },
                    )
                } else {
                    OutlinedButton(
                        onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Enable Camera for QR Scan")
                    }
                }
                OutlinedTextField(
                    value = manualCode,
                    onValueChange = { manualCode = it },
                    label = { Text("Pairing Code (USYNC-XXXX-XXXX) or URI") },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        color = USColors.Danger,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy && manualCode.isNotBlank(),
                onClick = { onCodeSubmit(manualCode) },
            ) {
                Text(if (isBusy) "Pairing..." else "Pair")
            }
        },
        dismissButton = {
            TextButton(enabled = !isBusy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun CameraQrScannerBox(onCodeDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var alreadyHandled by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .clip(RoundedCornerShape(12.dp)),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                }
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    try {
                        val provider = future.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setTargetResolution(Size(640, 480))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()

                        val reader = MultiFormatReader()
                        analysis.setAnalyzer(executor) { imageProxy ->
                            if (!alreadyHandled) {
                                val plane = imageProxy.planes.firstOrNull()
                                if (plane != null) {
                                    val buffer = plane.buffer
                                    val bytes = ByteArray(buffer.remaining())
                                    buffer.get(bytes)
                                    val source = PlanarYUVLuminanceSource(
                                        bytes,
                                        imageProxy.width,
                                        imageProxy.height,
                                        0,
                                        0,
                                        imageProxy.width,
                                        imageProxy.height,
                                        false,
                                    )
                                    val bitmap = BinaryBitmap(HybridBinarizer(source))
                                    val text = runCatching { reader.decode(bitmap).text }.getOrNull()
                                    if (!text.isNullOrBlank()) {
                                        alreadyHandled = true
                                        ContextCompat.getMainExecutor(ctx).execute {
                                            onCodeDetected(text)
                                        }
                                    }
                                }
                            }
                            imageProxy.close()
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis,
                        )
                    } catch (e: Exception) {
                        cameraError = e.message ?: "Camera unavailable"
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
        )
        if (!cameraError.isNullOrBlank()) {
            Text(
                text = "Camera unavailable: ${cameraError}\nEnter code manually below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(12.dp),
            )
        }
    }
}

@Composable
fun KeyboardSetupScreen(syncManager: ClipboardSyncManager) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by syncManager.settings.collectAsState()
    var testInput by remember { mutableStateOf("") }

    val imm = remember { context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager }
    val expectedIdPart = "${context.packageName}/.ime.UniversalSyncInputMethodService"
    val isEnabled = imm.enabledInputMethodList.any { it.id.contains(context.packageName) }
    val defaultIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
    val isSelected = defaultIme.contains(context.packageName) || defaultIme == expectedIdPart

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Universal Sync Keyboard", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Enable the native keyboard to sync and paste text or images directly inside any app.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isEnabled) Icons.Default.CheckCircle else Icons.Default.Keyboard,
                        contentDescription = null,
                        tint = if (isEnabled) USColors.Success else USColors.Accent,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Step 1: Enable Keyboard in System Settings", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (isEnabled) "Enabled in Android Input Methods" else "Not enabled yet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Button(
                    onClick = {
                        context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open Keyboard Settings")
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.Keyboard,
                        contentDescription = null,
                        tint = if (isSelected) USColors.Success else USColors.Accent,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Step 2: Select Universal Sync Keyboard", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (isSelected) "Currently active default keyboard" else "Tap below to switch input method",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OutlinedButton(
                    onClick = { imm.showInputMethodPicker() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Choose Active Keyboard")
                }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Keyboard Size (${(settings.keyboardHeightScale * 100).toInt()}%)", fontWeight = FontWeight.SemiBold)
                Slider(
                    value = settings.keyboardHeightScale,
                    onValueChange = { scale ->
                        scope.launch {
                            syncManager.updateSettings(settings.copy(keyboardHeightScale = scale))
                        }
                    },
                    valueRange = 0.85f..1.25f,
                )
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Test Keyboard & Clipboard Panel", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = testInput,
                    onValueChange = { testInput = it },
                    placeholder = { Text("Tap here and try typing or pasting from the Clipboard bar...") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
    return runCatching {
        val matrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
            }
        }
        bmp
    }.getOrNull()
}
