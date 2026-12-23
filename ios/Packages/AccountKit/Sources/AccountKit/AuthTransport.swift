import Foundation

/// One HTTPS request of the account code. Plain data, so a test transport can record and answer it.
public struct AuthRequest: Equatable, Sendable {
    public var method: String
    public var url: String
    public var headers: [String: String]
    public var body: Data?
    public init(method: String, url: String, headers: [String: String] = [:], body: Data? = nil) { self.method = method; self.url = url; self.headers = headers; self.body = body }
}

public struct AuthResponse: Equatable, Sendable {
    public var status: Int
    public var body: Data
    public init(status: Int, body: Data) { self.status = status; self.body = body }
}

public enum AuthTransportError: Error, Equatable, Sendable {
    /// No connection, timeout, a refused or broken TLS handshake.
    case offline
    /// More than `AuthLimits.maxResponseBytes`.
    case tooLarge
    /// The server answered with a redirect: never followed (AC5).
    case redirected
}

/// The one door to the network for the account code. The real one (`ios/App/Platform/URLSessionAuthTransport.swift`) uses an ephemeral session with no
/// cookies and no cache, refuses every redirect and times out after 15 s. Tests answer from the recorded fixtures.
public protocol AuthTransport: Sendable {
    func send(_ request: AuthRequest) async throws -> AuthResponse
}

public enum AuthLimits {
    public static let maxResponseBytes = 64 * 1024
    public static let maxRequestBytes = 64 * 1024
    public static let maxJWTBytes = 8 * 1024
    public static let clockSkewSeconds = 300.0
    /// Seconds before expiry at which an ID token is renewed (4.1).
    public static let renewBeforeSeconds = 300.0
    public static let flowLifetimeMs = 10.0 * 60 * 1000
    public static let recentLoginMs = 5.0 * 60 * 1000
}

/// The hosts of ACCOUNTS-SPEC 2.1 that Updraft code sends a request to. Compile-time constants: no setting, config value or server answer can
/// add one (AC5). accounts.google.com and appleid.apple.com are opened by the system, never by this code.
public enum AuthHosts {
    public static let toolkit = "identitytoolkit.googleapis.com"
    public static let secureToken = "securetoken.googleapis.com"
    public static let googleOAuth = "oauth2.googleapis.com"
    public static let all: Set<String> = [toolkit, secureToken, googleOAuth]
    public static let googleSignIn = "accounts.google.com"
    public static let appleSignIn = "appleid.apple.com"

    public static func isAllowed(_ url: String) -> Bool {
        guard let c = URLComponents(string: url), c.scheme == "https", c.user == nil, c.password == nil, c.port == nil, let host = c.host else { return false }
        return all.contains(host.lowercased())
    }
}
