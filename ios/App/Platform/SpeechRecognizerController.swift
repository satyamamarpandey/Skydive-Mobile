import AVFoundation
import Foundation
import GuideCore
import Speech

/// Speech in: `SFSpeechRecognizer` on the microphone, on-device whenever the language supports it (`requiresOnDeviceRecognition`),
/// otherwise only after the user accepted the network disclosure (`SpeechInputPolicy`). One recognition task at a time; it is
/// restarted after each final result, and a pause of 1.2 s ends an utterance. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class SpeechRecognizerController {
    var onPartial: ((String) -> Void)?
    var onFinal: ((String) -> Void)?
    var onListening: ((Bool) -> Void)?
    /// Every result with the number of the recognition it belongs to (text, isFinal, generation). A result of a recognition that has ended is
    /// never delivered, by this or by `onPartial` and `onFinal` (docs/REALTIME-VOICE-SPEC.md R10).
    var onResult: ((String, Bool, Int) -> Void)?
    /// The number of the current recognition: a new one starts with every `beginTask` (after each final, and on `restartRecognition`).
    private(set) var generation = 0

    private let engine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var recognizer: SFSpeechRecognizer?
    private var silenceTimer: Task<Void, Never>?
    private var lastPartial = ""
    private var wantsOnDevice = false
    private var running = false

    static func decision(speechTag: String, networkAllowed: Bool) -> SpeechInputPolicy.Decision {
        guard let r = SFSpeechRecognizer(locale: Locale(identifier: speechTag)) else { return .unavailable }
        return SpeechInputPolicy.decide(available: r.isAvailable, onDeviceSupported: r.supportsOnDeviceRecognition, networkAllowed: networkAllowed)
    }

    /// Asks for the microphone and speech permissions (the purpose strings are in Config/App.Info.plist).
    static func requestPermissions() async -> Bool {
        let speech = await withCheckedContinuation { (c: CheckedContinuation<Bool, Never>) in
            SFSpeechRecognizer.requestAuthorization { c.resume(returning: $0 == .authorized) }
        }
        guard speech else { return false }
        return await AVAudioApplication.requestRecordPermission()
    }

    func start(speechTag: String, onDevice: Bool) throws {
        stop()
        guard let r = SFSpeechRecognizer(locale: Locale(identifier: speechTag)), r.isAvailable else { throw NSError(domain: "dev.updraft.speech", code: 1) }
        recognizer = r; wantsOnDevice = onDevice; running = true
        try beginTask()
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 1024, format: format, block: Self.tap(requestBox))
        engine.prepare()
        try engine.start()
        onListening?(true)
    }

    func stop() {
        running = false
        silenceTimer?.cancel(); silenceTimer = nil
        task?.cancel(); task = nil
        request?.endAudio(); request = nil; requestBox.request = nil
        if engine.isRunning { engine.stop() }
        engine.inputNode.removeTap(onBus: 0)
        onListening?(false)
    }

    /// Shares the current request with the audio thread. The closure is made in a nonisolated function so that it does not
    /// inherit the main actor (the audio thread calls it).
    private final class RequestBox: @unchecked Sendable {
        private let lock = NSLock()
        private var value: SFSpeechAudioBufferRecognitionRequest?
        var request: SFSpeechAudioBufferRecognitionRequest? {
            get { lock.lock(); defer { lock.unlock() }; return value }
            set { lock.lock(); value = newValue; lock.unlock() }
        }
    }
    private let requestBox = RequestBox()

    private nonisolated static func tap(_ box: RequestBox) -> AVAudioNodeTapBlock {
        { buffer, _ in box.request?.append(buffer) }
    }

    private nonisolated static func resultHandler(_ owner: SpeechRecognizerController?, _ gen: Int) -> @Sendable (SFSpeechRecognitionResult?, Error?) -> Void {
        { [weak owner] result, error in
            let text = result?.bestTranscription.formattedString ?? ""
            let isFinal = result?.isFinal ?? false
            let failed = error != nil
            Task { @MainActor in owner?.handle(text: text, isFinal: isFinal, failed: failed, generation: gen) }
        }
    }

    private func beginTask() throws {
        guard let recognizer else { return }
        let req = SFSpeechAudioBufferRecognitionRequest()
        req.shouldReportPartialResults = true
        req.requiresOnDeviceRecognition = wantsOnDevice
        req.taskHint = .dictation
        request = req; requestBox.request = req; lastPartial = ""
        generation += 1
        task = recognizer.recognitionTask(with: req, resultHandler: Self.resultHandler(self, generation))
    }

    /// Ends the current recognition without waiting for its final and starts a new one (R10): used when the app has decided that the sentence is
    /// over (the voice layer's end of utterance, a stop), or that what was heard so far must not count (the guide spoke). Whatever the old
    /// recognition still delivers is dropped. Returns the number of the new recognition.
    @discardableResult
    func restartRecognition() -> Int {
        guard running else { return generation }
        silenceTimer?.cancel(); silenceTimer = nil
        task?.cancel(); task = nil
        request?.endAudio()
        try? beginTask()
        return generation
    }

    private func handle(text: String, isFinal: Bool, failed: Bool, generation gen: Int) {
        guard running, gen == generation else { return } // a result of a recognition that ended: nothing reads it
        if !text.isEmpty, text != lastPartial {
            lastPartial = text
            onPartial?(text)
            onResult?(text, false, gen)
            silenceTimer?.cancel()
            silenceTimer = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(1_200))
                guard !Task.isCancelled else { return }
                self?.request?.endAudio()      // the final result for this utterance follows
            }
        }
        if isFinal || failed {
            silenceTimer?.cancel(); silenceTimer = nil
            if isFinal, !text.isEmpty { onFinal?(text); onResult?(text, true, gen) }
            task = nil
            try? beginTask()                   // ready for the next utterance
        }
    }
}
