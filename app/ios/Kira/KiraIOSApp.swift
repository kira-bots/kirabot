import Foundation
import Network
import Security
import SwiftUI
import UIKit
import KiraShared

/// The iOS host (T-R1-PLAT-02): a SwiftUI scene that shows the shared Compose UI.
@main
struct KiraIOSApp: App {
    @UIApplicationDelegateAdaptor(KiraPushAppDelegate.self) private var appDelegate
    @State private var surfaceGeneration: Int = 0
    @State private var backgroundEnteredAt: Date? = nil
    @State private var memoryWarningInBackground: Bool = false

    init() {
        // Install the Swift NWConnection SSRF-pinned HTTP bridge before Koin constructs EgressBroker,
        // so Apple Network.framework callbacks never cross Kotlin/Native's ObjC ref bridge on iOS 27+.
        SwiftPinnedHttpBridge.install()
        KiraLiveBrowserBridge.install()
        // Before launch finishes, so a reminder tap that starts Kira reaches the delegate.
        IosNotificationHandlingKt.installNotificationHandling()
    }

    var body: some Scene {
        WindowGroup {
            ComposeRoot()
                .id(surfaceGeneration)
                .ignoresSafeArea()
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in
                    MainViewControllerKt.onSceneWillResignActive()
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)) { _ in
                    if backgroundEnteredAt == nil {
                        backgroundEnteredAt = Date()
                    }
                    MainViewControllerKt.onSceneWillResignActive()
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in
                    if UIApplication.shared.applicationState != .active {
                        memoryWarningInBackground = true
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
                    // Only rebuild the Metal/Compose surface when a memory warning occurred in the
                    // background or after a prolonged suspension (>= 30s) where iOS may have purged
                    // volatile Metal textures. Brief app switches (e.g., copying an API key, OAuth,
                    // Face ID, or system sheets) preserve in-flight sheet drafts and Compose state.
                    let bgDuration = backgroundEnteredAt.map { Date().timeIntervalSince($0) } ?? 0
                    let shouldRebuildSurface = memoryWarningInBackground || bgDuration >= 30.0
                    backgroundEnteredAt = nil
                    memoryWarningInBackground = false
                    if shouldRebuildSurface {
                        MainViewControllerKt.prepareForSurfaceRebuild()
                        surfaceGeneration &+= 1
                    }
                    DispatchQueue.main.async {
                        MainViewControllerKt.onSceneDidBecomeActive()
                    }
                }
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    if let url = activity.webpageURL {
                        _ = MainViewControllerKt.handleOAuthCallbackUrl(url: url.absoluteString)
                    }
                }
                .onOpenURL { url in
                    let raw = url.absoluteString
                    if !MainViewControllerKt.handleDeepLinkUrl(url: raw) {
                        _ = MainViewControllerKt.handleOAuthCallbackUrl(url: raw)
                    }
                }
        }
    }
}

/// Bridges APNs remote push token registration and silent wake notifications into KMP without crashing
/// when a local dev provisioning profile omits `aps-environment` (gracefully falls back to BGAppRefreshTask).
private final class KiraPushAppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        DispatchQueue.main.async {
            application.registerForRemoteNotifications()
        }
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        let tokenHex = deviceToken.map { String(format: "%02x", $0) }.joined()
        let bundleId = Bundle.main.bundleIdentifier ?? "dev.kira.app"
        #if DEBUG
        let isSandbox = true
        #else
        let isSandbox = false
        #endif
        MainViewControllerKt.onApnsTokenRegistered(tokenHex: tokenHex, sandbox: isSandbox, bundleId: bundleId)
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        MainViewControllerKt.onApnsTokenFailed(reason: error.localizedDescription)
    }

    func application(
        _ application: UIApplication,
        didReceiveRemoteNotification userInfo: [AnyHashable: Any],
        fetchCompletionHandler completionHandler: @escaping (UIBackgroundFetchResult) -> Void
    ) {
        let envelopeB64 = userInfo["kira_e2ee"] as? String
        let eventId = userInfo["kira_event_id"] as? String
        MainViewControllerKt.onRemotePushWake(envelopeB64: envelopeB64, eventId: eventId) { hasNewData in
            completionHandler(hasNewData.boolValue ? .newData : .noData)
        }
    }
}

private struct ComposeRoot: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        #if UI_TEST
        let env = ProcessInfo.processInfo.environment
        let seedPopulated = env["KIRA_UITEST_SEED"] == "1" || (Bundle.main.object(forInfoDictionaryKey: "KiraUiTestSeed") as? Bool == true)
        let seedVisualTour = env["KIRA_VISUAL_TOUR"] == "1" || (Bundle.main.object(forInfoDictionaryKey: "KiraVisualTour") as? Bool == true)
        return MainViewControllerKt.MainViewController(showGallery: true, seedPopulated: seedPopulated, seedVisualTour: seedVisualTour)
        #elseif DEBUG
        return MainViewControllerKt.MainViewController(showGallery: true, seedPopulated: false, seedVisualTour: false)
        #else
        return MainViewControllerKt.MainViewController(showGallery: false, seedPopulated: false, seedVisualTour: false)
        #endif
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// Native Swift `NWConnection` pool for SSRF-pinned untrusted URL reads (#122).
/// Connects strictly to guard-approved literal IPv4/IPv6 addresses with `preferNoProxies = true` and
/// TLS SNI certificate validation for `tlsServerName`.
private final class SwiftPinnedHttpBridge: @unchecked Sendable {
    static let shared = SwiftPinnedHttpBridge()

    private let queue = DispatchQueue(label: "dev.kira.net.swift-pinned")
    private var active: [String: SwiftPinnedExchange] = [:]

    static func install() {
        MainViewControllerKt.installNativePinnedHttp(
            start: { requestId, address, port, tlsServerName, requestBase64, maxResponseBytes, timeoutMillis, onComplete in
                SwiftPinnedHttpBridge.shared.start(
                    requestId: requestId,
                    address: address,
                    port: port,
                    tlsServerName: tlsServerName,
                    requestBase64: requestBase64,
                    maxResponseBytes: Int(maxResponseBytes) ?? 2_300_000,
                    timeoutMillis: Int(timeoutMillis) ?? 30_000,
                    onComplete: { b64, err in _ = onComplete(b64, err) }
                )
            },
            cancel: { requestId in
                SwiftPinnedHttpBridge.shared.cancel(requestId: requestId)
            }
        )
    }

    func start(
        requestId: String,
        address: String,
        port: String,
        tlsServerName: String?,
        requestBase64: String,
        maxResponseBytes: Int,
        timeoutMillis: Int,
        onComplete: @escaping (String?, String?) -> Void
    ) {
        queue.async { [weak self] in
            guard let self else { return }
            let exchange = SwiftPinnedExchange(
                requestId: requestId,
                address: address,
                port: port,
                tlsServerName: tlsServerName,
                requestBase64: requestBase64,
                maxResponseBytes: max(65_536, maxResponseBytes),
                timeoutMillis: max(1_000, timeoutMillis),
                queue: self.queue,
                onCleanup: { [weak self] id in
                    self?.active.removeValue(forKey: id)
                },
                onComplete: onComplete
            )
            self.active[requestId] = exchange
            exchange.begin()
        }
    }

    func cancel(requestId: String) {
        queue.async { [weak self] in
            guard let exchange = self?.active.removeValue(forKey: requestId) else { return }
            exchange.cancelSilently()
        }
    }
}

private final class SwiftPinnedExchange: @unchecked Sendable {
    private let requestId: String
    private let address: String
    private let port: String
    private let tlsServerName: String?
    private let requestBase64: String
    private let maxResponseBytes: Int
    private let timeoutMillis: Int
    private let queue: DispatchQueue
    private let onCleanup: (String) -> Void
    private let onComplete: (String?, String?) -> Void

    private var connection: NWConnection?
    private var timeoutWork: DispatchWorkItem?
    private var waitingWork: DispatchWorkItem?
    private var lastWaitingError: String?
    private var responseData = Data()
    private var sentRequest = false
    private var finished = false
    private var requestIsHead = false
    private var headersParsed = false
    private var headerEndIndex = 0
    private var expectedContentLength: Int? = nil
    private var isChunked = false
    private var expectsNoBody = false

    private static let headerDelimiter = Data([0x0D, 0x0A, 0x0D, 0x0A])
    private static let crlf = Data([0x0D, 0x0A])

    init(
        requestId: String,
        address: String,
        port: String,
        tlsServerName: String?,
        requestBase64: String,
        maxResponseBytes: Int,
        timeoutMillis: Int,
        queue: DispatchQueue,
        onCleanup: @escaping (String) -> Void,
        onComplete: @escaping (String?, String?) -> Void
    ) {
        self.requestId = requestId
        self.address = address
        self.port = port
        self.tlsServerName = tlsServerName
        self.requestBase64 = requestBase64
        self.maxResponseBytes = maxResponseBytes
        self.timeoutMillis = timeoutMillis
        self.queue = queue
        self.onCleanup = onCleanup
        self.onComplete = onComplete
    }

    func begin() {
        guard let requestData = Data(base64Encoded: requestBase64) else {
            finish(data: nil, error: "invalid request encoding")
            return
        }
        self.requestIsHead = requestData.starts(with: Data("HEAD ".utf8))
        guard let nwPort = NWEndpoint.Port(port) else {
            finish(data: nil, error: "CONNECT:invalid port")
            return
        }
        let cleanedAddress = address.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        let host: NWEndpoint.Host
        if let v4 = IPv4Address(cleanedAddress) {
            host = .ipv4(v4)
        } else if let v6 = IPv6Address(cleanedAddress) {
            host = .ipv6(v6)
        } else {
            finish(data: nil, error: "CONNECT:not a literal IP address")
            return
        }

        let tcpOptions = NWProtocolTCP.Options()
        tcpOptions.connectionTimeout = max(1, min(15, timeoutMillis / 1000))
        let params: NWParameters
        if let serverName = tlsServerName, !serverName.isEmpty {
            let tlsOptions = NWProtocolTLS.Options()
            serverName.withCString { cStr in
                sec_protocol_options_set_tls_server_name(tlsOptions.securityProtocolOptions, cStr)
            }
            params = NWParameters(tls: tlsOptions, tcp: tcpOptions)
        } else {
            params = NWParameters(tls: nil, tcp: tcpOptions)
        }
        params.preferNoProxies = true

        let conn = NWConnection(to: .hostPort(host: host, port: nwPort), using: params)
        self.connection = conn

        let timeout = DispatchWorkItem { [weak self] in
            guard let self else { return }
            let prefix = self.sentRequest ? "" : "CONNECT:"
            if let waitErr = self.lastWaitingError {
                self.finish(data: nil, error: "\(prefix)connect waiting: \(waitErr)")
            } else {
                self.finish(data: nil, error: "\(prefix)request timed out")
            }
        }
        self.timeoutWork = timeout
        queue.asyncAfter(deadline: .now() + .milliseconds(timeoutMillis), execute: timeout)

        conn.stateUpdateHandler = { [weak self] state in
            guard let self, !self.finished else { return }
            switch state {
            case .ready:
                self.waitingWork?.cancel()
                self.waitingWork = nil
                self.lastWaitingError = nil
                guard !self.sentRequest else { return }
                self.sentRequest = true
                // Use isComplete: false so we do not send a premature TCP FIN (half-close)
                // on HTTP/1.1 requests; edge servers such as api.github.com reset half-closed streams.
                conn.send(
                    content: requestData,
                    contentContext: .defaultMessage,
                    isComplete: false,
                    completion: .contentProcessed { [weak self] error in
                        guard let self, !self.finished else { return }
                        if let error {
                            self.finish(data: nil, error: "send failed: \(error.localizedDescription)")
                        } else {
                            self.receiveNext(conn)
                        }
                    }
                )
            case .waiting(let error):
                // NWConnection `.waiting` is frequently transient on iOS (Wi-Fi/cellular handoff,
                // Tailscale route wakeup, or DNS/path negotiation). Give it a short grace window
                // to transition to `.ready` before failing with a clear CONNECT error.
                if !self.sentRequest {
                    self.lastWaitingError = error.localizedDescription
                    if self.waitingWork == nil {
                        let graceMs = max(1_000, min(3_000, timeoutMillis / 2))
                        let work = DispatchWorkItem { [weak self] in
                            guard let self, !self.finished, !self.sentRequest else { return }
                            let reason = self.lastWaitingError ?? error.localizedDescription
                            self.finish(data: nil, error: "CONNECT:connect waiting: \(reason)")
                        }
                        self.waitingWork = work
                        self.queue.asyncAfter(deadline: .now() + .milliseconds(graceMs), execute: work)
                    }
                } else if self.isHttpResponseComplete() {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.lastWaitingError = error.localizedDescription
                    if self.waitingWork == nil {
                        let work = DispatchWorkItem { [weak self] in
                            guard let self, !self.finished else { return }
                            if self.isHttpResponseComplete() {
                                self.finish(data: self.responseData, error: nil)
                            } else {
                                let reason = self.lastWaitingError ?? error.localizedDescription
                                self.finish(data: nil, error: "connection waiting: \(reason)")
                            }
                        }
                        self.waitingWork = work
                        self.queue.asyncAfter(deadline: .now() + .milliseconds(2_000), execute: work)
                    }
                }
            case .failed(let error):
                if !self.sentRequest {
                    self.finish(data: nil, error: "CONNECT:connect failed: \(error.localizedDescription)")
                } else if self.isHttpResponseComplete() {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "connection failed: \(error.localizedDescription)")
                }
            case .cancelled:
                if self.isHttpResponseComplete() {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "connection cancelled")
                }
            default:
                break
            }
        }
        conn.start(queue: queue)
    }

    private func parseHeadersIfAvailable() {
        guard !headersParsed else { return }
        guard let range = responseData.range(of: Self.headerDelimiter) else { return }
        headersParsed = true
        headerEndIndex = range.upperBound
        let headerBytes = responseData.subdata(in: 0..<range.lowerBound)
        let headerText = String(data: headerBytes, encoding: .isoLatin1) ?? ""
        let lines = headerText.components(separatedBy: "\r\n")
        if let statusLine = lines.first {
            let parts = statusLine.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: true)
            if parts.count >= 2, let code = Int(parts[1]) {
                if requestIsHead || (100...199).contains(code) || code == 204 || code == 304 {
                    expectsNoBody = true
                }
            }
        }
        for line in lines.dropFirst() {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            if name == "transfer-encoding" {
                if value.lowercased().contains("chunked") {
                    isChunked = true
                    expectedContentLength = nil
                }
            } else if name == "content-length" && !isChunked {
                if let len = Int(value), len >= 0 {
                    expectedContentLength = len
                }
            }
        }
    }

    /// Returns true once HTTP/1.1 framing proves the response is complete (no-body status, Content-Length,
    /// or terminal chunked frame), allowing keep-alive responses to finish immediately without waiting for TCP FIN.
    private func isHttpResponseComplete() -> Bool {
        parseHeadersIfAvailable()
        guard headersParsed else { return false }
        if expectsNoBody { return true }
        if isChunked {
            return isChunkedBodyComplete(from: headerEndIndex)
        }
        if let expected = expectedContentLength {
            return (responseData.count - headerEndIndex) >= expected
        }
        return false
    }

    /// True if connection EOF (`isComplete`) terminates a valid HTTP/1.1 response (either framing completed or
    /// close-delimited body without Content-Length/chunked framing).
    private func isHttpResponseCompleteOnEof() -> Bool {
        parseHeadersIfAvailable()
        guard headersParsed else { return false }
        if expectsNoBody { return true }
        if isChunked { return isChunkedBodyComplete(from: headerEndIndex) }
        if let expected = expectedContentLength {
            return (responseData.count - headerEndIndex) >= expected
        }
        return true
    }

    private func isChunkedBodyComplete(from start: Int) -> Bool {
        var pos = start
        let total = responseData.count
        while pos < total {
            guard let lineRange = responseData.range(of: Self.crlf, in: pos..<total) else {
                return false
            }
            let sizeSlice = responseData.subdata(in: pos..<lineRange.lowerBound)
            guard let sizeLine = String(data: sizeSlice, encoding: .ascii) else { return false }
            let hexPart = sizeLine.split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first?
                .trimmingCharacters(in: .whitespaces) ?? ""
            guard !hexPart.isEmpty, let chunkSize = Int(hexPart, radix: 16), chunkSize >= 0 else {
                return false
            }
            let afterSizeLine = lineRange.upperBound
            if chunkSize == 0 {
                // Empty trailer ends immediately with \r\n; non-empty trailers end with \r\n\r\n.
                if afterSizeLine + 2 <= total &&
                    responseData[afterSizeLine] == 0x0D &&
                    responseData[afterSizeLine + 1] == 0x0A {
                    return true
                }
                if responseData.range(of: Self.headerDelimiter, in: afterSizeLine..<total) != nil {
                    return true
                }
                return false
            }
            let nextPos = afterSizeLine + chunkSize + 2
            if nextPos > total {
                return false
            }
            pos = nextPos
        }
        return false
    }

    private func receiveNext(_ conn: NWConnection) {
        guard !finished else { return }
        conn.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self, !self.finished else { return }
            if let chunk = data, !chunk.isEmpty {
                let remaining = self.maxResponseBytes - self.responseData.count
                if remaining > 0 {
                    if chunk.count >= remaining {
                        self.responseData.append(chunk.prefix(remaining))
                        self.finish(data: self.responseData, error: nil)
                        return
                    } else {
                        self.responseData.append(chunk)
                    }
                }
            }
            if self.isHttpResponseComplete() {
                self.finish(data: self.responseData, error: nil)
                return
            }
            if isComplete {
                if self.isHttpResponseCompleteOnEof() {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "truncated HTTP response")
                }
                return
            }
            if let error {
                self.finish(data: nil, error: "receive failed: \(error.localizedDescription)")
                return
            }
            if data == nil {
                if self.isHttpResponseCompleteOnEof() {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "truncated HTTP response")
                }
                return
            }
            self.receiveNext(conn)
        }
    }

    func cancelSilently() {
        guard !finished else { return }
        finished = true
        timeoutWork?.cancel()
        timeoutWork = nil
        waitingWork?.cancel()
        waitingWork = nil
        connection?.stateUpdateHandler = nil
        connection?.cancel()
        connection = nil
    }

    private func finish(data: Data?, error: String?) {
        guard !finished else { return }
        finished = true
        timeoutWork?.cancel()
        timeoutWork = nil
        waitingWork?.cancel()
        waitingWork = nil
        connection?.stateUpdateHandler = nil
        connection?.cancel()
        connection = nil
        onCleanup(requestId)
        let responsePayload = data
        let callback = onComplete
        DispatchQueue.global(qos: .userInitiated).async {
            let b64 = responsePayload?.base64EncodedString()
            callback(b64, error)
        }
    }
}
