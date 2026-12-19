import Foundation

/// Matches a regex fragment of risk-words.json by hand at one position and returns every end index the fragment can reach
/// (a regex engine would backtrack through them when the boundary after the match fails). No regular expression is used.
///
/// The English risk fragments that cannot be written as a finite word list because of an unbounded gap
/// (docs/NATIVE-APPS-SPEC.md 2.3 rule 6). Each is registered by its exact source text from risk-words.json; a source that is not
/// registered makes `FragmentMatchers.matcher(for:)` fail, which fails the lexicon load in every test that touches it.
///
///     sign(?:s|ing)?[\s-]*in   sign in, signs in, signing in, sign-in, sign - in, signin
///     log(?:s|ging)?[\s-]*in   log in, logs in, logging in, log-in, login
struct FragmentMatcher: Sendable {
    let stem: [Unicode.Scalar]
    let suffixes: [[Unicode.Scalar]]

    func matchEnds(_ s: [Unicode.Scalar], at: Int) -> [Int] {
        guard Self.has(s, at, stem) else { return [] }
        let afterStem = at + stem.count
        var starts = suffixes.filter { Self.has(s, afterStem, $0) }.map { afterStem + $0.count }
        starts.append(afterStem)
        var ends: [Int] = []
        let tail: [Unicode.Scalar] = ["i", "n"]
        for start in starts {
            var i = start
            while i < s.count, s[i] == "-" || JS.isSpace(s[i]) { i += 1 }
            if Self.has(s, i, tail) { ends.append(i + 2) }
        }
        return ends
    }

    private static func has(_ s: [Unicode.Scalar], _ at: Int, _ w: [Unicode.Scalar]) -> Bool {
        guard at >= 0, at + w.count <= s.count else { return false }
        for (k, u) in w.enumerated() where s[at + k] != u { return false }
        return true
    }
}

enum FragmentMatchers {
    private static func w(_ s: String) -> [Unicode.Scalar] { Array(s.unicodeScalars) }

    private static let registry: [String: FragmentMatcher] = [
        #"sign(?:s|ing)?[\s-]*in"#: FragmentMatcher(stem: w("sign"), suffixes: [w("s"), w("ing")]),
        #"log(?:s|ging)?[\s-]*in"#: FragmentMatcher(stem: w("log"), suffixes: [w("s"), w("ging")]),
    ]

    static var sources: Set<String> { Set(registry.keys) }

    static func matcher(for source: String) -> FragmentMatcher {
        guard let m = registry[source] else { preconditionFailure("risk fragment not covered by a hand matcher (add one and a test): \(source)") }
        return m
    }
}
