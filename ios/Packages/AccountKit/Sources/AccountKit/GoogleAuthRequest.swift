import Foundation

/// Where random bytes come from (SecRandomCopyBytes on the phone, a fixed sequence in tests).
public protocol RandomSource: Sendable {
    func bytes(_ count: Int) -> [UInt8]
}

/// PKCE, RFC 7636 with S256 only: the verifier is 32 random bytes in base64url and the challenge is base64url(SHA-256(verifier)) (11.1).
public enum PKCE {
    public static func newVerifier(random: RandomSource) -> String { Base64URL.encode(random.bytes(32)) }
    public static func challenge(forVerifier verifier: String) -> String { Base64URL.encode(SHA256.hash(verifier)) }
}

/// The form body of the authorization-code exchange (11.2 step 5): `client_id`, `code`, `code_verifier`, `grant_type`, `redirect_uri`. No secret.
public struct GoogleTokenRequest: Equatable, Sendable {
    public let fields: [String: String]
    public init(clientId: String, code: String, verifier: String, redirectURI: String) {
        fields = ["client_id": clientId, "code": code, "code_verifier": verifier, "grant_type": "authorization_code", "redirect_uri": redirectURI]
    }
}

/// One Google sign-in in flight on iOS (11.2): the state, the nonce and the PKCE verifier of this app instance, valid for 10 minutes, used once (AC7).
/// It builds the authorization URL for `ASWebAuthenticationSession`, validates what comes back, and builds the token request. It makes no request
/// itself. The values live in memory only (4.1) and are not printed.
public struct GoogleAuthRequest: Sendable, CustomStringConvertible {
    public static let issuer = "https://accounts.google.com"
    public static let maxCodeBytes = 2048

    public let clientId: String
    public let state: String
    public let nonce: String
    public let verifier: String
    public let startedAtMs: Double
    public var description: String { "GoogleAuthRequest(redacted)" }

    public init(clientId: String, state: String, nonce: String, verifier: String, startedAtMs: Double) {
        self.clientId = clientId; self.state = state; self.nonce = nonce; self.verifier = verifier; self.startedAtMs = startedAtMs
    }

    /// nil when the build has no Google client.
    public static func make(config: AccountConfig, random: RandomSource, nowMs: Double) -> GoogleAuthRequest? {
        guard let id = config.googleClientId else { return nil }
        return GoogleAuthRequest(clientId: id, state: Base64URL.encode(random.bytes(32)), nonce: Base64URL.encode(random.bytes(32)), verifier: PKCE.newVerifier(random: random), startedAtMs: nowMs)
    }

    public var challenge: String { PKCE.challenge(forVerifier: verifier) }

    public var redirectScheme: String {
        let prefix = clientId.replacingOccurrences(of: ".apps.googleusercontent.com", with: "")
        return "com.googleusercontent.apps." + prefix
    }
    public var redirectURI: String { redirectScheme + ":/oauth2redirect" }

    public func isFresh(nowMs: Double) -> Bool { nowMs >= startedAtMs && nowMs - startedAtMs <= AuthLimits.flowLifetimeMs }

    /// `https://accounts.google.com/o/oauth2/v2/auth?...` with `prompt=select_account` (11.2 step 2). The scope is `openid email` and nothing else.
    public var authorizationURL: URL {
        let q = [("client_id", clientId), ("redirect_uri", redirectURI), ("response_type", "code"), ("scope", "openid email"), ("state", state), ("nonce", nonce),
                 ("code_challenge", challenge), ("code_challenge_method", "S256"), ("prompt", "select_account")]
        let query = q.map { "\(AuthAPI.formEncode($0.0))=\(AuthAPI.formEncode($0.1))" }.joined(separator: "&")
        return URL(string: "https://\(AuthHosts.googleSignIn)/o/oauth2/v2/auth?\(query)")!
    }

    /// 11.2 step 4, in this order: the scheme and the path exact; no `error`; `state` equal (constant time); `iss`, if present, equal to Google's;
    /// `code` present, non-empty and under 2 KiB. A parameter that appears twice is refused. Returns the code, and only the code.
    public func validateCallback(_ url: URL, nowMs: Double) -> Result<String, AuthError> {
        guard isFresh(nowMs: nowMs) else { return .failure(.notAllowedNow) }
        guard let c = URLComponents(url: url, resolvingAgainstBaseURL: false), c.scheme?.lowercased() == redirectScheme.lowercased(),
              (c.host ?? "").isEmpty, c.user == nil, c.password == nil, c.port == nil, c.path == "/oauth2redirect", c.fragment == nil else { return .failure(.rejectedSignIn) }
        var values: [String: String] = [:]
        for item in c.queryItems ?? [] {
            if values[item.name] != nil { return .failure(.rejectedSignIn) }
            values[item.name] = item.value ?? ""
        }
        if values["error"] != nil { return .failure(values["error"] == "access_denied" ? .cancelled : .rejectedSignIn) }
        guard let s = values["state"], constantTimeEquals(s, state) else { return .failure(.rejectedSignIn) }
        if let iss = values["iss"], iss != Self.issuer { return .failure(.rejectedSignIn) }
        guard let code = values["code"], !code.isEmpty, code.utf8.count < Self.maxCodeBytes else { return .failure(.rejectedSignIn) }
        return .success(code)
    }

    public func tokenRequest(code: String) -> GoogleTokenRequest { GoogleTokenRequest(clientId: clientId, code: code, verifier: verifier, redirectURI: redirectURI) }

    /// 4.3 "Google ID token, iOS".
    public func validateIdToken(_ token: String, nowSec: Double) throws {
        try TokenValidator.googleIOS(token, clientId: clientId, nonce: nonce, nowSec: nowSec)
    }
}

/// One Sign in with Apple in flight (11.3): a raw nonce of 32 random bytes in hex, the request carries its SHA-256 in hex, and Identity Toolkit gets
/// the raw one. Valid for 10 minutes, used once.
public struct AppleAuthRequest: Sendable, CustomStringConvertible {
    public let rawNonce: String
    public let startedAtMs: Double
    public var description: String { "AppleAuthRequest(redacted)" }

    public init(rawNonce: String, startedAtMs: Double) { self.rawNonce = rawNonce; self.startedAtMs = startedAtMs }

    public static func make(random: RandomSource, nowMs: Double) -> AppleAuthRequest {
        AppleAuthRequest(rawNonce: SHA256.hex(random.bytes(32)), startedAtMs: nowMs)
    }

    /// What goes into `ASAuthorizationAppleIDRequest.nonce`.
    public var hashedNonce: String { SHA256.hex(SHA256.hash(rawNonce)) }
    public func isFresh(nowMs: Double) -> Bool { nowMs >= startedAtMs && nowMs - startedAtMs <= AuthLimits.flowLifetimeMs }

    public func validateIdentityToken(_ token: String, bundleId: String, nowSec: Double) throws {
        try TokenValidator.apple(token, bundleId: bundleId, rawNonce: rawNonce, nowSec: nowSec)
    }
}
