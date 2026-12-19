import Foundation
import GuideCore

/// Darwin notifications between the broadcast extension and the app. They carry no payload (docs/NATIVE-APPS-SPEC.md 8.5).
/// Not compiled locally; verified only by the macOS workflow.
struct DarwinNotifier: Notifier {
    func post(_ name: String) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(), CFNotificationName(name as CFString), nil, nil, true)
    }
}

/// Calls `handler` on the main queue each time the named notification arrives. Unregisters when released.
final class DarwinObserver {
    private let name: String
    private let handler: () -> Void

    init(name: String, handler: @escaping () -> Void) {
        self.name = name
        self.handler = handler
        CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), Unmanaged.passUnretained(self).toOpaque(),
                                        { _, observer, _, _, _ in
                                            guard let observer else { return }
                                            let me = Unmanaged<DarwinObserver>.fromOpaque(observer).takeUnretainedValue()
                                            DispatchQueue.main.async { me.handler() }
                                        },
                                        name as CFString, nil, .deliverImmediately)
    }

    deinit {
        CFNotificationCenterRemoveObserver(CFNotificationCenterGetDarwinNotifyCenter(), Unmanaged.passUnretained(self).toOpaque(),
                                           CFNotificationName(name as CFString), nil)
    }
}
