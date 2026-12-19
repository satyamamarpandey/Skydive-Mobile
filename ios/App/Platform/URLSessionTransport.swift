import Foundation
import GuideCore

/// The one place the app opens a connection to a model provider. The URL was already checked by `Providers.assertBaseUrl`
/// inside `ProviderEncoder.build`; this class adds nothing to it and follows no redirect to another host.
/// Not compiled locally; verified only by the macOS workflow.
final class URLSessionTransport: NSObject, HTTPTransport, URLSessionTaskDelegate, @unchecked Sendable {
    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.ephemeral          // no cache, no cookies, nothing written to disk
        c.timeoutIntervalForRequest = 30
        c.timeoutIntervalForResource = 120
        c.waitsForConnectivity = false
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()

    func stream(_ spec: HTTPRequestSpec) -> AsyncThrowingStream<[UInt8], Error> {
        AsyncThrowingStream { continuation in
            guard let url = URL(string: spec.url) else { continuation.finish(throwing: ModelFailure("The address is not valid.")); return }
            var request = URLRequest(url: url)
            request.httpMethod = spec.method
            request.httpBody = Data(spec.body)
            for (k, v) in spec.headers { request.setValue(v, forHTTPHeaderField: k) }
            let task = Task {
                do {
                    let (bytes, response) = try await self.session.bytes(for: request)
                    guard let http = response as? HTTPURLResponse else { throw ModelFailure("No answer from the server.") }
                    if !(200..<300).contains(http.statusCode) {
                        var body: [UInt8] = []
                        for try await b in bytes { body.append(b); if body.count > 4_000 { break } }
                        throw HTTPStatusError(status: http.statusCode, body: body)
                    }
                    var chunk: [UInt8] = []
                    for try await b in bytes {
                        chunk.append(b)
                        if b == 0x0A || chunk.count >= 512 { continuation.yield(chunk); chunk.removeAll(keepingCapacity: true) }
                    }
                    if !chunk.isEmpty { continuation.yield(chunk) }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// A redirect is never followed: a provider that moves its API is a reason to update the app, not to send a key elsewhere.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
