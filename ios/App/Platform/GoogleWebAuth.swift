import AccountKit
import AuthenticationServices
import Foundation
import UIKit

/// The Google credential step on iOS (docs/ACCOUNTS-SPEC 11.2, K8): `ASWebAuthenticationSession` with the reversed client id as callback scheme and an
/// **ephemeral** web session, so there is never a one-tap "continue as" row and Google asks for the password, which the controller never types (H5).
/// No `WKWebView` (Google refuses embedded user agents). No scheme is registered in Info.plist and neither app implements an open-URL handler for it:
/// the callback arrives only in this session's completion handler, so another app that registers the same scheme receives nothing from this flow
/// (a scan test checks it). One of two files that import AuthenticationServices. Not compiled locally; verified only by the macOS workflow.
/// (device) item: the owner must see step 3 of 11.2 succeed once on a phone before phase IA3 is called done.
@MainActor
final class GoogleWebAuth: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var running: ASWebAuthenticationSession?

    /// Opens Google's page for `url` and returns the callback URL. Cancelling the sheet is `AuthError.cancelled`.
    func authenticate(url: URL, callbackScheme: String) async throws -> URL {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<URL, Error>) in
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: callbackScheme) { [weak self] callback, error in
                Task { @MainActor in self?.running = nil }
                if let callback { c.resume(returning: callback); return }
                if let e = error as? ASWebAuthenticationSessionError, e.code == .canceledLogin { c.resume(throwing: AuthError.cancelled); return }
                c.resume(throwing: AuthError.other)
            }
            session.prefersEphemeralWebBrowserSession = true
            session.presentationContextProvider = self
            running = session
            if !session.start() { running = nil; c.resume(throwing: AuthError.unavailable) }
        }
    }

    /// The account screen went away or the app stopped the flow: the sheet closes and nothing arrives.
    func cancel() { running?.cancel(); running = nil }

    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            return scenes.flatMap(\.windows).first { $0.isKeyWindow } ?? scenes.first.flatMap { $0.windows.first } ?? ASPresentationAnchor()
        }
    }
}
