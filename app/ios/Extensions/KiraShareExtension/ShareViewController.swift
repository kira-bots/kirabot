import Foundation
import UIKit
import UniformTypeIdentifiers

/// Pure-Swift iOS Share Extension for Kira Bot.
///
/// Stages shared text, URLs, images, PDFs, and files up to 50 MB into the App Group container
/// (`shared-intake/<intakeId>/`) without linking `KiraShared`, then hands off to the host app via
/// `kira://share-intake/<intakeId>`.
final class ShareViewController: UIViewController {
    private static let defaultAppGroupId = "group.dev.kira.app"
    private static let maxTotalBytes: Int64 = 50 * 1024 * 1024 // 50 MB hard cap
    private static let streamChunkSize = 64 * 1024

    private let statusLabel: UILabel = {
        let label = UILabel()
        label.translatesAutoresizingMaskIntoConstraints = false
        label.textAlignment = .center
        label.numberOfLines = 0
        label.font = .preferredFont(forTextStyle: .callout)
        label.text = "Sending to Kira…"
        return label
    }()

    private var didStartStaging = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        view.addSubview(statusLabel)
        NSLayoutConstraint.activate([
            statusLabel.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            statusLabel.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            statusLabel.leadingAnchor.constraint(greaterThanOrEqualTo: view.leadingAnchor, constant: 24),
            statusLabel.trailingAnchor.constraint(lessThanOrEqualTo: view.trailingAnchor, constant: -24),
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !didStartStaging else { return }
        didStartStaging = true
        stageSharedItems()
    }

    private func stageSharedItems() {
        let appGroupId = (Bundle.main.object(forInfoDictionaryKey: "KiraAppGroupIdentifier") as? String)
            .flatMap { $0.isEmpty ? nil : $0 } ?? Self.defaultAppGroupId

        guard let containerUrl = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupId) else {
            finishWithError("Shared App Group container is not configured.")
            return
        }

        let intakeId = UUID().uuidString.lowercased()
        let intakeRoot = containerUrl
            .appendingPathComponent("shared-intake", isDirectory: true)
            .appendingPathComponent(intakeId, isDirectory: true)

        do {
            try FileManager.default.createDirectory(at: intakeRoot, withIntermediateDirectories: true)
        } catch {
            finishWithError("Failed to prepare shared intake staging directory.")
            return
        }

        let inputItems = (extensionContext?.inputItems as? [NSExtensionItem]) ?? []
        let providers = inputItems.flatMap { $0.attachments ?? [] }
        guard !providers.isEmpty else {
            cleanupDirectory(intakeRoot)
            finishWithError("Nothing to share with Kira.")
            return
        }

        let group = DispatchGroup()
        let lock = NSLock()
        var stagedEntries: [StagedEntry] = []
        var totalBytes: Int64 = 0
        var sizeExceeded = false

        for (index, provider) in providers.enumerated() {
            group.enter()
            stageProvider(
                provider,
                index: index,
                intakeRoot: intakeRoot,
                reserveBytes: { needed in
                    lock.lock()
                    defer { lock.unlock() }
                    if totalBytes + needed > Self.maxTotalBytes {
                        sizeExceeded = true
                        return false
                    }
                    totalBytes += needed
                    return true
                }
            ) { entry in
                if let entry {
                    lock.lock()
                    stagedEntries.append(entry)
                    lock.unlock()
                }
                group.leave()
            }
        }

        group.notify(queue: .main) { [weak self] in
            guard let self else { return }
            if sizeExceeded && stagedEntries.isEmpty {
                self.cleanupDirectory(intakeRoot)
                self.finishWithError("Shared content exceeds Kira's 50 MB limit.")
                return
            }
            guard !stagedEntries.isEmpty else {
                self.cleanupDirectory(intakeRoot)
                self.finishWithError("No supported content could be staged.")
                return
            }

            let manifest = IntakeManifest(
                version: 1,
                intakeId: intakeId,
                createdAtMs: Int64(Date().timeIntervalSince1970 * 1000),
                totalBytes: totalBytes,
                items: stagedEntries.sorted { $0.index < $1.index }
            )
            let manifestUrl = intakeRoot.appendingPathComponent("manifest.json")
            do {
                let encoded = try JSONEncoder().encode(manifest)
                try encoded.write(to: manifestUrl, options: .atomic)
            } catch {
                self.cleanupDirectory(intakeRoot)
                self.finishWithError("Failed to write share intake manifest.")
                return
            }

            if let deepLink = URL(string: "kira://share-intake/\(intakeId)") {
                self.openHostApp(url: deepLink) {
                    self.extensionContext?.completeRequest(returningItems: nil)
                }
            } else {
                self.extensionContext?.completeRequest(returningItems: nil)
            }
        }
    }

    private func stageProvider(
        _ provider: NSItemProvider,
        index: Int,
        intakeRoot: URL,
        reserveBytes: @escaping (Int64) -> Bool,
        completion: @escaping (StagedEntry?) -> Void
    ) {
        // Explicit file/media types first so local file URLs, PDFs, images, and audio are copied as files.
        if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) ||
            provider.hasItemConformingToTypeIdentifier(UTType.pdf.identifier) ||
            provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) ||
            provider.hasItemConformingToTypeIdentifier(UTType.audio.identifier) {
            let typeId = preferredFileTypeIdentifier(for: provider)
            stageFileProvider(provider, typeId: typeId, index: index, intakeRoot: intakeRoot, reserveBytes: reserveBytes, completion: completion)
            return
        }

        // Check URL and plainText BEFORE generic UTType.data (both conform to public.data in Apple's UTType hierarchy).
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
            provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) { item, _ in
                let urlObj = (item as? URL) ?? (item as? String).flatMap(URL.init(string:))
                guard let url = urlObj else {
                    completion(nil)
                    return
                }
                let raw = url.absoluteString
                let size = Int64(raw.utf8.count)
                guard reserveBytes(size) else {
                    completion(nil)
                    return
                }
                completion(StagedEntry(index: index, kind: "url", mimeType: "text/uri-list", fileName: nil, text: nil, url: raw, bytes: size))
            }
            return
        }

        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { item, _ in
                guard let text = item as? String, !text.isEmpty else {
                    completion(nil)
                    return
                }
                let size = Int64(text.utf8.count)
                guard reserveBytes(size) else {
                    completion(nil)
                    return
                }
                completion(StagedEntry(index: index, kind: "text", mimeType: "text/plain", fileName: nil, text: text, url: nil, bytes: size))
            }
            return
        }

        // Fall back to generic UTType.data only after explicit file, URL, and text types.
        if provider.hasItemConformingToTypeIdentifier(UTType.data.identifier) {
            stageFileProvider(provider, typeId: UTType.data.identifier, index: index, intakeRoot: intakeRoot, reserveBytes: reserveBytes, completion: completion)
            return
        }

        completion(nil)
    }

    private func stageFileProvider(
        _ provider: NSItemProvider,
        typeId: String,
        index: Int,
        intakeRoot: URL,
        reserveBytes: @escaping (Int64) -> Bool,
        completion: @escaping (StagedEntry?) -> Void
    ) {
        provider.loadFileRepresentation(forTypeIdentifier: typeId) { url, _ in
            guard let sourceUrl = url else {
                completion(nil)
                return
            }
            let fileName = self.sanitizedFileName(sourceUrl.lastPathComponent, fallbackIndex: index, typeId: typeId)
            let destUrl = intakeRoot.appendingPathComponent(fileName)
            guard let copiedBytes = self.copyFileWithinBudget(from: sourceUrl, to: destUrl, reserveBytes: reserveBytes) else {
                completion(nil)
                return
            }
            let mime = UTType(typeId)?.preferredMIMEType ?? "application/octet-stream"
            completion(StagedEntry(index: index, kind: "file", mimeType: mime, fileName: fileName, text: nil, url: nil, bytes: copiedBytes))
        }
    }

    private func preferredFileTypeIdentifier(for provider: NSItemProvider) -> String {
        for candidate in [UTType.pdf, UTType.image, UTType.audio, UTType.fileURL, UTType.data] {
            if provider.hasItemConformingToTypeIdentifier(candidate.identifier) {
                return candidate.identifier
            }
        }
        return UTType.data.identifier
    }

    private func sanitizedFileName(_ raw: String, fallbackIndex: Int, typeId: String) -> String {
        let base = raw
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "..", with: "_")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !base.isEmpty {
            return "\(fallbackIndex)-\(base)"
        }
        let ext = UTType(typeId)?.preferredFilenameExtension ?? "bin"
        return "item-\(fallbackIndex).\(ext)"
    }

    private func copyFileWithinBudget(
        from sourceUrl: URL,
        to destUrl: URL,
        reserveBytes: (Int64) -> Bool
    ) -> Int64? {
        guard let input = InputStream(url: sourceUrl), let output = OutputStream(url: destUrl, append: false) else {
            return nil
        }
        input.open()
        output.open()
        defer {
            input.close()
            output.close()
        }

        let buffer = UnsafeMutablePointer<UInt8>.allocate(capacity: Self.streamChunkSize)
        defer { buffer.deallocate() }

        var copied: Int64 = 0
        while input.hasBytesAvailable {
            let readCount = input.read(buffer, maxLength: Self.streamChunkSize)
            if readCount < 0 {
                try? FileManager.default.removeItem(at: destUrl)
                return nil
            }
            if readCount == 0 {
                break
            }
            guard reserveBytes(Int64(readCount)) else {
                try? FileManager.default.removeItem(at: destUrl)
                return nil
            }
            var written = 0
            while written < readCount {
                let n = output.write(buffer.advanced(by: written), maxLength: readCount - written)
                if n <= 0 {
                    try? FileManager.default.removeItem(at: destUrl)
                    return nil
                }
                written += n
            }
            copied += Int64(readCount)
        }
        return copied
    }

    private func openHostApp(url: URL, completion: @escaping () -> Void) {
        var responder: UIResponder? = self
        while let current = responder {
            if let app = current as? UIApplication {
                app.open(url, options: [:]) { _ in
                    completion()
                }
                return
            }
            responder = current.next
        }
        completion()
    }

    private func cleanupDirectory(_ dir: URL) {
        try? FileManager.default.removeItem(at: dir)
    }

    private func finishWithError(_ message: String) {
        statusLabel.text = message
        let err = NSError(domain: "dev.kira.share", code: 1, userInfo: [NSLocalizedDescriptionKey: message])
        extensionContext?.cancelRequest(withError: err)
    }
}

private struct IntakeManifest: Encodable {
    let version: Int
    let intakeId: String
    let createdAtMs: Int64
    let totalBytes: Int64
    let items: [StagedEntry]
}

private struct StagedEntry: Encodable {
    let index: Int
    let kind: String
    let mimeType: String
    let fileName: String?
    let text: String?
    let url: String?
    let bytes: Int64
}
