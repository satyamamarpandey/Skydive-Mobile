import Foundation
import GuideCore

public struct PracticeApp: Equatable, Sendable { public let id: String; public let name: String; public let icon: String; public let color: String }

/// One entry of the screenshot ("Guide") catalog of well-known real apps (`REAL_CATALOG` in js/apps.js).
public struct CatalogApp: Equatable, Sendable { public let id: String; public let name: String; public let category: String; public let sensitive: Bool }

/// The six practice apps of the PWA, built from `practice-apps.json`. Used by the parity tests; a phone uses `DeclaredRegistry`
/// instead (spec 2.4). Behaviour is `js/apps.js`.
public final class PracticeRegistry: AppRegistry, @unchecked Sendable {
    public let apps: [PracticeApp]
    public var ids: [String] { apps.map(\.id) }
    public let localNames: [String: [String]]
    public let appCaps: [String: [Cap]]
    public let defaultOn: [String: [Cap]]
    public let realCatalog: [CatalogApp]
    public let sensitiveNote: String
    private let foldedLocal: [String: [String]]

    init(root: JSONValue) {
        func str(_ v: JSONValue?) -> String { v?.stringValue ?? "" }
        apps = (root["practiceApps"]?.arrayValue ?? []).map { PracticeApp(id: str($0["id"]), name: str($0["name"]), icon: str($0["icon"]), color: str($0["color"])) }
        func strings(_ v: JSONValue?) -> [String] { (v?.arrayValue ?? []).compactMap { $0.stringValue } }
        var ln: [String: [String]] = [:]
        for m in root["localAppNames"]?.members ?? [] { ln[m.key] = strings(m.value) }
        localNames = ln
        foldedLocal = ln.mapValues { $0.map { MatchText.fold($0) } }
        func caps(_ v: JSONValue?) -> [String: [Cap]] {
            var out: [String: [Cap]] = [:]
            for m in v?.members ?? [] { out[m.key] = strings(m.value).map { c in Cap.of(c) ?? { preconditionFailure("practice-apps.json names an unknown capability: \(c)") }() } }
            return out
        }
        appCaps = caps(root["appCaps"])
        defaultOn = caps(root["defaultOn"])
        realCatalog = (root["realCatalog"]?.arrayValue ?? []).map { CatalogApp(id: str($0["id"]), name: str($0["name"]), category: str($0["category"]), sensitive: $0["sensitive"]?.boolValue == true) }
        sensitiveNote = str(root["sensitiveNote"])
        precondition(Set(apps.map(\.id)) == Set(appCaps.keys) && Set(appCaps.keys) == Set(defaultOn.keys), "practice-apps.json: app tables disagree")
    }

    /// The registry of this build's `practice-apps.json`.
    public static let shared = PracticeRegistry(root: GateResources.require("practice-apps.json"))

    /// `appName`: the name of an app, "Home screen" for the launcher, or the id itself.
    public func appName(_ id: String?) -> String {
        if let a = apps.first(where: { $0.id == id }) { return a.name }
        return id == homeApp ? "Home screen" : (id ?? "")
    }

    public func label(_ app: String) -> String { appName(app) }
    public func offers(_ app: String, _ cap: Cap) -> Bool { appCaps[app]?.contains(cap) == true }
    public func category(_ app: String) -> AppCategory { .normal }

    public func resolveApp(_ name: String) -> AppRef? {
        guard let id = resolveId(name) else { return nil }
        return id == homeApp ? .home : .app(id)
    }

    /// `resolveApp` of js/apps.js: an app id, `"home"`, or nil. A loose name ("messages", "Settings app", "dir", "Mensajes").
    public func resolveId(_ name: String?) -> String? {
        let lowered = JS.lowercase(name ?? "")
        let n = JS.trim(Self.removeFirstWordApp(lowered))
        if n == "home" || n == "home screen" { return homeApp }
        let byName = apps.first(where: { JS.same(JS.lowercase($0.name), n) || $0.id == n })
            ?? apps.first(where: { JS.lowercase($0.name).hasPrefixScalars(n) && n.utf16.count >= 3 })
            ?? apps.first(where: { !n.isEmpty && n.containsScalars(JS.lowercase($0.name)) })
        if let byName { return byName.id }
        // The aliases, in the order of the PWA (apps[0] directory, apps[1] messages, apps[4] shop).
        if ["contact", "people", "phonebook", "phone book"].contains(where: { n.containsScalars($0) }) { return apps[0].id }
        if ["sms", "chat", "text"].contains(where: { n.containsScalars($0) }) { return apps[1].id }
        if ["store", "cart", "buy"].contains(where: { n.containsScalars($0) }) { return apps[4].id }
        return localApp(name)?.id
    }

    /// A name in any shipped language: the whole name, or the front of a longer one ("mensajes app").
    private func localApp(_ name: String?) -> PracticeApp? {
        let f = JS.trim(Self.removeAppWords(MatchText.fold(name)))
        if f.isEmpty { return nil }
        for a in apps where (foldedLocal[a.id] ?? []).contains(where: { JS.same($0, f) }) { return a }
        for a in apps where f.utf16.count >= 3 && (foldedLocal[a.id] ?? []).contains(where: { $0.hasPrefixScalars(f) || f.hasPrefixScalars($0) }) { return a }
        return nil
    }

    // JavaScript's \\b: a boundary between an ASCII word character and anything else (also the ends of the string).
    private static func isWord(_ u: Unicode.Scalar) -> Bool { isASCIIWord(u) }

    private static func boundary(_ s: [Unicode.Scalar], _ i: Int) -> Bool {
        let before = i > 0 && isWord(s[i - 1])
        let after = i < s.count && isWord(s[i])
        return before != after
    }

    /// `s.replace(/\\bapp\\b/, '')`: the first whole word "app" only.
    static func removeFirstWordApp(_ str: String) -> String {
        let s = Array(str.unicodeScalars)
        let app: [Unicode.Scalar] = ["a", "p", "p"]
        var from = 0
        while from + 3 <= s.count {
            if Array(s[from..<from + 3]) == app, boundary(s, from), boundary(s, from + 3) { return JS.string(Array(s[0..<from]) + Array(s[(from + 3)...])) }
            from += 1
        }
        return str
    }

    // The words for "app" of the shipped languages, in the order of js/apps.js (the first that fits at a position wins).
    private static let appWords: [[Unicode.Scalar]] = ["app", "aplicacion", "aplicativo", "aplikasi", "application", "appli", "ऐप", "تطبيق", "অ্যাপ", "приложение", "アプリ",
                                                      "应用程序", "应用", "anwendung", "uygulaması", "uygulamasını", "uygulama", "ایپ"].map { Array($0.unicodeScalars) }

    /// `s.replace(/\\b(?:app|aplicacion|...)\\b/gu, '')`. JavaScript's \\b looks at ASCII word characters only, so a word written in
    /// another script is removed only where it touches an ASCII letter or digit.
    static func removeAppWords(_ str: String) -> String {
        let s = Array(str.unicodeScalars)
        var out: [Unicode.Scalar] = []
        var i = 0
        while i < s.count {
            if let w = appWords.first(where: { w in i + w.count <= s.count && Array(s[i..<i + w.count]) == w && boundary(s, i) && boundary(s, i + w.count) }) { i += w.count } else { out.append(s[i]); i += 1 }
        }
        return JS.string(out)
    }

    /// `slug`: a short id from a display name: ASCII lower case, digits and single hyphens, at most 40 characters.
    public static func slug(_ name: String?) -> String {
        let nfkd = (name ?? "").decomposedStringWithCompatibilityMapping
        var lower: [Unicode.Scalar] = []
        for u in JS.lowercase(String(String.UnicodeScalarView(nfkd.unicodeScalars.filter { !($0.value >= 0x300 && $0.value <= 0x36F) }))).unicodeScalars { lower.append(u) }
        var runs: [Unicode.Scalar] = []
        var inRun = false
        for u in lower {
            if (u.value >= 0x61 && u.value <= 0x7A) || (u.value >= 0x30 && u.value <= 0x39) { runs.append(u); inRun = false } else if !inRun { runs.append("-"); inRun = true }
        }
        var a = 0, b = runs.count
        while a < b, runs[a] == "-" { a += 1 }
        while b > a, runs[b - 1] == "-" { b -= 1 }
        var cut = Array(runs[a..<b].prefix(40))
        while let l = cut.last, l == "-" { cut.removeLast() }
        return cut.isEmpty ? "app" : JS.string(cut)
    }
}

func isASCIIWord(_ u: Unicode.Scalar) -> Bool { (u.value >= 0x61 && u.value <= 0x7A) || (u.value >= 0x41 && u.value <= 0x5A) || (u.value >= 0x30 && u.value <= 0x39) || u == "_" }

extension String {
    /// Scalar-exact prefix test (`startsWith`), without the canonical equivalence of Swift's `hasPrefix`.
    func hasPrefixScalars(_ p: String) -> Bool { unicodeScalars.starts(with: p.unicodeScalars) }
    /// Scalar-exact substring test (`includes`).
    func containsScalars(_ p: String) -> Bool {
        let h = Array(unicodeScalars), n = Array(p.unicodeScalars)
        if n.isEmpty { return true }
        if h.count < n.count { return false }
        for i in 0...(h.count - n.count) where h[i] == n[0] && Array(h[i..<i + n.count]) == n { return true }
        return false
    }
}
