import Foundation

public final class OfflineQueueStore: @unchecked Sendable {
    public let baseDirectory: URL
    private let queueFileURL: URL
    private let historyFileURL: URL
    private let configFileURL: URL
    private let imagesDirURL: URL
    private let fileManager = FileManager.default
    private let lock = NSLock()

    public init(baseDirectory: URL? = nil) {
        let defaultDir = FileManager.default
            .urls(for: .applicationSupportDirectory, in: .userDomainMask)
            .first!
            .appendingPathComponent("UniversalSync", isDirectory: true)
        self.baseDirectory = baseDirectory ?? defaultDir
        self.queueFileURL = self.baseDirectory.appendingPathComponent("pending_queue.json")
        self.historyFileURL = self.baseDirectory.appendingPathComponent("history_cache.json")
        self.configFileURL = self.baseDirectory.appendingPathComponent("config.json")
        self.imagesDirURL = self.baseDirectory.appendingPathComponent("cached_images", isDirectory: true)
        try? fileManager.createDirectory(at: self.baseDirectory, withIntermediateDirectories: true)
        try? fileManager.createDirectory(at: self.imagesDirURL, withIntermediateDirectories: true)
    }

    public func loadPendingQueue() -> [PendingClipboardUpload] {
        lock.lock()
        defer { lock.unlock() }
        guard let data = try? Data(contentsOf: queueFileURL) else { return [] }
        return (try? JSONDecoder().decode([PendingClipboardUpload].self, from: data)) ?? []
    }

    public func savePendingQueue(_ items: [PendingClipboardUpload]) {
        lock.lock()
        defer { lock.unlock() }
        if let data = try? JSONEncoder().encode(items) {
            try? data.write(to: queueFileURL, options: .atomic)
        }
    }

    public func enqueue(_ item: PendingClipboardUpload) {
        var current = loadPendingQueue()
        if !current.contains(where: { $0.id == item.id }) {
            current.append(item)
            savePendingQueue(current)
        }
    }

    public func removePending(id: String) {
        var current = loadPendingQueue()
        current.removeAll { $0.id == id }
        savePendingQueue(current)
    }

    public func markRetry(id: String) {
        var current = loadPendingQueue()
        if let idx = current.firstIndex(where: { $0.id == id }) {
            current[idx].attemptCount += 1
            let backoff = min(pow(2.0, Double(current[idx].attemptCount)), 300.0)
            current[idx].nextRetryAt = Date().addingTimeInterval(backoff)
            savePendingQueue(current)
        }
    }

    public func saveHistoryCache(_ items: [LocalClipboardItem]) {
        lock.lock()
        defer { lock.unlock() }
        if let data = try? JSONEncoder().encode(items) {
            try? data.write(to: historyFileURL, options: .atomic)
        }
    }

    public func loadHistoryCache() -> [LocalClipboardItem] {
        lock.lock()
        defer { lock.unlock() }
        guard let data = try? Data(contentsOf: historyFileURL) else { return [] }
        return (try? JSONDecoder().decode([LocalClipboardItem].self, from: data)) ?? []
    }

    public func saveConfiguration(_ config: AppConfiguration) {
        lock.lock()
        defer { lock.unlock() }
        if let data = try? JSONEncoder().encode(config) {
            try? data.write(to: configFileURL, options: .atomic)
        }
    }

    public func loadConfiguration() -> AppConfiguration {
        lock.lock()
        defer { lock.unlock() }
        guard let data = try? Data(contentsOf: configFileURL),
              let parsed = try? JSONDecoder().decode(AppConfiguration.self, from: data) else {
            return .defaults
        }
        return parsed
    }

    public func saveCachedImage(itemId: String, suffix: String, data: Data) -> String? {
        let url = imagesDirURL.appendingPathComponent("\(itemId).\(suffix)")
        do {
            try data.write(to: url, options: .atomic)
            return url.path
        } catch {
            return nil
        }
    }

    public func removeCachedImages(itemId: String) {
        let contents = (try? fileManager.contentsOfDirectory(at: imagesDirURL, includingPropertiesForKeys: nil)) ?? []
        for url in contents where url.lastPathComponent.hasPrefix("\(itemId).") {
            try? fileManager.removeItem(at: url)
        }
    }

    public func clearAllCachedImages() {
        try? fileManager.removeItem(at: imagesDirURL)
        try? fileManager.createDirectory(at: imagesDirURL, withIntermediateDirectories: true)
    }
}
