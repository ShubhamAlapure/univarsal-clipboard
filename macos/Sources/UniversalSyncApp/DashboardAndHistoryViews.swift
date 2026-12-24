import AppKit
import SwiftUI
import UniformTypeIdentifiers
import UniversalSyncCore

struct DashboardView: View {
    @ObservedObject var coordinator: SyncCoordinator
    let onNavigate: (AppNavTab) -> Void
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                // Header
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Dashboard")
                            .font(.system(size: 24, weight: .bold))
                        Text(coordinator.userProfile?.email ?? "Universal Sync")
                            .font(.system(size: 13))
                            .foregroundStyle(USTheme.textSecondary(scheme))
                    }
                    Spacer()
                    Button {
                        Task { await coordinator.togglePauseResume() }
                    } label: {
                        Label(
                            coordinator.settings.autoSyncEnabled ? "Pause Sync" : "Resume Sync",
                            systemImage: coordinator.settings.autoSyncEnabled ? "pause.circle.fill" : "play.circle.fill"
                        )
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(coordinator.settings.autoSyncEnabled ? USTheme.accent : .orange)
                }

                if let error = coordinator.activeError {
                    HStack {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                        Text(error)
                            .font(.system(size: 12))
                        Spacer()
                        Button("Dismiss") { coordinator.activeError = nil }
                            .buttonStyle(.borderless)
                    }
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 10).fill(Color.orange.opacity(0.12)))
                }

                // KPI Cards
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 185), spacing: 14)], spacing: 14) {
                    MetricCard(
                        title: "Sync Status",
                        value: statusTitle,
                        subtitle: coordinator.pendingUploadCount > 0 ? "\(coordinator.pendingUploadCount) pending offline" : "Real-time active",
                        icon: "arrow.triangle.2.circlepath",
                        tint: statusColor
                    )
                    MetricCard(
                        title: "Connected Devices",
                        value: "\(coordinator.devices.filter(\.isActive).count)",
                        subtitle: "Paired to account",
                        icon: "laptopcomputer.and.iphone",
                        tint: USTheme.accent
                    )
                    MetricCard(
                        title: "Last Synced",
                        value: coordinator.lastSyncAt?.formatted(date: .omitted, time: .shortened) ?? "Never",
                        subtitle: coordinator.lastSyncAt?.formatted(date: .abbreviated, time: .omitted) ?? "Waiting for event",
                        icon: "clock",
                        tint: .blue
                    )
                    MetricCard(
                        title: "Encrypted Storage",
                        value: ByteCountFormatter.string(fromByteCount: Int64(coordinator.storageUsageBytes), countStyle: .file),
                        subtitle: "Private vault blobs",
                        icon: "externaldrive.badge.checkmark",
                        tint: .purple
                    )
                }

                // Quick Actions
                VStack(alignment: .leading, spacing: 12) {
                    Text("Quick Actions")
                        .font(.system(size: 14, weight: .semibold))
                    HStack(spacing: 12) {
                        Button {
                            onNavigate(.devices)
                        } label: {
                            Label("Pair New Device", systemImage: "qrcode")
                        }
                        .buttonStyle(.bordered)

                        Button {
                            onNavigate(.history)
                        } label: {
                            Label("Browse History (⌘⇧V)", systemImage: "clock.arrow.circlepath")
                        }
                        .buttonStyle(.bordered)

                        Button {
                            Task { await coordinator.refreshHistoryFromServer() }
                        } label: {
                            Label("Sync Now", systemImage: "arrow.clockwise")
                        }
                        .buttonStyle(.bordered)

                        Button {
                            Task { await coordinator.flushPendingQueue() }
                        } label: {
                            Label("Flush Offline Queue", systemImage: "tray.and.arrow.up")
                        }
                        .buttonStyle(.bordered)
                        .disabled(coordinator.pendingUploadCount == 0)
                    }
                }
                .usCard()

                // Recent Clipboard Items
                VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Recent Clipboard Items")
                            .font(.system(size: 15, weight: .semibold))
                        Spacer()
                        Button("View All") { onNavigate(.history) }
                            .buttonStyle(.borderless)
                    }

                    if coordinator.clipboardItems.isEmpty {
                        VStack(spacing: 8) {
                            Image(systemName: "doc.on.clipboard")
                                .font(.system(size: 28))
                                .foregroundStyle(.secondary)
                            Text("Nothing synced yet")
                                .font(.system(size: 13, weight: .medium))
                            Text("Copy text or a screenshot on your Mac or Android device.")
                                .font(.system(size: 12))
                                .foregroundStyle(USTheme.textSecondary(scheme))
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 28)
                    } else {
                        ForEach(coordinator.clipboardItems.prefix(6)) { item in
                            ClipboardItemRow(item: item, coordinator: coordinator, onPreviewImage: nil)
                        }
                    }
                }
                .usCard()
            }
            .padding(24)
        }
        .background(USTheme.background(scheme))
    }

    private var statusTitle: String {
        switch coordinator.connectionStatus {
        case .online: return "Online"
        case .syncing: return "Syncing"
        case .paused: return "Paused"
        case .offline: return "Offline"
        case .revoked: return "Revoked"
        }
    }

    private var statusColor: Color {
        switch coordinator.connectionStatus {
        case .online, .syncing: return .green
        case .paused: return .orange
        case .offline, .revoked: return .red
        }
    }
}

struct MetricCard: View {
    let title: String
    let value: String
    let subtitle: String
    let icon: String
    let tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(title)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                Image(systemName: icon)
                    .foregroundStyle(tint)
            }
            Text(value)
                .font(.system(size: 22, weight: .bold))
            Text(subtitle)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        }
        .usCard()
    }
}

struct ClipboardHistoryView: View {
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.colorScheme) private var scheme

    enum FilterKind: String, CaseIterable {
        case all = "All"
        case text = "Text"
        case images = "Images"
        case pinned = "Pinned"
        case favorites = "Favorites"
    }

    @State private var searchText = ""
    @State private var filter: FilterKind = .all
    @State private var selectedDeviceFilter: String = "ALL"
    @State private var selectedItem: LocalClipboardItem?
    @State private var selectedBulkIds: Set<String> = []
    @State private var isBulkSelectMode = false
    @State private var previewImageItem: LocalClipboardItem?
    @State private var confirmClear = false
    @State private var confirmEmptyImages = false

    private var pinnedImageCount: Int {
        coordinator.clipboardItems.filter { $0.contentType == .image && $0.isPinned }.count
    }

    private var filteredItems: [LocalClipboardItem] {
        coordinator.clipboardItems.filter { item in
            let matchesFilter: Bool
            switch filter {
            case .all: matchesFilter = true
            case .text: matchesFilter = item.contentType != .image
            case .images: matchesFilter = item.contentType == .image
            case .pinned: matchesFilter = item.isPinned
            case .favorites: matchesFilter = item.isFavorite
            }

            let matchesDevice = selectedDeviceFilter == "ALL" || item.sourceDeviceId == selectedDeviceFilter

            let matchesSearch: Bool
            if searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                matchesSearch = true
            } else {
                let q = searchText.lowercased()
                matchesSearch = (item.fullText ?? item.textPreview ?? "").lowercased().contains(q)
                    || item.sourceDeviceName.lowercased().contains(q)
            }

            return matchesFilter && matchesDevice && matchesSearch
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            // Top bar
            VStack(spacing: 12) {
                HStack(spacing: 12) {
                    TextField("Search clipboard history...", text: $searchText)
                        .textFieldStyle(.roundedBorder)

                    Picker("Device", selection: $selectedDeviceFilter) {
                        Text("All Devices").tag("ALL")
                        ForEach(coordinator.devices) { dev in
                            Text(dev.deviceName).tag(dev.id)
                        }
                    }
                    .frame(width: 170)

                    Button(isBulkSelectMode ? "Done" : "Select") {
                        isBulkSelectMode.toggle()
                        if !isBulkSelectMode { selectedBulkIds.removeAll() }
                    }
                    .buttonStyle(.bordered)
                    .disabled(filteredItems.isEmpty)

                    if isBulkSelectMode && !selectedBulkIds.isEmpty {
                        Button(role: .destructive) {
                            let toDelete = selectedBulkIds
                            selectedBulkIds.removeAll()
                            isBulkSelectMode = false
                            Task { await coordinator.bulkDeleteItems(toDelete) }
                        } label: {
                            Label("Delete (\(selectedBulkIds.count))", systemImage: "trash")
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                    }

                    Button(role: .destructive) {
                        confirmClear = true
                    } label: {
                        Label("Clear", systemImage: "trash")
                    }
                    .buttonStyle(.bordered)
                    .disabled(coordinator.clipboardItems.isEmpty)
                }

                HStack(spacing: 8) {
                    ForEach(FilterKind.allCases, id: \.self) { kind in
                        Button {
                            filter = kind
                        } label: {
                            Text(kind.rawValue)
                                .font(.system(size: 12, weight: .medium))
                                .padding(.horizontal, 12)
                                .padding(.vertical, 5)
                                .background(
                                    Capsule().fill(filter == kind ? USTheme.accent : USTheme.elevated(scheme))
                                )
                                .foregroundStyle(filter == kind ? Color.white : USTheme.textPrimary(scheme))
                        }
                        .buttonStyle(.plain)
                    }
                    Spacer()
                    if filter == .images {
                        Button(role: .destructive) {
                            confirmEmptyImages = true
                        } label: {
                            Label("Empty Stored Screenshots", systemImage: "photo.badge.minus")
                                .font(.system(size: 12, weight: .medium))
                        }
                        .buttonStyle(.bordered)
                        .tint(.red)
                    }
                    Text("\(filteredItems.count) items")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(16)

            Divider()

            if filteredItems.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 30))
                        .foregroundStyle(.secondary)
                    Text("No matching clipboard items")
                        .font(.system(size: 14, weight: .medium))
                    Text("Try adjusting your search or filter.")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                HSplitView {
                    List(filteredItems, selection: $selectedItem) { item in
                        HStack(spacing: 8) {
                            if isBulkSelectMode {
                                Button {
                                    if selectedBulkIds.contains(item.id) {
                                        selectedBulkIds.remove(item.id)
                                    } else {
                                        selectedBulkIds.insert(item.id)
                                    }
                                } label: {
                                    Image(systemName: selectedBulkIds.contains(item.id) ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(selectedBulkIds.contains(item.id) ? USTheme.accent : .secondary)
                                }
                                .buttonStyle(.borderless)
                            }
                            ClipboardItemRow(
                                item: item,
                                coordinator: coordinator,
                                onPreviewImage: { previewImageItem = item }
                            )
                        }
                        .tag(item)
                        .onTapGesture {
                            if isBulkSelectMode {
                                if selectedBulkIds.contains(item.id) {
                                    selectedBulkIds.remove(item.id)
                                } else {
                                    selectedBulkIds.insert(item.id)
                                }
                            } else {
                                selectedItem = item
                            }
                        }
                    }
                    .frame(minWidth: 340)

                    if let item = selectedItem ?? filteredItems.first {
                        ClipboardDetailPane(
                            item: item,
                            coordinator: coordinator,
                            onOpenImagePreview: { previewImageItem = item }
                        )
                        .frame(minWidth: 280)
                    }
                }
            }
        }
        .background(USTheme.background(scheme))
        .confirmationDialog(
            "Clear unpinned clipboard history across all paired devices?",
            isPresented: $confirmClear,
            titleVisibility: .visible
        ) {
            Button("Clear Unpinned History", role: .destructive) {
                Task { await coordinator.clearHistory(includePinned: false) }
            }
            Button("Clear Everything (Including Pinned)", role: .destructive) {
                Task { await coordinator.clearHistory(includePinned: true) }
            }
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog(
            "Empty stored screenshots and images from Supabase Storage? Text, URL, and code items will be kept.",
            isPresented: $confirmEmptyImages,
            titleVisibility: .visible
        ) {
            if pinnedImageCount > 0 {
                Button("Empty Unpinned Screenshots", role: .destructive) {
                    Task { await coordinator.clearStoredImages(includePinned: false) }
                }
                Button("Empty All Screenshots (Including \(pinnedImageCount) Pinned)", role: .destructive) {
                    Task { await coordinator.clearStoredImages(includePinned: true) }
                }
            } else {
                Button("Empty Stored Screenshots", role: .destructive) {
                    Task { await coordinator.clearStoredImages(includePinned: true) }
                }
            }
            Button("Cancel", role: .cancel) {}
        }
        .sheet(item: $previewImageItem) { item in
            ImagePreviewModal(item: item, coordinator: coordinator)
        }
    }
}

struct ClipboardItemRow: View {
    let item: LocalClipboardItem
    @ObservedObject var coordinator: SyncCoordinator
    let onPreviewImage: (() -> Void)?

    var body: some View {
        HStack(spacing: 12) {
            if item.contentType == .image,
               let thumbPath = item.localThumbnailPath ?? item.localImagePath,
               let nsImage = NSImage(contentsOfFile: thumbPath) {
                Image(nsImage: nsImage)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 42, height: 42)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .onTapGesture { onPreviewImage?() }
            } else {
                Image(systemName: iconName)
                    .font(.system(size: 16))
                    .foregroundStyle(USTheme.accent)
                    .frame(width: 42, height: 42)
                    .background(USTheme.accentSoft)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(item.textPreview ?? "Clipboard item")
                    .font(.system(size: 13, weight: .medium))
                    .lineLimit(2)
                HStack(spacing: 6) {
                    Text(item.sourceDeviceName)
                    Text("·")
                    Text(item.createdAt.formatted(date: .abbreviated, time: .shortened))
                    Text("·")
                    Text(item.syncState.capitalized)
                }
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
            }

            Spacer()

            HStack(spacing: 6) {
                Button {
                    Task { await coordinator.copyItemAgain(item) }
                } label: {
                    Image(systemName: "doc.on.doc")
                }
                .buttonStyle(.borderless)
                .help("Copy Again")

                Button {
                    Task { await coordinator.togglePin(item) }
                } label: {
                    Image(systemName: item.isPinned ? "pin.fill" : "pin")
                        .foregroundStyle(item.isPinned ? USTheme.accent : .secondary)
                }
                .buttonStyle(.borderless)
                .help("Pin")

                Button {
                    Task { await coordinator.toggleFavorite(item) }
                } label: {
                    Image(systemName: item.isFavorite ? "star.fill" : "star")
                        .foregroundStyle(item.isFavorite ? .yellow : .secondary)
                }
                .buttonStyle(.borderless)
                .help("Favorite")

                Button(role: .destructive) {
                    Task { await coordinator.deleteItem(item) }
                } label: {
                    Image(systemName: "trash")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.borderless)
                .help("Delete")
            }
        }
        .padding(.vertical, 4)
    }

    private var iconName: String {
        switch item.contentType {
        case .text: return "doc.text"
        case .url: return "link"
        case .code: return "chevron.left.forwardslash.chevron.right"
        case .image: return "photo"
        }
    }
}

struct ClipboardDetailPane: View {
    let item: LocalClipboardItem
    @ObservedObject var coordinator: SyncCoordinator
    let onOpenImagePreview: () -> Void
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Label(item.contentType.rawValue.uppercased(), systemImage: "tag")
                    .font(.system(size: 11, weight: .semibold))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Capsule().fill(USTheme.accentSoft))
                    .foregroundStyle(USTheme.accent)
                Spacer()
                Button("Copy to Clipboard") {
                    Task { await coordinator.copyItemAgain(item) }
                }
                .buttonStyle(.borderedProminent)
                .tint(USTheme.accent)
            }

            if item.contentType == .image {
                let path = item.localImagePath ?? item.localThumbnailPath
                if let path, let img = NSImage(contentsOfFile: path) {
                    Image(nsImage: img)
                        .resizable()
                        .scaledToFit()
                        .frame(maxHeight: 280)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                        .onTapGesture { onOpenImagePreview() }
                }
                Button("Open Full Image Preview") {
                    onOpenImagePreview()
                }
                .buttonStyle(.bordered)
            } else {
                ScrollView {
                    Text(item.fullText ?? item.textPreview ?? "")
                        .font(item.contentType == .code ? .system(.body, design: .monospaced) : .body)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                }
                .background(RoundedRectangle(cornerRadius: 10).fill(USTheme.surface(scheme)))
            }

            Divider()

            VStack(alignment: .leading, spacing: 6) {
                DetailMetaRow(label: "Source Device", value: item.sourceDeviceName)
                DetailMetaRow(label: "Timestamp", value: item.createdAt.formatted(date: .long, time: .standard))
                DetailMetaRow(label: "Sync Status", value: item.syncState.capitalized)
                if let size = item.fileSize {
                    DetailMetaRow(label: "Size", value: ByteCountFormatter.string(fromByteCount: Int64(size), countStyle: .file))
                }
            }
            Spacer()
        }
        .padding(18)
    }
}

struct DetailMetaRow: View {
    let label: String
    let value: String

    var body: some View {
        HStack {
            Text(label)
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .font(.system(size: 12, weight: .medium))
        }
    }
}

struct ImagePreviewModal: View {
    let item: LocalClipboardItem
    @ObservedObject var coordinator: SyncCoordinator
    @Environment(\.dismiss) private var dismiss
    @State private var loadedImage: NSImage?

    var body: some View {
        VStack(spacing: 16) {
            HStack {
                VStack(alignment: .leading) {
                    Text("Encrypted Image Preview")
                        .font(.system(size: 16, weight: .semibold))
                    Text("\(item.sourceDeviceName) · \(item.mimeType ?? "image/png")")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button("Copy Image") {
                    Task { await coordinator.copyItemAgain(item) }
                }
                .buttonStyle(.borderedProminent)
                .tint(USTheme.accent)

                Button("Save As...") {
                    saveImagePanel()
                }
                .buttonStyle(.bordered)

                Button("Close") { dismiss() }
                    .buttonStyle(.bordered)
            }

            if let loadedImage {
                Image(nsImage: loadedImage)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: 720, maxHeight: 500)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
            } else {
                ProgressView("Decrypting image...")
                    .frame(width: 480, height: 320)
            }
        }
        .padding(20)
        .frame(minWidth: 560, minHeight: 420)
        .task {
            if let path = await coordinator.ensureFullImageDownloaded(item) ?? item.localThumbnailPath {
                loadedImage = NSImage(contentsOfFile: path)
            }
        }
    }

    private func saveImagePanel() {
        guard let path = item.localImagePath ?? item.localThumbnailPath,
              let data = try? Data(contentsOf: URL(fileURLWithPath: path)) else { return }
        let panel = NSSavePanel()
        panel.allowedContentTypes = [.png, .jpeg]
        panel.nameFieldStringValue = "universalsync-\(item.id.prefix(8)).png"
        if panel.runModal() == .OK, let url = panel.url {
            try? data.write(to: url)
        }
    }
}
