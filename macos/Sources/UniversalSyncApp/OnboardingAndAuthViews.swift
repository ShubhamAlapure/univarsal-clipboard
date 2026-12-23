import SwiftUI
import UniversalSyncCore

struct OnboardingView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme
    @State private var step = 0

    private let slides: [(icon: String, title: String, subtitle: String)] = [
        (
            "doc.on.clipboard.fill",
            "One Clipboard. All Your Devices.",
            "Copy text, links, code, and images on your Android phone and paste seamlessly on your Mac with Cmd + V."
        ),
        (
            "lock.shield.fill",
            "End-to-End Encrypted",
            "Your clipboard is encrypted on-device with AES-256-GCM before leaving your computer. Only paired devices hold the vault key."
        ),
        (
            "menubar.rectangle",
            "Lives Quietly in Your Menu Bar",
            "Automatic sync runs unobtrusively from the macOS menu bar with Cmd + Shift + V instant history access."
        )
    ]

    var body: some View {
        VStack(spacing: 28) {
            Spacer()

            Image(systemName: slides[step].icon)
                .font(.system(size: 56))
                .foregroundStyle(USTheme.accent)
                .padding(24)
                .background(Circle().fill(USTheme.accentSoft))

            VStack(spacing: 10) {
                Text(slides[step].title)
                    .font(.system(size: 24, weight: .bold))
                    .multilineTextAlignment(.center)
                Text(slides[step].subtitle)
                    .font(.system(size: 14))
                    .foregroundStyle(USTheme.textSecondary(scheme))
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 420)
            }

            HStack(spacing: 8) {
                ForEach(0..<slides.count, id: \.self) { i in
                    Capsule()
                        .fill(i == step ? USTheme.accent : Color.secondary.opacity(0.3))
                        .frame(width: i == step ? 24 : 8, height: 8)
                }
            }

            Spacer()

            HStack(spacing: 14) {
                if step > 0 {
                    Button("Back") {
                        withAnimation { step -= 1 }
                    }
                    .buttonStyle(.bordered)
                }
                Spacer()
                if step < slides.count - 1 {
                    Button("Continue") {
                        withAnimation { step += 1 }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                } else {
                    Button("Get Started") {
                        coordinator.completeOnboarding()
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                }
            }
            .padding(.horizontal, 40)
            .padding(.bottom, 32)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(USTheme.background(scheme))
    }
}

struct AuthView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme

    enum Mode: String, CaseIterable {
        case login = "Sign In"
        case register = "Create Account"
        case reset = "Reset Password"
    }

    @State private var mode: Mode = .login
    @State private var email = ""
    @State private var password = ""
    @State private var displayName = ""
    @State private var showServerConfig = false
    @State private var backendURL = ""
    @State private var supabaseURL = ""
    @State private var supabaseKey = ""
    @State private var resetSent = false

    var body: some View {
        VStack(spacing: 24) {
            Spacer()

            VStack(spacing: 8) {
                Image(systemName: "doc.on.clipboard.fill")
                    .font(.system(size: 36))
                    .foregroundStyle(USTheme.accent)
                Text("Universal Sync")
                    .font(.system(size: 26, weight: .bold))
                Text("One Clipboard. All Your Devices.")
                    .font(.system(size: 13))
                    .foregroundStyle(USTheme.textSecondary(scheme))
            }

            VStack(spacing: 16) {
                Picker("", selection: $mode) {
                    ForEach(Mode.allCases, id: \.self) { m in
                        Text(m.rawValue).tag(m)
                    }
                }
                .pickerStyle(.segmented)

                if mode == .register {
                    TextField("Display Name", text: $displayName)
                        .textFieldStyle(.roundedBorder)
                }

                TextField("Email Address", text: $email)
                    .textFieldStyle(.roundedBorder)

                if mode != .reset {
                    SecureField("Password", text: $password)
                        .textFieldStyle(.roundedBorder)
                }

                if let err = coordinator.activeError {
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundStyle(.red)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                if resetSent {
                    Text("Password reset email sent. Check your inbox.")
                        .font(.system(size: 12))
                        .foregroundStyle(.green)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                Button {
                    Task {
                        resetSent = false
                        switch mode {
                        case .login:
                            await coordinator.signIn(email: email, password: password)
                        case .register:
                            await coordinator.signUp(
                                email: email,
                                password: password,
                                displayName: displayName.isEmpty ? "User" : displayName
                            )
                        case .reset:
                            resetSent = await coordinator.resetPassword(email: email)
                        }
                    }
                } label: {
                    HStack {
                        if coordinator.isBusy {
                            ProgressView().controlSize(.small)
                        }
                        Text(mode.rawValue)
                            .fontWeight(.semibold)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                }
                .buttonStyle(.borderedProminent)
                .tint(USTheme.accent)
                .disabled(coordinator.isBusy || email.isEmpty || (mode != .reset && password.isEmpty))

                DisclosureGroup("Backend & Supabase Configuration", isExpanded: $showServerConfig) {
                    VStack(alignment: .leading, spacing: 8) {
                        TextField("Backend URL (e.g. https://universal-sync-backend.onrender.com)", text: $backendURL)
                            .textFieldStyle(.roundedBorder)
                        TextField("Supabase Project URL", text: $supabaseURL)
                            .textFieldStyle(.roundedBorder)
                        TextField("Supabase Publishable Key (sb_publishable_...)", text: $supabaseKey)
                            .textFieldStyle(.roundedBorder)
                        Button("Save Connection Config") {
                            var cfg = coordinator.configuration
                            cfg.backendBaseURL = backendURL
                            cfg.supabaseURL = supabaseURL
                            cfg.supabasePublishableKey = supabaseKey
                            coordinator.saveConfiguration(cfg)
                        }
                        .buttonStyle(.bordered)
                    }
                    .padding(.top, 8)
                }
                .font(.system(size: 12))
            }
            .frame(width: 400)
            .usCard()

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(USTheme.background(scheme))
        .onAppear {
            backendURL = coordinator.configuration.backendBaseURL
            supabaseURL = coordinator.configuration.supabaseURL
            supabaseKey = coordinator.configuration.supabasePublishableKey
        }
    }
}
