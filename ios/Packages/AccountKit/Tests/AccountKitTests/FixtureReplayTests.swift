import XCTest
@testable import AccountKit

/// The shared fixtures of shared/fixtures/accounts (recorded from the fake identity service) replayed against `AuthAPI`: every recorded request must be exactly
/// what the Swift client builds from the same inputs (method, URL with the key, content type, locale header, body fields), and every recorded answer must
/// parse the way the flow expects. This is the contract the three platforms share (13.1). Only the Swift AuthAPI is exercised here; the session flows have
/// their own tests against `FakeIdentity`.
final class FixtureReplayTests: XCTestCase {
    struct Step { var request: [String: Any]?; var response: [String: Any]?; var world: [String: Any]? }

    func fixtures() throws -> [(name: String, fake: [String: Any], steps: [Step])] {
        let files = try FileManager.default.contentsOfDirectory(atPath: Repo.fixtures.path).filter { $0.hasSuffix(".json") && !$0.hasPrefix("web-") }.sorted()
        return try files.map { f in
            let o = try JSONSerialization.jsonObject(with: Data(contentsOf: Repo.fixtures.appendingPathComponent(f))) as! [String: Any]
            let steps = (o["steps"] as! [[String: Any]]).map { s -> Step in
                s["type"] as? String == "world" ? Step(request: nil, response: nil, world: s) : Step(request: s["request"] as? [String: Any], response: s["response"] as? [String: Any], world: nil)
            }
            return (f, o["fake"] as! [String: Any], steps)
        }
    }

    func testThereAreFixturesToReplay() throws {
        let all = try fixtures()
        XCTAssertGreaterThanOrEqual(all.count, 14)
        XCTAssertGreaterThan(all.flatMap(\.steps).filter { $0.request != nil }.count, 60)
    }

    func formFields(_ s: String) -> [String: String] {
        var out: [String: String] = [:]
        for p in s.split(separator: "&") {
            let kv = p.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            out[kv[0].removingPercentEncoding ?? kv[0]] = (kv.count > 1 ? kv[1].replacingOccurrences(of: "+", with: " ") : "").removingPercentEncoding ?? ""
        }
        return out
    }

    func testEveryRecordedRequestIsWhatTheClientBuilds() async throws {
        var replayed = 0, skipped: [String] = []
        for fx in try fixtures() {
            let apiKey = fx.fake["apiKey"] as! String
            let clientIds = fx.fake["iosClientIds"] as! [String]
            let config = AccountConfig(projectId: fx.fake["projectId"] as! String, apiKey: apiKey, googleClientId: clientIds[0], apple: true, requireSignIn: false, bundleId: guideBundle)!
            let queue = Queue(fx.steps.compactMap { $0.request == nil ? nil : ($0.request!, $0.response!) })
            let transport = ScriptedTransport { [queue] req in
                let (rec, res) = queue.next()!
                XCTAssertEqual(req.method, rec["method"] as? String, fx.name)
                XCTAssertEqual(req.url, rec["url"] as? String, fx.name)
                let recHeaders = (rec["headers"] as? [String: String]) ?? [:]
                for (k, v) in recHeaders { XCTAssertEqual(req.headers.first { $0.key.lowercased() == k.lowercased() }?.value, v, "\(fx.name) header \(k)") }
                // the only headers beyond the recorded ones are the platform's (6.4) and the content type
                let extra = Set(req.headers.keys.map { $0.lowercased() }).subtracting(recHeaders.keys.map { $0.lowercased() })
                XCTAssertTrue(extra.isSubset(of: ["x-ios-bundle-identifier", "content-type"]), "\(fx.name): \(extra)")
                switch rec["bodyFormat"] as? String {
                case "json": XCTAssertEqual(bodyJSON(req) as NSDictionary, rec["body"] as! NSDictionary, fx.name)
                case "form": XCTAssertEqual(self.formFields(String(data: req.body ?? Data(), encoding: .utf8)!), self.formFields(rec["body"] as! String), fx.name)
                default: XCTAssertNil(req.body, fx.name)
                }
                return AuthResponse(status: res["status"] as! Int, body: jsonData(res["body"] as Any))
            }
            let api = AuthAPI(config: config, transport: transport)
            for step in fx.steps {
                guard let rec = step.request, let res = step.response else { continue }
                let status = res["status"] as! Int
                let url = rec["url"] as! String
                let b: [String: Any] = (rec["bodyFormat"] as? String) == "json" ? (rec["body"] as? [String: Any] ?? [:]) : [:]
                var error: AuthError?
                func run(_ f: () async throws -> Void) async { do { try await f() } catch let e as AuthError { error = e } catch { XCTFail("\(error)") } }
                let headers = (rec["headers"] as? [String: String]) ?? [:]
                let locale = headers["x-firebase-locale"] ?? "en"
                if url.contains("accounts:signUp") {
                    if let id = b["idToken"] as? String { await run { _ = try await api.addPassword(idToken: id, email: b["email"] as! String, password: b["password"] as! String) } }
                    else { await run { _ = try await api.signUp(email: b["email"] as! String, password: b["password"] as! String) } }
                } else if url.contains("signInWithPassword") {
                    await run { _ = try await api.signIn(email: b["email"] as! String, password: b["password"] as! String) }
                } else if url.contains("signInWithIdp") {
                    let post = self.formFields(b["postBody"] as! String)
                    let token: AuthAPI.IdpToken = post["providerId"] == "apple.com" ? .apple(identityToken: post["id_token"]!, rawNonce: post["nonce"]!) : .google(idToken: post["id_token"]!)
                    XCTAssertEqual(post["providerId"] == "apple.com" ? ["id_token", "nonce", "providerId"] : ["id_token", "providerId"], post.keys.sorted(), fx.name)
                    await run { _ = try await api.signInWithIdp(token, linkingIdToken: b["idToken"] as? String) }
                } else if url.contains("accounts:lookup") {
                    await run { _ = try await api.lookup(idToken: b["idToken"] as! String) }
                } else if url.contains("sendOobCode") {
                    if b["requestType"] as? String == "VERIFY_EMAIL" { await run { try await api.sendVerification(idToken: b["idToken"] as! String, locale: locale) } }
                    else { await run { try await api.sendPasswordReset(email: b["email"] as! String, locale: locale) } }
                } else if url.contains("accounts:update") {
                    if let pw = b["password"] as? String { await run { _ = try await api.changePassword(idToken: b["idToken"] as! String, newPassword: pw) } }
                    else if let del = b["deleteProvider"] as? [String] { await run { try await api.removeProviders(idToken: b["idToken"] as! String, providerIds: del) } }
                    else { await run { try await api.dropProfileFields(idToken: b["idToken"] as! String) } }
                } else if url.contains("accounts:delete") {
                    await run { try await api.deleteAccount(idToken: b["idToken"] as! String) }
                } else if url.contains("passwordPolicy") {
                    let p = await api.passwordPolicy()
                    XCTAssertEqual(p, status == 200 ? PasswordPolicy(minLength: 12) : nil, fx.name)
                } else if url.contains("revokeToken") {
                    await run { try await api.revokeApple(idToken: b["idToken"] as! String, authorizationCode: b["token"] as! String) }
                } else if url.contains("securetoken.googleapis.com") {
                    let f = self.formFields(rec["body"] as! String)
                    await run { _ = try await api.refresh(refreshToken: f["refresh_token"]!) }
                } else if url.contains("oauth2.googleapis.com/token") {
                    let f = self.formFields(rec["body"] as! String)
                    await run { _ = try await api.exchangeGoogleCode(GoogleTokenRequest(clientId: f["client_id"]!, code: f["code"]!, verifier: f["code_verifier"]!, redirectURI: f["redirect_uri"]!)) }
                } else if url.contains("mfaSignIn") {
                    skipped.append("\(fx.name): mfaSignIn:finalize (TOTP is not built, owner decision 3)"); _ = queue.next(); continue
                } else { XCTFail("\(fx.name): no client method for \(url)"); continue }
                if url.contains("passwordPolicy") { replayed += 1; continue }
                if status >= 400 { XCTAssertNotNil(error, "\(fx.name): \(url) answered \(status) and the client did not fail") }
                else if let error, !(url.contains("signInWithPassword") || url.contains("signInWithIdp")) { XCTFail("\(fx.name): \(url) failed with \(error)") }
                replayed += 1
            }
            XCTAssertTrue(queue.isEmpty, "\(fx.name): recorded requests were not all made")
        }
        XCTAssertGreaterThan(replayed, 55)
        XCTAssertLessThanOrEqual(skipped.count, 1, "\(skipped)")
    }

    final class Queue: @unchecked Sendable {
        private let lock = NSLock()
        private var items: [([String: Any], [String: Any])]
        init(_ i: [([String: Any], [String: Any])]) { items = i }
        func next() -> ([String: Any], [String: Any])? { lock.lock(); defer { lock.unlock() }; return items.isEmpty ? nil : items.removeFirst() }
        var isEmpty: Bool { lock.lock(); defer { lock.unlock() }; return items.isEmpty }
    }

    func testRecordedErrorsMapToTheClosedSetNeverToServerText() throws {
        var seen = Set<String>()
        for fx in try fixtures() {
            for s in fx.steps {
                guard let res = s.response, (res["status"] as! Int) >= 400, let body = res["body"] as? [String: Any] else { continue }
                if let e = body["error"] as? [String: Any], let m = e["message"] as? String {
                    let code = m.components(separatedBy: " : ")[0]
                    seen.insert(code)
                    let mapped = AuthError.fromServer(code: m, status: res["status"] as! Int)
                    XCTAssertNotEqual(mapped, .other, "\(fx.name): \(code) is not in the catalogue")
                }
            }
        }
        XCTAssertTrue(seen.isSuperset(of: ["EMAIL_EXISTS", "INVALID_LOGIN_CREDENTIALS", "TOO_MANY_ATTEMPTS_TRY_LATER", "USER_DISABLED", "CREDENTIAL_TOO_OLD_LOGIN_AGAIN", "TOKEN_EXPIRED", "USER_NOT_FOUND", "FEDERATED_USER_ID_ALREADY_LINKED"]), "\(seen)")
    }

    // MARK: the iOS Google flow (11.2) against ios-google-pkce.json

    func testTheAuthorizationURLAndCallbackMatchTheRecordedFlow() throws {
        let fx = try fixtures().first { $0.name == "ios-google-pkce.json" }!
        let world = fx.steps.compactMap(\.world).filter { $0["event"] as? String == "googleAuthorizeIos" }
        XCTAssertEqual(world.count, 2)
        let w = world[1]
        let r = w["random"] as! [String: String]
        let config = testConfig()
        let req = GoogleAuthRequest(clientId: config.googleClientId!, state: r["state"]!, nonce: r["nonce"]!, verifier: r["verifier"]!, startedAtMs: startMs)
        XCTAssertEqual(req.authorizationURL.absoluteString, w["url"] as? String, "the URL the client opens equals the recorded one byte for byte")
        let cb = URL(string: w["result"] as! String)!
        guard case .success(let code) = req.validateCallback(cb, nowMs: startMs + 1000) else { return XCTFail("the recorded callback is valid") }
        let recordedToken = fx.steps.compactMap(\.request).first { ($0["body"] as? String)?.contains(r["verifier"]!) == true }!
        XCTAssertEqual(formFields(recordedToken["body"] as! String), req.tokenRequest(code: code).fields)
        let idToken = (fx.steps.compactMap(\.response).first { ($0["body"] as? [String: Any])?["id_token"] != nil }!["body"] as! [String: Any])["id_token"] as! String
        XCTAssertNoThrow(try req.validateIdToken(idToken, nowSec: startMs / 1000), "the recorded Google token passes 4.3 for this client, nonce and time")
        XCTAssertEqual(config.googleRedirectURI, "com.googleusercontent.apps.100000000002-iosguidefake1:/oauth2redirect")
        // the second app has its own client: its token does not pass here
        let other = GoogleAuthRequest(clientId: controllerClientId, state: r["state"]!, nonce: r["nonce"]!, verifier: r["verifier"]!, startedAtMs: startMs)
        XCTAssertThrowsError(try other.validateIdToken(idToken, nowSec: startMs / 1000))
    }

    func testTheRecordedAppleTokenPassesForTheGuideAppAndNotForTheController() throws {
        let fx = try fixtures().first { $0.name == "apple-signin-and-revocation.json" }!
        let w = fx.steps.compactMap(\.world).first { $0["event"] as? String == "appleIdentityToken" }!
        let raw = w["rawNonce"] as! String, token = w["result"] as! String
        let req = AppleAuthRequest(rawNonce: raw, startedAtMs: startMs)
        XCTAssertNoThrow(try req.validateIdentityToken(token, bundleId: guideBundle, nowSec: startMs / 1000))
        XCTAssertThrowsError(try req.validateIdentityToken(token, bundleId: "dev.updraft.ios.controller", nowSec: startMs / 1000))
        XCTAssertEqual(JWT.parse(token)?.string("nonce"), req.hashedNonce)
        XCTAssertEqual(req.hashedNonce.count, 64)
    }
}
