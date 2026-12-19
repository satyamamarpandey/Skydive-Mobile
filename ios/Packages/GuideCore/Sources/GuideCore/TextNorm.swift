import Foundation

/// Text normalisation for what is shown or sent (ported from js/textnorm.js; the match forms `fold`, `skeleton` and the
/// rest belong to GateKit, phase I10).
public enum TextNorm {
    /// NFKC, line breaks and tabs to spaces, no format or control characters, single spaces, trimmed.
    public static func displayText(_ s: String?) -> String {
        let normalized = (s ?? "").precomposedStringWithCompatibilityMapping
        var out: [Unicode.Scalar] = []
        var pendingSpace = false
        var started = false
        // [\r\n\t]+ -> " ", then the Cf and Cc classes removed, then \s+ -> " ", then trim: one pass is equivalent because
        // every character of the first and third steps is a separator and the second step only deletes.
        for u in normalized.unicodeScalars {
            if u == "\r" || u == "\n" || u == "\t" { pendingSpace = true; continue }
            if UnicodeClasses.Cf.contains(u) || UnicodeClasses.Cc.contains(u) { continue }
            if isJSSpace(u) { pendingSpace = true; continue }
            if pendingSpace && started { out.append(" ") }
            pendingSpace = false
            started = true
            out.append(u)
        }
        return scalarString(out)
    }

    private static let hiddenNames: [UInt32: String] = [
        0x202A: "LRE", 0x202B: "RLE", 0x202C: "PDF", 0x202D: "LRO", 0x202E: "RLO",
        0x2066: "LRI", 0x2067: "RLI", 0x2068: "FSI", 0x2069: "PDI", 0x200E: "LRM", 0x200F: "RLM", 0x061C: "ALM",
        0x200B: "ZWSP", 0x200C: "ZWNJ", 0x200D: "ZWJ", 0x2060: "WJ", 0xFEFF: "BOM", 0x00AD: "SHY", 0x2028: "LS", 0x2029: "PS",
    ]

    /// Everything that takes no visible space (see js/textnorm.js `HIDDEN_RX`).
    private static func isHidden(_ u: Unicode.Scalar) -> Bool {
        let v = u.value
        if UnicodeClasses.Cf.contains(v) || UnicodeClasses.Co.contains(v) || UnicodeClasses.Zl.contains(v) || UnicodeClasses.Zp.contains(v) { return true }
        if v <= 0x08 || (v >= 0x0B && v <= 0x1F) || (v >= 0x7F && v <= 0x9F) { return true }
        if (v >= 0xFE00 && v <= 0xFE0D) || (v >= 0xE0100 && v <= 0xE01EF) { return true }
        return v == 0x115F || v == 0x1160 || v == 0x3164 || v == 0xFFA0 || v == 0x2800
    }

    private static func joinsBefore(_ u: Unicode.Scalar) -> Bool {
        let v = u.value
        return UnicodeClasses.L.contains(v) || UnicodeClasses.M.contains(v) || UnicodeClasses.pictographic.contains(v) || v == 0xFE0F || (v >= 0x1F3FB && v <= 0x1F3FF)
    }

    private static func joinsAfter(_ u: Unicode.Scalar) -> Bool {
        let v = u.value
        return UnicodeClasses.L.contains(v) || UnicodeClasses.M.contains(v) || UnicodeClasses.pictographic.contains(v)
    }

    /// Characters that cannot be seen, written as visible `⟦RLO⟧`-style markers. A zero-width joiner or non-joiner
    /// between two letters or emoji is ordinary spelling and is left alone.
    public static func showBidi(_ s: String?) -> String {
        let sc = Array((s ?? "").unicodeScalars)
        var out = String.UnicodeScalarView()
        for (k, u) in sc.enumerated() {
            guard isHidden(u) else { out.append(u); continue }
            if u.value == 0x200C || u.value == 0x200D {
                if k > 0, k + 1 < sc.count, joinsBefore(sc[k - 1]), joinsAfter(sc[k + 1]) { out.append(u); continue }
            }
            let marker: String
            if u.value >= 0xE0020 && u.value <= 0xE007E {
                marker = "⟦TAG \(Character(Unicode.Scalar(u.value - 0xE0000)!))⟧"
            } else if let name = hiddenNames[u.value] {
                marker = "⟦\(name)⟧"
            } else {
                var hex = String(u.value, radix: 16, uppercase: true)
                while hex.count < 4 { hex = "0" + hex }
                marker = "⟦U+\(hex)⟧"
            }
            out.append(contentsOf: marker.unicodeScalars)
        }
        return String(out)
    }
}
