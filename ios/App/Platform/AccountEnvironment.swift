import AccountKit
import Foundation
import GuideCore
import SwiftUI

/// Backs the limiter and the "chose no account" flag with the App Group defaults (`KeyValueStore` of GuideCore): numbers and one flag, no account data.
final class AccountDefaultsStore: AccountKeyValue, @unchecked Sendable {
    private let store: KeyValueStore
    init(_ store: KeyValueStore) { self.store = store }
    func data(forKey key: String) -> Data? { store.data(forKey: key) }
    func set(_ data: Data?, forKey key: String) { store.set(data, forKey: key) }
}

/// The platform's random bytes: Swift's system generator, which is cryptographically secure on Apple platforms.
struct SystemRandomBytes: RandomSource {
    func bytes(_ count: Int) -> [UInt8] {
        var g = SystemRandomNumberGenerator()
        return (0..<count).map { _ in UInt8.random(in: 0...255, using: &g) }
    }
}

/// The app's whole account layer (docs/ACCOUNTS-SPEC 11.1): the session, the latch, the platform credential steps and the wiring to the rest of the app.
/// It exists only when the build has an account configuration (`init?` returns nil with empty Info.plist keys): no screen, no request, no string is
/// reachable otherwise (AC4). Nothing in the app reads the account to decide anything (AC1): the rest of the app learns two things from here and no more,
/// through closures that carry no account type: "an account screen is about to open" (stop whatever is running, end the broadcast, close the microphone) and
/// "an account screen is open: yes or no" (the Actor's hold, the discarding of frames).
/// Not compiled locally; verified only by the macOS workflow.
@MainActor
final class AccountEnvironment: ObservableObject {
    let config: AccountConfig
    let session: AccountSession
    let latch: AuthLatch
    /// Bumped on every change of the session, so SwiftUI redraws.
    @Published private(set) var revision = 0

    /// Run, in order, just before the latch is granted: stop a run, end a guide session, close the microphone, ask the broadcast to finish. Each must work offline.
    var beforeHold: [@MainActor () -> Void] = []
    /// Told yes or no whenever the latch changes, and every 5 s while it is held (the broadcast's marker expires after 15 s if the app dies).
    var heldChanged: [@MainActor (Bool) -> Void] = []

    private let google: GoogleWebAuth?
    private var refresher: Task<Void, Never>?
    private var lastHeld = false

    var runActive: () -> Bool = { false }
    /// The controller's audit log hears only `account.signin`, `account.signout`, `account.deleted` and `account.link`: no address, no identifier (4.2).
    var onAudit: ((String) -> Void)?

    init?(info: [String: Any], bundleId: String, defaults: KeyValueStore) {
        guard let config = AccountConfig(info: info, bundleId: bundleId) else { return nil }
        // 4.2: the session is sealed in a group the build named and that is not the one the share extension reads. With no group the Keychain would
        // choose the app's first group itself, which for the guide is the shared one: such a build has no accounts rather than a readable refresh token.
        guard config.sealsPrivately(sharedGroup: SharedIdentity.keychainGroup) else { return nil }
        self.config = config
        let latch = AuthLatch(nowMs: { Date().timeIntervalSince1970 * 1000 })
        self.latch = latch
        let kv = AccountDefaultsStore(defaults)
        session = AccountSession(config: config, transport: URLSessionAuthTransport(), store: AccountKeychainStore(privateGroup: config.keychainGroup), latch: latch, kv: kv,
                                 random: SystemRandomBytes(), locale: { Self.emailLocale() })
        google = config.googleClientId == nil ? nil : GoogleWebAuth()
        session.onChange = { [weak self] in self?.changed() }
        session.onEvent = { [weak self] e in self?.onAudit?(e.rawValue) }
        latch.observe { [weak self] held in Task { @MainActor in self?.latchChanged(held) } }
        session.restore()
    }

    /// The language of the verification and reset mails (`X-Firebase-Locale`): the person's first preferred language, nothing else about them.
    static func emailLocale() -> String {
        let tag = Locale.preferredLanguages.first ?? "en"
        return tag.split(separator: "-").first.map(String.init) ?? "en"
    }

    func s(_ key: String, _ params: [String: String] = [:]) -> String { AccountStrings.text(key, params) }
    func errorText(_ e: AuthError) -> String {
        if case .tooManyAttempts(let ms) = e { return s("account.err.tooMany") + " (" + String(max(1, Int((ms / 60_000).rounded(.up)))) + " min)" }
        return AccountStrings.errorText(e)
    }
    func changed() { revision += 1 }

    var googleOffered: Bool { config.googleClientId != nil }
    var appleOffered: Bool { config.apple }

    // MARK: the latch

    /// An account screen appeared. Whatever is running stops first, through its normal Stop path, and only then is the latch granted (AC8).
    func screenOpened() -> AuthLatch.Hold {
        for f in beforeHold { f() }
        let hold = latch.acquire("account screen")
        return hold
    }

    func screenClosed(_ hold: AuthLatch.Hold) { latch.release(hold) }

    /// A Google or Apple request is about to go (11.2 step 1). The latch stays held 2 s after it returns.
    func credentialRequestStarted(_ what: String) -> AuthLatch.Hold {
        for f in beforeHold { f() }
        return latch.acquire(what)
    }
    func credentialRequestEnded(_ hold: AuthLatch.Hold) {
        latch.releaseAfterGrace(hold)
        let ends = latch.graceEndsAtMs
        Task { @MainActor [weak self] in
            let wait = max(0, ends - Date().timeIntervalSince1970 * 1000) + 50
            try? await Task.sleep(for: .milliseconds(Int(wait)))
            self?.latch.reevaluate()
        }
    }

    private func latchChanged(_ held: Bool) {
        guard held != lastHeld else { return }
        lastHeld = held
        for f in heldChanged { f(held) }
        refresher?.cancel(); refresher = nil
        if held {
            refresher = Task { @MainActor [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(5))
                    guard let self, !Task.isCancelled, self.latch.isHeld else { return }
                    for f in self.heldChanged { f(true) }
                }
            }
        }
        changed()
    }

    // MARK: Google (11.2)

    /// Tap on "Continue with Google": the request is made, the sheet opens, the callback is checked and exchanged. The latch is held for all of it and 2 s more.
    func continueWithGoogle(purpose: FederatedPurpose) async -> AccountResult {
        guard let google, let request = session.beginGoogle(purpose: purpose) else { return .failure(.unavailable) }
        let hold = credentialRequestStarted("google")
        defer { credentialRequestEnded(hold) }
        do {
            let callback = try await google.authenticate(url: request.authorizationURL, callbackScheme: request.redirectScheme)
            let result = await session.completeGoogle(callback: callback)
            changed()
            return result
        } catch let e as AuthError {
            session.abandonFederated(); return .failure(e)
        } catch {
            session.abandonFederated(); return .failure(.other)
        }
    }

    func cancelGoogle() { google?.cancel() }

    // MARK: foreground, background

    /// The app came to the front: the daily check (3.7), never during a run, never awaited by the UI.
    func appBecameActive() {
        // The marker the broadcast reads lasts 15 s and is refreshed by a timer of this process, which does not run while iOS has the app suspended.
        // Coming back with an account screen still open, the marker is written again before anything else, not up to 5 s later (AC12).
        if latch.isHeld { for f in heldChanged { f(true) } }
        if session.state == .signedOut { session.restore() }       // a Keychain that was locked at launch is read again now
        let active = runActive()
        Task { @MainActor [weak self] in await self?.session.dailyCheckIfDue(runActive: active) }
    }

    /// A re-authentication does not carry over into the background (AC9).
    func appEnteredBackground() { session.appDidEnterBackground() }
}
