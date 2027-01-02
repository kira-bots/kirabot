import Darwin
import Foundation
import UIKit
import WebKit
import KiraShared

/// Wraps non-Sendable Objective-C/Kotlin callback blocks cleanly across Swift 6 actor hops.
private final class SendableBox<T>: @unchecked Sendable {
    let value: T
    init(_ value: T) { self.value = value }
}

/// Non-focusable offscreen park window so background `WKWebView` automation keeps a real `390x844`
/// layout & `document.activeElement` for React/Lexical editors while UIKit NEVER promotes it to
/// key-window first responder or raises the iOS software keyboard over the Chat screen.
@MainActor
private final class NonFocusableParkWindow: UIWindow {
    override var canBecomeFirstResponder: Bool { false }
    override func makeKey() {}
    override func makeKeyAndVisible() { isHidden = false }
}

/// Managed `WKWebView` that suppresses first-responder & software-keyboard elevation whenever the
/// browser is running in automated background mode (re-enabled only when the interactive sheet is
/// visibly presented AND the user explicitly tapped "Take control").
@MainActor
private final class KiraManagedWKWebView: WKWebView {
    var allowKeyboardInput: Bool = false

    override var canBecomeFirstResponder: Bool {
        allowKeyboardInput && super.canBecomeFirstResponder
    }

    override func becomeFirstResponder() -> Bool {
        guard allowKeyboardInput else { return false }
        return super.becomeFirstResponder()
    }
}

/// Native Swift `WKWebView` Tier 1 Live Browser bridge for iOS (Track B).
///
/// - Enforces HTTPS-only and blocks loopback/RFC1918/CGNAT/link-local/ULA/local hostnames inside
///   `WKNavigationDelegate`.
/// - Uses `WKWebsiteDataStore.default()` for persistent user logins and `.nonPersistent()` for
///   incognito sessions.
/// - Hosts the live `WKWebView` in a `UINavigationController` + `UISheetPresentationController`
///   (`.medium()` / `.large()` detents, Back/Forward/Reload/URL bar + "Return to Kira") when
///   interactive, and parks it in a non-focusable background window when collapsed so JS and
///   session state stay warm without ever popping up the iOS software keyboard.
/// - Crosses the Kotlin/Native ObjC boundary strictly with `String` / `String?`.
@MainActor
final class KiraLiveBrowserBridge: NSObject, WKNavigationDelegate, UIAdaptivePresentationControllerDelegate {
    static let shared = KiraLiveBrowserBridge()

    private var webView: KiraManagedWKWebView?
    private var parkWindow: NonFocusableParkWindow?
    private var parkedContainer: UIView?
    private var presentedNav: UINavigationController?
    private weak var sheetController: LiveBrowserSheetViewController?
    private var isDismissingSheet: Bool = false
    private var pendingPresentAfterDismiss: (userTakeControl: Bool, fallbackUrl: String?)?
    private var currentIncognito: Bool = false
    private var userHasControl: Bool = false
    private var eventSink: (@Sendable (String) -> Void)?
    private var lastActivityAt: Date = Date()
    private var lastUrlString: String?
    private var idleHibernateWork: DispatchWorkItem?
    private var observersRegistered: Bool = false
    private var safariUnwrapRedirectCount: Int = 0

    private static let mobileSafariUserAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.4 Mobile/15E148 Safari/604.1"

    private static func normalizeUrlString(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = trimmed.lowercased()
        if lower.hasPrefix("x-safari-https://") {
            return "https://" + trimmed.dropFirst("x-safari-https://".count)
        }
        if lower.hasPrefix("x-safari-http://") {
            return "http://" + trimmed.dropFirst("x-safari-http://".count)
        }
        return trimmed
    }

    private var isInteractiveControlActive: Bool {
        presentedNav != nil && userHasControl
    }

    private var pendingNavigation: PendingNavigation?

    private struct PendingNavigation {
        let snapshotScript: String?
        let timeoutWork: DispatchWorkItem
        let completion: @Sendable (String?, String?) -> Void
    }

    nonisolated static func install() {
        MainViewControllerKt.installNativeLiveBrowser(
            execute: { requestId, commandJson, onComplete in
                let boxedComplete = SendableBox(onComplete)
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        KiraLiveBrowserBridge.shared.handleCommand(
                            requestId: requestId,
                            commandJson: commandJson,
                            onComplete: { result, err in _ = boxedComplete.value(result, err) }
                        )
                    }
                }
            },
            registerEventSink: { onEvent in
                let boxedEvent = SendableBox(onEvent)
                DispatchQueue.main.async {
                    MainActor.assumeIsolated {
                        KiraLiveBrowserBridge.shared.setEventSink { eventJson in
                            _ = boxedEvent.value(eventJson)
                        }
                    }
                }
            }
        )
    }

    func setEventSink(_ sink: @escaping @Sendable (String) -> Void) {
        self.eventSink = sink
    }

    func handleCommand(
        requestId: String,
        commandJson: String,
        onComplete: @escaping @Sendable (String?, String?) -> Void
    ) {
        ensureLifecycleObservers()
        guard let data = commandJson.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let op = obj["op"] as? String else {
            onComplete(nil, "invalid browser command json")
            return
        }

        if op != "hibernate" && op != "close" {
            touchActivity()
        }

        switch op {
        case "open":
            let urlStr = (obj["url"] as? String) ?? ""
            let incognito = (obj["incognito"] as? Bool) ?? false
            let snapScript = obj["snapshotScript"] as? String
            self.lastUrlString = urlStr
            self.openUrl(urlStr, incognito: incognito, snapshotScript: snapScript, completion: onComplete)

        case "eval":
            let script = (obj["script"] as? String) ?? ""
            self.evalScript(script, completion: onComplete)

        case "navigate_back":
            let snapScript = obj["snapshotScript"] as? String
            self.navigateBack(snapshotScript: snapScript, completion: onComplete)

        case "screenshot":
            self.takeScreenshot(completion: onComplete)

        case "present":
            let takeControl = (obj["userTakeControl"] as? Bool) ?? true
            let fallbackUrl = obj["url"] as? String
            self.presentSheet(userTakeControl: takeControl, fallbackUrl: fallbackUrl)
            onComplete("{\"ok\":true}", nil)

        case "dismiss":
            self.dismissSheet(emitUserReturned: false)
            onComplete("{\"ok\":true}", nil)

        case "set_user_control":
            let requested = (obj["active"] as? Bool) ?? false
            // Never claim user control unless the interactive browser sheet is actually open.
            self.userHasControl = requested && (self.presentedNav != nil)
            self.syncKeyboardInputPolicy()
            self.emitStateEvent()
            onComplete("{\"ok\":true}", nil)

        case "hibernate":
            let force = (obj["force"] as? Bool) ?? false
            let idleMs = (obj["idleMillis"] as? Double) ?? 30_000.0
            self.hibernateParkedWebView(idleSeconds: idleMs / 1000.0, force: force)
            onComplete("{\"ok\":true}", nil)

        case "close":
            self.closeSession()
            onComplete("{\"ok\":true}", nil)

        case "clear_data":
            self.clearPersistentData(completion: onComplete)

        case "export_session":
            let domainOverride = (obj["domain"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            self.exportSession(domainOverride: domainOverride, completion: onComplete)

        default:
            onComplete(nil, "unknown browser op: \(op)")
        }
    }

    // MARK: - Core Operations (Main Thread)

    private func ensureWebView(incognito: Bool) -> KiraManagedWKWebView {
        if let existing = webView, currentIncognito == incognito {
            parkWebViewIfNeeded(existing)
            return existing
        }
        if webView != nil {
            destroyWebView()
        }
        currentIncognito = incognito
        let config = WKWebViewConfiguration()
        config.websiteDataStore = incognito ? WKWebsiteDataStore.nonPersistent() : WKWebsiteDataStore.default()
        config.allowsInlineMediaPlayback = false
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.defaultWebpagePreferences.allowsContentJavaScript = true

        let wv = KiraManagedWKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 844), configuration: config)
        wv.customUserAgent = Self.mobileSafariUserAgent
        wv.configuration.defaultWebpagePreferences.allowsContentJavaScript = true
        wv.navigationDelegate = self
        wv.allowsBackForwardNavigationGestures = true
        wv.allowKeyboardInput = isInteractiveControlActive
        wv.isUserInteractionEnabled = isInteractiveControlActive
        self.webView = wv
        parkWebViewIfNeeded(wv)
        return wv
    }

    private func activeWindowScene() -> UIWindowScene? {
        for scene in UIApplication.shared.connectedScenes {
            if let ws = scene as? UIWindowScene, ws.activationState == .foregroundActive {
                return ws
            }
        }
        for scene in UIApplication.shared.connectedScenes {
            if let ws = scene as? UIWindowScene {
                return ws
            }
        }
        return nil
    }

    private func keyWindow() -> UIWindow? {
        for scene in UIApplication.shared.connectedScenes {
            guard let windowScene = scene as? UIWindowScene else { continue }
            if let key = windowScene.windows.first(where: { $0.isKeyWindow && !($0 is NonFocusableParkWindow) }) {
                return key
            }
            if let first = windowScene.windows.first(where: { !($0 is NonFocusableParkWindow) }) {
                return first
            }
        }
        return nil
    }

    private func topViewController() -> UIViewController? {
        guard var top = keyWindow()?.rootViewController else { return nil }
        while let next = top.presentedViewController {
            top = next
        }
        return top
    }

    private func syncKeyboardInputPolicy() {
        guard let wv = webView else { return }
        let allow = isInteractiveControlActive
        wv.allowKeyboardInput = allow
        wv.isUserInteractionEnabled = allow
        if !allow {
            suppressBackgroundWebViewKeyboard()
        }
    }

    private func findFirstResponder(in view: UIView) -> UIResponder? {
        if view.isFirstResponder { return view }
        for sub in view.subviews {
            if let found = findFirstResponder(in: sub) {
                return found
            }
        }
        return nil
    }

    private func suppressBackgroundWebViewKeyboard() {
        guard !isInteractiveControlActive, let wv = webView else { return }
        if let responder = findFirstResponder(in: wv) {
            UIView.performWithoutAnimation {
                _ = responder.resignFirstResponder()
                wv.endEditing(true)
                parkedContainer?.endEditing(true)
                parkWindow?.endEditing(true)
            }
        }
    }

    private func parkWebViewIfNeeded(_ wv: KiraManagedWKWebView) {
        if presentedNav != nil { return }
        wv.allowKeyboardInput = false
        wv.isUserInteractionEnabled = false
        suppressBackgroundWebViewKeyboard()

        let container: UIView
        if let existing = parkedContainer, existing.superview != nil {
            container = existing
        } else if let scene = activeWindowScene() {
            let pw = NonFocusableParkWindow(windowScene: scene)
            pw.frame = CGRect(x: 0, y: 0, width: 1, height: 1)
            pw.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.normal.rawValue - 10)
            pw.backgroundColor = .clear
            pw.alpha = 0.01
            pw.isUserInteractionEnabled = false
            pw.isHidden = false
            let hostVc = UIViewController()
            hostVc.view.backgroundColor = .clear
            hostVc.view.isUserInteractionEnabled = false
            hostVc.view.clipsToBounds = true
            pw.rootViewController = hostVc
            self.parkWindow = pw
            self.parkedContainer = hostVc.view
            container = hostVc.view
        } else if let window = keyWindow() {
            let hidden = UIView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
            hidden.alpha = 0.01
            hidden.isUserInteractionEnabled = false
            hidden.clipsToBounds = true
            window.addSubview(hidden)
            self.parkedContainer = hidden
            container = hidden
        } else {
            return
        }
        if wv.superview !== container {
            wv.removeFromSuperview()
            wv.translatesAutoresizingMaskIntoConstraints = true
            wv.frame = CGRect(x: 0, y: 0, width: 390, height: 844)
            container.addSubview(wv)
        }
    }

    private func openUrl(
        _ rawUrl: String,
        incognito: Bool,
        snapshotScript: String?,
        completion: @escaping @Sendable (String?, String?) -> Void
    ) {
        let normalized = Self.normalizeUrlString(rawUrl)
        guard let url = URL(string: normalized), Self.isUrlAllowed(url) else {
            completion(nil, "Blocked URL (HTTPS public hosts only): \(rawUrl)")
            return
        }
        safariUnwrapRedirectCount = 0
        let wv = ensureWebView(incognito: incognito)
        failPendingNavigation(error: "superseded by new navigation")
        schedulePendingNavigation(snapshotScript: snapshotScript, completion: completion)
        wv.load(URLRequest(url: url))
    }

    private func navigateBack(
        snapshotScript: String?,
        completion: @escaping @Sendable (String?, String?) -> Void
    ) {
        guard let wv = webView else {
            completion(nil, "No live browser page is open")
            return
        }
        if !wv.canGoBack {
            if let script = snapshotScript {
                evalScript(script, completion: completion)
            } else {
                completion("{\"ok\":true}", nil)
            }
            return
        }
        failPendingNavigation(error: "superseded by back navigation")
        schedulePendingNavigation(snapshotScript: snapshotScript, completion: completion)
        wv.goBack()
    }

    private func schedulePendingNavigation(
        snapshotScript: String?,
        completion: @escaping @Sendable (String?, String?) -> Void
    ) {
        let timeout = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated {
                guard let self, let pending = self.pendingNavigation else { return }
                self.pendingNavigation = nil
                if let script = pending.snapshotScript, self.webView != nil {
                    // If the page partially rendered before timing out, still attempt a snapshot.
                    self.evalScript(script, completion: pending.completion)
                } else {
                    pending.completion(nil, "Navigation timed out")
                }
            }
        }
        self.pendingNavigation = PendingNavigation(
            snapshotScript: snapshotScript,
            timeoutWork: timeout,
            completion: completion
        )
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(20), execute: timeout)
    }

    private func failPendingNavigation(error: String) {
        guard let pending = pendingNavigation else { return }
        pendingNavigation = nil
        pending.timeoutWork.cancel()
        pending.completion(nil, error)
    }

    private func completePendingNavigationSuccess() {
        guard let pending = pendingNavigation else { return }
        pendingNavigation = nil
        pending.timeoutWork.cancel()
        let completion = pending.completion
        if let script = pending.snapshotScript {
            DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(450)) { [weak self] in
                MainActor.assumeIsolated {
                    self?.evalScript(script, completion: completion)
                }
            }
        } else {
            completion("{\"ok\":true}", nil)
        }
    }

    private func evalScript(_ script: String, completion: @escaping @Sendable (String?, String?) -> Void) {
        guard let wv = webView else {
            // If the parked WKWebView was hibernated for battery/RAM savings, lazily reload lastUrl using persistent cookies.
            if let resumeUrl = lastUrlString, !resumeUrl.isEmpty {
                openUrl(resumeUrl, incognito: currentIncognito, snapshotScript: script, completion: completion)
                return
            }
            completion(nil, "No live browser page is open")
            return
        }
        wv.evaluateJavaScript(script) { [weak self] result, error in
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self?.suppressBackgroundWebViewKeyboard()
                }
            }
            if let error {
                completion(nil, error.localizedDescription)
                return
            }
            if let str = result as? String {
                completion(str, nil)
            } else if let obj = result, JSONSerialization.isValidJSONObject(obj),
                      let data = try? JSONSerialization.data(withJSONObject: obj),
                      let str = String(data: data, encoding: .utf8) {
                completion(str, nil)
            } else {
                completion("{}", nil)
            }
        }
    }

    private func takeScreenshot(completion: @escaping @Sendable (String?, String?) -> Void) {
        guard let wv = webView else {
            completion(nil, "No live browser page is open")
            return
        }
        let config = WKSnapshotConfiguration()
        wv.takeSnapshot(with: config) { image, error in
            if let error {
                completion(nil, error.localizedDescription)
                return
            }
            guard let img = image else {
                completion(nil, "Screenshot failed")
                return
            }
            let width = Int(img.size.width * img.scale)
            let height = Int(img.size.height * img.scale)
            // Offload heavy PNG compression, Base64 encoding, and JSON serialization off @MainActor.
            DispatchQueue.global(qos: .userInitiated).async {
                guard let png = img.pngData() else {
                    completion(nil, "Screenshot failed")
                    return
                }
                let payload: [String: Any] = [
                    "pngBase64": png.base64EncodedString(),
                    "width": width,
                    "height": height,
                ]
                if let data = try? JSONSerialization.data(withJSONObject: payload),
                   let jsonStr = String(data: data, encoding: .utf8) {
                    completion(jsonStr, nil)
                } else {
                    completion(nil, "Screenshot JSON serialization failed")
                }
            }
        }
    }

    private func presentSheet(userTakeControl: Bool, fallbackUrl: String? = nil, retryCount: Int = 0) {
        if isDismissingSheet {
            pendingPresentAfterDismiss = (userTakeControl, fallbackUrl)
            return
        }
        var activeWebView = webView
        if activeWebView == nil {
            // Recreate hibernated WKWebView lazily from lastUrlString or fallbackUrl so tapping Take Control
            // after idle/background always opens the real interactive sheet instead of silently returning.
            let candidate = (fallbackUrl?.isEmpty == false ? fallbackUrl : nil) ?? lastUrlString
            if let raw = candidate, let url = URL(string: raw), Self.isUrlAllowed(url) {
                let recreated = ensureWebView(incognito: currentIncognito)
                recreated.load(URLRequest(url: url))
                self.lastUrlString = raw
                activeWebView = recreated
            }
        }
        guard let wv = activeWebView else {
            self.userHasControl = false
            self.syncKeyboardInputPolicy()
            self.emitStateEvent()
            return
        }
        // Clear any stale presentedNav reference if UIKit already dismissed the sheet (e.g. interactive swipe-down
        // or modal teardown) so subsequent Take Control taps never hang or no-op. If the sheet is still
        // animating out (interactive swipe-down or programmatic dismiss), queue the re-open until dismissal finishes.
        if let existingNav = presentedNav {
            if existingNav.isBeingDismissed {
                pendingPresentAfterDismiss = (userTakeControl, fallbackUrl)
                if retryCount < 6 {
                    DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(220)) { [weak self] in
                        MainActor.assumeIsolated {
                            guard let self, let pending = self.pendingPresentAfterDismiss else { return }
                            if self.presentedNav?.isBeingDismissed != true {
                                self.pendingPresentAfterDismiss = nil
                                self.presentSheet(
                                    userTakeControl: pending.userTakeControl,
                                    fallbackUrl: pending.fallbackUrl,
                                    retryCount: retryCount + 1
                                )
                            }
                        }
                    }
                }
                return
            }
            if existingNav.presentingViewController != nil {
                self.userHasControl = userTakeControl
                self.syncKeyboardInputPolicy()
                sheetController?.updateChrome()
                emitStateEvent()
                return
            }
            self.presentedNav = nil
            self.sheetController = nil
        }
        let presenter = topViewController()
        if let p = presenter, p.isBeingDismissed || p.presentedViewController != nil {
            pendingPresentAfterDismiss = (userTakeControl, fallbackUrl)
            if retryCount < 6 {
                DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(220)) { [weak self] in
                    MainActor.assumeIsolated {
                        guard let self, let pending = self.pendingPresentAfterDismiss else { return }
                        self.pendingPresentAfterDismiss = nil
                        self.presentSheet(
                            userTakeControl: pending.userTakeControl,
                            fallbackUrl: pending.fallbackUrl,
                            retryCount: retryCount + 1
                        )
                    }
                }
            }
            return
        }
        guard let activePresenter = presenter, !activePresenter.isBeingDismissed else {
            self.userHasControl = false
            self.syncKeyboardInputPolicy()
            self.emitStateEvent()
            return
        }

        let vc = LiveBrowserSheetViewController(webView: wv) { [weak self] in
            self?.dismissSheet(emitUserReturned: true)
        }
        let nav = UINavigationController(rootViewController: vc)
        nav.modalPresentationStyle = .pageSheet
        nav.presentationController?.delegate = self
        if let sheet = nav.sheetPresentationController {
            sheet.detents = [.medium(), .large()]
            sheet.selectedDetentIdentifier = .large
            sheet.prefersGrabberVisible = true
            sheet.prefersScrollingExpandsWhenScrolledToEdge = true
            sheet.largestUndimmedDetentIdentifier = .medium
        }
        self.sheetController = vc
        self.presentedNav = nav
        self.userHasControl = userTakeControl
        self.syncKeyboardInputPolicy()
        activePresenter.present(nav, animated: true) { [weak self] in
            MainActor.assumeIsolated {
                guard let self else { return }
                // Guard against UIKit rejecting presentation (e.g. concurrent modal transition):
                // never stay stuck in userHasControl=true if the sheet is not actually presented.
                if self.presentedNav?.presentingViewController == nil {
                    self.presentedNav = nil
                    self.sheetController = nil
                    self.userHasControl = false
                    if let currentWv = self.webView {
                        self.parkWebViewIfNeeded(currentWv)
                    }
                }
                self.syncKeyboardInputPolicy()
                self.emitStateEvent()
            }
        }
    }

    private func dismissSheet(emitUserReturned: Bool) {
        let nav = presentedNav
        presentedNav = nil
        sheetController = nil
        userHasControl = false
        webView?.allowKeyboardInput = false
        webView?.isUserInteractionEnabled = false
        webView?.endEditing(true)
        let finish: () -> Void = { [weak self] in
            MainActor.assumeIsolated {
                guard let self else { return }
                self.isDismissingSheet = false
                if let pending = self.pendingPresentAfterDismiss {
                    self.pendingPresentAfterDismiss = nil
                    self.presentSheet(userTakeControl: pending.userTakeControl, fallbackUrl: pending.fallbackUrl)
                    return
                }
                if let wv = self.webView {
                    self.parkWebViewIfNeeded(wv)
                }
                if emitUserReturned {
                    self.emitUserReturnedEvent()
                } else {
                    self.emitStateEvent()
                }
            }
        }
        if let nav, nav.presentingViewController != nil {
            isDismissingSheet = true
            var didFinish = false
            let completeOnce: () -> Void = {
                guard !didFinish else { return }
                didFinish = true
                finish()
            }
            nav.dismiss(animated: true, completion: completeOnce)
            // Safety valve: if UIKit skips the dismiss completion (e.g. dismiss called while
            // nav.isBeingPresented == true), ensure `isDismissingSheet` never wedges permanently.
            DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(1200)) { [weak self, weak nav] in
                MainActor.assumeIsolated {
                    guard let self, self.isDismissingSheet else { return }
                    if nav?.presentingViewController == nil || nav?.isBeingDismissed == false {
                        completeOnce()
                    }
                }
            }
        } else {
            isDismissingSheet = false
            finish()
        }
    }

    private func ensureLifecycleObservers() {
        guard !observersRegistered else { return }
        observersRegistered = true
        NotificationCenter.default.addObserver(
            forName: UIResponder.keyboardWillShowNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.suppressBackgroundWebViewKeyboard()
            }
        }
        NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.hibernateParkedWebView(idleSeconds: 0, force: true)
            }
        }
        NotificationCenter.default.addObserver(
            forName: UIApplication.didEnterBackgroundNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.hibernateParkedWebView(idleSeconds: 0, force: true)
            }
        }
    }

    private func touchActivity() {
        lastActivityAt = Date()
        idleHibernateWork?.cancel()
        // Keep parked page alive for 120s so pending HITL approvals (Opus Item 5) can execute
        // against the exact loaded page before hibernating idle background WebContent processes.
        let work = DispatchWorkItem { [weak self] in
            MainActor.assumeIsolated {
                self?.hibernateParkedWebView(idleSeconds: 120.0, force: false)
            }
        }
        idleHibernateWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + .seconds(120), execute: work)
    }

    /// Releases the hidden parked WKWebView (pausing JS timers, WebGL, and media decoders) while
    /// preserving persistent cookies in `WKWebsiteDataStore.default()` and remembering `lastUrlString`.
    private func hibernateParkedWebView(idleSeconds: Double, force: Bool) {
        guard webView != nil else { return }
        if presentedNav != nil || userHasControl || pendingNavigation != nil { return }
        if !force && Date().timeIntervalSince(lastActivityAt) < idleSeconds { return }
        if let currentUrl = webView?.url?.absoluteString, !currentUrl.isEmpty, currentUrl != "about:blank" {
            lastUrlString = currentUrl
        }
        idleHibernateWork?.cancel()
        idleHibernateWork = nil
        webView?.evaluateJavaScript(
            "try{document.querySelectorAll('video,audio').forEach(function(m){m.pause();});}catch(_e){}",
            completionHandler: nil
        )
        destroyWebView()
    }

    private func closeSession() {
        idleHibernateWork?.cancel()
        idleHibernateWork = nil
        lastUrlString = nil
        pendingPresentAfterDismiss = nil
        isDismissingSheet = false
        currentIncognito = false
        failPendingNavigation(error: "browser closed")
        dismissSheet(emitUserReturned: false)
        destroyWebView()
        emitEvent(["event": "closed"])
    }

    private func destroyWebView() {
        if let wv = webView {
            wv.allowKeyboardInput = false
            wv.isUserInteractionEnabled = false
            wv.endEditing(true)
            wv.navigationDelegate = nil
            wv.stopLoading()
            wv.removeFromSuperview()
        }
        webView = nil
        parkedContainer?.removeFromSuperview()
        parkedContainer = nil
        parkWindow?.isHidden = true
        parkWindow?.rootViewController = nil
        parkWindow = nil
        userHasControl = false
    }

    private func clearPersistentData(completion: @escaping @Sendable (String?, String?) -> Void) {
        let store = WKWebsiteDataStore.default()
        let types = WKWebsiteDataStore.allWebsiteDataTypes()
        store.fetchDataRecords(ofTypes: types) { records in
            store.removeData(ofTypes: types, for: records) {
                store.httpCookieStore.getAllCookies { cookies in
                    let group = DispatchGroup()
                    for cookie in cookies {
                        group.enter()
                        store.httpCookieStore.delete(cookie) {
                            group.leave()
                        }
                    }
                    group.notify(queue: .main) {
                        completion("{\"cleared\":true}", nil)
                    }
                }
            }
        }
    }

    // MARK: - UIAdaptivePresentationControllerDelegate

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        isDismissingSheet = false
        presentedNav = nil
        sheetController = nil
        userHasControl = false
        webView?.allowKeyboardInput = false
        webView?.isUserInteractionEnabled = false
        webView?.endEditing(true)
        if let pending = pendingPresentAfterDismiss {
            pendingPresentAfterDismiss = nil
            presentSheet(userTakeControl: pending.userTakeControl, fallbackUrl: pending.fallbackUrl)
            return
        }
        if let wv = webView {
            parkWebViewIfNeeded(wv)
        }
        emitUserReturnedEvent()
    }

    // MARK: - WKNavigationDelegate

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction
    ) async -> WKNavigationActionPolicy {
        guard let url = navigationAction.request.url else {
            return .cancel
        }
        if url.absoluteString == "about:blank" {
            return .allow
        }
        let absLower = url.absoluteString.lowercased()
        if absLower.hasPrefix("x-safari-https://") || absLower.hasPrefix("x-safari-http://") {
            let normalized = Self.normalizeUrlString(url.absoluteString)
            if safariUnwrapRedirectCount < 3, let rewritten = URL(string: normalized), Self.isUrlAllowed(rewritten) {
                safariUnwrapRedirectCount += 1
                webView.load(URLRequest(url: rewritten))
                return .cancel
            }
        }
        if Self.isUrlAllowed(url) {
            return .allow
        } else {
            if navigationAction.targetFrame?.isMainFrame != false {
                failPendingNavigation(error: "Blocked URL: \(url.absoluteString)")
            }
            return .cancel
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        sheetController?.updateChrome()
        emitStateEvent()
        completePendingNavigationSuccess()
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        let nsError = error as NSError
        if nsError.domain == NSURLErrorDomain && nsError.code == NSURLErrorCancelled {
            return
        }
        sheetController?.updateChrome()
        emitStateEvent()
        failPendingNavigation(error: error.localizedDescription)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        let nsError = error as NSError
        if nsError.domain == NSURLErrorDomain && nsError.code == NSURLErrorCancelled {
            return
        }
        sheetController?.updateChrome()
        emitStateEvent()
        failPendingNavigation(error: error.localizedDescription)
    }

    private func exportSession(
        domainOverride: String?,
        completion: @escaping @Sendable (String?, String?) -> Void
    ) {
        let activeUrl = webView?.url ?? lastUrlString.flatMap { URL(string: $0) }
        let targetDomain: String
        let targetUrlStr: String
        if let ov = domainOverride, !ov.isEmpty {
            let clean = ov.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
            targetDomain = clean
            targetUrlStr = (activeUrl?.host?.lowercased() == clean ? activeUrl?.absoluteString : nil) ?? "https://\(clean)/"
        } else if let u = activeUrl, let host = u.host, !host.isEmpty {
            targetDomain = host.lowercased()
            targetUrlStr = u.absoluteString
        } else {
            completion(nil, "No active browser domain to export")
            return
        }

        guard let parsedTarget = URL(string: targetUrlStr), Self.isUrlAllowed(parsedTarget) else {
            completion(nil, "Blocked domain for session export: \(targetDomain)")
            return
        }

        if currentIncognito {
            completion(nil, "Session export is disabled in incognito mode")
            return
        }

        let targetRoot = Self.registrableDomain(targetDomain)
        if Self.isPublicSuffix(targetRoot) {
            completion(nil, "Refusing to export cookies for shared public suffix: \(targetRoot)")
            return
        }
        let allowedRoots = Self.relatedRegistrableDomains(for: targetRoot)
        // Always read directly from the exact WKWebsiteDataStore backing the live WKWebView (MainActor),
        // falling back to `.default()` when the WebView is closed/hibernated (a newly created
        // nonPersistent() store is always empty).
        let dataStore = webView?.configuration.websiteDataStore ?? WKWebsiteDataStore.default()
        dataStore.httpCookieStore.getAllCookies { [weak self] allCookies in
            let matchingCookies: [[String: Any]] = allCookies.compactMap { cookie in
                let cDom = cookie.domain.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
                let matchesDomain = allowedRoots.contains { root in
                    cDom == root || cDom.hasSuffix(".\(root)")
                }
                guard matchesDomain else { return nil }
                var dict: [String: Any] = [
                    "name": cookie.name,
                    "value": cookie.value,
                    "domain": cookie.domain,
                    "path": cookie.path.isEmpty ? "/" : cookie.path,
                    "secure": cookie.isSecure,
                    "httpOnly": cookie.isHTTPOnly,
                ]
                if let ss = cookie.sameSitePolicy {
                    let norm: String?
                    switch ss {
                    case .sameSiteStrict: norm = "Strict"
                    case .sameSiteLax: norm = "Lax"
                    default:
                        let lower = ss.rawValue.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                        if lower == "none" { norm = "None" }
                        else if lower == "lax" { norm = "Lax" }
                        else if lower == "strict" { norm = "Strict" }
                        else { norm = nil }
                    }
                    if let norm { dict["sameSite"] = norm }
                }
                if !cookie.isSessionOnly, let exp = cookie.expiresDate {
                    let secs = exp.timeIntervalSince1970
                    if secs > 0 { dict["expires"] = secs }
                }
                return dict
            }

            let finishWithStorage: ([String: String]) -> Void = { storageMap in
                let payload: [String: Any] = [
                    "url": targetUrlStr,
                    "domain": targetDomain,
                    "cookies": matchingCookies,
                    "localStorage": storageMap,
                ]
                guard let data = try? JSONSerialization.data(withJSONObject: payload),
                      let text = String(data: data, encoding: .utf8) else {
                    completion(nil, "Failed to encode exported browser session")
                    return
                }
                completion(text, nil)
            }

            // Capture localStorage only when the live WKWebView is currently on the same registrable domain.
            if let wv = self?.webView,
               let liveHost = wv.url?.host?.lowercased(),
               (liveHost == targetRoot || liveHost.hasSuffix(".\(targetRoot)")) {
                let js = """
                (function(){
                  var out = {};
                  try {
                    var total = 0;
                    for (var i = 0; i < window.localStorage.length && i < 64; i++) {
                      var k = window.localStorage.key(i);
                      if (!k) continue;
                      var v = window.localStorage.getItem(k);
                      if (v == null) continue;
                      if (total + k.length + v.length > 65536) break;
                      out[k] = v;
                      total += k.length + v.length;
                    }
                  } catch (_e) {}
                  return JSON.stringify(out);
                })()
                """
                wv.evaluateJavaScript(js) { raw, _ in
                    var map: [String: String] = [:]
                    if let s = raw as? String,
                       let d = s.data(using: .utf8),
                       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: String] {
                        map = obj
                    }
                    finishWithStorage(map)
                }
            } else {
                finishWithStorage([:])
            }
        }
    }

    nonisolated private static func relatedRegistrableDomains(for root: String) -> [String] {
        switch root {
        case "x.com", "twitter.com": return ["x.com", "twitter.com"]
        default: return [root]
        }
    }

    nonisolated private static let genericSecondLevelLabels: Set<String> = [
        "co", "com", "org", "net", "gov", "edu", "ac", "mil", "gob", "nom",
        "ne", "or", "go", "ed", "gr", "lg", "re", "pe", "hs", "ms", "es",
        "sch", "nhs", "mod", "police", "ltd", "plc", "me", "web", "id",
        "biz", "info", "firm", "gen", "ind", "res", "pro", "int", "pp",
    ]

    nonisolated private static let sharedMultiPartPublicSuffixes: Set<String> = [
        "github.io", "gitlab.io", "vercel.app", "netlify.app", "pages.dev",
        "workers.dev", "web.app", "firebaseapp.com", "appspot.com", "herokuapp.com",
        "fly.dev", "onrender.com", "railway.app", "azurewebsites.net", "cloudfront.net",
        "amazonaws.com", "googleapis.com", "blogspot.com", "wordpress.com", "tumblr.com",
        "notion.site", "eu.org", "uk.com", "us.com", "de.com", "cn.com", "br.com",
        "ru.com", "jpn.com", "sa.com", "za.com", "in.net", "uk.net", "se.net",
        "gb.net", "hu.net", "jp.net",
    ]

    nonisolated private static func isTwoPartPublicSuffix(second: String, last: String) -> Bool {
        if sharedMultiPartPublicSuffixes.contains("\(second).\(last)") {
            return true
        }
        // Standard 2-letter ccTLD structured second-level domains (e.g. .co.kr, .com.sg, .com.mx,
        // .co.uk, .com.au, .co.jp, .co.il, .com.br, .com.tw, .com.hk, .co.za, .com.tr, .or.jp).
        if last.count == 2 && genericSecondLevelLabels.contains(second) {
            return true
        }
        return false
    }

    nonisolated private static func isPublicSuffix(_ host: String) -> Bool {
        let clean = host.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
        let parts = clean.split(separator: ".").map(String.init)
        if parts.count <= 1 { return true }
        if parts.count == 2 {
            return isTwoPartPublicSuffix(second: parts[0], last: parts[1])
        }
        return false
    }

    nonisolated private static func registrableDomain(_ host: String) -> String {
        let clean = host.trimmingCharacters(in: CharacterSet(charactersIn: ". ")).lowercased()
        let parts = clean.split(separator: ".").map(String.init)
        guard parts.count > 2 else { return clean }
        let last = parts[parts.count - 1]
        let second = parts[parts.count - 2]
        if isTwoPartPublicSuffix(second: second, last: last) {
            return "\(parts[parts.count - 3]).\(second).\(last)"
        }
        return "\(second).\(last)"
    }

    // MARK: - Event Emission

    private func emitStateEvent() {
        guard let wv = webView else { return }
        emitEvent([
            "event": "state",
            "url": wv.url?.absoluteString ?? "",
            "domain": wv.url?.host ?? "",
            "title": wv.title ?? "",
            "loading": wv.isLoading,
            "userHasControl": userHasControl,
            "sheetOpen": presentedNav != nil,
        ])
    }

    private func emitUserReturnedEvent() {
        emitEvent([
            "event": "user_returned",
            "url": webView?.url?.absoluteString ?? "",
            "domain": webView?.url?.host ?? "",
            "title": webView?.title ?? "",
        ])
    }

    private func emitEvent(_ payload: [String: Any]) {
        guard let sink = eventSink,
              let data = try? JSONSerialization.data(withJSONObject: payload),
              let jsonStr = String(data: data, encoding: .utf8) else { return }
        DispatchQueue.global(qos: .userInitiated).async {
            sink(jsonStr)
        }
    }

    // MARK: - HTTPS & SSRF URL Guard

    nonisolated static func isUrlAllowed(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased(), scheme == "https" else { return false }
        if url.user != nil || url.password != nil { return false }
        guard let rawHost = url.host, !rawHost.isEmpty else { return false }
        let host = rawHost
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
            .trimmingCharacters(in: CharacterSet(charactersIn: "."))
            .lowercased()
        if host.isEmpty { return false }
        if host == "localhost" || host.hasSuffix(".localhost") ||
            host.hasSuffix(".local") || host.hasSuffix(".internal") ||
            host.hasSuffix(".home.arpa") || host.hasSuffix(".lan") {
            return false
        }
        if let v4 = parseIPv4(host) {
            return isPublicIPv4(v4)
        }
        if let v6 = parseIPv6(host) {
            return isPublicIPv6(v6)
        }
        if !host.contains(".") { return false }
        if let lastLabel = host.split(separator: ".").last {
            let s = String(lastLabel)
            if s.allSatisfy({ $0.isNumber }) || s.hasPrefix("0x") {
                return false
            }
        }
        return true
    }

    nonisolated private static func parseIPv4(_ host: String) -> [UInt8]? {
        var addr = in_addr()
        let ok = host.withCString { inet_pton(AF_INET, $0, &addr) }
        guard ok == 1 else { return nil }
        let n = UInt32(bigEndian: addr.s_addr)
        return [
            UInt8((n >> 24) & 0xFF),
            UInt8((n >> 16) & 0xFF),
            UInt8((n >> 8) & 0xFF),
            UInt8(n & 0xFF),
        ]
    }

    nonisolated private static func isPublicIPv4(_ b: [UInt8]) -> Bool {
        let a = Int(b[0]), c = Int(b[1]), d = Int(b[2])
        if a == 0 || a == 10 || a == 127 || a >= 224 { return false }
        if a == 100 && (64...127).contains(c) { return false }
        if a == 169 && c == 254 { return false }
        if a == 172 && (16...31).contains(c) { return false }
        if a == 192 && c == 168 { return false }
        if a == 192 && c == 0 && (d == 0 || d == 2) { return false }
        if a == 198 && (c == 18 || c == 19) { return false }
        if a == 198 && c == 51 && d == 100 { return false }
        if a == 203 && c == 0 && d == 113 { return false }
        return true
    }

    nonisolated private static func parseIPv6(_ host: String) -> [UInt8]? {
        let clean = host.split(separator: "%", maxSplits: 1).first.map(String.init) ?? host
        var addr = in6_addr()
        let ok = clean.withCString { inet_pton(AF_INET6, $0, &addr) }
        guard ok == 1 else { return nil }
        return withUnsafeBytes(of: &addr) { Array($0) }
    }

    nonisolated private static func isPublicIPv6(_ b: [UInt8]) -> Bool {
        guard b.count == 16 else { return false }
        func word(_ i: Int) -> UInt16 {
            (UInt16(b[2 * i]) << 8) | UInt16(b[2 * i + 1])
        }
        if b.allSatisfy({ $0 == 0 }) { return false } // ::
        if (0..<7).allSatisfy({ word($0) == 0 }) && word(7) == 1 { return false } // ::1
        if (0..<5).allSatisfy({ word($0) == 0 }) && word(5) == 0xFFFF {
            return isPublicIPv4([b[12], b[13], b[14], b[15]])
        }
        if (word(0) & 0xFE00) == 0xFC00 { return false } // fc00::/7 ULA
        if (word(0) & 0xFFC0) == 0xFE80 { return false } // fe80::/10 link-local
        if (word(0) & 0xFF00) == 0xFF00 { return false } // multicast
        return (word(0) & 0xE000) == 0x2000 // 2000::/3 global unicast
    }
}

/// Interactive sheet hosting the live `WKWebView` with Back/Forward/Reload/URL bar + "Return to Kira".
private final class LiveBrowserSheetViewController: UIViewController {
    private let webView: WKWebView
    private let onReturn: @MainActor () -> Void
    private var backItem: UIBarButtonItem?
    private var forwardItem: UIBarButtonItem?

    init(webView: WKWebView, onReturn: @escaping @MainActor () -> Void) {
        self.webView = webView
        self.onReturn = onReturn
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground

        let back = UIBarButtonItem(
            image: UIImage(systemName: "chevron.backward"),
            style: .plain,
            target: self,
            action: #selector(goBackTapped)
        )
        let forward = UIBarButtonItem(
            image: UIImage(systemName: "chevron.forward"),
            style: .plain,
            target: self,
            action: #selector(goForwardTapped)
        )
        let reload = UIBarButtonItem(
            image: UIImage(systemName: "arrow.clockwise"),
            style: .plain,
            target: self,
            action: #selector(reloadTapped)
        )
        let returnTitle = (Locale.preferredLanguages.first?.hasPrefix("ar") == true)
            ? "العودة إلى كيرا"
            : "Return to Kira"
        let returnBtn = UIBarButtonItem(
            title: returnTitle,
            style: .done,
            target: self,
            action: #selector(returnTapped)
        )
        self.backItem = back
        self.forwardItem = forward
        navigationItem.leftBarButtonItems = [back, forward, reload]
        navigationItem.rightBarButtonItem = returnBtn

        webView.removeFromSuperview()
        webView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(webView)
        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            webView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            webView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        updateChrome()
    }

    func updateChrome() {
        let isAr = Locale.preferredLanguages.first?.hasPrefix("ar") == true
        let badge = isAr ? "متصفح الهاتف" : "Phone Browser"
        let host = webView.url?.host ?? webView.title ?? (isAr ? "المتصفح" : "Browser")
        title = "\(badge) · \(host)"
        backItem?.isEnabled = webView.canGoBack
        forwardItem?.isEnabled = webView.canGoForward
    }

    @objc private func goBackTapped() {
        if webView.canGoBack { webView.goBack() }
        updateChrome()
    }

    @objc private func goForwardTapped() {
        if webView.canGoForward { webView.goForward() }
        updateChrome()
    }

    @objc private func reloadTapped() {
        webView.reload()
    }

    @objc private func returnTapped() {
        onReturn()
    }
}
