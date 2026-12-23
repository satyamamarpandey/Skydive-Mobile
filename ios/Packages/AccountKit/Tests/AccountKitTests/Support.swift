import Foundation
import XCTest
@testable import AccountKit

enum Repo {
    static let root: URL = {
        var u = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 { u.deleteLastPathComponent() } // file, AccountKitTests, Tests, AccountKit, Packages, ios
        return u
    }()
    static let fixtures = root.appendingPathComponent("shared/fixtures/accounts")
    static let packageSources = root.appendingPathComponent("ios/Packages/AccountKit/Sources/AccountKit")
    static func text(_ rel: String) throws -> String { try String(contentsOf: root.appendingPathComponent(rel), encoding: .utf8) }
}

let testProject = "updraft-fake-1"
let testApiKey = "AIzaFakeKeyFakeKeyFakeKeyFakeKeyFakeKey"
let guideClientId = "100000000002-iosguidefake1.apps.googleusercontent.com"
let controllerClientId = "100000000003-ioscontrollerfake.apps.googleusercontent.com"
let guideBundle = "dev.updraft.ios"
let startMs = 1798016400000.0

func testConfig(google: Bool = true, apple: Bool = true, requireSignIn: Bool = false, bundle: String = guideBundle, clientId: String = guideClientId) -> AccountConfig {
    AccountConfig(projectId: testProject, apiKey: testApiKey, googleClientId: google ? clientId : nil, apple: apple, requireSignIn: requireSignIn, bundleId: bundle)!
}

final class TestClock: AccountClock, @unchecked Sendable {
    private let lock = NSLock()
    private var t: Double
    private(set) var sleeps: [Double] = []
    init(_ start: Double = startMs) { t = start }
    var nowMs: Double { lock.lock(); defer { lock.unlock() }; return t }
    func advance(_ ms: Double) { lock.lock(); t += ms; lock.unlock() }
    func sleep(ms: Double) async { lock.withLock { t += ms; sleeps.append(ms) } }
}

/// Deterministic "random" bytes: SHA-256 of a counter.
final class CountingRandom: RandomSource, @unchecked Sendable {
    private let lock = NSLock()
    private var n = 0
    private let seed: String
    init(_ seed: String = "seed") { self.seed = seed }
    func bytes(_ count: Int) -> [UInt8] {
        lock.lock(); n += 1; let k = n; lock.unlock()
        var out: [UInt8] = []
        var i = 0
        while out.count < count { out += SHA256.hash("\(seed)|\(k)|\(i)"); i += 1 }
        return Array(out.prefix(count))
    }
}

struct FixedRandom: RandomSource {
    let byte: UInt8
    func bytes(_ count: Int) -> [UInt8] { [UInt8](repeating: byte, count: count) }
}

// MARK: JWT builders (a header that says RS256, a payload, a made-up signature: the clients check no signature, 4.3)

func b64(_ obj: [String: Any]) -> String { Base64URL.encode((try? JSONSerialization.data(withJSONObject: obj, options: [.sortedKeys])) ?? Data()) }

func makeJWT(_ claims: [String: Any], header: [String: Any] = ["alg": "RS256", "kid": "k1", "typ": "JWT"], signature: String = "c2ln") -> String {
    "\(b64(header)).\(b64(claims)).\(signature)"
}

func googleToken(sub: String = "g-1", email: String = "user@gmail.com", clientId: String = guideClientId, nonce: String, nowSec: Double = startMs / 1000,
                 overrides: [String: Any?] = [:]) -> String {
    var c: [String: Any] = ["iss": "https://accounts.google.com", "aud": clientId, "azp": clientId, "sub": sub, "email": email, "email_verified": true,
                            "iat": nowSec, "exp": nowSec + 3600, "nonce": nonce]
    for (k, v) in overrides { if let v { c[k] = v } else { c[k] = nil } }
    return makeJWT(c)
}

func appleToken(sub: String = "apple-1", email: String = "x@privaterelay.appleid.com", bundle: String = guideBundle, rawNonce: String, nowSec: Double = startMs / 1000,
                overrides: [String: Any?] = [:]) -> String {
    var c: [String: Any] = ["iss": "https://appleid.apple.com", "aud": bundle, "sub": sub, "email": email, "iat": nowSec, "exp": nowSec + 3600,
                            "nonce": SHA256.hex(SHA256.hash(rawNonce))]
    for (k, v) in overrides { if let v { c[k] = v } else { c[k] = nil } }
    return makeJWT(c)
}

// MARK: a transport that answers from a closure and records everything it was asked

final class ScriptedTransport: AuthTransport, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [AuthRequest] = []
    var handler: @Sendable (AuthRequest) async throws -> AuthResponse
    init(_ handler: @escaping @Sendable (AuthRequest) async throws -> AuthResponse) { self.handler = handler }
    var requests: [AuthRequest] { lock.lock(); defer { lock.unlock() }; return log }
    func send(_ request: AuthRequest) async throws -> AuthResponse {
        lock.withLock { log.append(request) }
        return try await handler(request)
    }
}

func jsonData(_ o: Any) -> Data { (try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])) ?? Data() }
func bodyJSON(_ r: AuthRequest) -> [String: Any] { ((try? JSONSerialization.jsonObject(with: r.body ?? Data())) as? [String: Any]) ?? [:] }
func path(of r: AuthRequest) -> String {
    let c = URLComponents(string: r.url)!
    return c.host! + c.path
}

/// `XCTAssertEqual` for an expression that awaits: call it as `await AEq(await? ...)`: the autoclosure is async, so one `await` in front covers it.
func AEq<T: Equatable>(_ actual: @autoclosure () async throws -> T, _ expected: @autoclosure () -> T, _ message: String = "", file: StaticString = #filePath, line: UInt = #line) async {
    do { let a = try await actual(); XCTAssertEqual(a, expected(), message, file: file, line: line) } catch { XCTFail("threw \(error). \(message)", file: file, line: line) }
}
