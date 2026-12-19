import Foundation

// Translations (ported from js/i18n.js). English is the reference catalog. Another catalog is untrusted data: it is
// validated key by key, merged over English, and only ever rendered as plain `Text`. A catalog can change words and
// nothing else.

public enum CatalogValue: Equatable, Sendable {
    case text(String)
    /// Plural forms by CLDR category (`one`, `other` ...). `other` is always present.
    case plural([String: String])
}

public enum I18n {
    public static let supported = ["en", "es", "hi", "pt-BR", "id", "ar", "fr", "bn", "ru", "ja", "zh-Hans", "de", "tr", "ur"]
    public static let rtl: Set<String> = ["ar", "he", "fa", "ur"]
    static let pluralForms: Set<String> = ["zero", "one", "two", "few", "many", "other"]
    static let maxLen = 600

    /// A right-to-left language (by the part of the tag before the first hyphen; case matters, as in the PWA).
    public static func isRtl(_ tag: String) -> Bool {
        rtl.contains(String(tag.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""))
    }

    /// The setting if supported; else the device languages by exact tag, then by language subtag; else `en`.
    public static func pickLocale(_ setting: String?, _ navLanguages: [String] = []) -> String {
        if let setting, supported.contains(where: { exactlyEqual($0, setting) }) { return setting }
        for l in navLanguages {
            let low = l.lowercased()
            if let hit = supported.first(where: { exactlyEqual($0.lowercased(), low) }) { return hit }
            let base = String(low.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).first ?? "")
            if let sub = supported.first(where: { exactlyEqual($0.lowercased(), base) })
                ?? supported.first(where: { exactlyEqual(String($0.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).first ?? "").lowercased(), base) }) {
                return sub
            }
        }
        return "en"
    }

    // MARK: placeholders

    /// The sorted, comma-joined names of the `{name}` placeholders of a string (`\{(\w+)\}` with ASCII `\w`).
    static func params(_ s: String) -> String {
        var names: [String] = []
        let u = Array(s.unicodeScalars)
        var i = 0
        while i < u.count {
            if u[i] == "{" {
                var j = i + 1
                while j < u.count, isASCIILetter(u[j]) || isASCIIDigit(u[j]) || u[j] == "_" { j += 1 }
                if j > i + 1, j < u.count, u[j] == "}" {
                    names.append(scalarString(u[(i + 1)..<j]))
                    i = j + 1
                    continue
                }
            }
            i += 1
        }
        return names.sorted { Array($0.utf16).lexicographicallyPrecedes(Array($1.utf16)) }.joined(separator: ",")
    }

    private static func isBadChar(_ u: Unicode.Scalar) -> Bool {
        let v = u.value
        return v <= 0x1F || (v >= 0x7F && v <= 0x9F) || (v >= 0x202A && v <= 0x202E) || (v >= 0x2066 && v <= 0x2069)
    }

    /// Direction marks are ordinary in right-to-left text; every other character that cannot be seen has no place in a translation.
    private static func hasHidden(_ s: String) -> Bool {
        var x = String.UnicodeScalarView()
        for u in s.unicodeScalars where !(u.value == 0x200E || u.value == 0x200F || u.value == 0x061C) { x.append(u) }
        return !exactlyEqual(TextNorm.showBidi(String(x)), String(x))
    }

    private static func okString(_ v: JSONValue?, _ expect: String) -> Bool {
        guard case .string(let s)? = v else { return false }
        return !s.isEmpty && s.utf16.count <= maxLen && !s.unicodeScalars.contains(where: isBadChar) && !hasHidden(s) && params(s) == expect
    }

    /// Only keys that exist in English, with the same shape and placeholders. Anything else is dropped (in order).
    public static func validateCatalog(_ obj: JSONValue, against en: [String: CatalogValue]) -> (catalog: [String: CatalogValue], dropped: [String]) {
        var catalog: [String: CatalogValue] = [:]
        var dropped: [String] = []
        guard case .object(let members) = obj else { return ([:], ["(not an object)"]) }
        for m in members {
            let key = m.key
            if key == "_meta" { continue }
            guard let ref = en[key] else { dropped.append(key); continue }
            switch ref {
            case .text(let r):
                if okString(m.value, params(r)) { catalog[key] = .text(m.value.stringValue!) } else { dropped.append(key) }
            case .plural(let forms):
                let want = params(forms["other"] ?? "")
                if case .object(let fm) = m.value, fm.contains(where: { $0.key == "other" }),
                   fm.allSatisfy({ pluralForms.contains($0.key) && okString($0.value, want) }) {
                    var d: [String: String] = [:]
                    for f in fm { d[f.key] = f.value.stringValue! }
                    catalog[key] = .plural(d)
                } else { dropped.append(key) }
            }
        }
        return (catalog, dropped)
    }

    /// A catalog file as `CatalogValue`s, unvalidated (the English reference, which ships with the app).
    public static func parseReference(_ json: JSONValue) -> [String: CatalogValue] {
        var out: [String: CatalogValue] = [:]
        for m in json.members ?? [] {
            if m.key == "_meta" { continue }
            switch m.value {
            case .string(let s): out[m.key] = .text(s)
            case .object(let forms):
                var d: [String: String] = [:]
                for f in forms { if case .string(let s) = f.value { d[f.key] = s } }
                if d["other"] != nil { out[m.key] = .plural(d) }
            default: break
            }
        }
        return out
    }

    /// The reference catalog (English), from the bundle.
    public static let english: [String: CatalogValue] = {
        guard let j = try? Resources.json("locales/en.json") else { preconditionFailure("locales/en.json is missing from the GuideCore bundle") }
        return parseReference(j)
    }()

    /// Loads and validates `locales/<tag>.json` from the bundle. Never throws: any failure leaves English.
    public static func loadLocale(_ tag: String) -> Localizer {
        guard tag != "en", supported.contains(tag), let raw = try? Resources.json("locales/\(tag).json") else { return Localizer(tag: "en", catalog: [:], dropped: []) }
        let r = validateCatalog(raw, against: english)
        return Localizer(tag: tag, catalog: r.catalog, dropped: r.dropped)
    }
}

/// `t()` over a validated catalog merged over English.
public struct Localizer: Sendable {
    public let tag: String
    public let catalog: [String: CatalogValue]
    public let dropped: [String]
    /// What shows when `catalog` has no entry: English for the PWA catalogs, the native English (with the iOS keys) for `Localizer.native`.
    public let fallback: [String: CatalogValue]

    public init(tag: String, catalog: [String: CatalogValue], dropped: [String] = []) {
        self.tag = tag; self.catalog = catalog; self.dropped = dropped; self.fallback = I18n.english
    }

    public init(tag: String, catalog: [String: CatalogValue], dropped: [String], fallback: [String: CatalogValue]) {
        self.tag = tag; self.catalog = catalog; self.dropped = dropped; self.fallback = fallback
    }

    public static let english = Localizer(tag: "en", catalog: [:])

    private func entry(_ key: String) -> CatalogValue? { catalog[key] ?? fallback[key] }

    /// The text for a key; an unknown key gives the key itself. `{name}` placeholders are filled from `params`;
    /// `params["count"]` picks the plural form.
    public func t(_ key: String, _ params: [String: String] = [:]) -> String {
        guard let e = entry(key) else { return key }
        var template: String
        switch e {
        case .text(let s): template = s
        case .plural(let forms):
            let n = params["count"].flatMap { Double($0) } ?? 0
            let cat = PluralRules.category(language: tag, n: n.isFinite ? n : 0)
            template = forms[cat] ?? forms["other"] ?? ""
        }
        var out = String.UnicodeScalarView()
        let u = Array(template.unicodeScalars)
        var i = 0
        while i < u.count {
            if u[i] == "{" {
                var j = i + 1
                while j < u.count, isASCIILetter(u[j]) || isASCIIDigit(u[j]) || u[j] == "_" { j += 1 }
                if j > i + 1, j < u.count, u[j] == "}" {
                    let name = scalarString(u[(i + 1)..<j])
                    if let v = params[name] { out.append(contentsOf: v.unicodeScalars) } else { out.append(contentsOf: u[i...j]) }
                    i = j + 1
                    continue
                }
            }
            out.append(u[i])
            i += 1
        }
        return String(out)
    }
}

/// CLDR plural categories for the 14 app languages (what `Intl.PluralRules` answers for them), for whole numbers.
public enum PluralRules {
    public static func category(language tag: String, n: Double) -> String {
        let lang = String(tag.split(separator: "-").first ?? "en")
        guard n == n.rounded(), abs(n) < 1e15 else { return "other" } // fractions: "other" in all 14 (CLDR: en "other", ru "other", ar "other" ...)
        let i = Int64(abs(n))
        switch lang {
        case "ja", "zh", "id": return "other"
        case "en", "de", "ur": return i == 1 ? "one" : "other"
        case "tr": return i == 1 ? "one" : "other"
        case "es": return i == 1 ? "one" : (i != 0 && i % 1_000_000 == 0 ? "many" : "other")
        case "pt", "fr": return i <= 1 ? "one" : (i != 0 && i % 1_000_000 == 0 ? "many" : "other")
        case "hi", "bn": return i <= 1 ? "one" : "other"
        case "ar":
            if i == 0 { return "zero" }
            if i == 1 { return "one" }
            if i == 2 { return "two" }
            let m = i % 100
            if m >= 3 && m <= 10 { return "few" }
            if m >= 11 { return "many" }
            return "other"
        case "ru":
            let m10 = i % 10, m100 = i % 100
            if m10 == 1 && m100 != 11 { return "one" }
            if (2...4).contains(m10) && !(12...14).contains(m100) { return "few" }
            return "many"
        default: return i == 1 ? "one" : "other"
        }
    }
}
