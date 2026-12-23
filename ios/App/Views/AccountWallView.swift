import AccountKit
import SwiftUI

/// The `requireSignIn` wall (docs/ACCOUNTS-SPEC 7.1): one screen shown **instead of** the task input, never a check in a run path. It only explains and offers
/// the Account screen; it has no control that starts anything or grants a `StartPermit`. Stop, settings, the person's own data, sign-out and deletion stay
/// reachable from the other tabs and from here. The decision reads local state only and never waits for the network. A courtesy gate in client code, not a
/// security boundary. Not compiled locally; verified only by the macOS workflow.
struct AccountWallView: View {
    @ObservedObject var acct: AccountEnvironment
    @State private var showAccount = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: acct.s("account.wall.title")).font(.headline)
                    Text(verbatim: acct.s("account.wall.body"))
                    Button { showAccount = true } label: { Text(verbatim: acct.s("account.settings.signedOut")) }.buttonStyle(.borderedProminent)
                }
            }
            .navigationTitle(acct.s("account.title"))
            .sheet(isPresented: $showAccount) {
                NavigationStack { AccountView(acct: acct, onSignedIn: { showAccount = false }) }
            }
        }
    }
}

/// The content of a tab that starts something (a guide session, an explanation), or the wall in its place when the build asks for a sign-in and there is none.
/// With no account configuration `app.account` is nil and this is just the content.
struct WalledTab<Content: View>: View {
    @EnvironmentObject var app: AppEnvironment
    @ViewBuilder var content: () -> Content

    var body: some View {
        if let acct = app.account {
            WalledBody(acct: acct, content: content)
        } else {
            content()
        }
    }
}

private struct WalledBody<Content: View>: View {
    @ObservedObject var acct: AccountEnvironment
    @ViewBuilder var content: () -> Content
    var body: some View {
        let _ = acct.revision
        if acct.session.isWalled { AccountWallView(acct: acct) } else { content() }
    }
}

/// The row in Settings. Absent when no account is configured.
struct AccountSettingsRow: View {
    @ObservedObject var acct: AccountEnvironment

    var body: some View {
        let _ = acct.revision
        NavigationLink {
            AccountView(acct: acct, onSignedIn: nil)
        } label: {
            VStack(alignment: .leading) {
                Text(verbatim: acct.s("account.title"))
                if let email = acct.session.state.email { Text(verbatim: email).font(.footnote).foregroundStyle(.secondary) }
                else { Text(verbatim: acct.s("account.settings.signedOut")).font(.footnote).foregroundStyle(.secondary) }
            }
        }
    }
}

/// The last onboarding step when an account is configured (7): three choices of equal weight, the third being to go on without one.
struct AccountOnboardingChoices: View {
    @ObservedObject var acct: AccountEnvironment
    @State private var showAccount = false

    var body: some View {
        let _ = acct.revision
        if !acct.session.state.isSignedIn {
            VStack(alignment: .leading, spacing: 10) {
                Text(verbatim: acct.s("account.onboarding.title")).font(.headline)
                Text(verbatim: acct.s("account.onboarding.body")).font(.footnote)
                if acct.googleOffered {
                    Button { showAccount = true } label: { Text(verbatim: acct.s("account.google")).frame(maxWidth: .infinity, minHeight: 44) }.buttonStyle(.bordered)
                }
                Button { showAccount = true } label: { Text(verbatim: acct.s("account.useEmail")).frame(maxWidth: .infinity, minHeight: 44) }.buttonStyle(.bordered)
            }
            .sheet(isPresented: $showAccount) { NavigationStack { AccountView(acct: acct, onSignedIn: { showAccount = false }) } }
        }
    }
}

/// "Start using Updraft", or, when an account is configured and none is signed in, "Continue without an account": finishing onboarding is the same step either way.
struct AccountFinishLabel: View {
    @ObservedObject var acct: AccountEnvironment
    let normal: String
    var body: some View {
        let _ = acct.revision
        Text(verbatim: acct.session.state.isSignedIn ? normal : acct.s("account.continueWithout"))
    }
}
