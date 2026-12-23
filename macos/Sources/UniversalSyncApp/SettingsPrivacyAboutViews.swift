import SwiftUI
import UniversalSyncCore

struct SettingsView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme

    @State private var launchAtLogin = LaunchAtLoginManager.isEnabled
    @State private var launchStatusMsg: String?
    @State private var backendURL = ""
    @State private var supabaseURL = ""
    @State private var supabaseKey = ""
    @State private var shortcutsEnabled = true

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Text("Settings")
                    .font(.system(size: 24, weight: .bold))

                // Synchronization
                VStack(alignment: .leading, spacing: 12) {
                    Text("Synchronization")
                        .font(.system(size: 15, weight: .semibold))
                    Toggle("Automatic Clipboard Synchronization", isOn: binding(\.autoSyncEnabled))
                    Toggle("Synchronize Text, URLs, and Code", isOn: binding(\.textSyncEnabled))
                    Toggle("Synchronize Images and Screenshots", isOn: binding(\.imageSyncEnabled))
                    Toggle("Show Native Notifications (Content Redacted)", isOn: binding(\.notificationsEnabled))

                    HStack {
                        Text("Clipboard History Retention")
                        Spacer()
                        Picker("", selection: binding(\.historyRetentionDays)) {
                            Text("1 Day").tag(1)
                            Text("7 Days").tag(7)
                            Text("30 Days").tag(30)
                            Text("Unlimited").tag(0)
                        }
                        .frame(width: 150)
                    }
                }
                .usCard()

                // System & Shortcuts
                VStack(alignment: .leading, spacing: 12) {
                    Text("macOS Integration")
                        .font(.system(size: 15, weight: .semibold))
                    Toggle("Launch Universal Sync at Login", isOn: $launchAtLogin)
                        .onChange(of: launchAtLogin) { enabled in
                            launchStatusMsg = LaunchAtLoginManager.setEnabled(enabled)
                            if launchStatusMsg != nil {
                                launchAtLogin = LaunchAtLoginManager.isEnabled
                            }
                        }
                    if let launchStatusMsg {
                        Text(launchStatusMsg)
                            .font(.system(size: 11))
                            .foregroundStyle(.orange)
                    }

                    Toggle("Enable Global Shortcuts (⌘⇧V History · ⌘⇧S Open · ⌘⇧P Pause)", isOn: $shortcutsEnabled)
                        .onChange(of: shortcutsEnabled) { enabled in
                            var cfg = coordinator.configuration
                            cfg.globalShortcutsEnabled = enabled
                            coordinator.saveConfiguration(cfg)
                            if enabled { HotkeyManager.shared.registerDefaults() }
                            else { HotkeyManager.shared.unregisterAll() }
                        }

                    HStack {
                        Text("Appearance")
                        Spacer()
                        Picker("", selection: binding(\.theme)) {
                            Text("System").tag(ThemePreference.system)
                            Text("Light").tag(ThemePreference.light)
                            Text("Dark").tag(ThemePreference.dark)
                        }
                        .frame(width: 150)
                    }
                }
                .usCard()

                // Server & Supabase Config
                VStack(alignment: .leading, spacing: 12) {
                    Text("Backend & Supabase Endpoint")
                        .font(.system(size: 15, weight: .semibold))
                    TextField("Backend API URL", text: $backendURL)
                        .textFieldStyle(.roundedBorder)
                    TextField("Supabase Project URL", text: $supabaseURL)
                        .textFieldStyle(.roundedBorder)
                    TextField("Supabase Publishable Key", text: $supabaseKey)
                        .textFieldStyle(.roundedBorder)
                    Button("Save Server Settings") {
                        var cfg = coordinator.configuration
                        cfg.backendBaseURL = backendURL
                        cfg.supabaseURL = supabaseURL
                        cfg.supabasePublishableKey = supabaseKey
                        coordinator.saveConfiguration(cfg)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                }
                .usCard()

                // Account
                VStack(alignment: .leading, spacing: 12) {
                    Text("Account")
                        .font(.system(size: 15, weight: .semibold))
                    Text("Signed in as \(coordinator.userProfile?.email ?? "Unknown")")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                    Button("Sign Out") {
                        Task { await coordinator.signOut() }
                    }
                    .buttonStyle(.bordered)
                }
                .usCard()
            }
            .padding(24)
        }
        .background(USTheme.background(scheme))
        .onAppear {
            backendURL = coordinator.configuration.backendBaseURL
            supabaseURL = coordinator.configuration.supabaseURL
            supabaseKey = coordinator.configuration.supabasePublishableKey
            shortcutsEnabled = coordinator.configuration.globalShortcutsEnabled
        }
    }

    private func binding<T>(_ keyPath: WritableKeyPath<UserSettings, T>) -> Binding<T> {
        Binding(
            get: { coordinator.settings[keyPath: keyPath] },
            set: { newValue in
                var copy = coordinator.settings
                copy[keyPath: keyPath] = newValue
                Task { await coordinator.updateSettings(copy) }
            }
        )
    }
}

struct PrivacyView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme
    @State private var confirmDeleteAccount = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Text("Privacy & Security")
                    .font(.system(size: 24, weight: .bold))

                VStack(alignment: .leading, spacing: 12) {
                    Text("Sensitive Content Protection")
                        .font(.system(size: 15, weight: .semibold))
                    Toggle("Ignore Concealed & Password-Manager Clipboard Entries", isOn: Binding(
                        get: { coordinator.settings.sensitiveContentFilter },
                        set: { val in
                            var copy = coordinator.settings
                            copy.sensitiveContentFilter = val
                            Task { await coordinator.updateSettings(copy) }
                        }
                    ))
                    Text("Universal Sync checks NSPasteboard markers such as org.nspasteboard.ConcealedType and skips obvious API tokens or PEM private keys. Automated detection cannot guarantee catching all sensitive text — pause sync before copying secrets.")
                        .font(.system(size: 12))
                        .foregroundStyle(USTheme.textSecondary(scheme))
                }
                .usCard()

                VStack(alignment: .leading, spacing: 10) {
                    Text("End-to-End Encryption Vault")
                        .font(.system(size: 15, weight: .semibold))
                    DetailMetaRow(label: "Cipher Suite", value: "AES-256-GCM + HKDF-SHA-256")
                    DetailMetaRow(label: "Key Agreement", value: "Curve25519 (X25519)")
                    DetailMetaRow(label: "Key Storage", value: "macOS Keychain (ThisDeviceOnly)")
                    DetailMetaRow(label: "Vault Fingerprint", value: coordinator.keyFingerprint())
                }
                .usCard()

                VStack(alignment: .leading, spacing: 12) {
                    Text("Danger Zone")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.red)
                    Text("Deleting your account permanently removes your profile, devices, clipboard items, and encrypted storage blobs.")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                    Button("Delete Account Permanently", role: .destructive) {
                        confirmDeleteAccount = true
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.red)
                }
                .usCard()
            }
            .padding(24)
        }
        .background(USTheme.background(scheme))
        .confirmationDialog(
            "Permanently delete your Universal Sync account and all encrypted clipboard data?",
            isPresented: $confirmDeleteAccount,
            titleVisibility: .visible
        ) {
            Button("Delete Account", role: .destructive) {
                Task { await coordinator.deleteAccount() }
            }
            Button("Cancel", role: .cancel) {}
        }
    }
}

struct AboutView: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                HStack(spacing: 16) {
                    Image(systemName: "doc.on.clipboard.fill")
                        .font(.system(size: 40))
                        .foregroundStyle(USTheme.accent)
                        .padding(16)
                        .background(RoundedRectangle(cornerRadius: 14).fill(USTheme.accentSoft))
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Universal Sync for macOS")
                            .font(.system(size: 22, weight: .bold))
                        Text("Version 1.0.0 · Bundle com.universalsync.mac")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                        Text("One Clipboard. All Your Devices.")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(USTheme.accent)
                    }
                }
                .usCard()

                VStack(alignment: .leading, spacing: 10) {
                    Text("macOS Privacy & Permissions")
                        .font(.system(size: 15, weight: .semibold))
                    Text("• macOS 16+ / System Pasteboard Privacy: macOS may display a system pasteboard access banner or require user permission when reading the clipboard.\n• Camera Permission: Requested only if you open the QR camera scanner during device pairing.\n• Notifications: Used strictly for pairing and transfer alerts without exposing copied text on lock screens.")
                        .font(.system(size: 12))
                        .foregroundStyle(USTheme.textSecondary(scheme))
                }
                .usCard()
            }
            .padding(24)
        }
        .background(USTheme.background(scheme))
    }
}
