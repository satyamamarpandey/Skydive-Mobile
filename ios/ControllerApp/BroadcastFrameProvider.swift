import ControllerKit
import CoreGraphics
import Foundation
import GateKit
import GuideCore
import ImageIO

/// The Hands' `FrameProvider` over the broadcast and the OCR (docs/NATIVE-APPS-SPEC.md 9.1, 9.2): the extension writes a frame (up to five a
/// second at 720 px) and posts a Darwin notice; this class reads the newest JPEG from the App Group, makes the luminance grid for the pointer
/// tracker (`FrameLuma`) and the OCR table (`VisionOcrReader` + `GateKit.OcrLayout`), and keeps the newest `ScreenFrame`. OCR runs here, never
/// in the extension. A frame that arrives while the previous one is being read is skipped: the newest picture is what counts.
/// A frame's `atMs` is on the controller clock; the extension wrote its time on the wall clock, so the age is carried over.
/// Not compiled locally; verified only by the macOS workflow. (device): the cost of `.accurate` OCR per frame at 720 px and the real frame rate
/// (9.7 item 4). Every frame of a run is read at the same level, so the text-hash checks of 9.5 compare like with like.
final class BroadcastFrameProvider: FrameProvider, @unchecked Sendable {
    private let store: FrameStore
    private let clock: ControllerClock
    private let wall: SessionClock
    private let reader = VisionOcrReader()
    private let appLanguage: @Sendable () -> String
    private let queue = DispatchQueue(label: "dev.updraft.controller.ocr", qos: .userInitiated)
    private let lock = NSLock()
    private var newestFrame: ScreenFrame?
    private var counter = 0
    private var lastSeen: (epoch: Int, seq: Int)?
    private var busy = false
    /// An account screen is open (docs/ACCOUNTS-SPEC AC12): a frame is not read, not hashed, not recognised and not kept; there is no newest frame.
    private var discarding = false
    let level: VisionOcrReader.Level = .accurate
    /// Every frame, in order, once it is read (the session's `frameArrived`).
    var onFrame: (@Sendable (ScreenFrame) -> Void)?

    init(store: FrameStore, clock: ControllerClock, wall: SessionClock = SystemSessionClock(), appLanguage: @escaping @Sendable () -> String) {
        self.store = store; self.clock = clock; self.wall = wall; self.appLanguage = appLanguage
    }

    /// The extension posted a new frame.
    func frameWritten() {
        lock.lock()
        if busy || discarding { lock.unlock(); return }
        busy = true
        lock.unlock()
        queue.async { [self] in
            defer { lock.lock(); busy = false; lock.unlock() }
            ingest()
        }
    }

    /// Turned on before the account latch is granted and off when it is released. Turning it on forgets the newest frame.
    func setDiscarding(_ on: Bool) {
        lock.lock(); discarding = on; if on { newestFrame = nil; lastSeen = nil }; lock.unlock()
    }

    /// A run ended: frames never outlive a session.
    func reset() { lock.lock(); newestFrame = nil; lastSeen = nil; lock.unlock() }

    var isLive: Bool { lock.lock(); let off = discarding; lock.unlock(); return !off && store.isLive(nowMs: wall.nowMs) }

    private func ingest() {
        lock.lock(); let off = discarding; lock.unlock()
        if off { return }
        guard let (state, frame) = store.latest() else { return }
        lock.lock(); let seen = lastSeen; lock.unlock()
        if let s = seen, s.epoch == state.e, s.seq == state.seq { return }
        guard let src = CGImageSourceCreateWithData(Data(frame.jpeg) as CFData, nil), let image = CGImageSourceCreateImageAtIndex(src, 0, nil) else { return }
        let at = clock.nowMs - max(0, wall.nowMs - state.t)
        lock.lock(); counter += 1; let n = counter; lastSeen = (state.e, state.seq); lock.unlock()
        let plan = OcrLanguages.plan(appLanguage: appLanguage(), supported: reader.supportedLanguages(level: level))
        guard let luma = FrameLuma.luma(from: image, seq: n, atMs: at),
              let table = try? reader.table(image, level: level, languages: plan.codes) else { return }
        let f = ScreenFrame(luma: luma, table: table)
        // An account screen may have opened while this frame was being read (the OCR takes a while): it is dropped here, not kept for later (AC12).
        lock.lock()
        if discarding { lock.unlock(); return }
        newestFrame = f
        lock.unlock()
        onFrame?(f)
    }

    // MARK: FrameProvider

    func newest() -> ScreenFrame? { lock.lock(); defer { lock.unlock() }; return discarding ? nil : newestFrame }

    func next(after seq: Int, capturedAtOrAfterMs: Double, timeoutMs: Double) async -> ScreenFrame? {
        let deadline = clock.nowMs + timeoutMs
        while true {
            if let f = newest(), f.seq > seq, f.atMs >= capturedAtOrAfterMs { return f }
            if clock.nowMs >= deadline { return nil }
            await clock.sleep(ms: 20)
        }
    }
}
