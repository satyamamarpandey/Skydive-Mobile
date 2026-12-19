import Foundation
import GuideCore

/// The five kinds of risk, in the order the gate tests them (`ORDER` in js/safety.js).
public enum RiskCategory: String, CaseIterable, Sendable {
    case send, delete, pay, credentials, call
}

/// The risk words of every shipped language, from `risk-words.json` and `back-words.json`. Matching is the rule of js/safety.js:
/// a phrase is found when it is not preceded or followed by a letter, mark or number; a space in a phrase matches a run of white
/// space; Chinese and Japanese phrases match anywhere inside the text. Every form of `MatchText.matchForms` is tried. Every
/// shipped language is active at once, whatever the interface language.
public final class RiskLexicon: Sendable {
    private let index: [RiskCategory: PhraseIndex]
    public let backWords: Set<String>
    public let wordCount: Int

    init(risk: JSONValue, back: JSONValue) {
        let noSpace = Set((risk["noSpace"]?.arrayValue ?? []).compactMap { $0.stringValue })
        var idx: [RiskCategory: PhraseIndex] = [:]
        var count = 0
        let cats = (risk["categories"]?.arrayValue ?? []).compactMap { $0.stringValue }
        precondition(cats == RiskCategory.allCases.map(\.rawValue), "risk-words.json categories differ from the gate's order")
        for c in RiskCategory.allCases {
            var bounded: [Phrase] = []
            var loose: [Phrase] = []
            var frags: [FragmentMatcher] = []
            for lang in risk["words"]?[c.rawValue]?.members ?? [] {
                for w in (lang.value["words"]?.arrayValue ?? []).compactMap({ $0.stringValue }) {
                    guard let p = Phrase(w) else { preconditionFailure("bad risk phrase '\(w)'") }
                    if noSpace.contains(lang.key) { loose.append(p) } else { bounded.append(p) }
                    count += 1
                }
                for f in (lang.value["fragments"]?.arrayValue ?? []).compactMap({ $0.stringValue }) { frags.append(FragmentMatchers.matcher(for: f)) }
            }
            idx[c] = PhraseIndex(bounded: bounded, loose: loose, fragments: frags)
        }
        index = idx
        var backs = Set<String>()
        for lang in back["words"]?.members ?? [] { for w in (lang.value.arrayValue ?? []).compactMap({ $0.stringValue }) { backs.insert(w) } }
        backWords = backs
        wordCount = count
    }

    /// The lexicon of this build's `shared/data`, loaded once.
    public static let shared = RiskLexicon(risk: GateResources.require("risk-words.json"), back: GateResources.require("back-words.json"))

    /// True if `form` (already folded or skeleton-mapped) holds a risk word of `category`.
    func matches(_ category: RiskCategory, form: [Unicode.Scalar]) -> Bool { index[category]?.matches(form) ?? false }

    /// The category of risk a text names, in any shipped language, or nil (`classify` of js/safety.js).
    public func classify(_ text: String?) -> RiskCategory? {
        guard let text, !text.isEmpty else { return nil }
        for form in MatchText.matchForms(text) {
            if form.isEmpty { continue }
            let sc = Array(form.unicodeScalars)
            for c in RiskCategory.allCases where matches(c, form: sc) { return c }
        }
        return nil
    }

    public func isRisky(_ text: String?) -> Bool { classify(text) != nil }
}
