import SwiftUI
import UIKit
import KiraShared

/// The iOS host (T-R1-PLAT-02): a SwiftUI scene that shows the shared Compose UI.
@main
struct KiraIOSApp: App {
    var body: some Scene {
        WindowGroup {
            ComposeRoot()
                .ignoresSafeArea()
        }
    }
}

private struct ComposeRoot: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
