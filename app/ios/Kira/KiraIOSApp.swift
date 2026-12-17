import SwiftUI
import UIKit
import KiraShared

/// The iOS host (T-R1-PLAT-02): a SwiftUI scene that shows the shared Compose UI.
@main
struct KiraIOSApp: App {
    init() {
        // Before launch finishes, so a reminder tap that starts Kira reaches the delegate.
        IosNotificationHandlingKt.installNotificationHandling()
    }

    var body: some Scene {
        WindowGroup {
            ComposeRoot()
                .ignoresSafeArea()
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    if let url = activity.webpageURL {
                        _ = MainViewControllerKt.handleOAuthCallbackUrl(url: url.absoluteString)
                    }
                }
                .onOpenURL { url in
                    _ = MainViewControllerKt.handleOAuthCallbackUrl(url: url.absoluteString)
                }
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
