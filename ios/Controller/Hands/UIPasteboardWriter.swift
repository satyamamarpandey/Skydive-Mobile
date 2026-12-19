import ControllerKit
import Foundation
import UIKit
import UniformTypeIdentifiers

/// The device side of rung 2 of the typing ladder (docs/NATIVE-APPS-SPEC.md 9.3, H5, AT22): a local-only pasteboard item that expires after
/// 10 seconds, and the clearing of it. ControllerKit decides when (only for text the user cleared, never on a blocked screen, and always
/// cleared after the paste, on a failure and on stop); this class only touches `UIPasteboard`.
///
/// Compiled in the test bundle until the controller joins the app (phase I14); not compiled locally. Device items (9.7 item 6): whether an
/// app in the background may write the pasteboard at all, and whether the item really stays off the Universal Clipboard.
final class UIPasteboardWriter: PasteboardWriting, @unchecked Sendable {
    private let lock = NSLock()
    private var changeCountAfterWrite: Int?

    func write(_ item: PasteboardItem) -> Bool {
        onMain {
            let board = UIPasteboard.general
            let before = board.changeCount
            // `localOnly` keeps the item off the Universal Clipboard (other devices of the same Apple Account); the expiration date removes it even if
            // `clear()` is never reached (the app is killed between the write and the paste).
            board.setItems([[UTType.plainText.identifier: item.text]],
                           options: [.localOnly: item.localOnly, .expirationDate: Date(timeIntervalSinceNow: item.expiresAfterSeconds)])
            let wrote = board.changeCount != before
            lock.lock(); changeCountAfterWrite = wrote ? board.changeCount : nil; lock.unlock()
            return wrote
        }
    }

    /// Removes the item this class wrote. Something the person copied since is theirs and stays.
    func clear() {
        onMain {
            lock.lock(); let mine = changeCountAfterWrite; changeCountAfterWrite = nil; lock.unlock()
            guard let mine, UIPasteboard.general.changeCount == mine else { return }
            UIPasteboard.general.items = []
        }
    }

    private func onMain<T>(_ work: () -> T) -> T {
        Thread.isMainThread ? work() : DispatchQueue.main.sync(execute: work)
    }
}
