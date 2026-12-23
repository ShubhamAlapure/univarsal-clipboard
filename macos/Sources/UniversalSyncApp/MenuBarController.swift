import AppKit
import Combine
import SwiftUI
import UniversalSyncCore

@MainActor
public final class MenuBarController: NSObject {
    private var statusItem: NSStatusItem?
    private let popover = NSPopover()
    private let coordinator: SyncCoordinator
    private let onOpenMainWindow: (AppNavTab) -> Void
    private var cancellables = Set<AnyCancellable>()

    public init(
        coordinator: SyncCoordinator,
        onOpenMainWindow: @escaping (AppNavTab) -> Void
    ) {
        self.coordinator = coordinator
        self.onOpenMainWindow = onOpenMainWindow
        super.init()
        setupStatusItem()
        observeCoordinator()
    }

    private func setupStatusItem() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let button = item.button {
            button.image = NSImage(systemSymbolName: "doc.on.clipboard.fill", accessibilityDescription: "Universal Sync")
            button.action = #selector(togglePopover(_:))
            button.target = self
        }
        popover.contentSize = NSSize(width: 360, height: 470)
        popover.behavior = .transient
        popover.contentViewController = NSHostingController(
            rootView: MenuBarPopoverView(
                coordinator: coordinator,
                onOpenTab: { [weak self] tab in
                    self?.popover.performClose(nil)
                    self?.onOpenMainWindow(tab)
                },
                onQuit: {
                    NSApp.terminate(nil)
                }
            )
        )
        self.statusItem = item
    }

    private func observeCoordinator() {
        coordinator.$connectionStatus
            .receive(on: RunLoop.main)
            .sink { [weak self] status in
                self?.updateStatusIcon(status)
            }
            .store(in: &cancellables)
    }

    private func updateStatusIcon(_ status: ConnectionStatus) {
        guard let button = statusItem?.button else { return }
        let symbolName: String
        switch status {
        case .online, .syncing:
            symbolName = "doc.on.clipboard.fill"
        case .paused:
            symbolName = "pause.circle"
        case .offline, .revoked:
            symbolName = "exclamationmark.triangle"
        }
        button.image = NSImage(systemSymbolName: symbolName, accessibilityDescription: "Universal Sync: \(status.rawValue)")
    }

    @objc private func togglePopover(_ sender: Any?) {
        guard let button = statusItem?.button else { return }
        if popover.isShown {
            popover.performClose(sender)
        } else {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            NSApp.activate(ignoringOtherApps: true)
        }
    }

    public func openPopover() {
        guard let button = statusItem?.button else { return }
        if !popover.isShown {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            NSApp.activate(ignoringOtherApps: true)
        }
    }
}

struct MenuBarPopoverView: View {
    @ObservedObject var coordinator: SyncCoordinator
    let onOpenTab: (AppNavTab) -> Void
    let onQuit: () -> Void

    @State private var copiedFeedbackId: String?

    var body: some View {
        VStack(spacing: 0) {
            // Header status bar
            HStack(spacing: 10) {
                Circle()
                    .fill(statusColor)
                    .frame(width: 9, height: 9)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Universal Sync")
                        .font(.system(size: 13, weight: .semibold))
                    Text(statusSubtitle)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if coordinator.isAuthenticated {
                    Button {
                        Task { await coordinator.togglePauseResume() }
                    } label: {
                        Label(
                            coordinator.settings.autoSyncEnabled ? "Pause" : "Resume",
                            systemImage: coordinator.settings.autoSyncEnabled ? "pause.fill" : "play.fill"
                        )
                        .font(.system(size: 11, weight: .medium))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }
            .padding(14)

            Divider()

            if !coordinator.isAuthenticated {
                VStack(spacing: 12) {
                    Image(systemName: "lock.shield")
                        .font(.system(size: 28))
                        .foregroundStyle(USTheme.accent)
                    Text("Sign in to sync your clipboard")
                        .font(.system(size: 13, weight: .medium))
                    Button("Open Universal Sync") {
                        onOpenTab(.dashboard)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(USTheme.accent)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding()
            } else if coordinator.clipboardItems.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "clipboard")
                        .font(.system(size: 26))
                        .foregroundStyle(.secondary)
                    Text("No clipboard items yet")
                        .font(.system(size: 13, weight: .medium))
                    Text("Copy text or an image on Android or Mac.")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding()
            } else {
                ScrollView {
                    LazyVStack(spacing: 6) {
                        ForEach(coordinator.clipboardItems.prefix(8)) { item in
                            Button {
                                Task {
                                    await coordinator.copyItemAgain(item)
                                    copiedFeedbackId = item.id
                                    try? await Task.sleep(nanoseconds: 1_100_000_000)
                                    if copiedFeedbackId == item.id { copiedFeedbackId = nil }
                                }
                            } label: {
                                HStack(spacing: 10) {
                                    if item.contentType == .image,
                                       let tPath = item.localThumbnailPath,
                                       let nsImg = NSImage(contentsOfFile: tPath) {
                                        Image(nsImage: nsImg)
                                            .resizable()
                                            .scaledToFill()
                                            .frame(width: 34, height: 34)
                                            .clipShape(RoundedRectangle(cornerRadius: 6))
                                    } else {
                                        Image(systemName: iconFor(item.contentType))
                                            .font(.system(size: 13))
                                            .foregroundStyle(USTheme.accent)
                                            .frame(width: 34, height: 34)
                                            .background(USTheme.accentSoft)
                                            .clipShape(RoundedRectangle(cornerRadius: 6))
                                    }

                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(item.textPreview ?? "Clipboard item")
                                            .font(.system(size: 12, weight: .medium))
                                            .lineLimit(1)
                                            .foregroundStyle(.primary)
                                        Text("\(item.sourceDeviceName) · \(item.createdAt.formatted(date: .omitted, time: .shortened))")
                                            .font(.system(size: 10))
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if copiedFeedbackId == item.id {
                                        Text("Copied")
                                            .font(.system(size: 10, weight: .semibold))
                                            .foregroundStyle(.green)
                                    } else if item.isPinned {
                                        Image(systemName: "pin.fill")
                                            .font(.system(size: 10))
                                            .foregroundStyle(USTheme.accent)
                                    }
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 7)
                                .background(RoundedRectangle(cornerRadius: 8).fill(Color.primary.opacity(0.04)))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(10)
                }
            }

            Divider()

            VStack(spacing: 4) {
                HStack {
                    Button {
                        onOpenTab(.history)
                    } label: {
                        Label("Clipboard History", systemImage: "clock.arrow.circlepath")
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.borderless)
                    Text("⌘⇧V")
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 4)

                HStack {
                    Button {
                        onOpenTab(.dashboard)
                    } label: {
                        Label("Open Universal Sync", systemImage: "macwindow")
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.borderless)
                    Text("⌘⇧S")
                        .font(.system(size: 10, design: .monospaced))
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 4)

                HStack {
                    Button {
                        onOpenTab(.settings)
                    } label: {
                        Label("Settings", systemImage: "gearshape")
                    }
                    .buttonStyle(.borderless)

                    Spacer()

                    Button("Quit") {
                        onQuit()
                    }
                    .buttonStyle(.borderless)
                    .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 4)
            }
            .padding(.vertical, 6)
        }
    }

    private var statusColor: Color {
        switch coordinator.connectionStatus {
        case .online, .syncing: return .green
        case .paused: return .orange
        case .offline, .revoked: return .red
        }
    }

    private var statusSubtitle: String {
        if !coordinator.isAuthenticated { return "Not signed in" }
        switch coordinator.connectionStatus {
        case .online:
            return "\(coordinator.devices.count) device(s) · Active"
        case .syncing:
            return "Synchronizing..."
        case .paused:
            return "Sync paused"
        case .offline:
            return coordinator.pendingUploadCount > 0
                ? "Offline · \(coordinator.pendingUploadCount) queued"
                : "Offline"
        case .revoked:
            return "Device revoked"
        }
    }

    private func iconFor(_ kind: ClipboardContentType) -> String {
        switch kind {
        case .text: return "doc.text"
        case .url: return "link"
        case .code: return "chevron.left.forwardslash.chevron.right"
        case .image: return "photo"
        }
    }
}
