import AVFoundation
import Foundation
import GuideCore

/// Speech out with `AVSpeechSynthesizer`. The session hands over chunks from `VoiceText.chunkText`; `onFinished` is called when
/// the last one has been spoken, not when speech is stopped. Not compiled locally; verified only by the macOS workflow.
@MainActor
final class SpeechSynthesizerOutput: NSObject, SpeechOutput, @preconcurrency AVSpeechSynthesizerDelegate {
    var onFinished: (() -> Void)?
    private let synthesizer = AVSpeechSynthesizer()
    private var remaining = 0

    override init() {
        super.init()
        synthesizer.delegate = self
    }

    func speak(_ chunks: [String], language: String) {
        remaining = chunks.count
        let voice = AVSpeechSynthesisVoice(language: language)
        for chunk in chunks {
            let utterance = AVSpeechUtterance(string: chunk)
            utterance.voice = voice
            synthesizer.speak(utterance)
        }
    }

    func stop() {
        remaining = 0
        synthesizer.stopSpeaking(at: .immediate)
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        guard remaining > 0 else { return }
        remaining -= 1
        if remaining == 0 { onFinished?() }
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        // a stop() already set remaining to 0; a cancel from the system (an interruption) ends this round quietly
        if remaining > 0 { remaining = 0 }
    }
}
