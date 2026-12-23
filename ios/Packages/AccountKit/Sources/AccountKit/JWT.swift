import Foundation

public enum TokenProblem: Error, Equatable, Sendable {
    case malformed          // not three dot-separated base64url parts, bad JSON, over 8 KiB
    case algorithm          // alg is not RS256 (none is refused)
    case issuer, audience, subject, expired, issuedInFuture, nonce, authorizedParty, missingEmailVerified
}

/// A JWT split and decoded, nothing more. No signature is checked here or anywhere on the phone, deliberately (4.3): Identity Toolkit verifies the
/// Google and Apple tokens when it accepts them, and a Firebase ID token is only ever sent back to Google. These checks bind a response to
/// *our* request (nonce, audience) and catch configuration mistakes; by AC1 a forged token that passed would change a label on a screen and nothing else.
public struct ParsedJWT: @unchecked Sendable {
    public let header: [String: Any]
    public let claims: [String: Any]
    public func string(_ k: String) -> String? { claims[k] as? String }
    public func number(_ k: String) -> Double? {
        guard let n = claims[k] as? NSNumber, !CFGetTypeIDIsBool(n) else { return nil }
        return n.doubleValue
    }
    public var audiences: [String] {
        if let s = claims["aud"] as? String { return [s] }
        return (claims["aud"] as? [Any])?.compactMap { $0 as? String } ?? []
    }
}

public enum JWT {
    public static func parse(_ token: String) -> ParsedJWT? {
        guard token.utf8.count <= AuthLimits.maxJWTBytes else { return nil }
        let parts = token.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3, !parts[0].isEmpty, !parts[1].isEmpty,
              let h = Base64URL.decode(String(parts[0])), let p = Base64URL.decode(String(parts[1])), Base64URL.decode(String(parts[2])) != nil,
              let hj = (try? JSONSerialization.jsonObject(with: Data(h))) as? [String: Any], let pj = (try? JSONSerialization.jsonObject(with: Data(p))) as? [String: Any] else { return nil }
        return ParsedJWT(header: hj, claims: pj)
    }
}

/// The table of ACCOUNTS-SPEC 4.3, one function per row. `nowSec` is the injected clock.
public enum TokenValidator {
    static func common(_ t: String, nowSec: Double) throws -> ParsedJWT {
        guard let j = JWT.parse(t) else { throw TokenProblem.malformed }
        guard (j.header["alg"] as? String) == "RS256" else { throw TokenProblem.algorithm }
        guard let exp = j.number("exp"), exp > nowSec - AuthLimits.clockSkewSeconds else { throw TokenProblem.expired }
        if let iat = j.number("iat"), iat > nowSec + AuthLimits.clockSkewSeconds { throw TokenProblem.issuedInFuture }
        return j
    }

    /// The Firebase ID token the service issued for this project. `expectedLocalId` is the `localId` of the same response.
    @discardableResult
    public static func firebase(_ token: String, projectId: String, expectedLocalId: String, nowSec: Double) throws -> ParsedJWT {
        let j = try common(token, nowSec: nowSec)
        guard j.string("iss") == "https://securetoken.google.com/\(projectId)" else { throw TokenProblem.issuer }
        guard j.audiences == [projectId] else { throw TokenProblem.audience }
        guard let sub = j.string("sub"), !sub.isEmpty, sub.utf8.count <= 128, constantTimeEquals(sub, expectedLocalId) else { throw TokenProblem.subject }
        if let at = j.number("auth_time"), at > nowSec + AuthLimits.clockSkewSeconds { throw TokenProblem.issuedInFuture }
        return j
    }

    /// The Google ID token of the iOS code exchange (4.3): `aud` is this app's own iOS client id, `azp` (if present) too, and `nonce` is ours.
    @discardableResult
    public static func googleIOS(_ token: String, clientId: String, nonce: String, nowSec: Double) throws -> ParsedJWT {
        let j = try common(token, nowSec: nowSec)
        guard let iss = j.string("iss"), iss == "https://accounts.google.com" || iss == "accounts.google.com" else { throw TokenProblem.issuer }
        guard j.audiences == [clientId] else { throw TokenProblem.audience }
        if let azp = j.claims["azp"] { guard let s = azp as? String, constantTimeEquals(s, clientId) else { throw TokenProblem.authorizedParty } }
        guard let n = j.string("nonce"), constantTimeEquals(n, nonce) else { throw TokenProblem.nonce }
        guard j.claims["email_verified"] != nil else { throw TokenProblem.missingEmailVerified }
        return j
    }

    /// The Apple identity token (4.3): `aud` is this app's bundle id and `nonce` is the lower-case hex SHA-256 of the raw nonce.
    @discardableResult
    public static func apple(_ token: String, bundleId: String, rawNonce: String, nowSec: Double) throws -> ParsedJWT {
        let j = try common(token, nowSec: nowSec)
        guard j.string("iss") == "https://appleid.apple.com" else { throw TokenProblem.issuer }
        guard j.audiences == [bundleId] else { throw TokenProblem.audience }
        guard let n = j.string("nonce"), constantTimeEquals(n, SHA256.hex(SHA256.hash(rawNonce))) else { throw TokenProblem.nonce }
        return j
    }
}
