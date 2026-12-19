import Foundation

// The pure parts of voice (ported from js/voice.js): speech language tags and the sentence chunker for speech out.
// The recogniser and the synthesiser are `SFSpeechRecognizer` and `AVSpeechSynthesizer` in the app target.

public enum VoiceText {
    public static let speechLangs = ["en-US", "en-GB", "en-IN", "es-ES", "es-MX", "es-US", "hi-IN", "pt-BR", "pt-PT", "id-ID", "ar-SA", "ar-EG", "fr-FR", "fr-CA",
                                     "bn-IN", "bn-BD", "ru-RU", "ja-JP", "zh-CN", "de-DE", "tr-TR", "ur-PK"]
    private static let defaultTag: [String: String] = [
        "en": "en-US", "es": "es-ES", "hi": "hi-IN", "pt-BR": "pt-BR", "id": "id-ID", "ar": "ar-SA", "fr": "fr-FR", "bn": "bn-IN",
        "ru": "ru-RU", "ja": "ja-JP", "zh-Hans": "zh-CN", "de": "de-DE", "tr": "tr-TR", "ur": "ur-PK",
    ]
    public static let stableMs = 350
    public static let chunkMax = 220
    public static let speakMax = 1200

    /// A speech tag from the fixed list, or "".
    public static func validSpeechLang(_ tag: String?) -> String {
        guard let tag, speechLangs.contains(where: { exactlyEqual($0, tag) }) else { return "" }
        return tag
    }

    /// The recognition language: the setting, else the app language's default tag, else the device's.
    public static func speechTag(_ speechLang: String?, _ uiLocale: String, _ navLang: String = "") -> String {
        let v = validSpeechLang(speechLang)
        if !v.isEmpty { return v }
        if let d = defaultTag[uiLocale] { return d }
        return navLang.isEmpty ? "en-US" : navLang
    }

    /// Sentences of at most `max` UTF-16 units, never inside a grapheme (so never inside a surrogate pair), at most `total` units overall.
    public static func chunkText(_ text: String?, _ lang: String = "", max: Int = chunkMax, total: Int = speakMax) -> [String] {
        // /\s+/g -> " ", trim
        var collapsed = String.UnicodeScalarView()
        var pending = false
        var started = false
        for u in (text ?? "").unicodeScalars {
            if isJSSpace(u) { pending = true; continue }
            if pending && started { collapsed.append(" ") }
            pending = false; started = true
            collapsed.append(u)
        }
        let src = String(collapsed)
        if src.isEmpty { return [] }

        var sentences = SentenceBreaker.sentences(src).map(jsTrim).filter { !$0.isEmpty }
        if sentences.isEmpty { sentences = [src] }

        var out: [String] = []
        func len(_ s: String) -> Int { s.utf16.count }
        func pushLong(_ s: String) {
            var cur = ""
            func flush() { if !cur.isEmpty { out.append(cur); cur = "" } }
            for w in s.split(separator: " ", omittingEmptySubsequences: false).map(String.init) {
                if len(w) > max {
                    flush()
                    var piece = ""
                    for g in w {
                        if len(piece + String(g)) > max { out.append(piece); piece = "" }
                        piece += String(g)
                    }
                    cur = piece
                } else if len(cur.isEmpty ? w : cur + " " + w) > max {
                    flush(); cur = w
                } else { cur = cur.isEmpty ? w : cur + " " + w }
            }
            flush()
        }
        for s in sentences { if len(s) <= max { out.append(s) } else { pushLong(s) } }

        var capped: [String] = []
        var used = 0
        for c in out {
            if used + len(c) <= total { capped.append(c); used += len(c); continue }
            var piece = ""
            for g in c { if used + len(piece) + len(String(g)) > total { break }; piece += String(g) }
            if !piece.isEmpty { capped.append(piece) }
            break
        }
        return capped
    }
}
