import AppKit
import Foundation

public enum CapturedClipboardPayload: Sendable {
    case text(content: String, contentType: ClipboardContentType)
    case image(ProcessedClipboardImage)
}

public final class ClipboardMonitor: @unchecked Sendable {
    public static let originMarkerType = NSPasteboard.PasteboardType("org.universalsync.origin")

    private let pasteboard: NSPasteboard
    private var timer: Timer?
    private var lastChangeCount: Int
    private var lastWrittenChangeCount: Int = -1
    private var recentRemoteDigests: [String: Date] = [:]
    private let lock = NSLock()

    public var sensitiveFilterEnabled: Bool = true
    public var onCaptured: ((CapturedClipboardPayload) -> Void)?

    public init(pasteboard: NSPasteboard = .general) {
        self.pasteboard = pasteboard
        self.lastChangeCount = pasteboard.changeCount
    }

    public func startMonitoring(interval: TimeInterval = 0.35) {
        stopMonitoring()
        lastChangeCount = pasteboard.changeCount
        let t = Timer(timeInterval: interval, repeats: true) { [weak self] _ in
            self?.pollOnce()
        }
        RunLoop.main.add(t, forMode: .common)
        self.timer = t
    }

    public func stopMonitoring() {
        timer?.invalidate()
        timer = nil
    }

    public func pollOnce() {
        let current = pasteboard.changeCount
        guard current != lastChangeCount else { return }
        lastChangeCount = current

        if current == lastWrittenChangeCount {
            return
        }

        if let marker = pasteboard.string(forType: Self.originMarkerType), !marker.isEmpty {
            return
        }

        if sensitiveFilterEnabled && SensitiveContentFilter.isPasteboardConcealed(pasteboard) {
            return
        }

        // Prefer image extraction when pasteboard carries image representation (e.g. screenshots)
        if let image = ImageProcessor.extractFromPasteboard(pasteboard) {
            let digest = CryptoEngine.sha256Hex(image.data)
            if isRecentRemoteDigest(digest) { return }
            onCaptured?(.image(image))
            return
        }

        if let text = pasteboard.string(forType: .string), !text.isEmpty {
            if sensitiveFilterEnabled && SensitiveContentFilter.looksLikeSensitiveText(text) {
                return
            }
            let rawData = Data(text.utf8)
            let digest = CryptoEngine.sha256Hex(rawData)
            if isRecentRemoteDigest(digest) { return }
            let kind = classifyText(text)
            onCaptured?(.text(content: text, contentType: kind))
        }
    }

    public func writeTextToClipboard(_ text: String, originTag: String = "remote") {
        let digest = CryptoEngine.sha256Hex(Data(text.utf8))
        recordRemoteDigest(digest)

        pasteboard.clearContents()
        pasteboard.declareTypes([.string, Self.originMarkerType], owner: nil)
        pasteboard.setString(text, forType: .string)
        pasteboard.setString(originTag, forType: Self.originMarkerType)
        lastWrittenChangeCount = pasteboard.changeCount
        lastChangeCount = lastWrittenChangeCount
    }

    public func writeImageToClipboard(_ imageData: Data, mimeType: String, originTag: String = "remote") {
        let digest = CryptoEngine.sha256Hex(imageData)
        recordRemoteDigest(digest)

        guard let nsImage = NSImage(data: imageData) else { return }
        pasteboard.clearContents()

        var types: [NSPasteboard.PasteboardType] = [Self.originMarkerType]
        let primaryType: NSPasteboard.PasteboardType
        switch mimeType {
        case "image/jpeg": primaryType = NSPasteboard.PasteboardType("public.jpeg")
        case "image/heic": primaryType = NSPasteboard.PasteboardType("public.heic")
        case "image/webp": primaryType = NSPasteboard.PasteboardType("org.webmproject.webp")
        default: primaryType = .png
        }
        types.append(primaryType)
        if primaryType != .png {
            types.append(.png)
        }
        types.append(.tiff)

        pasteboard.declareTypes(types, owner: nil)
        pasteboard.setString(originTag, forType: Self.originMarkerType)
        pasteboard.setData(imageData, forType: primaryType)
        if primaryType != .png,
           let tiff = nsImage.tiffRepresentation,
           let rep = NSBitmapImageRep(data: tiff),
           let png = rep.representation(using: .png, properties: [:]) {
            pasteboard.setData(png, forType: .png)
        }
        if let tiffData = nsImage.tiffRepresentation {
            pasteboard.setData(tiffData, forType: .tiff)
        }

        lastWrittenChangeCount = pasteboard.changeCount
        lastChangeCount = lastWrittenChangeCount
    }

    public func classifyText(_ text: String) -> ClipboardContentType {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if (trimmed.hasPrefix("https://") || trimmed.hasPrefix("http://")),
           !trimmed.contains(" "),
           !trimmed.contains("\n"),
           URL(string: trimmed) != nil {
            return .url
        }
        if trimmed.contains("\n") &&
            (trimmed.contains("{") || trimmed.contains("func ") || trimmed.contains("def ") ||
             trimmed.contains("import ") || trimmed.contains("const ") || trimmed.contains("class ")) {
            return .code
        }
        return .text
    }

    private func recordRemoteDigest(_ digest: String) {
        lock.lock()
        defer { lock.unlock() }
        let now = Date()
        recentRemoteDigests[digest] = now.addingTimeInterval(30)
        recentRemoteDigests = recentRemoteDigests.filter { $0.value > now }
    }

    private func isRecentRemoteDigest(_ digest: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let now = Date()
        recentRemoteDigests = recentRemoteDigests.filter { $0.value > now }
        return recentRemoteDigests[digest] != nil
    }
}
