import AccountKit
import AuthenticationServices
import SwiftUI

/// Sign in with Apple (docs/ACCOUNTS-SPEC 11.3, guideline 4.8), the native flow: `ASAuthorizationAppleIDRequest` with `requestedScopes = [.email]` (no name) and
/// `nonce` set to the hex SHA-256 of the raw nonce `AccountSession.beginApple` made; the result is the identity token and the authorization code, which go
/// back to the session (it checks 4.3 and hands Identity Toolkit the RAW nonce). Apple's own button, so Apple's style rules hold; it has the same size and
/// rank as the Google button. The other of the two files that import AuthenticationServices. Not compiled locally; verified only by the macOS workflow.
/// (device) items: the sheet, the private-relay address, and the revocation at deletion.
struct AppleSignInButton: View {
    @ObservedObject var acct: AccountEnvironment
    let purpose: FederatedPurpose
    var onResult: (AccountResult) -> Void
    @State private var hold: AuthLatch.Hold?

    var body: some View {
        SignInWithAppleButton(.continue) { request in
            hold = acct.credentialRequestStarted("apple")
            request.requestedScopes = [.email]
            request.nonce = acct.session.beginApple(purpose: purpose)?.hashedNonce
        } onCompletion: { result in
            let h = hold; hold = nil
            switch result {
            case .failure(let e):
                acct.session.abandonFederated()
                if let h { acct.credentialRequestEnded(h) }
                onResult(.failure((e as? ASAuthorizationError)?.code == .canceled ? .cancelled : .other))
            case .success(let auth):
                guard let cred = auth.credential as? ASAuthorizationAppleIDCredential, let tokenData = cred.identityToken, let token = String(data: tokenData, encoding: .utf8) else {
                    acct.session.abandonFederated()
                    if let h { acct.credentialRequestEnded(h) }
                    onResult(.failure(.rejectedSignIn)); return
                }
                let code = cred.authorizationCode.flatMap { String(data: $0, encoding: .utf8) }
                Task { @MainActor in
                    let r = await acct.session.completeApple(identityToken: token, authorizationCode: code)
                    if let h { acct.credentialRequestEnded(h) }
                    acct.changed()
                    onResult(r)
                }
            }
        }
        .signInWithAppleButtonStyle(.black)
        .frame(height: 44)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier("apple-sign-in-button")
    }
}
