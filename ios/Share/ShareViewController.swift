import UIKit

/// "Explain this screenshot" from the share sheet. Phase I7 shows the answer inside the extension; the key is read
/// through the shared Keychain group only. Until then it closes immediately.
class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        extensionContext?.completeRequest(returningItems: nil)
    }
}
