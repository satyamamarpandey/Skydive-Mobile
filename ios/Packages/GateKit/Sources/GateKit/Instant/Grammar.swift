import Foundation
import GuideCore

/// One instant-command grammar with every phrase folded and the lookup tables built (`compileGrammar` of js/instant.js).
/// The phrases come from `instant-grammar/<lang>.json`, exported from `js/instant-grammar`.
public struct Grammar: Sendable {
    public let lang: String
    let polite: [String]
    let politeEnd: [String]
    let politeNamed: [String]
    let tasky: Set<String>
    let taskyList: [String]
    let back: Set<String>
    let home: Set<String>
    let open: [String]
    let openFinal: [String]
    let articles: Set<String>
    let appWord: Set<String>
    let goto: [String]
    let gotoNot: Set<String>
    let type: [String]
    let typeTask: [String]
    let typeFinal: [String]
    let nospace: Bool
    let press: [String]
    let pressFinal: [String]
    let again: Set<String>
    let more: Set<String>
    let clear: Set<String>
    let keys: [String: String]
    /// Folded scroll phrase to its tag (`V`, `PV`, `U`, `D`, `UV`, `DV`, `LITTLE`, `LOT`, `MORE`, `PAGE`, `DET`, `FILL`, `N<n>`).
    let tags: [String: String]
    /// The longest scroll phrase, in words (spaced languages) and in UTF-16 units (languages written without spaces).
    let maxWords: Int
    let maxUnits: Int

    init(json g: JSONValue) {
        func strings(_ v: JSONValue?) -> [String] { (v?.arrayValue ?? []).compactMap { $0.stringValue } }
        func folded(_ l: [String]) -> [String] { l.map { MatchText.fold($0) }.filter { !$0.isEmpty } }
        func f(_ k: String) -> [String] { folded(strings(g[k])) }
        lang = g["lang"]?.stringValue ?? ""
        polite = f("polite")
        politeEnd = g["politeEnd"] != nil ? f("politeEnd") : f("polite")
        politeNamed = f("politeNamed")
        taskyList = f("tasky")
        tasky = Set(taskyList)
        back = Set(f("back")); home = Set(f("home"))
        open = f("open"); openFinal = f("openFinal")
        articles = Set(f("articles")); appWord = Set(f("appWord"))
        goto = f("goto"); gotoNot = Set(f("gotoNot"))
        type = f("type"); typeTask = f("typeTask"); typeFinal = f("typeFinal")
        nospace = g["nospace"]?.boolValue == true
        press = f("press"); pressFinal = f("pressFinal")
        again = Set(f("again")); more = Set(f("more")); clear = Set(f("clear"))
        var k: [String: String] = [:]
        for m in g["keys"]?.members ?? [] { for w in folded(strings(m.value)) { k[w] = m.key } }
        keys = k
        let sc = g["scroll"]
        var t: [String: String] = [:]
        func add(_ tag: String, _ list: [String]) { for ph in folded(list) { t[ph] = tag } }
        let verbs = strings(sc?["verbs"])
        add("V", verbs)
        add("PV", strings(sc?["pageVerbs"]).filter { !verbs.contains($0) })
        add("U", strings(sc?["up"])); add("D", strings(sc?["down"]))
        add("UV", strings(sc?["upVerbs"])); add("DV", strings(sc?["downVerbs"]))
        add("LITTLE", strings(sc?["little"])); add("LOT", strings(sc?["lot"])); add("MORE", strings(sc?["more"]))
        add("PAGE", strings(sc?["page"])); add("DET", strings(sc?["determiners"])); add("FILL", strings(sc?["fillers"]))
        for m in g["numberWords"]?.members ?? [] { for w in folded(strings(m.value)) { t[w] = "N\(m.key)" } }
        tags = t
        maxWords = max(1, t.keys.map { $0.split(separator: " ", omittingEmptySubsequences: false).count }.max() ?? 1)
        maxUnits = max(1, t.keys.map { $0.utf16.count }.max() ?? 1)
    }
}

/// The 14 shipped grammars, loaded from the generated data on first use. English is always there.
public enum Grammars {
    public static let languages = ["en", "es", "hi", "pt", "id", "ar", "fr", "bn", "ru", "ja", "zh", "de", "tr", "ur"]

    private static let lock = NSLock()
    nonisolated(unsafe) private static var cache: [String: Grammar] = [:]

    public static func get(_ lang: String) -> Grammar? {
        guard languages.contains(lang) else { return nil }
        lock.lock(); defer { lock.unlock() }
        if let g = cache[lang] { return g }
        let g = Grammar(json: GateResources.require("instant-grammar/\(lang).json"))
        cache[lang] = g
        return g
    }
}
