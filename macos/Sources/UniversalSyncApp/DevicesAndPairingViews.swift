import AppKit
import SwiftUI
import UniformTypeIdentifiers
import UniversalSyncCore

struct DeviceManagementView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme

    @State private var showPairingSheet = false
    @State private var renamingDevice: DeviceInfo?
    @State private var renameText = ""

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Paired Devices")
                            .font(.system(size: 24, weight: .bold))
                        Text("Manage authorized Android and macOS endpoints sharing your E2EE vault key.")
                            .font(.system(size: 13))
                            .foregroundStyle(USTheme.textSecondary(scheme))
                    }
                    Spacer()
                    Button {
                        Task { await coordinator.refreshDevices() }
                    } label: {
                        Label("Refresh", systemImage: "arrow.clockwise")
                    }
                    .buttonStyle(.bordered)

                    Button {
                        showPairingSheet = true
                    } label: {
                        Label("Pair Device", systemImage: "qrcode")
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                }

                if !coordinator.hasVaultKey && coordinator.devices.count > 1 {
                    HStack(spacing: 10) {
                        Image(systemName: "key.fill")
                            .foregroundStyle(.orange)
                        Text("Encryption key is not synced on this Mac yet. Click Pair Device and scan/enter the code on your phone (or scan your phone's QR).")
                            .font(.system(size: 12))
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.orange.opacity(0.14))
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                }

                ForEach(coordinator.devices) { device in
                    HStack(spacing: 14) {
                        Image(systemName: device.platform == .macos ? "laptopcomputer" : "smartphone")
                            .font(.system(size: 22))
                            .foregroundStyle(USTheme.accent)
                            .frame(width: 44, height: 44)
                            .background(USTheme.accentSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 10))

                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 6) {
                                Text(device.deviceName)
                                    .font(.system(size: 14, weight: .semibold))
                                if device.id == coordinator.currentDevice?.id {
                                    Text("This Mac")
                                        .font(.system(size: 10, weight: .semibold))
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .background(Capsule().fill(USTheme.accentSoft))
                                        .foregroundStyle(USTheme.accent)
                                }
                            }
                            Text("OS: \(device.platform.rawValue.uppercased()) · Key v\(device.keyVersion) · Status: \(device.syncState?.connectionStatus.rawValue.capitalized ?? "Online")")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                            Text("Last seen: \(device.lastSeenAt)")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                        }

                        Spacer()

                        Button("Rename") {
                            renamingDevice = device
                            renameText = device.deviceName
                        }
                        .buttonStyle(.bordered)

                        if device.id != coordinator.currentDevice?.id {
                            Button("Revoke", role: .destructive) {
                                Task { await coordinator.revokeDevice(device.id) }
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                    .usCard()
                }
            }
            .padding(24)
        }
        .background(USTheme.background(scheme))
        .task {
            await coordinator.refreshDevices()
        }
        .sheet(isPresented: $showPairingSheet) {
            PairingSheetView(coordinator: coordinator)
        }
        .sheet(item: $renamingDevice) { dev in
            VStack(spacing: 14) {
                Text("Rename Device")
                    .font(.headline)
                TextField("Device Name", text: $renameText)
                    .textFieldStyle(.roundedBorder)
                    .frame(width: 280)
                HStack {
                    Button("Cancel") { renamingDevice = nil }
                        .buttonStyle(.bordered)
                    Button("Save") {
                        let name = renameText.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !name.isEmpty {
                            Task { await coordinator.renameDevice(dev.id, newName: name) }
                        }
                        renamingDevice = nil
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                }
            }
            .padding(24)
        }
    }
}

struct PairingSheetView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.dismiss) private var dismiss

    enum Tab: String, CaseIterable {
        case showQR = "Show Pairing QR"
        case joinDevice = "Scan or Enter Code"
    }

    @State private var tab: Tab = .showQR
    @State private var manualCode = ""
    @State private var statusMessage: String?
    @StateObject private var scanner = CameraQRScannerController()

    var body: some View {
        VStack(spacing: 18) {
            HStack {
                Text("Pair Device Securely")
                    .font(.system(size: 18, weight: .bold))
                Spacer()
                Button("Close") {
                    scanner.stop()
                    dismiss()
                }
                .buttonStyle(.bordered)
            }

            Picker("", selection: $tab) {
                ForEach(Tab.allCases, id: \.self) { t in
                    Text(t.rawValue).tag(t)
                }
            }
            .pickerStyle(.segmented)

            if tab == .showQR {
                if let session = coordinator.activePairingSession {
                    VStack(spacing: 12) {
                        if let qrImage = QRUtils.generateQRCode(from: session.qrPayload, size: 200) {
                            Image(nsImage: qrImage)
                                .interpolation(.none)
                                .resizable()
                                .frame(width: 200, height: 200)
                                .padding(10)
                                .background(Color.white)
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                        Text("Short Pairing Code")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                        HStack {
                            Text(session.shortCode)
                                .font(.system(size: 18, weight: .bold, design: .monospaced))
                                .textSelection(.enabled)
                            Button {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(session.shortCode, forType: .string)
                            } label: {
                                Image(systemName: "doc.on.doc")
                            }
                            .buttonStyle(.borderless)
                        }
                        Text("Single-use token · Expires in 5 minutes · X25519 key exchange automatic")
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                        Button("Generate New Code") {
                            Task { await coordinator.startPairingSession() }
                        }
                        .buttonStyle(.bordered)
                        .disabled(coordinator.isBusy)
                    }
                } else {
                    VStack(spacing: 12) {
                        if coordinator.isBusy {
                            ProgressView()
                            Text("Creating single-use pairing code...")
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)
                        } else {
                            Text("Generate a single-use pairing QR code to link your Android phone or another Mac.")
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)
                                .multilineTextAlignment(.center)
                            if let err = coordinator.activeError {
                                Text(err)
                                    .font(.system(size: 12))
                                    .foregroundStyle(.red)
                                    .multilineTextAlignment(.center)
                            }
                            Button("Generate Pairing Code") {
                                Task { await coordinator.startPairingSession() }
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(USTheme.accent)
                        }
                    }
                    .padding(.vertical, 40)
                }
            } else {
                VStack(spacing: 14) {
                    ZStack {
                        CameraPreviewView(session: scanner.session)
                            .frame(width: 280, height: 190)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12)
                                    .stroke(USTheme.accent.opacity(0.6), lineWidth: 1.5)
                            )
                        if let err = scanner.errorMessage {
                            Text(err)
                                .font(.system(size: 11))
                                .multilineTextAlignment(.center)
                                .padding(12)
                                .background(.ultraThinMaterial)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .padding()
                        }
                    }

                    HStack(spacing: 10) {
                        TextField("Paste pairing URI or USYNC-XXXX-XXXX code", text: $manualCode)
                            .textFieldStyle(.roundedBorder)
                        Button("Import QR Image") {
                            importQRFromFile()
                        }
                        .buttonStyle(.bordered)
                    }

                    if let statusMessage {
                        Text(statusMessage)
                            .font(.system(size: 12))
                            .foregroundStyle(statusMessage.contains("Paired") ? .green : .orange)
                    }

                    Button("Pair This Mac") {
                        Task {
                            let ok = await coordinator.joinPairing(qrOrCode: manualCode)
                            statusMessage = ok ? "Paired successfully!" : (coordinator.activeError ?? "Pairing failed")
                            if ok {
                                try? await Task.sleep(nanoseconds: 800_000_000)
                                dismiss()
                            }
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                    .disabled(manualCode.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || coordinator.isBusy)
                }
                .onAppear { scanner.start() }
                .onDisappear { scanner.stop() }
                .onChange(of: scanner.detectedCode) { newCode in
                    if let code = newCode {
                        manualCode = code
                        Task {
                            let ok = await coordinator.joinPairing(qrOrCode: code)
                            statusMessage = ok ? "Paired successfully!" : (coordinator.activeError ?? "Pairing failed")
                            if ok { dismiss() }
                        }
                    }
                }
            }
        }
        .padding(24)
        .frame(width: 480)
        .task {
            await coordinator.startPairingSession()
        }
        .onDisappear {
            coordinator.clearActivePairingSession()
        }
    }

    private func importQRFromFile() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.png, .jpeg, .tiff]
        if panel.runModal() == .OK, let url = panel.url, let img = NSImage(contentsOf: url) {
            if let decoded = QRUtils.detectQRCode(in: img) {
                manualCode = decoded
            } else {
                statusMessage = "No QR code detected in selected image."
            }
        }
    }
}
