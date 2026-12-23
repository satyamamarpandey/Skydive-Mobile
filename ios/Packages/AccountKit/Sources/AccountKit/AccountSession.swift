import Foundation

public protocol AccountClock: Sendable {
    var nowMs: Double { get }
    func sleep(ms: Double) async
}

public struct SystemAccountClock: AccountClock {
    public init() {}
    public var nowMs: Double { Date().timeIntervalSince1970 * 1000 }
    public func sleep(ms: Double) async { try? await Task.sleep(nanoseconds: UInt64(max(0, ms) * 1_000_000)) }
}

public struct AccountInfo: Equatable, Sendable {
    public var email: String
    public var emailVerified: Bool
    public var providerIds: [String]
}

/// 3: `SignedOut` ⇄ `Pending` (password account, address not verified) → `SignedIn`; `SecondFactorNeeded` is transient and, in this version, ends in a
/// polite refusal (3.8), so it is never a resting state. `NotConfigured` is the absence of an `AccountSession` at all.
public enum AccountState: Equatable, Sendable {
    case signedOut
    case pending(email: String)
    case signedIn(AccountInfo)

    public var isSignedIn: Bool { if case .signedIn = self { return true }; return false }
    public var email: String? {
        switch self { case .signedOut: return nil; case .pending(let e): return e; case .signedIn(let i): return i.email }
    }
}

public enum AccountOutcome: Equatable, Sendable {
    case signedIn(existingAccountNotice: Bool)
    case pendingVerification(emailSent: Bool)
    case verified
    case stillUnverified
    case verificationSent
    case resetRequested
    case passwordChanged
    case linked(providerId: String)
    case unlinked(providerId: String, appleRevocationFailed: Bool)
    case reauthenticated
    case deleted(appleRevocationFailed: Bool)
    case signedOut
}

public typealias AccountResult = Result<AccountOutcome, AuthError>

/// The only things the audit log may hear about an account (4.2): no identifier, no address.
public enum AccountEvent: String, Sendable { case signIn = "account.signin", signOut = "account.signout", deleted = "account.deleted", link = "account.link" }

public enum FederatedPurpose: Sendable, Equatable {
    /// An ordinary sign-in.
    case signIn
    /// Add this method to the signed-in account (needs a fresh re-authentication, AC9).
    case link
    /// Prove it is the same account again, for deleting, changing a password, linking or unlinking (AC9).
    case reauthenticate
}

/// One account per app process (3). Pure logic over injected seams: the REST client, the sealed store, the latch, the limiter, the clock and the
/// random source. It never reads or writes anything about settings, permissions, the gate or a run (AC1): the rest of the app reads `state` for a label.
///
/// Rules it enforces, each with a test:
///  - a sign-in step starts and finishes only while the `AuthLatch` is held (AC7, AC8); a callback with no matching pending request is dropped;
///  - every ID token and Google/Apple token is checked by 4.3 before use;
///  - an answer of the service that was asked for before a sign-out (or a deletion, or a definitive failure) is dropped: it is never adopted or sealed, and it
///    never ends or changes a session that began afterwards (`epoch`);
///  - a network failure never changes the state; only a definitive failure or an explicit sign-out does, through `onWillEndSession` first (7.1);
///  - changing a password, linking, unlinking and deleting need a re-authentication of the same account at most 5 minutes old, made in this foreground session (AC9);
///  - a federated sign-in never links on its own (3.4 step 1) and lands with the existing-account notice when this install never held that account (3.4 step 4);
///  - nothing is logged, and no error carries a server text (AC6).
@MainActor
public final class AccountSession {
    public private(set) var state: AccountState = .signedOut { didSet { if state != oldValue { onChange?() } } }
    /// The open existing-account notice (3.4 step 4). It stays until `dismissNotice()`.
    public private(set) var notice: ExistingAccountNotice? { didSet { if notice != oldValue { onChange?() } } }
    public var onChange: (() -> Void)?
    /// Called before the session ends for any reason (sign-out, deletion, a definitive refresh failure): the app ends listening and any hands-free session
    /// through the normal Stop path first, so no pill microphone survives into the walled state (7.1).
    public var onWillEndSession: (() -> Void)?
    public var onEvent: ((AccountEvent) -> Void)?

    public let config: AccountConfig
    private let api: AuthAPI
    private let store: TokenStore
    private let latch: AuthLatch
    private let limiter: AttemptLimiter
    private let kv: AccountKeyValue
    private let clock: AccountClock
    private let random: RandomSource
    private let locale: () -> String
    private let commonPasswords: Set<String>?

    private var tokens: SessionTokens?
    private var tokensIssuedAtMs = 0.0
    private var localId = ""
    private var email = ""
    private var emailVerified = false
    private var providerIds: [String] = []
    private var reauthAtMs: Double?
    private var reauthLocalId: String?
    private var appleCode: String?
    private var pendingGoogle: (request: GoogleAuthRequest, purpose: FederatedPurpose)?
    private var pendingApple: (request: AppleAuthRequest, purpose: FederatedPurpose)?
    private var refreshTask: Task<Void, Error>?
    private var cachedPolicy: PasswordPolicy?
    /// Counts the times this session was emptied or the person signed out. Every operation notes it before it first waits and compares it after each wait.
    private var epoch = 0

    public static let dailyCheckKey = "updraft.account.dailycheck.v1"
    public static let noAccountKey = "updraft.account.noaccount.v1"
    public static let dailyMs = 24.0 * 3600 * 1000
    public static let seenLimit = 8

    public init(config: AccountConfig, transport: AuthTransport, store: TokenStore, latch: AuthLatch, kv: AccountKeyValue, clock: AccountClock = SystemAccountClock(),
                random: RandomSource, locale: @escaping () -> String = { "en" }, commonPasswords: Set<String>? = nil) {
        self.config = config; self.api = AuthAPI(config: config, transport: transport); self.store = store; self.latch = latch; self.kv = kv
        self.limiter = AttemptLimiter(store: kv); self.clock = clock; self.random = random; self.locale = locale; self.commonPasswords = commonPasswords
    }

    public var nowSec: Double { clock.nowMs / 1000 }
    public var latchHeld: Bool { latch.isHeld }
    public var currentEmail: String { email }
    /// The wall of 7.1 reads only this: local state, never the network.
    public var isWalled: Bool { WallPolicy.isWalled(requireSignIn: config.requireSignIn, state: state) }

    // MARK: restoring

    /// Reads the sealed session. A file that does not decode, or a record that does not belong to it, signs out (T-TOKEN "a tampered vault file signs out").
    /// No network is used.
    public func restore() {
        // A read that fails (the device is locked, the Keychain is busy) says nothing about the session: nothing is changed and the app tries again when it comes to the front.
        let blob: Data?
        do { blob = try store.read(.session) } catch { return }
        guard let blob else { if !localId.isEmpty || state != .signedOut { wipe() }; return }       // the sealed item is gone: there is no session
        guard let sealed = try? JSONDecoder().decode(SealedSession.self, from: blob), !sealed.rt.isEmpty, !sealed.uid.isEmpty else { wipe(); return }
        localId = sealed.uid
        if let d = (try? store.read(.display)) ?? nil, let rec = try? JSONDecoder().decode(DisplayRecord.self, from: d) {
            email = rec.email; emailVerified = rec.emailVerified; providerIds = rec.providers; notice = rec.notice
        } else { email = ""; emailVerified = false; providerIds = [] }
        publishState()
    }

    private func publishState() {
        if localId.isEmpty { state = .signedOut }
        else if emailVerified { state = .signedIn(AccountInfo(email: email, emailVerified: true, providerIds: providerIds)) }
        else { state = .pending(email: email) }
    }

    // MARK: sealing

    private func seal(_ t: SessionTokens, localId: String) throws {
        let blob = try JSONEncoder().encode(SealedSession(rt: t.refreshToken, uid: localId))
        try store.write(blob, .session)
        tokens = t; tokensIssuedAtMs = clock.nowMs; self.localId = localId
    }

    private func saveDisplay() {
        if let d = try? JSONEncoder().encode(DisplayRecord(email: email, emailVerified: emailVerified, providers: providerIds, notice: notice)) { try? store.write(d, .display) }
    }

    /// Everything local about the session, gone: the sealed token, the display record, the memory copies, the pending flows. Works offline (AC3).
    private func wipe() {
        for s in [TokenSlot.session, .display] { try? store.delete(s) }
        tokens = nil; localId = ""; email = ""; emailVerified = false; providerIds = []; reauthAtMs = nil; reauthLocalId = nil; appleCode = nil
        pendingGoogle = nil; pendingApple = nil; refreshTask?.cancel(); refreshTask = nil; notice = nil
        epoch += 1
        state = .signedOut
    }

    /// A definitive failure ends the session once, whichever call noticed it first. A failure about a session that is already gone (`at`) ends nothing.
    private func lossEnds(_ e: AuthError, _ at: Int) { if e == .sessionEnded, at == epoch, !localId.isEmpty { endSession(.signOut) } }

    /// Call after every wait: throws when the session the request was made for is gone. The error is never `.sessionEnded`, so it ends nothing.
    private func stillIn(_ at: Int) throws { if at != epoch { throw AuthError.notAllowedNow } }

    private func endSession(_ event: AccountEvent?) {
        onWillEndSession?()
        wipe()
        if let event { onEvent?(event) }
    }

    // MARK: seen accounts (3.4 step 4)

    private func seenRecord() -> SeenAccounts {
        if let d = (try? store.read(.seen)) ?? nil, let s = try? JSONDecoder().decode(SeenAccounts.self, from: d) { return s }
        return SeenAccounts(salt: SHA256.hex(random.bytes(16)), hashes: [])
    }
    private func hash(_ id: String, salt: String) -> String { SHA256.hex(SHA256.hash("\(salt):\(id)")) }
    private func hasHeld(_ id: String) -> Bool { let s = seenRecord(); return s.hashes.contains(hash(id, salt: s.salt)) }
    private func remember(_ id: String) {
        var s = seenRecord()
        let h = hash(id, salt: s.salt)
        if !s.hashes.contains(h) { s.hashes.append(h); if s.hashes.count > Self.seenLimit { s.hashes.removeFirst(s.hashes.count - Self.seenLimit) } }
        if let d = try? JSONEncoder().encode(s) { try? store.write(d, .seen) }
    }

    // MARK: guards

    private func requireLatch() -> AuthError? { latch.isHeld ? nil : .notAllowedNow }

    /// AC9: a re-authentication of this same account, in this foreground session, at most 5 minutes ago.
    private func hasRecentAuth() -> Bool {
        guard let at = reauthAtMs, reauthLocalId == localId, !localId.isEmpty else { return false }
        return clock.nowMs - at <= AuthLimits.recentLoginMs && clock.nowMs >= at
    }

    /// The app went to the background: a re-authentication does not carry over (AC9 "same foreground session").
    public func appDidEnterBackground() { reauthAtMs = nil; reauthLocalId = nil; appleCode = nil }

    private func policyMinimum() async -> Int {
        if let p = cachedPolicy { return p.minLength }
        let p = await api.passwordPolicy() ?? .floor
        cachedPolicy = p
        return p.minLength
    }

    /// The password policy of 3.1 step 1, read when the sign-up or change-password screen opens. A failure uses the floor of 12.
    public func loadPasswordPolicy() async -> Int { cachedPolicy = nil; return await policyMinimum() }

    private func lookupPasswordProblem(_ pw: String, email: String) async -> AuthError? {
        AccountRules.checkPassword(pw, email: email, policyMinimum: await policyMinimum(), common: commonPasswords) == nil ? nil : .weakPassword
    }

    // MARK: tokens

    private func checkedFirebase(_ r: IdentityResponse) throws -> (SessionTokens, ParsedJWT) {
        guard let t = r.tokens else { throw AuthError.other }
        do {
            let j = try TokenValidator.firebase(t.idToken, projectId: config.projectId, expectedLocalId: r.localId, nowSec: nowSec)
            return (t, j)
        } catch { throw AuthError.rejectedSignIn }
    }

    /// A fresh ID token, renewed when under 5 minutes remain (4.1). One refresh at a time. A transient failure keeps the state; a definitive one ends the session.
    public func idToken() async throws -> String { try await idToken(epoch) }

    /// The token of the session `at`, never of one that began while the caller was waiting.
    private func idToken(_ at: Int) async throws -> String {
        try stillIn(at)
        if let t = tokens, let exp = JWT.parse(t.idToken)?.number("exp"), exp - nowSec > AuthLimits.renewBeforeSeconds { return t.idToken }
        try await refreshNow()
        try stillIn(at)
        guard let t = tokens else { throw AuthError.sessionEnded }
        return t.idToken
    }

    private func refreshNow() async throws {
        if let running = refreshTask { return try await running.value }
        let at = epoch
        let task = Task { @MainActor () -> Void in try await self.doRefresh(at) }
        refreshTask = task
        defer { if refreshTask == task { refreshTask = nil } }
        try await task.value
    }

    private func doRefresh(_ at: Int) async throws {
        try stillIn(at)
        guard let blob = (try? store.read(.session)) ?? nil, let sealed = try? JSONDecoder().decode(SealedSession.self, from: blob) else { endSession(nil); throw AuthError.sessionEnded }
        var attempt = 0
        while true {
            do {
                try stillIn(at)
                let r = try await api.refresh(refreshToken: sealed.rt)
                try stillIn(at)
                guard r.userId == sealed.uid else { throw AuthError.rejectedSignIn }
                do { try TokenValidator.firebase(r.tokens.idToken, projectId: config.projectId, expectedLocalId: sealed.uid, nowSec: nowSec) } catch { throw AuthError.rejectedSignIn }
                try seal(r.tokens, localId: sealed.uid)
                return
            } catch AuthError.sessionEnded {
                try stillIn(at)
                endSession(.signOut)
                throw AuthError.sessionEnded
            } catch AuthError.network {
                attempt += 1
                if attempt > 3 { throw AuthError.network }              // "at most three times", then wait for the next trigger (3.12)
                let base = 500.0 * pow(2, Double(attempt - 1))
                let jitter = Double(random.bytes(1).first ?? 0) / 255.0 * base   // 0 to 100 % more
                await clock.sleep(ms: base + jitter)
            } catch let e as AuthError {
                throw e
            } catch { throw AuthError.other }
        }
    }

    // MARK: sign-up and sign-in (3.1, 3.2)

    private func adoptPasswordSession(_ r: IdentityResponse, email address: String) throws -> Bool {
        let (t, claims) = try checkedFirebase(r)
        do { try seal(t, localId: r.localId) } catch { throw AuthError.other }
        email = r.email.isEmpty ? address : r.email
        emailVerified = (claims.claims["email_verified"] as? Bool) ?? false
        providerIds = ["password"]
        saveDisplay()
        remember(r.localId)
        publishState()
        return emailVerified
    }

    public func signUp(email raw: String, password: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard localId.isEmpty else { return .failure(.notAllowedNow) }                // one session at a time: sign out first
        let address = AccountRules.normalizedEmail(raw)
        guard AccountRules.checkEmail(address) == nil else { return .failure(.invalidEmail) }
        let at = epoch
        if let e = await lookupPasswordProblem(password, email: address) { return .failure(e) }
        do {
            try stillIn(at)
            let r = try await api.signUp(email: address, password: password)
            try stillIn(at)
            guard localId.isEmpty else { return .failure(.notAllowedNow) }          // another sign-in was quicker
            if r.mfaPending { return .failure(.secondFactorUnsupported) }
            _ = try adoptPasswordSession(r, email: address)
            onEvent?(.signIn)
            // 3.1 step 3: the verification mail, once; a failure here leaves the Pending screen with "Send again"
            let sent = await sendVerificationMail()
            return .success(.pendingVerification(emailSent: sent))
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    private func sendVerificationMail() async -> Bool {
        guard limiter.waitBeforeEmail(nowMs: clock.nowMs) == nil, let id = try? await idToken() else { return false }
        do { try await api.sendVerification(idToken: id, locale: locale()); limiter.recordEmailSent(nowMs: clock.nowMs); return true } catch { return false }
    }

    public func signIn(email raw: String, password: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard localId.isEmpty else { return .failure(.notAllowedNow) }
        let address = AccountRules.normalizedEmail(raw)
        guard AccountRules.checkEmail(address) == nil, !password.isEmpty else { return .failure(.credentials) }
        if let wait = limiter.waitBeforePasswordAttempt(nowMs: clock.nowMs) { return .failure(.tooManyAttempts(waitMs: wait)) }
        let at = epoch
        do {
            let r = try await api.signIn(email: address, password: password)
            limiter.recordSuccess()
            try stillIn(at)
            guard localId.isEmpty else { return .failure(.notAllowedNow) }
            if r.mfaPending { return .failure(.secondFactorUnsupported) }
            let verified = try adoptPasswordSession(r, email: address)
            onEvent?(.signIn)
            return .success(verified ? .signedIn(existingAccountNotice: false) : .pendingVerification(emailSent: false))
        } catch let e as AuthError {
            noteFailure(e)
            return .failure(e)
        } catch { return .failure(.other) }
    }

    private func noteFailure(_ e: AuthError) {
        switch e {
        case .credentials: limiter.recordFailure(nowMs: clock.nowMs)
        case .tooManyAttempts: limiter.recordTooManyAttempts(nowMs: clock.nowMs)
        default: break
        }
    }

    // MARK: reset (3.3)

    /// Whatever the server answers, the person is told the same sentence; only a network failure and a rate limit are different.
    public func requestPasswordReset(email raw: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        let address = AccountRules.normalizedEmail(raw)
        guard AccountRules.checkEmail(address) == nil else { return .failure(.invalidEmail) }
        if let wait = limiter.waitBeforeEmail(nowMs: clock.nowMs) { return .failure(.tooManyAttempts(waitMs: wait)) }
        do {
            try await api.sendPasswordReset(email: address, locale: locale())
            limiter.recordEmailSent(nowMs: clock.nowMs)
        } catch AuthError.network { return .failure(.network) } catch AuthError.tooManyAttempts(let w) { limiter.recordTooManyAttempts(nowMs: clock.nowMs); return .failure(.tooManyAttempts(waitMs: w)) } catch { /* the same sentence */ }
        return .success(.resetRequested)
    }

    /// 3.6 row A2: "Send me a reset link" to the account's own address.
    public func sendResetToOwnAddress() async -> AccountResult {
        guard state.email != nil, !email.isEmpty else { return .failure(.unavailable) }
        return await requestPasswordReset(email: email)
    }

    // MARK: pending (3.1 step 5)

    /// "I have verified": refresh, then `lookup`; `emailVerified` true moves to `SignedIn`.
    public func checkVerification() async -> AccountResult {
        guard case .pending = state else { return .success(state.isSignedIn ? .verified : .stillUnverified) }
        let at = epoch
        do {
            try await refreshNow()
            let rec = try await api.lookup(idToken: try await idToken(at))
            try stillIn(at)
            guard rec.localId == localId else { return .failure(.rejectedSignIn) }
            apply(record: rec)
            return .success(rec.emailVerified ? .verified : .stillUnverified)
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    private func apply(record rec: AccountRecord) {
        email = rec.email.isEmpty ? email : rec.email
        emailVerified = rec.emailVerified
        providerIds = rec.providerIds
        saveDisplay()
        publishState()
    }

    /// One per 60 s and five per day (3.12).
    public func resendVerification() async -> AccountResult {
        if let wait = limiter.waitBeforeEmail(nowMs: clock.nowMs) { return .failure(.tooManyAttempts(waitMs: wait)) }
        do {
            try await api.sendVerification(idToken: try await idToken(), locale: locale())
            limiter.recordEmailSent(nowMs: clock.nowMs)
            return .success(.verificationSent)
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    /// "Use another address": deletes the pending account after the password is typed again.
    public func discardPendingAccount(password: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard case .pending(let address) = state else { return .failure(.notAllowedNow) }
        if case .failure(let e) = await reauthenticate(password: password, email: address) { return .failure(e) }
        return await deleteAccount()
    }

    // MARK: Account screen

    /// `lookup` for the screen: the methods the account has, the creation date, whether the address is verified. A definitive failure signs out.
    @discardableResult
    public func loadAccount() async -> Result<AccountRecord, AuthError> {
        let at = epoch
        do {
            let rec = try await api.lookup(idToken: try await idToken(at))
            try stillIn(at)
            guard rec.localId == localId else { return .failure(.rejectedSignIn) }
            apply(record: rec)
            return .success(rec)
        } catch let e as AuthError {
            lossEnds(e, at)
            return .failure(e)
        } catch { return .failure(.other) }
    }

    /// 3.7: at most once per 24 h, on app start or foreground, never during a run, never delaying the UI (the caller does not await it on the main path).
    /// A definitive failure signs out locally; a network failure changes nothing and is tried again next time.
    public func dailyCheckIfDue(runActive: Bool) async {
        guard !runActive, state != .signedOut, !localId.isEmpty else { return }
        let last = kv.data(forKey: Self.dailyCheckKey).flatMap { String(data: $0, encoding: .utf8) }.flatMap(Double.init) ?? 0
        guard clock.nowMs - last >= Self.dailyMs || last > clock.nowMs else { return }
        switch await loadAccount() {
        case .success: kv.set(Data(String(clock.nowMs).utf8), forKey: Self.dailyCheckKey)
        case .failure: break
        }
    }

    public func dismissNotice() { notice = nil; saveDisplay() }

    // MARK: sign-out, deletion (3.7)

    /// This device only. Works offline. The refresh token is not revoked at the server (no client method exists).
    public func signOut() {
        epoch += 1                                                  // also with no session yet: a sign-in still on its way is dropped
        guard state != .signedOut || !localId.isEmpty else { return }
        endSession(.signOut)
    }

    /// Needs `hasRecentAuth` (AC9). Apple's token is revoked first when the fresh authorization code of the re-authentication is at hand; a failure is
    /// reported and does not block the deletion (3.7 step 3).
    public func deleteAccount() async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard !localId.isEmpty else { return .failure(.notAllowedNow) }
        guard hasRecentAuth() else { return .failure(.needsFreshSignIn) }
        var revokeFailed = false
        let at = epoch
        do {
            let id = try await idToken(at)
            if providerIds.contains("apple.com") {
                if let code = appleCode {
                    appleCode = nil
                    do { try await api.revokeApple(idToken: id, authorizationCode: code) } catch { revokeFailed = true }
                } else { revokeFailed = true }
            }
            try await api.deleteAccount(idToken: id)                // the person asked for it: a sign-out meanwhile does not call it off
        } catch let e as AuthError {
            lossEnds(e, at)
            return .failure(e)
        } catch { return .failure(.other) }
        // The account is gone at the service either way. A session that began while the request was on its way is not ended by it.
        if at == epoch { endSession(.deleted) } else { onEvent?(.deleted) }
        return .success(.deleted(appleRevocationFailed: revokeFailed))
    }

    // MARK: re-authentication (AC9)

    private func markReauthenticated() { reauthAtMs = clock.nowMs; reauthLocalId = localId }

    public func reauthenticate(password: String) async -> AccountResult { await reauthenticate(password: password, email: email) }

    func reauthenticate(password: String, email address: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard !localId.isEmpty else { return .failure(.notAllowedNow) }
        if let wait = limiter.waitBeforePasswordAttempt(nowMs: clock.nowMs) { return .failure(.tooManyAttempts(waitMs: wait)) }
        let at = epoch
        do {
            let r = try await api.signIn(email: address, password: password)
            limiter.recordSuccess()
            try stillIn(at)
            if r.mfaPending { return .failure(.secondFactorUnsupported) }
            guard r.localId == localId else { return .failure(.rejectedSignIn) }       // a different account: nothing is switched
            let (t, _) = try checkedFirebase(r)
            do { try seal(t, localId: localId) } catch { return .failure(.other) }
            markReauthenticated()
            return .success(.reauthenticated)
        } catch let e as AuthError { noteFailure(e); return .failure(e) } catch { return .failure(.other) }
    }

    // MARK: change password, add and remove methods (3.5, 3.7)

    /// "Change password and sign out other devices": needs a fresh re-authentication and a password account.
    public func changePassword(to newPassword: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard providerIds.contains("password") else { return .failure(.unavailable) }
        guard hasRecentAuth() else { return .failure(.needsFreshSignIn) }
        let at = epoch
        if let e = await lookupPasswordProblem(newPassword, email: email) { return .failure(e) }
        do {
            let t = try await api.changePassword(idToken: try await idToken(at), newPassword: newPassword)
            try stillIn(at)
            do { try TokenValidator.firebase(t.idToken, projectId: config.projectId, expectedLocalId: localId, nowSec: nowSec) } catch { return .failure(.rejectedSignIn) }
            do { try seal(t, localId: localId) } catch { return .failure(.other) }
            return .success(.passwordChanged)
        } catch let e as AuthError { lossEnds(e, at); return .failure(e) } catch { return .failure(.other) }
    }

    /// "Add a password": only when the address is verified.
    public func addPassword(_ password: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard emailVerified, !providerIds.contains("password") else { return .failure(.notAllowedNow) }
        guard hasRecentAuth() else { return .failure(.needsFreshSignIn) }
        let at = epoch
        if let e = await lookupPasswordProblem(password, email: email) { return .failure(e) }
        do {
            let id = try await idToken(at)
            let r = try await api.addPassword(idToken: id, email: email, password: password)
            try stillIn(at)
            guard r.localId == localId else { return .failure(.rejectedSignIn) }
            let (t, _) = try checkedFirebase(r)
            do { try seal(t, localId: localId) } catch { return .failure(.other) }
            providerIds.append("password"); saveDisplay(); publishState()
            onEvent?(.link)
            return .success(.linked(providerId: "password"))
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    /// "Remove a method": refused when it is the last one (3.5). Apple is revoked first when a fresh code is at hand.
    public func unlink(providerId: String) async -> AccountResult {
        if let e = requireLatch() { return .failure(e) }
        guard providerIds.contains(providerId) else { return .failure(.unavailable) }
        guard providerIds.count > 1 else { return .failure(.lastMethod) }
        guard hasRecentAuth() else { return .failure(.needsFreshSignIn) }
        var revokeFailed = false
        let at = epoch
        do {
            let id = try await idToken(at)
            if providerId == "apple.com" {
                if let code = appleCode { appleCode = nil; do { try await api.revokeApple(idToken: id, authorizationCode: code) } catch { revokeFailed = true } } else { revokeFailed = true }
            }
            try await api.removeProviders(idToken: id, providerIds: [providerId])
            try stillIn(at)
            providerIds.removeAll { $0 == providerId }
            saveDisplay(); publishState()
            onEvent?(.link)
            return .success(.unlinked(providerId: providerId, appleRevocationFailed: revokeFailed))
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    // MARK: Google and Apple (3.4, 11.2, 11.3)

    /// Step 1 of 11.2: the latch is held by the caller; the request lives in memory for 10 minutes and answers once.
    public func beginGoogle(purpose: FederatedPurpose) -> GoogleAuthRequest? {
        guard latch.isHeld, (purpose == .signIn) == localId.isEmpty, config.googleClientId != nil, let r = GoogleAuthRequest.make(config: config, random: random, nowMs: clock.nowMs) else { return nil }
        pendingGoogle = (r, purpose)
        return r
    }

    public func beginApple(purpose: FederatedPurpose) -> AppleAuthRequest? {
        guard latch.isHeld, (purpose == .signIn) == localId.isEmpty, config.apple else { return nil }
        let r = AppleAuthRequest.make(random: random, nowMs: clock.nowMs)
        pendingApple = (r, purpose)
        return r
    }

    /// The platform step is over without a result (cancelled, failed): the pending request is dropped.
    public func abandonFederated() { pendingGoogle = nil; pendingApple = nil }

    /// The callback URL `ASWebAuthenticationSession` returned. Dropped at once when no request is pending, when it is older than 10 minutes, or when the latch is not held.
    public func completeGoogle(callback: URL) async -> AccountResult {
        guard let pending = pendingGoogle else { return .failure(.notAllowedNow) }
        pendingGoogle = nil                                              // single use, whatever happens next
        guard latch.isHeld, pending.request.isFresh(nowMs: clock.nowMs) else { return .failure(.notAllowedNow) }
        switch pending.request.validateCallback(callback, nowMs: clock.nowMs) {
        case .failure(let e): return .failure(e)
        case .success(let code):
            let at = epoch
            do {
                let token = try await api.exchangeGoogleCode(pending.request.tokenRequest(code: code))
                do { try pending.request.validateIdToken(token, nowSec: nowSec) } catch { return .failure(.rejectedSignIn) }
                try stillIn(at)
                guard latch.isHeld else { return .failure(.notAllowedNow) }
                return await finishFederated(.google(idToken: token), purpose: pending.purpose, appleCode: nil)
            } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
        }
    }

    public func completeApple(identityToken: String, authorizationCode: String?) async -> AccountResult {
        guard let pending = pendingApple else { return .failure(.notAllowedNow) }
        pendingApple = nil
        guard latch.isHeld, pending.request.isFresh(nowMs: clock.nowMs) else { return .failure(.notAllowedNow) }
        do { try pending.request.validateIdentityToken(identityToken, bundleId: config.bundleId, nowSec: nowSec) } catch { return .failure(.rejectedSignIn) }
        return await finishFederated(.apple(identityToken: identityToken, rawNonce: pending.request.rawNonce), purpose: pending.purpose, appleCode: authorizationCode)
    }

    private func finishFederated(_ token: AuthAPI.IdpToken, purpose: FederatedPurpose, appleCode code: String?) async -> AccountResult {
        let providerId: String
        switch token { case .google: providerId = "google.com"; case .apple: providerId = "apple.com" }
        let at = epoch
        do {
            switch purpose {
            case .signIn:
                guard localId.isEmpty else { return .failure(.notAllowedNow) }
                let r = try await api.signInWithIdp(token)
                try stillIn(at)
                guard localId.isEmpty else { return .failure(.notAllowedNow) }
                return try await adoptFederated(r, providerId: providerId, at)
            case .reauthenticate:
                guard !localId.isEmpty else { return .failure(.notAllowedNow) }
                let r = try await api.signInWithIdp(token)
                try stillIn(at)
                if r.mfaPending { return .failure(.secondFactorUnsupported) }
                if r.needConfirmation { return .failure(.needsConfirmation) }
                guard r.localId == localId else { return .failure(.rejectedSignIn) }
                let (t, _) = try checkedFirebase(r)
                do { try seal(t, localId: localId) } catch { return .failure(.other) }
                markReauthenticated()
                if providerId == "apple.com" { appleCode = code }
                return .success(.reauthenticated)
            case .link:
                guard !localId.isEmpty else { return .failure(.notAllowedNow) }
                guard hasRecentAuth() else { return .failure(.needsFreshSignIn) }
                let r = try await api.signInWithIdp(token, linkingIdToken: try await idToken(at))
                try stillIn(at)
                if r.needConfirmation { return .failure(.needsConfirmation) }
                guard r.localId == localId else { return .failure(.alreadyLinked) }          // nothing is merged, ever (3.5)
                let (t, _) = try checkedFirebase(r)
                do { try seal(t, localId: localId) } catch { return .failure(.other) }
                if !providerIds.contains(providerId) { providerIds.append(providerId) }
                saveDisplay(); publishState()
                onEvent?(.link)
                try? await api.dropProfileFields(idToken: t.idToken)
                try stillIn(at)
                return .success(.linked(providerId: providerId))
            }
        } catch let e as AuthError { return .failure(e) } catch { return .failure(.other) }
    }

    /// 3.4 steps 1 to 4.
    private func adoptFederated(_ r: IdentityResponse, providerId: String, _ at: Int) async throws -> AccountResult {
        if r.needConfirmation { return .failure(.needsConfirmation) }                      // step 1: never link automatically; nothing is kept
        if r.mfaPending { return .failure(.secondFactorUnsupported) }                       // step 2
        let (t, claims) = try checkedFirebase(r)                                             // step 3
        do { try seal(t, localId: r.localId) } catch { return .failure(.other) }
        email = r.email.isEmpty ? ((claims.claims["email"] as? String) ?? "") : r.email
        emailVerified = (claims.claims["email_verified"] as? Bool) ?? false
        providerIds = [providerId]
        // step 4. "Not a new account" is `isNewUser` false OR absent: the live service leaves a false boolean out of its JSON, so asking for an
        // explicit false would never show the notice that warns the victim of a pre-hijack (3.6 cases A, A2, G).
        // The notice is part of the first record of this sign-in: the account is remembered as held right here, so a notice that only existed after
        // the requests below would be lost for good if the process ended while one of them was on its way.
        let existing = r.isNewUser != true && !hasHeld(r.localId)
        if existing { notice = ExistingAccountNotice(createdAtMs: nil, methods: [.init(providerId: providerId, usedHere: true)]) }
        saveDisplay()
        remember(r.localId)
        onEvent?(.signIn)
        try? await api.dropProfileFields(idToken: t.idToken)                                // data minimisation: names and photo address
        try stillIn(at)
        if existing {
            // A failed lookup (a bad connection at this moment) leaves the date and the other methods unknown; the notice still says the account was there before.
            let rec = try? await api.lookup(idToken: t.idToken)
            try stillIn(at)
            if let rec, rec.localId == r.localId {
                var once = Set<String>()
                let listed = rec.providerIds.filter { once.insert($0).inserted }           // one line per method, in the order the service lists them
                if !listed.isEmpty { providerIds = listed }
                emailVerified = rec.emailVerified
                notice = ExistingAccountNotice(createdAtMs: rec.createdAtMs, methods: providerIds.map { .init(providerId: $0, usedHere: $0 == providerId) })
                saveDisplay()
            }
        }
        publishState()
        return .success(.signedIn(existingAccountNotice: existing))
    }

    // MARK: onboarding choice (7)

    public var choseNoAccount: Bool { kv.data(forKey: Self.noAccountKey) != nil }
    public func chooseNoAccount() { kv.set(Data([1]), forKey: Self.noAccountKey) }
}

/// 7.1: the wall is a screen shown in place of the task input, decided from local state only. `requireSignIn` defaults to false (owner decision 5).
/// A pending (unverified) account does not pass the wall (3.1). Nothing in a run path reads this (AC1); the views do.
public enum WallPolicy {
    public static func isWalled(requireSignIn: Bool, state: AccountState) -> Bool { requireSignIn && !state.isSignedIn }

    /// The table of 7.1, cell by cell. Everything in `alwaysAvailable` works signed out, offline, with the wall up; `behindWall` is what the wall replaces.
    public enum Control: String, CaseIterable, Sendable {
        case stop, pause, killSwitch, revokeAll, permissionsPanel, turnServiceOff, activityLog, savedAnswers, recordings, workflowsViewExportDelete,
             settings, language, deleteProviderKeys, localDataWipe, diagnostics, accountDeletion, signOut
        case startTask, startWorkflowOrRoutine, addProviderKey
    }
    public static let alwaysAvailable: Set<Control> = [.stop, .pause, .killSwitch, .revokeAll, .permissionsPanel, .turnServiceOff, .activityLog, .savedAnswers, .recordings,
                                                        .workflowsViewExportDelete, .settings, .language, .deleteProviderKeys, .localDataWipe, .diagnostics, .accountDeletion, .signOut]
    public static let behindWall: Set<Control> = [.startTask, .startWorkflowOrRoutine, .addProviderKey]
    public static func isAvailable(_ c: Control, walled: Bool) -> Bool { !walled || alwaysAvailable.contains(c) }
}
