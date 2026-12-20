import ControllerKit
import Foundation
import UIKit

/// Runs a Shortcut the person bound to an app (phase I15, docs/NATIVE-APPS-SPEC.md 9.3 "fast path"). The only URL it ever opens is the one
/// `ShortcutURL` builds: `shortcuts://run-shortcut?name=...`. It is called only from `ShortcutFastPath`, which `HidBridgeHands` calls after the
/// Actor allowed an `open`. Whether the system lets a background app open it is a device item (9.7). Not compiled locally; verified only by the macOS workflow.
struct ShortcutsLauncher: ShortcutLaunching {
    func run(shortcutNamed name: String) async -> Bool {
        guard let s = ShortcutURL.run(name), let url = URL(string: s), url.scheme == "shortcuts" else { return false }
        return await withCheckedContinuation { c in
            DispatchQueue.main.async { UIApplication.shared.open(url, options: [:]) { c.resume(returning: $0) } }
        }
    }
}
