package com.universalsync.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.universalsync.app.data.LocalClipboardItem
import com.universalsync.app.sync.ClipboardSyncManager
import com.universalsync.app.ui.AccountSettingsScreen
import com.universalsync.app.ui.ClipboardHistoryScreen
import com.universalsync.app.ui.DashboardScreen
import com.universalsync.app.ui.ImagePreviewScreen
import com.universalsync.app.ui.KeyboardSetupScreen
import com.universalsync.app.ui.LoginScreen
import com.universalsync.app.ui.OnboardingScreen
import com.universalsync.app.ui.PairedDevicesScreen
import com.universalsync.app.ui.PrivacySettingsScreen
import com.universalsync.app.ui.RegisterScreen
import com.universalsync.app.ui.SplashScreen
import com.universalsync.app.ui.SyncSettingsScreen
import com.universalsync.app.ui.UniversalSyncTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var syncManager: ClipboardSyncManager

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncManager = (application as UniversalSyncApp).syncManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        handleDeepLink(intent)

        setContent {
            val settings by syncManager.settings.collectAsState()
            UniversalSyncTheme(preference = settings.theme) {
                UniversalSyncRoot(syncManager = syncManager)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            lifecycleScope.launch {
                syncManager.setScreenInteractive(true)
                syncManager.captureCurrentClipboard(explicitUserTrigger = false)
            }
        }
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "universalsync" && data.host == "pair") {
            lifecycleScope.launch {
                syncManager.joinPairing(data.toString())
            }
        }
    }
}

private enum class RootStage {
    SPLASH,
    ONBOARDING,
    LOGIN,
    REGISTER,
    MAIN,
}

private enum class MainTab(val label: String) {
    DASHBOARD("Home"),
    HISTORY("History"),
    DEVICES("Devices"),
    SETTINGS("Settings"),
}

private enum class SubRoute {
    NONE,
    KEYBOARD_SETUP,
    PRIVACY,
    ACCOUNT,
    IMAGE_PREVIEW,
}

@Composable
private fun UniversalSyncRoot(syncManager: ClipboardSyncManager) {
    val isAuthenticated by syncManager.isAuthenticated.collectAsState()
    val onboardingDone by syncManager.hasCompletedOnboarding.collectAsState()

    var stage by remember { mutableStateOf(RootStage.SPLASH) }
    var activeTab by remember { mutableStateOf(MainTab.DASHBOARD) }
    var subRoute by remember { mutableStateOf(SubRoute.NONE) }
    var previewItem by remember { mutableStateOf<LocalClipboardItem?>(null) }

    LaunchedEffect(isAuthenticated, onboardingDone) {
        if (stage != RootStage.SPLASH) {
            stage = when {
                !onboardingDone -> RootStage.ONBOARDING
                !isAuthenticated && stage != RootStage.REGISTER -> RootStage.LOGIN
                isAuthenticated -> RootStage.MAIN
                else -> stage
            }
        }
    }

    when (stage) {
        RootStage.SPLASH -> SplashScreen {
            stage = when {
                !onboardingDone -> RootStage.ONBOARDING
                !isAuthenticated -> RootStage.LOGIN
                else -> RootStage.MAIN
            }
        }

        RootStage.ONBOARDING -> OnboardingScreen(syncManager = syncManager) {
            stage = if (isAuthenticated) RootStage.MAIN else RootStage.LOGIN
        }

        RootStage.LOGIN -> LoginScreen(
            syncManager = syncManager,
            onNavigateRegister = { stage = RootStage.REGISTER },
            onLoginSuccess = { stage = RootStage.MAIN },
        )

        RootStage.REGISTER -> RegisterScreen(
            syncManager = syncManager,
            onNavigateBack = { stage = RootStage.LOGIN },
            onRegisterSuccess = { stage = RootStage.MAIN },
        )

        RootStage.MAIN -> {
            if (subRoute == SubRoute.IMAGE_PREVIEW && previewItem != null) {
                ImagePreviewScreen(
                    item = previewItem!!,
                    syncManager = syncManager,
                    onBack = {
                        subRoute = SubRoute.NONE
                        previewItem = null
                    },
                )
            } else if (subRoute == SubRoute.KEYBOARD_SETUP) {
                @OptIn(ExperimentalMaterial3Api::class)
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Keyboard Setup") },
                            navigationIcon = {
                                IconButton(onClick = { subRoute = SubRoute.NONE }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { pad ->
                    androidx.compose.foundation.layout.Box(Modifier.padding(pad)) {
                        KeyboardSetupScreen(syncManager = syncManager)
                    }
                }
            } else if (subRoute == SubRoute.PRIVACY) {
                PrivacySettingsScreen(
                    syncManager = syncManager,
                    onBack = { subRoute = SubRoute.NONE },
                )
            } else if (subRoute == SubRoute.ACCOUNT) {
                AccountSettingsScreen(
                    syncManager = syncManager,
                    onBack = { subRoute = SubRoute.NONE },
                    onSignedOut = {
                        subRoute = SubRoute.NONE
                        stage = RootStage.LOGIN
                    },
                )
            } else {
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = activeTab == MainTab.DASHBOARD,
                                onClick = { activeTab = MainTab.DASHBOARD },
                                icon = { Icon(Icons.Default.Home, null) },
                                label = { Text(MainTab.DASHBOARD.label) },
                            )
                            NavigationBarItem(
                                selected = activeTab == MainTab.HISTORY,
                                onClick = { activeTab = MainTab.HISTORY },
                                icon = { Icon(Icons.Default.History, null) },
                                label = { Text(MainTab.HISTORY.label) },
                            )
                            NavigationBarItem(
                                selected = activeTab == MainTab.DEVICES,
                                onClick = { activeTab = MainTab.DEVICES },
                                icon = { Icon(Icons.Default.Devices, null) },
                                label = { Text(MainTab.DEVICES.label) },
                            )
                            NavigationBarItem(
                                selected = activeTab == MainTab.SETTINGS,
                                onClick = { activeTab = MainTab.SETTINGS },
                                icon = { Icon(Icons.Default.Settings, null) },
                                label = { Text(MainTab.SETTINGS.label) },
                            )
                        }
                    },
                ) { innerPadding ->
                    androidx.compose.foundation.layout.Box(modifier = Modifier.padding(innerPadding)) {
                        when (activeTab) {
                            MainTab.DASHBOARD -> DashboardScreen(
                                syncManager = syncManager,
                                onOpenHistory = { activeTab = MainTab.HISTORY },
                                onOpenPairing = { activeTab = MainTab.DEVICES },
                                onOpenKeyboardSetup = { subRoute = SubRoute.KEYBOARD_SETUP },
                                onOpenImage = {
                                    previewItem = it
                                    subRoute = SubRoute.IMAGE_PREVIEW
                                },
                            )

                            MainTab.HISTORY -> ClipboardHistoryScreen(
                                syncManager = syncManager,
                                onOpenImage = {
                                    previewItem = it
                                    subRoute = SubRoute.IMAGE_PREVIEW
                                },
                            )

                            MainTab.DEVICES -> PairedDevicesScreen(syncManager = syncManager)

                            MainTab.SETTINGS -> SyncSettingsScreen(
                                syncManager = syncManager,
                                onOpenPrivacy = { subRoute = SubRoute.PRIVACY },
                                onOpenAccount = { subRoute = SubRoute.ACCOUNT },
                                onOpenDevices = { activeTab = MainTab.DEVICES },
                                onOpenKeyboardSetup = { subRoute = SubRoute.KEYBOARD_SETUP },
                            )
                        }
                    }
                }
            }
        }
    }
}
