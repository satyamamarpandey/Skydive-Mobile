import Foundation
@testable import GuideCore

/// A transport that plays back scripted bodies (or a status error) and records what it was asked.
final class FakeTransport: HTTPTransport, @unchecked Sendable {
    enum Script { case body([UInt8]), status(Int, String) }
    private let lock = NSLock()
    private var scripts: [Script]
    private(set) var requests: [HTTPRequestSpec] = []
    init(_ scripts: [Script]) { self.scripts = scripts }

    func stream(_ spec: HTTPRequestSpec) -> AsyncThrowingStream<[UInt8], Error> {
        lock.lock(); requests.append(spec); let s = scripts.isEmpty ? Script.body([]) : scripts.removeFirst(); lock.unlock()
        return AsyncThrowingStream { c in
            switch s {
            case .body(let b): c.yield(Array(b.prefix(40))); if b.count > 40 { c.yield(Array(b.dropFirst(40))) }; c.finish()
            case .status(let code, let text): c.finish(throwing: HTTPStatusError(status: code, body: Array(text.utf8)))
            }
        }
    }
}

/// A model that answers with fixed text (in pieces) or fails.
final class ScriptedModel: ModelClient, @unchecked Sendable {
    private let lock = NSLock()
    private var replies: [Result<String, Error>]
    private(set) var requests: [ModelRequest] = []
    init(_ replies: [Result<String, Error>]) { self.replies = replies }
    convenience init(_ text: String) { self.init([.success(text)]) }

    func stream(_ cfg: ProviderConfig, _ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
        lock.lock(); requests.append(req); let r = replies.isEmpty ? Result<String, Error>.success("") : replies.removeFirst(); lock.unlock()
        return AsyncThrowingStream { c in
            switch r {
            case .success(let t): var rest = Substring(t); while !rest.isEmpty { let n = Swift.min(7, rest.count); c.yield(String(rest.prefix(n))); rest = rest.dropFirst(n) }; c.finish()
            case .failure(let e): c.finish(throwing: e)
            }
        }
    }
    var count: Int { lock.lock(); defer { lock.unlock() }; return requests.count }
}

enum TestJPEG {
    /// Not a decodable picture: the two start-of-image bytes and padding, which is all the core checks.
    static func bytes(_ n: Int = 64) -> [UInt8] { [0xFF, 0xD8, 0xFF] + [UInt8](repeating: 7, count: Swift.max(0, n - 3)) }
    static func frame(w: Int = 390, h: Int = 844, bytes n: Int = 64) -> Frame { Frame(jpeg: bytes(n), width: w, height: h) }
}

struct Env {
    let kv = InMemoryKeyValueStore()
    let secrets = InMemorySecretStore()
    let clock = FakeClock(1_000)
    var settings: SettingsStore { SettingsStore(store: kv) }
}
