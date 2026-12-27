import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

struct SharedFile: Identifiable {
    let id = UUID()
    let name: String
    let mimeType: String
    let size: Int
    let url: URL
}

/// The files of one share, staged in the app group container. They reach the app
/// only once `handOver` wrote the list the app looks for (see AppDelegate).
final class ShareInbox: Sendable {

    private static let convertibleImages: [UTType] = [.heic, .heif, .webP, .tiff]

    private let directory: URL
    private let metadata: URL
    private let stamp = Int(Date().timeIntervalSince1970 * 1000)

    init?() {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupId) else {
            return nil
        }

        directory = container.appendingPathComponent("share_inbox", isDirectory: true)
        metadata = container.appendingPathComponent("share_inbox.json")
        discard()

        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        } catch {
            return nil
        }
    }

    /// Keeps the order the user picked. A file that cannot be read is missing in the result.
    func collect(_ providers: [NSItemProvider]) async -> [SharedFile] {
        var files: [SharedFile] = []

        // One after the other: an extension has little memory and photos are large.
        for (index, provider) in providers.enumerated() {
            if let file = await store(provider, index: index) {
                files.append(file)
            }
        }

        return files
    }

    func handOver(_ files: [SharedFile], to server: ShareCredentials?) {
        let entries: [[String: Any]] = files.map {
            [
                "name": $0.name,
                "mimeType": $0.mimeType,
                "size": $0.size,
                "path": $0.url.lastPathComponent,
                "server": server?.serverUrl.absoluteString ?? "",
            ]
        }

        try? JSONSerialization.data(withJSONObject: entries).write(to: metadata, options: .atomic)
    }

    /// Takes back `handOver`, so the app does not offer files that are being sent already.
    func withdraw() {
        try? FileManager.default.removeItem(at: metadata)
    }

    func discard() {
        withdraw()
        try? FileManager.default.removeItem(at: directory)
    }

    private func store(_ provider: NSItemProvider, index: Int) async -> SharedFile? {
        let suggestedName = provider.suggestedName

        if let typeId = contentTypeIdentifier(for: provider) {
            return await withCheckedContinuation { continuation in
                provider.loadFileRepresentation(forTypeIdentifier: typeId) { url, _ in
                    // The url is only valid inside this callback
                    continuation.resume(returning: url.flatMap {
                        self.copy(from: $0, index: index, typeId: typeId, suggestedName: suggestedName)
                    })
                }
            }
        }

        guard provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) else { return nil }

        // Nothing but a file reference on offer. Resolve it to the real
        // document rather than letting the URL itself be materialised.
        return await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                guard let url = Self.fileURL(from: item) else {
                    continuation.resume(returning: nil)
                    return
                }

                let scoped = url.startAccessingSecurityScopedResource()
                defer {
                    if scoped {
                        url.stopAccessingSecurityScopedResource()
                    }
                }

                continuation.resume(returning: self.copy(
                    from: url, index: index, typeId: nil, suggestedName: suggestedName
                ))
            }
        }
    }

    private func copy(from url: URL, index: Int, typeId: String?, suggestedName: String?) -> SharedFile? {
        // The provider's suggested name is the document name; the url may be a
        // temporary copy whose name says nothing about the original.
        var name = suggestedName ?? url.lastPathComponent
        if (name as NSString).pathExtension.isEmpty && !url.pathExtension.isEmpty {
            name += ".\(url.pathExtension)"
        }

        let type = UTType(filenameExtension: (name as NSString).pathExtension) ?? typeId.flatMap { UTType($0) }

        // Photos are HEIC on every current iPhone, which the server cannot read
        if let type, Self.convertibleImages.contains(where: type.conforms(to:)) {
            let jpegName = (name as NSString).deletingPathExtension + ".jpg"
            let target = target(for: jpegName, index: index)

            if Self.writeJpeg(from: url, to: target) {
                return file(name: jpegName, mimeType: "image/jpeg", url: target)
            }
        }

        let target = target(for: name, index: index)

        do {
            try FileManager.default.copyItem(at: url, to: target)
        } catch {
            return nil
        }

        return file(name: name, mimeType: type?.preferredMIMEType ?? "application/octet-stream", url: target)
    }

    private func file(name: String, mimeType: String, url: URL) -> SharedFile {
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0

        return SharedFile(name: name, mimeType: mimeType, size: size, url: url)
    }

    private func target(for name: String, index: Int) -> URL {
        let sanitized = name.replacingOccurrences(of: "[^a-zA-Z0-9._-]", with: "_", options: .regularExpression)

        return directory.appendingPathComponent("\(stamp)_\(index)_\(sanitized)")
    }

    private static func writeJpeg(from source: URL, to target: URL) -> Bool {
        // The size limit keeps a 48 megapixel photo within the memory of an extension
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 4032,
        ]

        guard let imageSource = CGImageSourceCreateWithURL(source as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(imageSource, 0, options as CFDictionary),
              let destination = CGImageDestinationCreateWithURL(
                target as CFURL, UTType.jpeg.identifier as CFString, 1, nil
              ) else {
            return false
        }

        CGImageDestinationAddImage(
            destination, image, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary
        )

        return CGImageDestinationFinalize(destination)
    }

    /// The identifier whose file representation is the document itself.
    ///
    /// `public.file-url` must never be returned here: its representation is the
    /// URL, so `loadFileRepresentation` writes a temp file holding the path
    /// instead of the document. Conformance alone is not a safe test either,
    /// because `public.file-url` conforms to `public.url` and through it to
    /// `public.data`, so asking for `public.data` hits the same trap.
    private func contentTypeIdentifier(for provider: NSItemProvider) -> String? {
        let concrete = provider.registeredTypeIdentifiers.filter { identifier in
            guard let type = UTType(identifier) else { return false }
            return type.conforms(to: .data) && !type.conforms(to: .url)
        }

        for preferred in [UTType.pdf, UTType.image] {
            if let match = concrete.first(where: { UTType($0)?.conforms(to: preferred) == true }) {
                return match
            }
        }

        return concrete.first
    }

    private static func fileURL(from item: NSSecureCoding?) -> URL? {
        if let url = item as? URL {
            return url.isFileURL ? url : nil
        }

        // Some providers hand the url over as its data representation
        if let data = item as? Data, let url = URL(dataRepresentation: data, relativeTo: nil) {
            return url.isFileURL ? url : nil
        }

        return nil
    }
}
