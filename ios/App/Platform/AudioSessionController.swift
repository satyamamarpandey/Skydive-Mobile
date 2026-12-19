import AVFoundation
import Foundation

/// The audio session of a guide session: play and record, voice chat mode (echo cancellation), kept active for the whole
/// session so the app stays alive in the background (UIBackgroundModes: audio). It is used only for listening to the user
/// and speaking to them, and is deactivated when the session ends (docs/NATIVE-APPS-SPEC.md 8.3, 8.6).
/// Not compiled locally; verified only by the macOS workflow. (device): confirm the app stays alive while another app is in front.
@MainActor
final class AudioSessionController {
    var onInterruption: ((_ began: Bool) -> Void)?
    private var observer: NSObjectProtocol?

    func activate() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetoothHFP, .defaultToSpeaker])
        try session.setActive(true)
        if observer == nil {
            observer = NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
                guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt, let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
                MainActor.assumeIsolated { self?.onInterruption?(type == .began) }
            }
        }
    }

    func deactivate() {
        if let observer { NotificationCenter.default.removeObserver(observer); self.observer = nil }
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}
