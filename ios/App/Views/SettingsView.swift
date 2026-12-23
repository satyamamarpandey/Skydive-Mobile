import GuideCore
import SwiftUI

/// Provider, model, key, address: shared by onboarding and Settings.
struct ProviderPicker: View {
    @EnvironmentObject var app: AppEnvironment

    var body: some View {
        let m = app.provider
        VStack(alignment: .leading, spacing: 10) {
            Picker(selection: Binding(get: { m.current.provider }, set: { m.select($0) })) {
                ForEach(m.providers, id: \.id) { p in Text(verbatim: Providers.label(p.id, app.l)).tag(p.id) }
            } label: { Text(verbatim: app.t("ios.settings.provider")) }
            .pickerStyle(.menu)
            Text(verbatim: m.egressText(app.l)).font(.footnote).foregroundStyle(.secondary)
            if m.takesAddress {
                TextField(app.t("ios.settings.baseUrl"), text: Binding(get: { m.current.baseUrl }, set: { m.setBaseUrl($0) }))
                    .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            }
            if m.needsKey {
                SecureField(m.keySaved ? app.t("settings.keyPlaceholderSaved") : app.t("ios.settings.keyPlaceholder"),
                            text: Binding(get: { m.keyDraft }, set: { m.keyDraft = $0 }))
                    .textInputAutocapitalization(.never).autocorrectionDisabled().textContentType(.password)
                HStack {
                    Button { m.saveKey() } label: { Text(verbatim: app.t("ios.settings.saveKey")) }.buttonStyle(.bordered)
                    if m.keySaved { Button(role: .destructive) { m.forgetKey() } label: { Text(verbatim: app.t("ios.settings.forgetKey")) }.buttonStyle(.bordered) }
                }
                if m.keySaved { Text(verbatim: app.t("settings.rememberOn")).font(.footnote).foregroundStyle(.secondary) }
            } else {
                Text(verbatim: app.t("ios.settings.needsNoKey")).font(.footnote).foregroundStyle(.secondary)
            }
            let notice = m.noticeText(app.l)
            if !notice.isEmpty { Text(verbatim: notice).font(.footnote) }
        }
    }
}

struct SettingsView: View {
    @EnvironmentObject var app: AppEnvironment

    var body: some View {
        NavigationStack {
            Form {
                // present only in a build with an account configuration (docs/ACCOUNTS-SPEC 6.3): nil otherwise, so nothing of it exists
                if let acct = app.account { Section { AccountSettingsRow(acct: acct) } }
                Section { ProviderPicker() } header: { Text(verbatim: app.t("ios.settings.provider")) }
                Section {
                    Picker(selection: Binding(get: { app.language.selection }, set: { app.language.select($0) })) {
                        Text(verbatim: app.t("ios.settings.languageAuto")).tag("")
                        ForEach(app.language.choices, id: \.tag) { c in Text(verbatim: c.name).tag(c.tag) }
                    } label: { Text(verbatim: app.t("ios.settings.language")) }
                    Picker(selection: Binding(get: { app.settings.value.pacing }, set: { v in app.settings.update { $0.pacing = v }; app.bump() })) {
                        Text(verbatim: app.t("ios.settings.pacing.onRequest")).tag(Pacing.onRequest)
                        Text(verbatim: app.t("ios.settings.pacing.followMe")).tag(Pacing.followMe)
                    } label: { Text(verbatim: app.t("ios.settings.pacing")) }
                    Toggle(isOn: Binding(get: { app.settings.value.voiceOn }, set: { v in app.settings.update { $0.voiceOn = v }; app.bump() })) {
                        Text(verbatim: app.t("ios.settings.voice"))
                    }
                    // phase I8: off by default; the footer says what it does
                    if PipPointerController.supported {
                        Toggle(isOn: Binding(get: { app.settings.value.pipPointer }, set: { v in app.settings.update { $0.pipPointer = v }; app.bump() })) {
                            Text(verbatim: app.t("ios.settings.pip"))
                        }
                        Text(verbatim: app.t("ios.settings.pip.note")).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section {
                    let hosts = app.consent.grantedHosts
                    if hosts.isEmpty { Text(verbatim: app.t("ios.settings.noConsents")).foregroundStyle(.secondary) }
                    ForEach(hosts, id: \.self) { h in
                        Button(role: .destructive) { app.consent.revoke(host: h); app.bump() } label: { Text(verbatim: app.t("ios.settings.revoke", ["host": h])) }
                    }
                } header: { Text(verbatim: app.t("ios.settings.consents")) }
                Section {
                    Button(role: .destructive) {
                        try? app.vault.forgetAll(); app.consent.revokeAll(); app.bump()
                    } label: { Text(verbatim: app.t("ios.settings.resetAll")) }
                }
                Section { Text(verbatim: app.t("settings.tips.5")).font(.footnote) }
            }
            .navigationTitle(app.t("ios.settings.title"))
        }
    }
}
