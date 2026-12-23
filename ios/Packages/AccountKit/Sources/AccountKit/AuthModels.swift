import Foundation

/// The two tokens of a session. Printing one says nothing (AC6): a stray `print`, a crash report or an error description cannot leak it.
public struct SessionTokens: Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    public let idToken: String
    public let refreshToken: String
    public let expiresInSec: Double
    public init(idToken: String, refreshToken: String, expiresInSec: Double) { self.idToken = idToken; self.refreshToken = refreshToken; self.expiresInSec = expiresInSec }
    public var description: String { "SessionTokens(redacted)" }
    public var debugDescription: String { description }
}

/// An answer of `signUp`, `signInWithPassword`, `signInWithIdp` or `update`. Fields not listed here are dropped at once and never stored (2.2):
/// the Google access token, the provider's ID token, the raw user info, names and photo address.
public struct IdentityResponse: Sendable, Equatable {
    public var localId: String
    public var email: String
    public var tokens: SessionTokens?
    /// Only `signInWithIdp` says it.
    public var isNewUser: Bool?
    /// 3.4 step 1: an account with this address exists and the provider is not trusted for it.
    public var needConfirmation: Bool
    /// 3.8: the account has a second factor.
    public var mfaPending: Bool
    public var providerId: String?
    public static func == (a: IdentityResponse, b: IdentityResponse) -> Bool {
        a.localId == b.localId && a.email == b.email && a.tokens?.idToken == b.tokens?.idToken && a.isNewUser == b.isNewUser && a.needConfirmation == b.needConfirmation && a.mfaPending == b.mfaPending
    }
}

/// `accounts:lookup`, reduced to what the screens and the existing-account notice need.
public struct AccountRecord: Sendable, Equatable {
    public var localId: String
    public var email: String
    public var emailVerified: Bool
    public var providerIds: [String]
    public var createdAtMs: Double?
    public var disabled: Bool
    public var hasSecondFactor: Bool
}

public struct PasswordPolicy: Sendable, Equatable {
    public var minLength: Int
    public static let floor = PasswordPolicy(minLength: 12)
}

/// Strict, small JSON reading. An object only, at most `AuthLimits.maxResponseBytes`.
struct JSONObject {
    let raw: [String: Any]
    init?(data: Data) {
        guard data.count <= AuthLimits.maxResponseBytes, let any = try? JSONSerialization.jsonObject(with: data), let d = any as? [String: Any] else { return nil }
        raw = d
    }
    init(_ d: [String: Any]) { raw = d }
    func string(_ k: String) -> String? { raw[k] as? String }
    func bool(_ k: String) -> Bool? {
        guard let n = raw[k] as? NSNumber, CFGetTypeIDIsBool(n) else { return nil }
        return n.boolValue
    }
    func double(_ k: String) -> Double? {
        if let n = raw[k] as? NSNumber, !CFGetTypeIDIsBool(n) { return n.doubleValue }
        if let s = raw[k] as? String { return Double(s) }
        return nil
    }
    func object(_ k: String) -> JSONObject? { (raw[k] as? [String: Any]).map(JSONObject.init) }
    func array(_ k: String) -> [Any]? { raw[k] as? [Any] }
    func has(_ k: String) -> Bool { raw[k] != nil }
}

/// `NSNumber` created from a JSON `true`/`false` versus a number, on Apple platforms and on Linux.
func CFGetTypeIDIsBool(_ n: NSNumber) -> Bool {
    #if canImport(Darwin)
    return CFGetTypeID(n) == CFBooleanGetTypeID()
    #else
    return String(cString: n.objCType) == "c"
    #endif
}
