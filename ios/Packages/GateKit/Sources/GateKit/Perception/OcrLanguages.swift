import Foundation

/// Which languages the OCR is asked to read (spec 9.2: "languages from the user's setting"). Vision's list of recognition languages
/// differs by OS version, so the app passes the list the device reports and this picks from it.
public enum OcrLanguages {
    /// Vision codes to try for each of the 14 app languages, best first. Hindi, Bengali and Urdu are listed as hoped-for codes: where the
    /// device does not offer them, Latin text still reads and the go/no-go report records the gap (9.7 item 4 and VERIFY-ON-MAC.md).
    public static let preferred: [String: [String]] = [
        "en": ["en-US"], "es": ["es-ES", "en-US"], "hi": ["hi-IN", "en-US"], "pt-BR": ["pt-BR", "en-US"], "id": ["id-ID", "en-US"],
        "ar": ["ar-SA", "en-US"], "fr": ["fr-FR", "en-US"], "bn": ["bn-IN", "en-US"], "ru": ["ru-RU", "en-US"], "ja": ["ja-JP", "en-US"],
        "zh-Hans": ["zh-Hans", "en-US"], "de": ["de-DE", "en-US"], "tr": ["tr-TR", "en-US"], "ur": ["ur-PK", "ar-SA", "en-US"],
    ]

    /// The codes to give `VNRecognizeTextRequest.recognitionLanguages`: the person's language first, English next, in the order of
    /// `preferred`, keeping only what `supported` offers (compared without regard to case). Never empty: with nothing supported the
    /// request is left to detect the language itself (an empty list), and `usesAutomaticDetection` says so.
    public static func plan(appLanguage: String, supported: [String]) -> (codes: [String], usesAutomaticDetection: Bool) {
        let want = preferred[appLanguage] ?? preferred[String(appLanguage.split(separator: "-").first ?? "")] ?? ["en-US"]
        let have = Dictionary(supported.map { ($0.lowercased(), $0) }, uniquingKeysWith: { a, _ in a })
        var out: [String] = []
        for w in want { if let h = have[w.lowercased()], !out.contains(h) { out.append(h) } }
        return (out, out.isEmpty)
    }
}
