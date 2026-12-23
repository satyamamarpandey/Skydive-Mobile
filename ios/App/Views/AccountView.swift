import AccountKit
import SwiftUI

/// The Account screen (docs/ACCOUNTS-SPEC 11.1): sign in or create an account, check your email, and, signed in, the methods, a new password, sign-out and
/// deletion. While it is on screen the account latch is held: nothing acts, nothing listens and no frame is read (AC8, AC12). It exists only in a build
/// with an account configuration. Every string is `Text(verbatim:)`; no link is ever opened (the email links open in the person's own mail app).
/// Not compiled locally; verified only by the macOS workflow.
struct AccountView: View {
    @ObservedObject var acct: AccountEnvironment
    /// After a sign-in from onboarding or the wall: close the screen.
    var onSignedIn: (() -> Void)?
    @State private var hold: AuthLatch.Hold?

    var body: some View {
        let _ = acct.revision
        Form {
            Section {
                Text(verbatim: acct.s("account.about")).font(.footnote)
                Text(verbatim: acct.s("account.listening")).font(.footnote).foregroundStyle(.secondary)
            }
            switch acct.session.state {
            case .signedOut: AccountSignInPanel(acct: acct, onSignedIn: onSignedIn)
            case .pending(let email): AccountPendingPanel(acct: acct, email: email)
            case .signedIn(let info): AccountSignedInPanel(acct: acct, info: info)
            }
        }
        .navigationTitle(acct.s("account.title"))
        .onAppear { if hold == nil { hold = acct.screenOpened() } }
        .onDisappear { if let h = hold { acct.cancelGoogle(); acct.screenClosed(h); hold = nil } }
    }
}

/// A password the person types: a secure field, with a show and hide control. Never filled by voice, never spoken, never part of anything we read back.
struct AccountPasswordField: View {
    let title: String
    @Binding var text: String
    var isNew = false
    @ObservedObject var acct: AccountEnvironment
    @State private var shown = false

    var body: some View {
        HStack {
            if shown {
                TextField(title, text: $text).textInputAutocapitalization(.never).autocorrectionDisabled().textContentType(isNew ? .newPassword : .password)
            } else {
                SecureField(title, text: $text).textInputAutocapitalization(.never).autocorrectionDisabled().textContentType(isNew ? .newPassword : .password)
            }
            Button { shown.toggle() } label: { Image(systemName: shown ? "eye.slash" : "eye") }
                .buttonStyle(.borderless).accessibilityLabel(acct.s(shown ? "account.password.hide" : "account.password.show"))
        }
    }
}

/// One sentence, in the colour of its kind.
struct AccountMessage: View {
    let text: String
    var good = false
    var body: some View { if !text.isEmpty { Text(verbatim: text).font(.footnote).foregroundStyle(good ? Color.secondary : Color.red) } }
}

private struct AccountSignInPanel: View {
    @ObservedObject var acct: AccountEnvironment
    var onSignedIn: (() -> Void)?
    enum Mode: Hashable { case signIn, signUp, reset }
    @State private var mode: Mode = .signIn
    @State private var email = ""
    @State private var password = ""
    @State private var message = ""
    @State private var good = false
    @State private var busy = false

    var body: some View {
        Section {
            if mode != .reset {
                Picker(selection: $mode) {
                    Text(verbatim: acct.s("account.mode.signIn")).tag(Mode.signIn)
                    Text(verbatim: acct.s("account.mode.signUp")).tag(Mode.signUp)
                } label: { Text(verbatim: acct.s("account.title")) }
                .pickerStyle(.segmented)
            } else {
                Text(verbatim: acct.s("account.reset.title")).font(.headline)
            }
            TextField(acct.s("account.email"), text: $email).textContentType(.username).keyboardType(.emailAddress)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            if mode != .reset { AccountPasswordField(title: acct.s("account.password"), text: $password, isNew: mode == .signUp, acct: acct) }
            if mode == .signUp { Text(verbatim: acct.s("account.password.advice", ["min": "12"])).font(.footnote).foregroundStyle(.secondary) }
            switch mode {
            case .signIn: Button { run { await signIn() } } label: { Text(verbatim: acct.s("account.signIn.button")) }.buttonStyle(.borderedProminent).disabled(busy || email.isEmpty || password.isEmpty)
            case .signUp: Button { run { await signUp() } } label: { Text(verbatim: acct.s("account.signUp.button")) }.buttonStyle(.borderedProminent).disabled(busy || email.isEmpty || password.isEmpty)
            case .reset:
                Button { run { await reset() } } label: { Text(verbatim: acct.s("account.reset.send")) }.buttonStyle(.borderedProminent).disabled(busy || email.isEmpty)
                Text(verbatim: acct.s("account.reset.note")).font(.footnote).foregroundStyle(.secondary)
            }
            if mode == .signIn { Button { mode = .reset; message = "" } label: { Text(verbatim: acct.s("account.forgot")) }.buttonStyle(.borderless) }
            if mode == .reset { Button { mode = .signIn; message = "" } label: { Text(verbatim: acct.s("account.mode.signIn")) }.buttonStyle(.borderless) }
            AccountMessage(text: busy ? acct.s("account.working") : message, good: good || busy)
        }
        if mode != .reset, acct.googleOffered || acct.appleOffered {
            Section {
                if acct.googleOffered {
                    Button { run { await google() } } label: { Text(verbatim: acct.s("account.google")).frame(maxWidth: .infinity, minHeight: 44) }.buttonStyle(.bordered).disabled(busy)
                }
                if acct.appleOffered {
                    AppleSignInButton(acct: acct, purpose: .signIn) { r in finish(r) }
                }
                if acct.appleOffered { Text(verbatim: acct.s("account.apple.note")).font(.footnote).foregroundStyle(.secondary) }
            } header: { Text(verbatim: acct.s("account.or")) }
        }
        Section { Text(verbatim: acct.s("account.neverAsk")).font(.footnote).foregroundStyle(.secondary) }
    }

    private func run(_ body: @escaping () async -> Void) { busy = true; message = ""; Task { await body(); busy = false } }

    private func signIn() async { finish(await acct.session.signIn(email: email, password: password)) }
    private func signUp() async { finish(await acct.session.signUp(email: email, password: password)) }
    private func google() async { finish(await acct.continueWithGoogle(purpose: .signIn)) }
    private func reset() async {
        switch await acct.session.requestPasswordReset(email: email) {
        case .success: message = acct.s("account.reset.sent"); good = true
        case .failure(let e): message = acct.errorText(e); good = false
        }
    }

    private func finish(_ r: AccountResult) {
        acct.changed()
        switch r {
        case .success: password = ""; good = true; message = ""; if acct.session.state.isSignedIn { onSignedIn?() }
        case .failure(let e): good = false; message = e == .cancelled ? "" : acct.errorText(e)
        }
    }
}

private struct AccountPendingPanel: View {
    @ObservedObject var acct: AccountEnvironment
    let email: String
    @State private var message = ""
    @State private var good = false
    @State private var busy = false
    @State private var another = false
    @State private var password = ""

    var body: some View {
        Section {
            Text(verbatim: acct.s("account.pending.title")).font(.headline)
            Text(verbatim: acct.s("account.pending.body", ["email": email]))
            Button { run { await verify() } } label: { Text(verbatim: acct.s("account.pending.verified")) }.buttonStyle(.borderedProminent).disabled(busy)
            Button { run { await resend() } } label: { Text(verbatim: acct.s("account.pending.resend")) }.buttonStyle(.bordered).disabled(busy)
            AccountMessage(text: message, good: good)
        }
        Section {
            if another {
                Text(verbatim: acct.s("account.pending.another.note")).font(.footnote)
                AccountPasswordField(title: acct.s("account.password"), text: $password, acct: acct)
                Button(role: .destructive) { run { await discard() } } label: { Text(verbatim: acct.s("account.pending.another")) }.disabled(busy || password.isEmpty)
            } else {
                Button { another = true } label: { Text(verbatim: acct.s("account.pending.another")) }
            }
            Button(role: .destructive) { acct.session.signOut() } label: { Text(verbatim: acct.s("account.signOut")) }
        }
    }

    private func run(_ body: @escaping () async -> Void) { busy = true; message = ""; Task { await body(); busy = false; acct.changed() } }
    private func verify() async {
        switch await acct.session.checkVerification() {
        case .success(.stillUnverified): message = acct.s("account.pending.still"); good = true
        case .success: break
        case .failure(let e): message = acct.errorText(e); good = false
        }
    }
    private func resend() async {
        switch await acct.session.resendVerification() {
        case .success: message = acct.s("account.pending.sent"); good = true
        case .failure(let e): message = acct.errorText(e); good = false
        }
    }
    private func discard() async {
        if case .failure(let e) = await acct.session.discardPendingAccount(password: password) { message = acct.errorText(e); good = false }
        password = ""
    }
}
