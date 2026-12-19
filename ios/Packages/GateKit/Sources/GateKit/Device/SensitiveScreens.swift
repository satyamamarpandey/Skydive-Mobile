import Foundation
import GuideCore

/// A screen on which the controller never acts and from which no frame goes to a model (docs/NATIVE-APPS-SPEC.md 9.4, decision N18).
public struct BlockedScreen: Equatable, Sendable {
    /// The id of the entry of `sensitive-screens-ios.json` (`passcode`, `apple-account`, `face-id`, `wallet-pay`, `trust-computer`,
    /// `permission-alert`, `settings`, `bank-payment`, `app-store-purchase`).
    public let id: String
    public let reason: String
    /// The text on the screen that matched (a folded form), for the log. Never sent anywhere.
    public let matched: String
}

/// The hand-kept list of blocked iPhone screens (`shared/data/sensitive-screens-ios.json`) and of app names that cannot be declared or
/// are sensitive. Matching is on the OCR text of the whole frame, folded like every risk word (`MatchText.matchForms`): a phrase counts
/// only between non-letters, and phrases written without spaces (Chinese, Japanese, Korean) match anywhere. Every language is active at
/// once. A wrong or short phrase can only add a block.
public final class SensitiveScreens: Sendable {
    struct Entry: Sendable {
        let id: String
        let reason: String
        /// A rule is a list of groups; it matches when every group has one phrase on the screen.
        let rules: [[PhraseIndex]]
        let phraseCount: Int
    }

    let entries: [Entry]
    private let protectedNames: PhraseIndex
    private let sensitiveNames: PhraseIndex
    public let screenIds: [String]
    public let phraseCount: Int

    static func isUnspaced(_ s: String) -> Bool {
        s.unicodeScalars.contains { JS.han.contains($0.value) || JS.hiragana.contains($0.value) || JS.katakana.contains($0.value) || JS.hangul.contains($0.value) }
    }

    static func index(_ phrases: [String]) -> PhraseIndex {
        var bounded: [Phrase] = [], loose: [Phrase] = []
        for raw in phrases {
            let folded = MatchText.fold(raw)
            guard !folded.isEmpty, let p = Phrase(folded) else { continue }
            if isUnspaced(folded) { loose.append(p) } else { bounded.append(p) }
        }
        return PhraseIndex(bounded: bounded, loose: loose)
    }

    init(json: JSONValue) {
        var es: [Entry] = []
        var total = 0
        for s in json["screens"]?.arrayValue ?? [] {
            var rules: [[PhraseIndex]] = []
            var count = 0
            for rule in s["rules"]?.arrayValue ?? [] {
                var groups: [PhraseIndex] = []
                for g in rule.arrayValue ?? [] {
                    let phrases = (g.arrayValue ?? []).compactMap { $0.stringValue }
                    count += phrases.count
                    groups.append(Self.index(phrases))
                }
                rules.append(groups)
            }
            es.append(Entry(id: s["id"]?.stringValue ?? "", reason: s["reason"]?.stringValue ?? "", rules: rules, phraseCount: count))
            total += count
        }
        entries = es
        screenIds = es.map(\.id)
        phraseCount = total
        protectedNames = Self.index((json["protectedAppNames"]?.arrayValue ?? []).compactMap { $0.stringValue })
        sensitiveNames = Self.index((json["sensitiveAppNames"]?.arrayValue ?? []).compactMap { $0.stringValue })
    }

    /// The list of this build, loaded once.
    public static let shared = SensitiveScreens(json: GateResources.require("sensitive-screens-ios.json"))

    /// The blocked screen that this frame's OCR text shows, or nil. `lines` are the text boxes of the frame (rows of the OCR table).
    public func blocked(ocrText lines: [String]) -> BlockedScreen? {
        let text = lines.joined(separator: " ")
        if JS.trim(text).isEmpty { return nil }
        let forms = MatchText.matchForms(text).filter { !$0.isEmpty }.map { Array($0.unicodeScalars) }
        for e in entries {
            for rule in e.rules where !rule.isEmpty {
                var first: String?
                var all = true
                for g in rule {
                    guard let hit = forms.lazy.compactMap({ g.firstMatch($0) }).first else { all = false; break }
                    if first == nil { first = hit }
                }
                if all { return BlockedScreen(id: e.id, reason: e.reason, matched: first ?? "") }
            }
        }
        return nil
    }

    /// An app name that cannot be declared (Settings, Wallet, the App Store, Updraft itself ...).
    public func isProtectedAppName(_ name: String) -> Bool { matches(protectedNames, name) }

    /// An app name that is a bank, a payment app, a password manager or an authenticator.
    public func isSensitiveAppName(_ name: String) -> Bool { matches(sensitiveNames, name) }

    private func matches(_ idx: PhraseIndex, _ name: String) -> Bool {
        MatchText.matchForms(name).contains { !$0.isEmpty && idx.matches(Array($0.unicodeScalars)) }
    }
}
