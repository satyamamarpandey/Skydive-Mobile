import AccountKit
import Foundation

/// The one place the account code opens a connection (ACCOUNTS-SPEC AC5, 11.1): an ephemeral session (no cookies, no cache, nothing on disk), a delegate
/// that refuses every redirect, 15 s, no waiting for connectivity, and at most 64 KiB of answer. `AuthAPI` only hands it URLs on the three fixed hosts;
/// this class checks that again and checks that the answer came from the same host. Not compiled locally; verified only by the macOS workflow.
final class URLSessionAuthTransport: NSObject, AuthTransport, URLSessionTaskDelegate, @unchecked Sendable {
    private lazy var session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil
        c.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        c.httpCookieStorage = nil
        c.httpShouldSetCookies = false
        c.timeoutIntervalForRequest = 15
        c.timeoutIntervalForResource = 30
        c.waitsForConnectivity = false
        c.tlsMinimumSupportedProtocolVersion = .TLSv12
        return URLSession(configuration: c, delegate: self, delegateQueue: nil)
    }()

    func send(_ request: AuthRequest) async throws -> AuthResponse {
        guard AuthHosts.isAllowed(request.url), let url = URL(string: request.url) else { throw AuthTransportError.offline }
        var r = URLRequest(url: url)
        r.httpMethod = request.method
        r.httpBody = request.body
        for (k, v) in request.headers { r.setValue(v, forHTTPHeaderField: k) }
        do {
            let (bytes, response) = try await session.bytes(for: r)
            guard let http = response as? HTTPURLResponse, http.url?.host == url.host else { throw AuthTransportError.redirected }
            var body = Data()
            for try await b in bytes {
                body.append(b)
                if body.count > AuthLimits.maxResponseBytes { throw AuthTransportError.tooLarge }
            }
            return AuthResponse(status: http.statusCode, body: body)
        } catch let e as AuthTransportError {
            throw e
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw AuthTransportError.offline
        }
    }

    /// A redirect is never followed (AC5): the 3xx answer itself is returned, and `AuthAPI` treats it as a failure.
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
