import CryptoKit
import Foundation
import Security
import UserNotifications

/// Pure-Swift APNs Notification Service Extension for Kira Bot E2EE pushes (`kira-push-v1`).
///
/// Intentionally links ZERO `KiraShared` / Kotlin/Native code to stay under ~2 MB RSS (well below
/// iOS's 24 MB Notification Service Extension Jetsam limit). Wire-compatible with KMP
/// `dev.kira.domain.notifications.EncryptedPushEnvelope`.
final class NotificationService: UNNotificationServiceExtension {
    private static let defaultAppGroupId = "group.dev.kira.app"
    private static let keychainService = "dev.kira.push.keys"
    private static let pushHandleDefaultsKey = "kira.push.handle"
    private static let seenEventIdsDefaultsKey = "kira.push.seen_event_ids"
    private static let redactLockScreenDefaultsKey = "notif.redact_lock_screen"
    private static let hitlApprovalCategory = "KIRA_HITL_APPROVAL"
    private static let validBucketSizes: Set<Int> = [256, 512, 1024]

    private var contentHandler: ((UNNotificationContent) -> Void)?
    private var bestAttemptContent: UNMutableNotificationContent?

    override func didReceive(
        _ request: UNNotificationRequest,
        withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
    ) {
        self.contentHandler = contentHandler
        let mutable = (request.content.mutableCopy() as? UNMutableNotificationContent)
            ?? UNMutableNotificationContent()
        self.bestAttemptContent = mutable

        let appGroupId = (Bundle.main.object(forInfoDictionaryKey: "KiraAppGroupIdentifier") as? String)
            .flatMap { $0.isEmpty ? nil : $0 } ?? Self.defaultAppGroupId
        let defaults = UserDefaults(suiteName: appGroupId)
        // Show full alert details by default unless the user explicitly opted into strict lock-screen redaction.
        let redactOnLockScreen = (defaults?.object(forKey: Self.redactLockScreenDefaultsKey) as? Bool) ?? false

        let outerPriority = (request.content.userInfo["kira_priority"] as? String)?.lowercased()
        applyPriority(outerPriority, to: mutable)

        guard
            let envelopeB64 = request.content.userInfo["kira_e2ee"] as? String,
            let pushHandle = defaults?.string(forKey: Self.pushHandleDefaultsKey),
            !pushHandle.isEmpty,
            let payload = decryptEnvelope(envelopeBase64: envelopeB64, pushHandle: pushHandle)
        else {
            if redactOnLockScreen {
                applyRedactedFallback(to: mutable)
            }
            contentHandler(mutable)
            return
        }

        applyPriority(payload.priority?.lowercased() ?? outerPriority, to: mutable)

        let isApproval = payload.category == Self.hitlApprovalCategory || payload.kind == "approval"
        if isApproval {
            mutable.categoryIdentifier = Self.hitlApprovalCategory
        } else if !payload.category.isEmpty {
            mutable.categoryIdentifier = payload.category
        }

        if redactOnLockScreen {
            mutable.title = isApproval ? "Kira approval required" : "Kira notification"
            mutable.body = "Open Kira to view details"
        } else {
            mutable.title = payload.title
            mutable.body = payload.body
        }

        var userInfo = mutable.userInfo
        userInfo["kira_deep_link"] = payload.deepLink
        userInfo["deep_link"] = payload.deepLink
        userInfo["kira_kind"] = payload.kind
        if let eventId = payload.eventId, !eventId.isEmpty {
            userInfo["kira_event_id"] = eventId
            recordSeenEventId(eventId, defaults: defaults)
        } else if let nodeId = payload.daemonNodeId, let seq = payload.seq, !nodeId.isEmpty {
            let canonical = "daemon:\(nodeId):\(seq)"
            userInfo["kira_event_id"] = canonical
            recordSeenEventId(canonical, defaults: defaults)
        }
        if let spaceId = payload.spaceId, !spaceId.isEmpty {
            userInfo["kira_space_id"] = spaceId
        }
        if let chatId = payload.chatId, !chatId.isEmpty {
            userInfo["kira_chat_id"] = chatId
        }
        if let effectId = payload.effectId {
            userInfo["kira_effect_id"] = effectId
        }
        if let threadId = payload.threadId {
            userInfo["kira_thread_id"] = threadId
            mutable.threadIdentifier = threadId
        }
        mutable.userInfo = userInfo

        contentHandler(mutable)
    }

    private func applyPriority(_ priority: String?, to content: UNMutableNotificationContent) {
        switch priority {
        case "low":
            content.interruptionLevel = .passive
            content.sound = nil
            content.relevanceScore = 0.1
        case "medium":
            content.interruptionLevel = .active
            content.sound = .default
            content.relevanceScore = 0.6
        default:
            content.interruptionLevel = .timeSensitive
            content.sound = UNNotificationSound(named: UNNotificationSoundName("kira_chime.caf"))
            content.relevanceScore = 1.0
        }
    }

    private func recordSeenEventId(_ eventId: String, defaults: UserDefaults?) {
        guard let defaults else { return }
        let existing = (defaults.string(forKey: Self.seenEventIdsDefaultsKey) ?? "")
            .split(separator: "\n")
            .map(String.init)
            .filter { !$0.isEmpty }
        var updated = existing.filter { $0 != eventId }
        updated.append(eventId)
        if updated.count > 256 {
            updated = Array(updated.suffix(256))
        }
        defaults.set(updated.joined(separator: "\n"), forKey: Self.seenEventIdsDefaultsKey)
    }

    override func serviceExtensionTimeWillExpire() {
        guard let handler = contentHandler else { return }
        let fallback = bestAttemptContent ?? UNMutableNotificationContent()
        applyRedactedFallback(to: fallback)
        handler(fallback)
    }

    private func applyRedactedFallback(to content: UNMutableNotificationContent) {
        content.title = "Kira notification"
        content.body = "Open Kira to view encrypted update"
    }

    private func decryptEnvelope(envelopeBase64: String, pushHandle: String) -> DecryptedPushPayload? {
        guard
            let envelopeJson = Data(base64Encoded: envelopeBase64.trimmingCharacters(in: .whitespacesAndNewlines)),
            let envelope = try? JSONDecoder().decode(WirePushEnvelope.self, from: envelopeJson),
            envelope.v == 1,
            !envelope.kid.isEmpty,
            let epoch32 = UInt32(exactly: envelope.epoch),
            let counter64 = UInt64(exactly: envelope.counter),
            let sealedCombined = Data(base64Encoded: envelope.sealed_b64),
            sealedCombined.count >= 12 + 16,
            let keyData = loadPushKey(kid: envelope.kid),
            keyData.count == 32
        else {
            return nil
        }

        let expectedNonce = buildDeterministicNonce(epoch: epoch32, counter: counter64)
        guard sealedCombined.prefix(12) == expectedNonce else {
            return nil
        }

        let aad = buildAad(kid: envelope.kid, pushHandle: pushHandle)
        guard
            let sealedBox = try? ChaChaPoly.SealedBox(combined: sealedCombined),
            let padded = try? ChaChaPoly.open(sealedBox, using: SymmetricKey(data: keyData), authenticating: aad),
            let rawJson = unpadBucket(padded)
        else {
            return nil
        }

        return try? JSONDecoder().decode(DecryptedPushPayload.self, from: rawJson)
    }

    private func buildDeterministicNonce(epoch: UInt32, counter: UInt64) -> Data {
        var data = Data(capacity: 12)
        var beEpoch = epoch.bigEndian
        var beCounter = counter.bigEndian
        withUnsafeBytes(of: &beEpoch) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: &beCounter) { data.append(contentsOf: $0) }
        return data
    }

    /// Exact AAD: `"kira-push-v1:" || UTF8(kid) || SHA256(UTF8(push_handle))`.
    private func buildAad(kid: String, pushHandle: String) -> Data {
        var aad = Data("kira-push-v1:".utf8)
        aad.append(Data(kid.utf8))
        let digest = SHA256.hash(data: Data(pushHandle.utf8))
        aad.append(contentsOf: digest)
        return aad
    }

    private func unpadBucket(_ padded: Data) -> Data? {
        guard Self.validBucketSizes.contains(padded.count), padded.count >= 2 else {
            return nil
        }
        let len = (Int(padded[0]) << 8) | Int(padded[1])
        guard len > 0, len + 2 <= padded.count else {
            return nil
        }
        for byte in padded[(2 + len)...] where byte != 0 {
            return nil
        }
        return padded.subdata(in: 2..<(2 + len))
    }

    private func loadPushKey(kid: String) -> Data? {
        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: Self.keychainService,
            kSecAttrAccount as String: kid,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        if let accessGroup = Bundle.main.object(forInfoDictionaryKey: "KiraKeychainAccessGroup") as? String,
           !accessGroup.isEmpty {
            query[kSecAttrAccessGroup as String] = accessGroup
        }
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else {
            return nil
        }
        return data
    }
}

private struct WirePushEnvelope: Decodable {
    let v: Int
    let kid: String
    let epoch: Int
    let counter: Int64
    let sealed_b64: String
}

private struct DecryptedPushPayload: Decodable {
    let kind: String
    let title: String
    let body: String
    let deepLink: String
    let category: String
    let threadId: String?
    let effectId: String?
    let createdAt: Int64?
    let eventId: String?
    let spaceId: String?
    let chatId: String?
    let daemonNodeId: String?
    let seq: Int64?
    let priority: String?
}
