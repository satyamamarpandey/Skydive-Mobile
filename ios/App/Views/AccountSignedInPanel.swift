import AccountKit
import SwiftUI

/// The Account screen while signed in (3.5, 3.6, 3.7): who, the existing-account notice, the methods, the sensitive actions behind a fresh confirmation,
/// sign-out and deletion. Not compiled locally; verified only by the macOS workflow.
struct AccountSignedInPanel: View {
    @ObservedObject var acct: AccountEnvironment
    let info: AccountInfo
    @State private var message = ""
    @State private var good = false
    @State private var busy = false
    @State private var confirmed = false
    @State private var showDelete = false
    @State private var fresh = false
    @State private var currentPassword = ""
    @State private var newPassword = ""
    @State private var addPassword = ""

    var body: some View {
        Section {
            Text(verbatim: acct.s("account.signedInAs", ["email": info.email])).font(.headline)
            if !info.emailVerified { Text(verbatim: acct.s("account.notVerified")).font(.footnote).foregroundStyle(.orange) }
        }
        if let notice = acct.session.notice { noticeBanner(notice) }
        Section {
            ForEach(info.providerIds, id: \.self) { id in
                HStack {
                    Text(verbatim: AccountStrings.methodName(id))
                    Spacer()
                    if info.providerIds.count > 1 {
                        Button(role: .destructive) { run { await remove(id) } } label: { Text(verbatim: acct.s("account.remove")) }.buttonStyle(.borderless).disabled(busy)
                    }
                }
            }
        } header: { Text(verbatim: acct.s("account.methods")) }
        Section {
            if confirmed {
                Text(verbatim: acct.s("account.reauth.done")).font(.footnote).foregroundStyle(.secondary)
            } else {
                Text(verbatim: acct.s("account.delete.confirmWith")).font(.footnote)
                if info.providerIds.contains("password") {
                    AccountPasswordField(title: acct.s("account.password.current"), text: $currentPassword, acct: acct)
                    Button { run { await reauthWithPassword() } } label: { Text(verbatim: acct.s("account.mode.signIn")) }.buttonStyle(.bordered).disabled(busy || currentPassword.isEmpty)
                }
                if info.providerIds.contains("google.com"), acct.googleOffered {
                    Button { run { await reauthWithGoogle() } } label: { Text(verbatim: acct.s("account.google")).frame(maxWidth: .infinity, minHeight: 44) }.buttonStyle(.bordered).disabled(busy)
                }
                if info.providerIds.contains("apple.com"), acct.appleOffered {
                    AppleSignInButton(acct: acct, purpose: .reauthenticate) { r in handleReauth(r) }
                }
            }
            AccountMessage(text: busy ? acct.s("account.working") : message, good: good || busy)
        }
        if confirmed {
            Section {
                if info.providerIds.contains("password") {
                    AccountPasswordField(title: acct.s("account.password.new"), text: $newPassword, isNew: true, acct: acct)
                    Text(verbatim: acct.s("account.password.advice", ["min": "12"])).font(.footnote).foregroundStyle(.secondary)
                    Button { run { await changePassword() } } label: { Text(verbatim: acct.s("account.changePassword")) }.disabled(busy || newPassword.isEmpty)
                } else if info.emailVerified {
                    AccountPasswordField(title: acct.s("account.password.new"), text: $addPassword, isNew: true, acct: acct)
                    Button { run { await addPasswordMethod() } } label: { Text(verbatim: acct.s("account.add.password")) }.disabled(busy || addPassword.isEmpty)
                }
                if !info.providerIds.contains("google.com"), acct.googleOffered {
                    Button { run { await link { await acct.continueWithGoogle(purpose: .link) } } } label: { Text(verbatim: acct.s("account.add.google")) }.disabled(busy)
                }
                if !info.providerIds.contains("apple.com"), acct.appleOffered {
                    AppleSignInButton(acct: acct, purpose: .link) { r in handleLink(r, name: "apple.com") }
                }
            }
        }
        Section {
            if !info.providerIds.contains("password") { Text(verbatim: acct.s("account.signOutEverywhere")).font(.footnote).foregroundStyle(.secondary) }
            if info.providerIds.contains("apple.com") { Text(verbatim: acct.s("account.apple.note")).font(.footnote).foregroundStyle(.secondary) }
            Button { acct.session.signOut() } label: { Text(verbatim: acct.s("account.signOut")) }
            Button(role: .destructive) { fresh = false; showDelete = true } label: { Text(verbatim: acct.s("account.delete.title")) }
        }
        .sheet(isPresented: $showDelete) { AccountDeleteSheet(acct: acct, info: info, fresh: fresh, confirmed: confirmed) }
        .onAppear { Task { _ = await acct.session.loadAccount(); acct.changed() } }
    }

    @ViewBuilder private func noticeBanner(_ n: ExistingAccountNotice) -> some View {
        Section {
            Text(verbatim: acct.s("account.notice.title")).font(.headline)
            if let ms = n.createdAtMs {
                Text(verbatim: acct.s("account.notice.body", ["date": Date(timeIntervalSince1970: ms / 1000).formatted(date: .abbreviated, time: .omitted)]))
            } else { Text(verbatim: acct.s("account.notice.bodyNoDate")) }
            ForEach(n.methods, id: \.providerId) { m in
                Text(verbatim: m.usedHere ? "\(AccountStrings.methodName(m.providerId)): \(acct.s("account.method.usedHere"))" : "\(AccountStrings.methodName(m.providerId)): \(acct.s("account.method.notHere"))")
                    .font(.footnote).foregroundStyle(m.usedHere ? Color.primary : Color.orange)
            }
            Button { acct.session.dismissNotice(); acct.changed() } label: { Text(verbatim: acct.s("account.notice.mine")) }.buttonStyle(.bordered)
            if n.methods.contains(where: { $0.providerId == "password" && !$0.usedHere }) {
                Button { run { await sendReset() } } label: { Text(verbatim: acct.s("account.notice.reset")) }.buttonStyle(.bordered).disabled(busy)
            }
            Button(role: .destructive) { fresh = true; showDelete = true } label: { Text(verbatim: acct.s("account.notice.fresh")) }.buttonStyle(.bordered)
            Text(verbatim: acct.s("account.notice.fresh.body")).font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func run(_ body: @escaping () async -> Void) { busy = true; message = ""; Task { await body(); busy = false; acct.changed() } }
    private func show(_ r: AccountResult, ok: String = "") {
        switch r {
        case .success: message = ok; good = true
        case .failure(let e): message = e == .cancelled ? "" : acct.errorText(e); good = false
        }
    }
    private func reauthWithPassword() async { let r = await acct.session.reauthenticate(password: currentPassword); currentPassword = ""; handleReauth(r) }
    private func reauthWithGoogle() async { handleReauth(await acct.continueWithGoogle(purpose: .reauthenticate)) }
    private func handleReauth(_ r: AccountResult) { if case .success = r { confirmed = true; message = "" } else { show(r) }; acct.changed() }
    private func changePassword() async {
        let r = await acct.session.changePassword(to: newPassword); newPassword = ""
        show(r, ok: acct.s("account.password.changed")); if case .failure(.needsFreshSignIn) = r { confirmed = false }
    }
    private func addPasswordMethod() async {
        let r = await acct.session.addPassword(addPassword); addPassword = ""
        show(r, ok: acct.s("account.link.added", ["method": AccountStrings.methodName("password")]))
    }
    private func link(_ f: () async -> AccountResult) async { let r = await f(); handleLink(r, name: "google.com") }
    private func handleLink(_ r: AccountResult, name: String) { show(r, ok: acct.s("account.link.added", ["method": AccountStrings.methodName(name)])); if case .failure(.needsFreshSignIn) = r { confirmed = false }; acct.changed() }
    private func remove(_ id: String) async {
        let r = await acct.session.unlink(providerId: id)
        show(r, ok: acct.s("account.link.removed", ["method": AccountStrings.methodName(id)]))
        if case .success(.unlinked(_, true)) = r { message = acct.s("account.delete.appleFailed"); good = false }
        if case .failure(.needsFreshSignIn) = r { confirmed = false }
    }
    private func sendReset() async { show(await acct.session.sendResetToOwnAddress(), ok: acct.s("account.reset.sent")) }
}

/// Deletion (3.7): what is deleted and what is not, a fresh confirmation by a method of this account, then `accounts:delete`. Offline it says so.
struct AccountDeleteSheet: View {
    @ObservedObject var acct: AccountEnvironment
    let info: AccountInfo
    let fresh: Bool
    @State var confirmed: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var message = ""
    @State private var busy = false
    @State private var done = false

    init(acct: AccountEnvironment, info: AccountInfo, fresh: Bool, confirmed: Bool) {
        self.acct = acct; self.info = info; self.fresh = fresh; _confirmed = State(initialValue: confirmed)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: acct.s("account.delete.body"))
                    if fresh { Text(verbatim: acct.s("account.notice.fresh.body")).font(.footnote).foregroundStyle(.secondary) }
                }
                if done {
                    Section {
                        Text(verbatim: acct.s("account.delete.done")).font(.headline)
                        if !message.isEmpty { Text(verbatim: message).font(.footnote) }
                        Button { dismiss() } label: { Text(verbatim: acct.s("account.title")) }
                    }
                } else {
                    Section {
                        if !confirmed {
                            Text(verbatim: acct.s("account.delete.confirmWith")).font(.footnote)
                            if info.providerIds.contains("password") {
                                AccountPasswordField(title: acct.s("account.password.current"), text: $password, acct: acct)
                                Button { run { await reauthPassword() } } label: { Text(verbatim: acct.s("account.mode.signIn")) }.buttonStyle(.bordered).disabled(busy || password.isEmpty)
                            }
                            if info.providerIds.contains("google.com"), acct.googleOffered {
                                Button { run { await reauthGoogle() } } label: { Text(verbatim: acct.s("account.google")).frame(maxWidth: .infinity, minHeight: 44) }.buttonStyle(.bordered).disabled(busy)
                            }
                            if info.providerIds.contains("apple.com"), acct.appleOffered {
                                AppleSignInButton(acct: acct, purpose: .reauthenticate) { r in reauthed(r) }
                            }
                        } else {
                            Button(role: .destructive) { run { await delete() } } label: { Text(verbatim: acct.s("account.delete.button")) }.disabled(busy)
                        }
                        AccountMessage(text: busy ? acct.s("account.working") : message, good: busy)
                    }
                }
            }
            .navigationTitle(acct.s("account.delete.title"))
        }
    }

    private func run(_ body: @escaping () async -> Void) { busy = true; message = ""; Task { await body(); busy = false; acct.changed() } }
    private func reauthPassword() async { let r = await acct.session.reauthenticate(password: password); password = ""; reauthed(r) }
    private func reauthGoogle() async { reauthed(await acct.continueWithGoogle(purpose: .reauthenticate)) }
    private func reauthed(_ r: AccountResult) {
        switch r {
        case .success: confirmed = true; message = ""
        case .failure(let e): message = e == .cancelled ? "" : (e == .network ? acct.s("account.delete.offline") : acct.errorText(e))
        }
    }
    private func delete() async {
        switch await acct.session.deleteAccount() {
        case .success(.deleted(let revokeFailed)): done = true; message = revokeFailed ? acct.s("account.delete.appleFailed") : ""
        case .success: break
        case .failure(.needsFreshSignIn): confirmed = false; message = acct.errorText(.needsFreshSignIn)      // 3.7 step 4: back to the confirmation, once
        case .failure(.network): message = acct.s("account.delete.offline")
        case .failure(let e): message = acct.errorText(e)
        }
    }
}
