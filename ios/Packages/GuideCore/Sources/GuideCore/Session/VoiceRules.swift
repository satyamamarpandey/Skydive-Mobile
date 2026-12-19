import Foundation

/// What a spoken phrase means to a running session.
public enum VoiceIntent: Equatable, Sendable {
    case next
    case repeatStep
    case stop
    /// Anything else: a follow-up question or a new wish, passed to the model.
    case question(String)

    /// Matches a recognised phrase against the catalog's phrase lists (`ios.voice.phrases.*`, pipe-separated). A phrase matches
    /// when it is the whole utterance, or the utterance plus one of a few filler words ("next please"); anything longer is a question.
    public static func match(_ heard: String, _ l: Localizer) -> VoiceIntent {
        let said = normalize(heard)
        if said.isEmpty { return .question("") }
        func hit(_ key: String) -> Bool {
            for p in l.t(key).split(separator: "|").map({ normalize(String($0)) }) where !p.isEmpty {
                if said == p { return true }
                if said.hasPrefix(p + " "), fillers.contains(String(said.dropFirst(p.count + 1))) { return true }
            }
            return false
        }
        if hit("ios.voice.phrases.stop") { return .stop }
        if hit("ios.voice.phrases.repeat") { return .repeatStep }
        if hit("ios.voice.phrases.next") { return .next }
        return .question(ModelText.clean(heard, max: 300))
    }

    private static let fillers: Set<String> = ["please", "one", "step", "now", "thanks", "thank you"]

    /// Lower-case, apostrophes unified, punctuation to spaces, spaces collapsed.
    static func normalize(_ s: String) -> String {
        var out = String.UnicodeScalarView()
        var pendingSpace = false
        for u in TextNorm.displayText(s).lowercased().unicodeScalars {
            let isWord = u.properties.isAlphabetic || u.properties.numericType != nil || u == "'" || u == "\u{2019}" || u.properties.generalCategory == .nonspacingMark || u.properties.generalCategory == .spacingMark
            if !isWord { pendingSpace = true; continue }
            if pendingSpace, !out.isEmpty { out.append(" ") }
            pendingSpace = false
            out.append(u == "\u{2019}" ? "'" : u)
        }
        return String(out)
    }
}

/// Barge-in: when does what the user says cut off what the guide is saying? (docs/NATIVE-APPS-SPEC.md 8.3.) A button always
/// does. Speech does only when it is long enough to be words, did not start within the first moments of the guide's own
/// speech, and is not just the recogniser hearing the guide.
public enum BargeInPolicy {
    public static let minHeardScalars = 4
    public static let guardMs = 250.0

    public static func shouldInterrupt(heard: String, whileSpeaking spoken: String, speechAgeMs: Double) -> Bool {
        let h = VoiceIntent.normalize(heard)
        if h.unicodeScalars.count < minHeardScalars { return false }
        if speechAgeMs < guardMs { return false }
        let s = VoiceIntent.normalize(spoken)
        if !s.isEmpty, s.contains(h) { return false } // an echo of the guide's own words
        return true
    }
}

/// Whether voice input may run, from what the recogniser reports.
public enum SpeechInputPolicy {
    public enum Decision: Equatable, Sendable {
        case onDevice
        /// The language needs Apple's speech service: ask first (`ios.speech.disclosure.*`).
        case needsDisclosure
        case network
        case unavailable
    }

    /// `onDeviceSupported`: `SFSpeechRecognizer.supportsOnDeviceRecognition`. `available`: the recogniser exists for the language and is available.
    public static func decide(available: Bool, onDeviceSupported: Bool, networkAllowed: Bool) -> Decision {
        if !available { return .unavailable }
        if onDeviceSupported { return .onDevice }
        return networkAllowed ? .network : .needsDisclosure
    }
}
