package com.universalsync.app.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.universalsync.app.data.AppConfiguration
import com.universalsync.app.sync.ClipboardSyncManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SplashScreen(onFinished: () -> Unit) {
    LaunchedEffect(Unit) {
        delay(550L)
        onFinished()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(78.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(USColors.AccentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = "Universal Sync",
                    tint = USColors.Accent,
                    modifier = Modifier.size(40.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Universal Sync",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "One Clipboard. All Your Devices.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun OnboardingScreen(
    syncManager: ClipboardSyncManager,
    onContinue: () -> Unit,
) {
    var step by remember { mutableIntStateOf(0) }
    var consented by remember { mutableStateOf(true) }

    val titles = listOf(
        "Seamless Android ↔ Mac Clipboard",
        "End-to-End Encrypted Vault",
        "Android Keyboard & Consent",
    )
    val descriptions = listOf(
        "Copy text, URLs, code snippets, and images on Android and paste natively on macOS with Cmd + V — and vice versa.",
        "Every item is encrypted locally with AES-256-GCM before upload. Keys are protected by Android Keystore and exchanged directly via X25519.",
        "Android 10+ restricts background clipboard reads. Universal Sync uses its custom Keyboard IME and an optional foreground notification with your explicit consent.",
    )
    val icons = listOf(
        Icons.Default.ContentPaste,
        Icons.Default.Lock,
        Icons.Default.Keyboard,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(USColors.AccentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icons[step],
                    contentDescription = null,
                    tint = USColors.Accent,
                    modifier = Modifier.size(42.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = titles[step],
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = descriptions[step],
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (step == 2) {
                Spacer(Modifier.height(20.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(checked = consented, onCheckedChange = { consented = it })
                    Text(
                        text = "I understand and consent to synchronizing clipboard text and images when Universal Sync is active.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                repeat(3) { idx ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .size(width = if (idx == step) 22.dp else 8.dp, height = 8.dp)
                            .clip(CircleShape)
                            .background(if (idx == step) USColors.Accent else Color.Gray.copy(alpha = 0.35f)),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (step > 0) {
                    OutlinedButton(onClick = { step-- }) { Text("Back") }
                } else {
                    Spacer(Modifier.size(1.dp))
                }
                if (step < 2) {
                    Button(onClick = { step++ }) { Text("Next") }
                } else {
                    Button(
                        enabled = consented,
                        onClick = {
                            syncManager.completeOnboarding(consented = true)
                            onContinue()
                        },
                    ) {
                        Text("Get Started")
                    }
                }
            }
        }
    }
}

@Composable
fun LoginScreen(
    syncManager: ClipboardSyncManager,
    onNavigateRegister: () -> Unit,
    onLoginSuccess: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isBusy by syncManager.isBusy.collectAsState()
    val error by syncManager.activeError.collectAsState()
    val config by syncManager.configuration.collectAsState()

    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showResetDialog by remember { mutableStateOf(false) }
    var showServerDialog by remember { mutableStateOf(false) }
    var resetMessage by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Welcome Back", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Sign in with your Universal Sync account",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (error != null) {
                    Text(error!!, color = USColors.Danger, style = MaterialTheme.typography.bodySmall)
                }
                if (resetMessage != null) {
                    Text(resetMessage!!, color = USColors.Success, style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = {
                        scope.launch {
                            if (syncManager.signIn(email.trim(), password)) {
                                onLoginSuccess()
                            }
                        }
                    },
                    enabled = !isBusy && email.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Sign In")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = { showResetDialog = true }) { Text("Forgot Password?") }
                    TextButton(onClick = onNavigateRegister) { Text("Create Account") }
                }

                TextButton(
                    onClick = { showServerDialog = true },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text("Configure Backend & Supabase URL")
                }
            }
        }
    }

    if (showResetDialog) {
        var resetEmail by remember { mutableStateOf(email) }
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Reset Password") },
            text = {
                OutlinedTextField(
                    value = resetEmail,
                    onValueChange = { resetEmail = it },
                    label = { Text("Email address") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        if (syncManager.resetPassword(resetEmail.trim())) {
                            resetMessage = "Password reset email sent."
                        }
                        showResetDialog = false
                    }
                }) { Text("Send Link") }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("Cancel") }
            },
        )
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
}

@Composable
fun RegisterScreen(
    syncManager: ClipboardSyncManager,
    onNavigateBack: () -> Unit,
    onRegisterSuccess: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isBusy by syncManager.isBusy.collectAsState()
    val error by syncManager.activeError.collectAsState()

    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Create Account", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "One encrypted clipboard across Android and macOS",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("Display Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password (min 8 characters)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (error != null) {
                    Text(error!!, color = USColors.Danger, style = MaterialTheme.typography.bodySmall)
                }

                Button(
                    onClick = {
                        scope.launch {
                            if (syncManager.signUp(email.trim(), password, displayName.trim().ifEmpty { "User" })) {
                                onRegisterSuccess()
                            }
                        }
                    },
                    enabled = !isBusy && email.isNotBlank() && password.length >= 6,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Create Account")
                }

                TextButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text("Already have an account? Sign In")
                }
            }
        }
    }
}

@Composable
fun ServerConfigDialog(
    current: AppConfiguration,
    onDismiss: () -> Unit,
    onSave: (AppConfiguration) -> Unit,
) {
    var backendUrl by remember { mutableStateOf(current.backendBaseUrl) }
    var supabaseUrl by remember { mutableStateOf(current.supabaseUrl) }
    var supabaseKey by remember { mutableStateOf(current.supabasePublishableKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Server & Supabase Setup") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = backendUrl,
                    onValueChange = { backendUrl = it },
                    label = { Text("Backend URL (e.g. https://universal-sync-backend.onrender.com)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = supabaseUrl,
                    onValueChange = { supabaseUrl = it },
                    label = { Text("Supabase Project URL") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = supabaseKey,
                    onValueChange = { supabaseKey = it },
                    label = { Text("Supabase Publishable Key") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(AppConfiguration(backendUrl, supabaseUrl, supabaseKey))
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
