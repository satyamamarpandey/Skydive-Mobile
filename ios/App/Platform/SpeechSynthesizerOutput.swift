import AVFoundation
import Foundation
import GuideCore

/// Speech out with `AVSpeechSynthesizer`. The session hands over chunks from `VoiceText.chunkText`; `onFinished` is called when
/// the last one has been spoken, not when speech is stopped. "The last one" is the last of everything queued: a second `speak` before the first
/// has ended adds to the count (`SpeechTally`), so `onFinished` never says the voice is silent while it is still talking (REALTIME-VOICE-SPEC R4:
/// what the microphone hears while Updraft speaks is never the person). Not compiled locally; verified only by the macOS workflow.
@MainActor
final class SpeechSynthesizerOutput: NSObject, SpeechOutput, @preconcurrency AVSpeechSynthesizerDelegate {
    var onFinished: (() -> Void)?
    private let synthesizer = AVSpeechSynthesizer()
    private var tally = SpeechTally()
    /// The synthesiser is speaking or has something queued, whatever this class has counted.
    var isSpeaking: Bool { synthesizer.isSpeaking || tally.isSpeaking }

    override init() {
        super.init()
        synthesizer.delegate = self
    }

    func speak(_ chunks: [String], language: String) {
        tally.queued(chunks.count)
        let voice = AVSpeechSynthesisVoice(language: language)
        for chunk in chunks {
            let utterance = AVSpeechUtterance(string: chunk)
            utterance.voice = voice
            synthesizer.speak(utterance)
        }
    }

    func stop() {
        tally.stopped()
        synthesizer.stopSpeaking(at: .immediate)
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        if tally.finishedOne() { onFinished?() }
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        // a stop() already set remaining to 0; a cancel from the system (an interruption) ends this round quietly
        tally.stopped()
    }
}
