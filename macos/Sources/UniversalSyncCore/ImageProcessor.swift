import AppKit
import Foundation

public struct ProcessedClipboardImage: Sendable {
    public let data: Data
    public let mimeType: String
    public let width: Int
    public let height: Int
    public let thumbnailJpegData: Data
}

public enum ImageProcessor {
    public static let maxImageBytes = 25 * 1024 * 1024

    public static func extractFromPasteboard(_ pasteboard: NSPasteboard) -> ProcessedClipboardImage? {
        let pngType = NSPasteboard.PasteboardType.png
        let jpegType = NSPasteboard.PasteboardType("public.jpeg")
        let heicType = NSPasteboard.PasteboardType("public.heic")
        let webpType = NSPasteboard.PasteboardType("org.webmproject.webp")
        let tiffType = NSPasteboard.PasteboardType.tiff

        if let data = pasteboard.data(forType: pngType), !data.isEmpty {
            return buildProcessed(data: data, mimeType: "image/png")
        }
        if let data = pasteboard.data(forType: jpegType), !data.isEmpty {
            return buildProcessed(data: data, mimeType: "image/jpeg")
        }
        if let data = pasteboard.data(forType: heicType), !data.isEmpty {
            return buildProcessed(data: data, mimeType: "image/heic")
        }
        if let data = pasteboard.data(forType: webpType), !data.isEmpty {
            return buildProcessed(data: data, mimeType: "image/webp")
        }
        if let tiffData = pasteboard.data(forType: tiffType), !tiffData.isEmpty {
            if let rep = NSBitmapImageRep(data: tiffData),
               let pngData = rep.representation(using: .png, properties: [:]) {
                return buildProcessed(data: pngData, mimeType: "image/png")
            }
        }
        if let urls = pasteboard.readObjects(forClasses: [NSURL.self], options: [
            .urlReadingFileURLsOnly: true
        ]) as? [URL], let first = urls.first {
            let ext = first.pathExtension.lowercased()
            let mimeMap: [String: String] = [
                "png": "image/png",
                "jpg": "image/jpeg",
                "jpeg": "image/jpeg",
                "heic": "image/heic",
                "webp": "image/webp"
            ]
            if let mime = mimeMap[ext],
               let fileData = try? Data(contentsOf: first),
               fileData.count <= maxImageBytes {
                return buildProcessed(data: fileData, mimeType: mime)
            }
        }
        return nil
    }

    public static func buildProcessed(data: Data, mimeType: String) -> ProcessedClipboardImage? {
        guard data.count <= maxImageBytes, let image = NSImage(data: data) else {
            return nil
        }
        let rep = image.representations.first
        let width = rep?.pixelsWide ?? Int(image.size.width)
        let height = rep?.pixelsHigh ?? Int(image.size.height)
        guard width > 0, height > 0 else { return nil }
        let thumb = makeThumbnailJpeg(from: image, maxDimension: 256) ?? Data()
        return ProcessedClipboardImage(
            data: data,
            mimeType: mimeType,
            width: width,
            height: height,
            thumbnailJpegData: thumb
        )
    }

    public static func makeThumbnailJpeg(from image: NSImage, maxDimension: CGFloat = 256) -> Data? {
        let origSize = image.size
        guard origSize.width > 0, origSize.height > 0 else { return nil }
        let scale = min(maxDimension / origSize.width, maxDimension / origSize.height, 1.0)
        let targetSize = NSSize(
            width: max(1, floor(origSize.width * scale)),
            height: max(1, floor(origSize.height * scale))
        )

        guard let bitmap = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: Int(targetSize.width),
            pixelsHigh: Int(targetSize.height),
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        ) else { return nil }

        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
        image.draw(in: NSRect(origin: .zero, size: targetSize), from: .zero, operation: .copy, fraction: 1.0)
        NSGraphicsContext.restoreGraphicsState()

        return bitmap.representation(using: .jpeg, properties: [.compressionFactor: 0.78])
    }
}
