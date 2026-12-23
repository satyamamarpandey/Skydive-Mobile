import Foundation

public enum EmailProblem: Equatable, Sendable { case empty, tooLong, shape, controlCharacter }
public enum PasswordProblem: Equatable, Sendable {
    case tooShort(minimum: Int), tooLong, sameAsEmail, containsName, common
}

/// The local checks of 3.1 and 3.10: they run before anything is sent, in every client the same way (T-RULES). They give the person a reason; the
/// service has the last word. The typed bytes are the bytes sent: nothing is trimmed from a password and no Unicode normalisation is applied.
public enum AccountRules {
    public static let minPasswordLength = 12
    public static let maxPasswordLength = 128
    public static let maxEmailBytes = 254

    /// One "@", at most 254 bytes, no control character or space, something before and a dotted domain after it.
    public static func checkEmail(_ raw: String) -> EmailProblem? {
        let s = raw.trimmingCharacters(in: .whitespaces)
        if s.isEmpty { return .empty }
        if s.utf8.count > maxEmailBytes { return .tooLong }
        for u in s.unicodeScalars where u.value < 0x20 || u.value == 0x7F || (0x80...0x9F).contains(u.value) || u.properties.isWhitespace { return .controlCharacter }
        let parts = s.split(separator: "@", omittingEmptySubsequences: false)
        guard parts.count == 2, !parts[0].isEmpty, !parts[1].isEmpty, parts[1].contains("."), !parts[1].hasPrefix("."), !parts[1].hasSuffix(".") else { return .shape }
        return nil
    }

    /// The address as it is sent: surrounding spaces removed (a keyboard adds them), nothing else changed.
    public static func normalizedEmail(_ raw: String) -> String { raw.trimmingCharacters(in: .whitespaces) }

    /// `policyMinimum` is what the service said it requires; it can raise the floor of 12, never lower it.
    public static func checkPassword(_ password: String, email: String?, policyMinimum: Int? = nil, common: Set<String>? = nil) -> PasswordProblem? {
        let minimum = max(minPasswordLength, policyMinimum ?? 0)
        let n = password.unicodeScalars.count
        if n < minimum { return .tooShort(minimum: minimum) }
        if n > maxPasswordLength { return .tooLong }
        let folded = password.lowercased()
        if let email {
            let e = normalizedEmail(email).lowercased()
            let local = e.split(separator: "@", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? e
            if !e.isEmpty, folded == e { return .sameAsEmail }
            if !local.isEmpty, folded == local { return .sameAsEmail }
        }
        if folded == "updraft" { return .containsName }
        if (common ?? CommonPasswords.shared).contains(folded) { return .common }
        return nil
    }
}

/// `shared/data/common-passwords.json`: 200 widely seen passwords of 12 or more characters, lower case. Copied into Resources by
/// `scripts/native/ios-sync-resources.mjs`; no network.
public enum CommonPasswords {
    public static let shared: Set<String> = load()

    static func load() -> Set<String> {
        guard let url = Bundle.module.url(forResource: "common-passwords", withExtension: "json", subdirectory: "Resources"),
              let data = try? Data(contentsOf: url), let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let list = obj["passwords"] as? [String] else { return [] }
        return Set(list.map { $0.lowercased() })
    }
}
