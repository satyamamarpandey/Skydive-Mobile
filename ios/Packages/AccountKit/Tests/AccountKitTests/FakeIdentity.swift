import Foundation
@testable import AccountKit

/// A small in-memory identity service for the session tests (the Swift side of tests/helpers/identity-fake.mjs, reduced to what the flows need):
/// users with providers, one account per email, trusted and untrusted providers, needConfirmation, refresh rotation, session versions, an outbox, a
/// password policy, recent-login checks and error injection. It asserts on every request (13.1): the three API hosts, https, the key as `key=`, the
/// iOS bundle header on Identity Toolkit and Secure Token calls, no secret-shaped value in a URL, bodies under 64 KiB.
final class FakeIdentity: AuthTransport, @unchecked Sendable {
    struct User {
        var localId: String; var email: String; var password: String?; var verified: Bool
        var providers: [(id: String, raw: String)]; var createdAtMs: Double; var sessionVersion = 1; var disabled = false
    }
    struct Mail { var to: String; var type: String; var locale: String }

    private let lock = NSLock()
    let clock: TestClock
    let projectId: String
    let bundleId: String
    var users: [String: User] = [:]
    var refreshTokens: [String: (localId: String, uv: Int)] = [:]
    var outbox: [Mail] = []
    var requests: [AuthRequest] = []
    var violations: [String] = []
    var offline = false
    var injected: [String: [(status: Int, message: String)]] = [:]
    var policyMin: Int? = 12
    var counter = 0
    var secrets: Set<String> = []
    var revokedApple: [String] = []
    var appleCodes: [String: String] = [:]
    var lastAuthTime: [String: Double] = [:]      // token string -> auth_time
    /// Google's token endpoint (11.2 step 5): the authorization code a test registered and the ID token it answers with; the form it was sent.
    var googleCodes: [String: (idToken: String, challenge: String)] = [:]
    var tokenForms: [[String: String]] = []

    init(clock: TestClock, projectId: String = testProject, bundleId: String = guideBundle) { self.clock = clock; self.projectId = projectId; self.bundleId = bundleId }

    // MARK: world

    @discardableResult
    func createUser(email: String, password: String?, verified: Bool, providers: [(String, String)] = []) -> User {
        counter += 1
        var ps: [(id: String, raw: String)] = providers.map { (id: $0.0, raw: $0.1) }
        if password != nil { ps.insert((id: "password", raw: email), at: 0) }
        let u = User(localId: "uid\(counter)\(String(repeating: "x", count: 20))", email: email.lowercased(), password: password, verified: verified, providers: ps, createdAtMs: clock.nowMs)
        users[u.localId] = u
        return u
    }
    func user(email: String) -> User? { users.values.first { $0.email == email.lowercased() } }
    func verify(_ email: String) { if var u = user(email: email) { u.verified = true; users[u.localId] = u } }
    func reset(_ email: String, newPassword: String) {
        if var u = user(email: email) { u.password = newPassword; u.sessionVersion += 1; users[u.localId] = u }
    }
    func linkProvider(email: String, id: String, raw: String) { if var u = user(email: email) { u.providers.append((id: id, raw: raw)); users[u.localId] = u } }
    func fail(_ key: String, status: Int = 400, message: String, times: Int = 1) { injected[key, default: []] += Array(repeating: (status, message), count: times) }
    func appleCode(sub: String) -> String { counter += 1; let c = "apple-code-\(counter)"; appleCodes[c] = sub; return c }

    func calls(_ name: String) -> [AuthRequest] { requests.filter { $0.url.contains(name) } }

    // MARK: tokens

    private func sign(_ head: String, _ payload: String) -> String { Base64URL.encode(SHA256.hash("\(head).\(payload).fake-signing-secret")) }
    private func firebaseJWT(_ u: User, provider: String, authTime: Double) -> String {
        let now = clock.nowMs / 1000
        let head = b64(["alg": "RS256", "kid": "fake-kid", "typ": "JWT"])
        let payload = b64(["iss": "https://securetoken.google.com/\(projectId)", "aud": projectId, "sub": u.localId, "user_id": u.localId, "iat": now, "exp": now + 3600,
                           "auth_time": authTime, "email": u.email, "email_verified": u.verified, "uv": u.sessionVersion, "firebase": ["sign_in_provider": provider]])
        return "\(head).\(payload).\(sign(head, payload))"
    }
    private func mint(_ u: User, provider: String, authTime: Double? = nil) -> (idToken: String, refresh: String) {
        let at = authTime ?? clock.nowMs / 1000
        let id = firebaseJWT(u, provider: provider, authTime: at)
        counter += 1
        let rt = "AMf-fake-rt-\(counter)-\(SHA256.hex(SHA256.hash("rt\(counter)")).prefix(16))"
        refreshTokens[rt] = (u.localId, u.sessionVersion)
        secrets.insert(id); secrets.insert(rt)
        lastAuthTime[id] = at
        return (id, rt)
    }
    private func claims(of token: String) -> [String: Any]? {
        let p = token.split(separator: ".", omittingEmptySubsequences: false)
        guard p.count == 3, sign(String(p[0]), String(p[1])) == String(p[2]), let d = Base64URL.decode(String(p[1])) else { return nil }
        return (try? JSONSerialization.jsonObject(with: Data(d))) as? [String: Any]
    }
    private func userFor(idToken: String, recent: Bool = false) -> (User?, String?) {
        guard let c = claims(of: idToken), let sub = c["sub"] as? String, let exp = c["exp"] as? Double, let uv = c["uv"] as? Int, let at = c["auth_time"] as? Double else { return (nil, "INVALID_ID_TOKEN") }
        if exp * 1000 <= clock.nowMs { return (nil, "TOKEN_EXPIRED") }
        guard let u = users[sub] else { return (nil, "USER_NOT_FOUND") }
        if uv != u.sessionVersion { return (nil, "TOKEN_EXPIRED") }
        if recent, clock.nowMs / 1000 - at > 300 { return (nil, "CREDENTIAL_TOO_OLD_LOGIN_AGAIN") }
        return (u, nil)
    }

    // MARK: transport

    private func err(_ message: String, _ status: Int = 400) -> AuthResponse { AuthResponse(status: status, body: jsonData(["error": ["code": status, "message": message]])) }
    /// The live service writes its answers the proto3 way: a boolean that is false is left out. So an existing account's `signInWithIdp` answer has no
    /// `isNewUser` key at all. Off by default so the older tests keep the explicit `false` they were written against.
    var omitsFalseBooleans = false
    private func ok(_ o: [String: Any]) -> AuthResponse {
        var o = o
        if omitsFalseBooleans { for (k, v) in o { if let n = v as? NSNumber, CFGetTypeIDIsBool(n), !n.boolValue { o[k] = nil } } }
        return AuthResponse(status: 200, body: jsonData(o))
    }

    /// Run on the main actor while a request is on its way, before the service answers it: what the person does in that time.
    var onRequest: (@MainActor (AuthRequest) async -> Void)?

    func send(_ r: AuthRequest) async throws -> AuthResponse {
        if let f = onRequest { await f(r) }
        return try handle(r)
    }

    private func handle(_ r: AuthRequest) throws -> AuthResponse {
        lock.lock(); defer { lock.unlock() }
        requests.append(r)
        check(r)
        if offline { throw AuthTransportError.offline }
        guard let c = URLComponents(string: r.url), let host = c.host else { throw AuthTransportError.offline }
        let route = String(c.path.dropFirst())
        let key = host == AuthHosts.secureToken ? "token" : route
        if var q = injected[key], !q.isEmpty {
            let first = q.removeFirst(); injected[key] = q
            if first.status >= 500 { return AuthResponse(status: first.status, body: jsonData(["error": ["code": first.status, "message": first.message]])) }
            return host == AuthHosts.secureToken ? AuthResponse(status: first.status, body: jsonData(["error": ["code": first.status, "message": first.message, "status": "INVALID_ARGUMENT"]])) : err(first.message, first.status)
        }
        let b = bodyJSON(r)
        if host == AuthHosts.googleOAuth { return googleToken(r) }
        if host == AuthHosts.secureToken { return refresh(r) }
        switch route {
        case "v1/accounts:signUp": return signUp(b)
        case "v1/accounts:signInWithPassword": return signInPassword(b)
        case "v1/accounts:signInWithIdp": return signInIdp(b)
        case "v1/accounts:lookup": return lookup(b)
        case "v1/accounts:sendOobCode": return oob(b, r)
        case "v1/accounts:update": return update(b)
        case "v1/accounts:delete": return delete(b)
        case "v2/passwordPolicy":
            guard let m = policyMin else { return err("CONFIGURATION_NOT_FOUND") }
            return ok(["customStrengthOptions": ["minPasswordLength": m, "maxPasswordLength": 4096], "enforcementState": "ENFORCE"])
        case "v2/accounts:revokeToken": return revoke(b)
        default: return err("OPERATION_NOT_ALLOWED", 404)
        }
    }

    private func check(_ r: AuthRequest) {
        guard let c = URLComponents(string: r.url), let host = c.host else { violations.append("bad url"); return }
        if c.scheme != "https" { violations.append("not https: \(host)") }
        if !AuthHosts.all.contains(host) { violations.append("unexpected host \(host)") }
        if host == AuthHosts.googleOAuth {
            if c.query != nil { violations.append("a query on Google's token endpoint") }
            let form = String(data: r.body ?? Data(), encoding: .utf8) ?? ""
            if form.contains("client_secret") { violations.append("client_secret sent") }
        } else {
            if (c.queryItems ?? []).map(\.name) != ["key"] { violations.append("query is not exactly key=") }
            if c.queryItems?.first?.value != testApiKey { violations.append("wrong key") }
            if r.headers["X-Ios-Bundle-Identifier"] != bundleId { violations.append("X-Ios-Bundle-Identifier missing or wrong") }
        }
        if let body = r.body, body.count > AuthLimits.maxRequestBytes { violations.append("body over 64 KiB") }
        let pathAndQuery = c.path + "?" + (c.query ?? "")
        if pathAndQuery.range(of: "[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*", options: .regularExpression) != nil { violations.append("JWT-shaped value in a URL") }
        for s in secrets where r.url.contains(s) { violations.append("a secret is in a URL") }
        let isOob = r.url.contains("sendOobCode")
        if isOob != (r.headers["X-Firebase-Locale"] != nil) { violations.append("X-Firebase-Locale must be on sendOobCode and only there") }
        if let b = r.body, let o = (try? JSONSerialization.jsonObject(with: b)) as? [String: Any], o["identifier"] != nil { violations.append("identifier sent") }
    }

    private func policyBad(_ pw: String) -> String? {
        if pw.isEmpty { return "MISSING_PASSWORD" }
        if let m = policyMin, pw.unicodeScalars.count < m { return "PASSWORD_DOES_NOT_MEET_REQUIREMENTS : Missing password requirements: [Password must contain at least \(m) characters]" }
        return pw.count < 6 ? "WEAK_PASSWORD : Password should be at least 6 characters" : nil
    }

    private func signUp(_ b: [String: Any]) -> AuthResponse {
        if let id = b["idToken"] as? String {                      // add a password to a signed-in account
            let (u0, e) = userFor(idToken: id, recent: true)
            guard var u = u0 else { return err(e!) }
            guard u.verified, let pw = b["password"] as? String, let em = b["email"] as? String, em.lowercased() == u.email else { return err("INVALID_EMAIL") }
            if let bad = policyBad(pw) { return err(bad) }
            u.password = pw; u.providers.insert((id: "password", raw: u.email), at: 0); users[u.localId] = u; secrets.insert(pw)
            let t = mint(u, provider: "password")
            return ok(["localId": u.localId, "email": u.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600"])
        }
        guard let em = b["email"] as? String, em.contains("@"), let pw = b["password"] as? String else { return err("INVALID_EMAIL") }
        if let bad = policyBad(pw) { return err(bad) }
        if user(email: em) != nil { return err("EMAIL_EXISTS") }
        let u = createUser(email: em, password: pw, verified: false)
        secrets.insert(pw)
        let t = mint(u, provider: "password")
        return ok(["kind": "identitytoolkit#SignupNewUserResponse", "localId": u.localId, "email": u.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600"])
    }

    private func signInPassword(_ b: [String: Any]) -> AuthResponse {
        guard let em = b["email"] as? String, let pw = b["password"] as? String, let u = user(email: em), u.password == pw, !u.disabled else { return err("INVALID_LOGIN_CREDENTIALS") }
        if u.providers.contains(where: { $0.id == "totp-test" }) { return ok(["mfaPendingCredential": "pending"]) }
        let t = mint(u, provider: "password")
        return ok(["localId": u.localId, "email": u.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600", "registered": true])
    }

    private func signInIdp(_ b: [String: Any]) -> AuthResponse {
        let current: User?
        if let id = b["idToken"] as? String { let (u, e) = userFor(idToken: id, recent: true); guard let u else { return err(e!) }; current = u } else { current = nil }
        guard let post = b["postBody"] as? String else { return err("INVALID_IDP_RESPONSE") }
        var params: [String: String] = [:]
        for pair in post.split(separator: "&") { let kv = pair.split(separator: "=", maxSplits: 1).map(String.init); if kv.count == 2 { params[kv[0]] = kv[1] } }
        guard let tok = params["id_token"], let pid = params["providerId"], let c = claimsAny(tok), let sub = c["sub"] as? String, let email = (c["email"] as? String)?.lowercased() else { return err("INVALID_IDP_RESPONSE") }
        if pid == "apple.com", let raw = params["nonce"], c["nonce"] as? String != SHA256.hex(SHA256.hash(raw)) { return err("INVALID_IDP_RESPONSE") }
        let trusted = pid == "apple.com" || email.hasSuffix("@gmail.com")
        let existingLink = users.values.first { $0.providers.contains { $0.id == pid && $0.raw == sub } }
        if var cur = current {
            if let other = existingLink, other.localId != cur.localId { return err("FEDERATED_USER_ID_ALREADY_LINKED") }
            if existingLink == nil { cur.providers.append((id: pid, raw: sub)); users[cur.localId] = cur }
            let t = mint(cur, provider: pid)
            return ok(["localId": cur.localId, "email": cur.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600", "providerId": pid, "isNewUser": false])
        }
        if var u = existingLink {
            if u.providers.contains(where: { $0.id == "totp-test" }) { return ok(["mfaPendingCredential": "pending"]) }
            u.verified = u.verified || trusted; users[u.localId] = u
            let t = mint(u, provider: pid)
            return ok(["localId": u.localId, "email": u.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600", "providerId": pid, "isNewUser": false])
        }
        if var same = user(email: email) {
            guard trusted else { return ok(["needConfirmation": true, "email": email, "providerId": pid]) }
            if !same.verified { same.password = nil; same.providers.removeAll { $0.id == "password" } }          // R15: a trusted provider overwrites the untrusted method
            same.verified = true; same.providers.append((id: pid, raw: sub)); users[same.localId] = same
            let t = mint(same, provider: pid)
            return ok(["localId": same.localId, "email": same.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600", "providerId": pid, "isNewUser": false])
        }
        let u = createUser(email: email, password: nil, verified: trusted, providers: [(pid, sub)])
        let t = mint(u, provider: pid)
        return ok(["localId": u.localId, "email": u.email, "idToken": t.idToken, "refreshToken": t.refresh, "expiresIn": "3600", "providerId": pid, "isNewUser": true, "displayName": "A Name", "photoUrl": "https://example.com/p.png"])
    }

    private func claimsAny(_ token: String) -> [String: Any]? {
        let p = token.split(separator: ".", omittingEmptySubsequences: false)
        guard p.count == 3, let d = Base64URL.decode(String(p[1])) else { return nil }
        return (try? JSONSerialization.jsonObject(with: Data(d))) as? [String: Any]
    }

    private func lookup(_ b: [String: Any]) -> AuthResponse {
        let (u0, e) = userFor(idToken: b["idToken"] as? String ?? "")
        guard let u = u0 else { return err(e!) }
        var rec: [String: Any] = ["localId": u.localId, "email": u.email, "emailVerified": u.verified, "createdAt": String(Int(u.createdAtMs)),
                                  "providerUserInfo": u.providers.filter { $0.id != "totp-test" }.map { ["providerId": $0.id, "rawId": $0.raw, "federatedId": $0.raw] }]
        if u.disabled { rec["disabled"] = true }
        return ok(["users": [rec]])
    }

    private func oob(_ b: [String: Any], _ r: AuthRequest) -> AuthResponse {
        let locale = r.headers["X-Firebase-Locale"] ?? ""
        if b["requestType"] as? String == "VERIFY_EMAIL" {
            let (u0, e) = userFor(idToken: b["idToken"] as? String ?? "")
            guard let u = u0 else { return err(e!) }
            outbox.append(Mail(to: u.email, type: "verify", locale: locale))
            return ok(["email": u.email])
        }
        guard let em = b["email"] as? String, em.contains("@") else { return err("INVALID_EMAIL") }
        if user(email: em) != nil { outbox.append(Mail(to: em.lowercased(), type: "reset", locale: locale)) }       // enumeration protection: the same answer either way
        return ok(["email": em.lowercased()])
    }

    private func update(_ b: [String: Any]) -> AuthResponse {
        let (u0, e) = userFor(idToken: b["idToken"] as? String ?? "", recent: true)
        guard var u = u0 else { return err(e!) }
        var changedPassword = false
        if let pw = b["password"] as? String {
            guard u.password != nil else { return err("OPERATION_NOT_ALLOWED") }
            if let bad = policyBad(pw) { return err(bad) }
            u.password = pw; u.sessionVersion += 1; changedPassword = true; secrets.insert(pw)
        }
        if let del = b["deleteProvider"] as? [String] {
            for id in del { guard u.providers.contains(where: { $0.id == id }) else { return err("NO_SUCH_PROVIDER") }; u.providers.removeAll { $0.id == id }; if id == "password" { u.password = nil } }
        }
        users[u.localId] = u
        var res: [String: Any] = ["localId": u.localId, "email": u.email]
        if b["returnSecureToken"] as? Bool == true || changedPassword {
            let t = mint(u, provider: "password", authTime: claims(of: b["idToken"] as? String ?? "")?["auth_time"] as? Double)
            res["idToken"] = t.idToken; res["refreshToken"] = t.refresh; res["expiresIn"] = "3600"
        }
        return ok(res)
    }

    private func delete(_ b: [String: Any]) -> AuthResponse {
        let (u0, e) = userFor(idToken: b["idToken"] as? String ?? "", recent: true)
        guard let u = u0 else { return err(e!) }
        users[u.localId] = nil
        return ok(["kind": "identitytoolkit#DeleteAccountResponse"])
    }

    private func revoke(_ b: [String: Any]) -> AuthResponse {
        let (u0, e) = userFor(idToken: b["idToken"] as? String ?? "")
        guard let u = u0 else { return err(e!) }
        guard b["providerId"] as? String == "apple.com", let code = b["token"] as? String, let sub = appleCodes[code], u.providers.contains(where: { $0.id == "apple.com" && $0.raw == sub }) else { return err("INVALID_IDP_RESPONSE") }
        revokedApple.append(code); appleCodes[code] = nil
        return ok([:])
    }

    private func googleToken(_ r: AuthRequest) -> AuthResponse {
        var f: [String: String] = [:]
        for p in (String(data: r.body ?? Data(), encoding: .utf8) ?? "").split(separator: "&") {
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { f[kv[0]] = kv[1].replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? "" }
        }
        tokenForms.append(f)
        func oerr(_ e: String) -> AuthResponse { AuthResponse(status: 400, body: jsonData(["error": e])) }
        guard f["grant_type"] == "authorization_code", let code = f["code"], let rec = googleCodes[code], let verifier = f["code_verifier"] else { return oerr("invalid_grant") }
        guard Base64URL.encode(SHA256.hash(verifier)) == rec.challenge else { return oerr("invalid_grant") }       // PKCE is checked like Google does
        googleCodes[code] = nil                                                                                     // single use
        return ok(["access_token": "dropped", "expires_in": 3599, "id_token": rec.idToken, "token_type": "Bearer", "scope": "openid email"])
    }

    private func refresh(_ r: AuthRequest) -> AuthResponse {
        let form = String(data: r.body ?? Data(), encoding: .utf8) ?? ""
        var f: [String: String] = [:]
        for p in form.split(separator: "&") { let kv = p.split(separator: "=", maxSplits: 1).map(String.init); if kv.count == 2 { f[kv[0]] = kv[1] } }
        func tokErr(_ m: String) -> AuthResponse { AuthResponse(status: 400, body: jsonData(["error": ["code": 400, "message": m, "status": "INVALID_ARGUMENT"]])) }
        guard f["grant_type"] == "refresh_token", let rt = f["refresh_token"], let rec = refreshTokens[rt] else { return tokErr("INVALID_REFRESH_TOKEN") }
        guard let u = users[rec.localId] else { return tokErr("USER_NOT_FOUND") }
        if u.disabled { return tokErr("USER_DISABLED") }
        if rec.uv != u.sessionVersion { return tokErr("TOKEN_EXPIRED") }
        refreshTokens[rt] = nil                                           // rotation: the old one stops working
        let t = mint(u, provider: u.providers.first?.id ?? "password")
        return ok(["id_token": t.idToken, "access_token": t.idToken, "refresh_token": t.refresh, "expires_in": "3600", "user_id": u.localId, "token_type": "Bearer"])
    }
}
