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
    @State private var wasInBackground: Bool = false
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
                    wasInBackground = true
                    MainViewControllerKt.onSceneWillResignActive()
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in
                    if UIApplication.shared.applicationState != .active {
                        memoryWarningInBackground = true
                    }
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
                    // iOS can purge Skia Metal's volatile glyph/texture atlas on ANY background cycle
                    // (including brief notification wakes < 15s, causing empty bubbles with missing text/icons).
                    // Rebuild ComposeRoot strictly AFTER reaching `.active` on EVERY return from background
                    // while Koin's KiraAppController & KiraShellNavigationMemory preserve route, scroll & drafts,
                    // then flush queued notification deep links on the next main-runloop tick.
                    if wasInBackground || memoryWarningInBackground {
                        wasInBackground = false
                        memoryWarningInBackground = false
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
        guard let nwPort = NWEndpoint.Port(port) else {
            finish(data: nil, error: "CONNECT:invalid port")
            return
        }
        let host: NWEndpoint.Host
        if let v4 = IPv4Address(address) {
            host = .ipv4(v4)
        } else if let v6 = IPv6Address(address) {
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
                } else if !self.responseData.isEmpty {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.lastWaitingError = error.localizedDescription
                    if self.waitingWork == nil {
                        let work = DispatchWorkItem { [weak self] in
                            guard let self, !self.finished else { return }
                            if !self.responseData.isEmpty {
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
                } else if !self.responseData.isEmpty {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "connection failed: \(error.localizedDescription)")
                }
            case .cancelled:
                if !self.responseData.isEmpty {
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
            if isComplete {
                self.finish(data: self.responseData, error: nil)
                return
            }
            if let error {
                if !self.responseData.isEmpty {
                    self.finish(data: self.responseData, error: nil)
                } else {
                    self.finish(data: nil, error: "receive failed: \(error.localizedDescription)")
                }
                return
            }
            if data == nil {
                self.finish(data: self.responseData, error: nil)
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
        let b64 = data?.base64EncodedString()
        let callback = onComplete
        DispatchQueue.global(qos: .userInitiated).async {
            callback(b64, error)
        }
    }
}
