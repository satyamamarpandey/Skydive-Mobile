import Foundation

// Talking to a model: the app supplies an `HTTPTransport` (URLSession); everything else (request building, SSE, per-provider
// decoding, retry without speed hints, key redaction) is here and runs on Linux with a fake transport.

/// A non-2xx answer. The body is what the server said, for the message (never shown without `Providers.redact`).
public struct HTTPStatusError: Error, Equatable, Sendable {
    public let status: Int
    public let body: [UInt8]
    public init(status: Int, body: [UInt8]) { self.status = status; self.body = body }
}

/// Opens one HTTPS request and streams the response body. Throws `HTTPStatusError` for a non-2xx status.
public protocol HTTPTransport: Sendable {
    func stream(_ spec: HTTPRequestSpec) -> AsyncThrowingStream<[UInt8], Error>
}

/// Why a model call failed, in words that are safe to show: the key is already redacted.
public struct ModelFailure: Error, Equatable, CustomStringConvertible, Sendable {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// One streamed reply: text pieces as they arrive.
public protocol ModelClient: Sendable {
    func stream(_ cfg: ProviderConfig, _ req: ModelRequest) -> AsyncThrowingStream<String, Error>
}

public struct ProviderModelClient: ModelClient {
    private let transport: HTTPTransport
    private let localizer: Localizer
    public init(transport: HTTPTransport, localizer: Localizer = .english) { self.transport = transport; self.localizer = localizer }

    public func stream(_ cfg: ProviderConfig, _ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
        let transport = self.transport, localizer = self.localizer
        return AsyncThrowingStream { cont in
            let task = Task {
                do {
                    var spec = try ProviderEncoder.build(cfg, req, localizer)
                    var retried = false
                    while true {
                        var sse = SSEParser()
                        var dec = StreamDecoder(provider: cfg.provider, key: cfg.key)
                        do {
                            for try await chunk in transport.stream(spec) {
                                try Task.checkCancellation()
                                for payload in sse.feed(chunk) { if let t = try dec.decode(payload) { cont.yield(t) } }
                            }
                            for payload in sse.finish() { if let t = try dec.decode(payload) { cont.yield(t) } }
                            cont.finish()
                            return
                        } catch let e as HTTPStatusError {
                            // a server that rejects the speed hints gets the plain body once
                            if e.status == 400, !retried, spec.body != spec.bodyWithoutHints { spec.body = spec.bodyWithoutHints; retried = true; continue }
                            let host = Providers.providerHost(cfg.provider, cfg.baseUrl)
                            throw ModelFailure(ProviderEncoder.failureMessage(status: e.status, host: host, body: e.body, key: cfg.key))
                        }
                    }
                } catch is CancellationError {
                    cont.finish(throwing: CancellationError())
                } catch let e as ModelFailure {
                    cont.finish(throwing: e)
                } catch {
                    cont.finish(throwing: ModelFailure(Providers.redact("\(error)", cfg.key)))
                }
            }
            cont.onTermination = { _ in task.cancel() }
        }
    }
}

/// The demo provider (no key, no network): a scripted answer in the Guide grammar, so a reviewer can try every screen.
public struct DemoModelClient: ModelClient {
    public init() {}

    public func stream(_ cfg: ProviderConfig, _ req: ModelRequest) -> AsyncThrowingStream<String, Error> {
        let text = Self.script(for: req)
        return AsyncThrowingStream { cont in
            // a few pieces, so the streaming path is exercised the same way as with a real provider
            var rest = Substring(text)
            while !rest.isEmpty { let n = min(24, rest.count); cont.yield(String(rest.prefix(n))); rest = rest.dropFirst(n) }
            cont.finish()
        }
    }

    /// "Screen: 390x844" or "... pixels" in the last user message gives the size; the points sit at fixed fractions of it.
    static func script(for req: ModelRequest) -> String {
        let last = req.messages.last(where: { $0.role == "user" })?.content ?? ""
        guard let size = size(in: last) else {
            return "say \"This is the demo. Add a provider in Settings for real answers.\"\nanswer \"This is the offline demo. It cannot read your screen. Choose a provider in Settings and paste your key to get real answers.\"\ndone \"demo\"\n"
        }
        func n(_ v: Double) -> String { String(Int(v.rounded())) }
        let (w, h) = size
        return """
        say "This is the demo. Here is where a real answer would point."
        point \(n(w * 0.5)) \(n(h * 0.2)) "Demo spot"
        step 1 \(n(w * 0.5)) \(n(h * 0.2)) "First"
        step 2 \(n(w * 0.5)) \(n(h * 0.6)) "Then"
        answer "1. Look at the first mark near the top.\\n2. Then the second mark in the middle.\\nThis is the offline demo: add a provider in Settings for real answers."
        done "demo"

        """
    }

    static func size(in text: String) -> (Double, Double)? {
        let u = Array(text.unicodeScalars)
        var i = 0
        func number(_ from: Int) -> (Double, Int)? {
            var j = from
            while j < u.count, (u[j].value >= 48 && u[j].value <= 57) { j += 1 }
            guard j > from, let v = Double(String(String.UnicodeScalarView(u[from..<j]))) else { return nil }
            return (v, j)
        }
        while i < u.count {
            if u[i].value >= 48 && u[i].value <= 57, let (w, j) = number(i), j < u.count, u[j] == "x", let (h, k) = number(j + 1), w >= 50, h >= 50 { _ = k; return (w, h) }
            i += 1
        }
        return nil
    }
}
