import Foundation

/// The REST client of ACCOUNTS-SPEC 2.2: Identity Toolkit and Secure Token over `AuthTransport`, plus Google's token endpoint for the iOS code
/// exchange. All POST, JSON (the refresh and the code exchange are form posts), the API key only as `?key=`, the credential always in the body (AC5, T5).
/// Hosts are the constants of `AuthHosts`. It keeps nothing: no token, no state; the session object owns those. Every failure is an `AuthError`,
/// and the server's own text never leaves this file.
public final class AuthAPI: @unchecked Sendable {
    public let config: AccountConfig
    private let transport: AuthTransport

    public init(config: AccountConfig, transport: AuthTransport) { self.config = config; self.transport = transport }

    // MARK: building

    private func toolkitURL(_ path: String) -> String { "https://\(AuthHosts.toolkit)/\(path)?key=\(config.apiKey)" }

    private func platformHeaders(_ extra: [String: String] = [:]) -> [String: String] {
        var h = ["X-Ios-Bundle-Identifier": config.bundleId]     // 6.4: the key's application restriction
        for (k, v) in extra { h[k] = v }
        return h
    }

    private func jsonBody(_ obj: [String: Any]) throws -> Data {
        guard let d = try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys]), d.count <= AuthLimits.maxRequestBytes else { throw AuthError.other }
        return d
    }

    /// `application/x-www-form-urlencoded`: keys sorted, everything except the unreserved characters percent-encoded, a space as "+" (the way the fake and the browser do it).
    static func form(_ fields: [String: String]) -> Data {
        Data(fields.keys.sorted().map { "\(formEncode($0))=\(formEncode(fields[$0] ?? ""))" }.joined(separator: "&").utf8)
    }

    static func formEncode(_ s: String) -> String {
        var out = ""
        for b in s.utf8 {
            switch b {
            case 0x30...0x39, 0x41...0x5A, 0x61...0x7A, 0x2D, 0x2E, 0x5F, 0x7E: out.unicodeScalars.append(Unicode.Scalar(b))
            case 0x20: out += "+"
            default: out += String(format: "%%%02X", Int(b))
            }
        }
        return out
    }

    // MARK: sending

    private struct Raw { var status: Int; var json: JSONObject?; var rawBody: Data }

    private func send(_ request: AuthRequest) async throws -> Raw {
        guard AuthHosts.isAllowed(request.url) else { throw AuthError.other }            // AC5: nothing else is ever contacted
        let response: AuthResponse
        do { response = try await transport.send(request) } catch is CancellationError { throw AuthError.cancelled } catch { throw AuthError.network }
        guard response.body.count <= AuthLimits.maxResponseBytes else { throw AuthError.network }
        if (300..<400).contains(response.status) { throw AuthError.other }
        return Raw(status: response.status, json: JSONObject(data: response.body), rawBody: response.body)
    }

    private func serverCode(_ r: Raw) -> String {
        if let e = r.json?.object("error") { return e.string("message") ?? "" }
        return r.json?.string("error") ?? ""
    }

    private func call(_ path: String, _ body: [String: Any], headers: [String: String] = [:], version: String = "v1") async throws -> JSONObject {
        let r = try await send(AuthRequest(method: "POST", url: toolkitURL("\(version)/\(path)"), headers: platformHeaders(["Content-Type": "application/json"].merging(headers) { $1 }), body: try jsonBody(body)))
        guard (200..<300).contains(r.status) else { throw AuthError.fromServer(code: serverCode(r), status: r.status) }
        return r.json ?? JSONObject([:])
    }

    // MARK: responses

    private func tokens(_ j: JSONObject, idKey: String = "idToken", refreshKey: String = "refreshToken") -> SessionTokens? {
        guard let id = j.string(idKey), let rt = j.string(refreshKey), !id.isEmpty, !rt.isEmpty else { return nil }
        return SessionTokens(idToken: id, refreshToken: rt, expiresInSec: j.double("expiresIn") ?? 3600)
    }

    private func identity(_ j: JSONObject) throws -> IdentityResponse {
        if j.has("mfaPendingCredential") { return IdentityResponse(localId: "", email: "", tokens: nil, isNewUser: nil, needConfirmation: false, mfaPending: true, providerId: nil) }
        if j.bool("needConfirmation") == true { return IdentityResponse(localId: "", email: "", tokens: nil, isNewUser: nil, needConfirmation: true, mfaPending: false, providerId: nil) }
        guard let id = j.string("localId"), !id.isEmpty, let t = tokens(j) else { throw AuthError.other }
        return IdentityResponse(localId: id, email: j.string("email") ?? "", tokens: t, isNewUser: j.bool("isNewUser"), needConfirmation: false, mfaPending: false, providerId: j.string("providerId"))
    }

    // MARK: methods

    public func signUp(email: String, password: String) async throws -> IdentityResponse {
        try identity(try await call("accounts:signUp", ["email": email, "password": password, "returnSecureToken": true]))
    }

    /// 3.5 "Add a password": `signUp` with the current `idToken`.
    public func addPassword(idToken: String, email: String, password: String) async throws -> IdentityResponse {
        try identity(try await call("accounts:signUp", ["idToken": idToken, "email": email, "password": password, "returnSecureToken": true]))
    }

    public func signIn(email: String, password: String) async throws -> IdentityResponse {
        try identity(try await call("accounts:signInWithPassword", ["email": email, "password": password, "returnSecureToken": true]))
    }

    public enum IdpToken: Sendable, Equatable {
        case google(idToken: String)
        /// The identity token and the RAW nonce (11.3, R23).
        case apple(identityToken: String, rawNonce: String)
    }

    /// `signInWithIdp`: sign in with, or (with `linkingIdToken`) link, a Google or Apple identity (2.2).
    public func signInWithIdp(_ token: IdpToken, linkingIdToken: String? = nil) async throws -> IdentityResponse {
        let postBody: String
        switch token {
        case .google(let t): postBody = "id_token=\(t)&providerId=google.com"
        case .apple(let t, let nonce): postBody = "id_token=\(t)&providerId=apple.com&nonce=\(nonce)"
        }
        var body: [String: Any] = ["requestUri": "http://localhost", "postBody": postBody, "returnSecureToken": true, "returnIdpCredential": false]
        if let linkingIdToken { body["idToken"] = linkingIdToken }
        return try identity(try await call("accounts:signInWithIdp", body))
    }

    public func lookup(idToken: String) async throws -> AccountRecord {
        let j = try await call("accounts:lookup", ["idToken": idToken])
        guard let u = (j.array("users")?.first as? [String: Any]).map(JSONObject.init), let id = u.string("localId") else { throw AuthError.sessionEnded }
        let providers = (u.array("providerUserInfo") ?? []).compactMap { ($0 as? [String: Any])?["providerId"] as? String }
        return AccountRecord(localId: id, email: u.string("email") ?? "", emailVerified: u.bool("emailVerified") ?? false, providerIds: providers,
                             createdAtMs: u.double("createdAt"), disabled: u.bool("disabled") ?? false, hasSecondFactor: !(u.array("mfaInfo") ?? []).isEmpty)
    }

    public func sendVerification(idToken: String, locale: String) async throws {
        _ = try await call("accounts:sendOobCode", ["requestType": "VERIFY_EMAIL", "idToken": idToken], headers: ["X-Firebase-Locale": locale])
    }

    public func sendPasswordReset(email: String, locale: String) async throws {
        _ = try await call("accounts:sendOobCode", ["requestType": "PASSWORD_RESET", "email": email], headers: ["X-Firebase-Locale": locale])
    }

    /// 3.7 "Change password": every other session of the account ends (R15); the new pair replaces ours.
    public func changePassword(idToken: String, newPassword: String) async throws -> SessionTokens {
        let j = try await call("accounts:update", ["idToken": idToken, "password": newPassword, "returnSecureToken": true])
        guard let t = tokens(j) else { throw AuthError.other }
        return t
    }

    public func removeProviders(idToken: String, providerIds: [String]) async throws {
        _ = try await call("accounts:update", ["idToken": idToken, "deleteProvider": providerIds])
    }

    /// Data minimisation after a federated sign-in (2.2): the name and the photo address are removed from the account record.
    public func dropProfileFields(idToken: String) async throws {
        _ = try await call("accounts:update", ["idToken": idToken, "deleteAttribute": ["DISPLAY_NAME", "PHOTO_URL"]])
    }

    public func deleteAccount(idToken: String) async throws {
        _ = try await call("accounts:delete", ["idToken": idToken])
    }

    /// nil when the service has no policy to read: the built-in floor applies (3.1).
    public func passwordPolicy() async -> PasswordPolicy? {
        guard let r = try? await send(AuthRequest(method: "GET", url: toolkitURL("v2/passwordPolicy"), headers: platformHeaders())),
              (200..<300).contains(r.status), let j = r.json, let n = j.object("customStrengthOptions")?.double("minPasswordLength"), n >= 1, n < 4096 else { return nil }
        return PasswordPolicy(minLength: Int(n))
    }

    /// 11.3: revoke Sign in with Apple's token with a fresh authorization code. The body field names are unverified against the live service (2.2).
    public func revokeApple(idToken: String, authorizationCode: String) async throws {
        _ = try await call("accounts:revokeToken", ["providerId": "apple.com", "tokenType": "CODE", "token": authorizationCode, "idToken": idToken], version: "v2")
    }

    public struct Refreshed: Sendable { public let tokens: SessionTokens; public let userId: String }

    /// `securetoken.googleapis.com/v1/token`. Definitive failures (`TOKEN_EXPIRED`, `USER_DISABLED`, `USER_NOT_FOUND`, `INVALID_REFRESH_TOKEN`) are `.sessionEnded`.
    public func refresh(refreshToken: String) async throws -> Refreshed {
        let body = Self.form(["grant_type": "refresh_token", "refresh_token": refreshToken])
        let r = try await send(AuthRequest(method: "POST", url: "https://\(AuthHosts.secureToken)/v1/token?key=\(config.apiKey)",
                                           headers: platformHeaders(["Content-Type": "application/x-www-form-urlencoded"]), body: body))
        guard (200..<300).contains(r.status) else {
            let code = serverCode(r).components(separatedBy: " : ")[0]
            if ["TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN"].contains(code) { throw AuthError.sessionEnded }
            throw r.status >= 500 || code.isEmpty ? AuthError.network : AuthError.other
        }
        guard let j = r.json, let id = j.string("id_token") ?? j.string("access_token"), let rt = j.string("refresh_token"), let uid = j.string("user_id"), !id.isEmpty, !rt.isEmpty else { throw AuthError.network }
        return Refreshed(tokens: SessionTokens(idToken: id, refreshToken: rt, expiresInSec: j.double("expires_in") ?? 3600), userId: uid)
    }

    /// 11.2 step 5: the authorization code and the PKCE verifier to Google's token endpoint. No secret (iOS clients have none). Returns the ID token and drops the rest.
    public func exchangeGoogleCode(_ form: GoogleTokenRequest) async throws -> String {
        let r = try await send(AuthRequest(method: "POST", url: "https://\(AuthHosts.googleOAuth)/token", headers: ["Content-Type": "application/x-www-form-urlencoded"], body: Self.form(form.fields)))
        guard (200..<300).contains(r.status) else { throw r.status >= 500 ? AuthError.network : AuthError.rejectedSignIn }
        guard let id = r.json?.string("id_token"), !id.isEmpty else { throw AuthError.rejectedSignIn }
        return id
    }
}
