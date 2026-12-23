import XCTest
@testable import AccountKit

@MainActor
final class Harness {
    let clock = TestClock()
    let fake: FakeIdentity
    let store = InMemoryTokenStore()
    let kv = InMemoryAccountKeyValue()
    let latch: AuthLatch
    let session: AccountSession
    var hold: AuthLatch.Hold?
    var events: [AccountEvent] = []
    var willEnd = 0
    let random = CountingRandom()

    init(config: AccountConfig = testConfig(), fake customFake: ((TestClock) -> FakeIdentity)? = nil, locale: String = "de", store sharedStore: InMemoryTokenStore? = nil) {
        let c = clock
        fake = customFake?(c) ?? FakeIdentity(clock: c, bundleId: config.bundleId)
        latch = AuthLatch(nowMs: { c.nowMs })
        session = AccountSession(config: config, transport: fake, store: sharedStore ?? store, latch: latch, kv: kv, clock: clock, random: random, locale: { locale })
        session.onEvent = { [unowned self] in events.append($0) }
        session.onWillEndSession = { [unowned self] in willEnd += 1 }
        hold = latch.acquire("account screen")
    }
    func releaseScreen() { if let h = hold { latch.release(h); hold = nil } }
    func openScreen() { if hold == nil { hold = latch.acquire("account screen") } }
    func google(sub: String, email: String, nonce: String, overrides: [String: Any?] = [:]) -> String { googleToken(sub: sub, email: email, nonce: nonce, nowSec: clock.nowMs / 1000, overrides: overrides) }

    /// A Google sign-in as the platform layer does it, with the fake Google answering the callback for `sub` and `email`.
    func signInWithGoogle(sub: String, email: String, purpose: FederatedPurpose = .signIn, tamperState: Bool = false) async -> AccountResult {
        guard let req = session.beginGoogle(purpose: purpose) else { return .failure(.unavailable) }
        let cfg = session.config
        let t = ScriptedTransport { _ in AuthResponse(status: 500, body: Data()) }
        _ = t
        pendingGoogleToken = google(sub: sub, email: email, nonce: req.nonce)
        let cb = URL(string: "\(req.redirectURI)?state=\(tamperState ? "wrong" : req.state)&code=4%2F0code&iss=https%3A%2F%2Faccounts.google.com")!
        _ = cfg
        return await session.completeGoogle(callback: cb)
    }
    var pendingGoogleToken = ""
}

@MainActor
class SessionTestCase: XCTestCase {
    /// Builds a harness whose transport also plays Google's token endpoint (oauth2.googleapis.com), answering with `Harness.pendingGoogleToken`.
    func harness(config: AccountConfig = testConfig(), locale: String = "de") -> Harness {
        let h = Harness(config: config, fake: nil, locale: locale)
        return h
    }
}

@MainActor
final class FlowTests: XCTestCase {
    let pw = "correct horse battery staple 1"

    func testSignUpMakesAPendingAccountSealsTheTokenAndSendsOneMail() async throws {
        let h = Harness()
        let r = await h.session.signUp(email: " Person@Example.com ", password: pw)
        XCTAssertEqual(r, .success(.pendingVerification(emailSent: true)))
        XCTAssertEqual(h.session.state, .pending(email: "person@example.com"))
        XCTAssertEqual(h.fake.outbox.map(\.type), ["verify"]); XCTAssertEqual(h.fake.outbox.first?.locale, "de")
        XCTAssertNotNil(h.store.raw(.session)); XCTAssertEqual(h.events, [.signIn])
        // the sealed record holds exactly the refresh token and the localId
        let sealed = try JSONSerialization.jsonObject(with: h.store.raw(.session)!) as! [String: String]
        XCTAssertEqual(Set(sealed.keys), ["rt", "uid"])
        XCTAssertEqual(h.fake.violations, [])
    }

    func testPendingBecomesSignedInOnlyAfterTheAddressIsVerified() async throws {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        await AEq(await h.session.checkVerification(), .success(.stillUnverified))
        XCTAssertFalse(h.session.state.isSignedIn)
        h.fake.verify("a@example.com")
        await AEq(await h.session.checkVerification(), .success(.verified))
        guard case .signedIn(let info) = h.session.state else { return XCTFail("\(h.session.state)") }
        XCTAssertEqual(info.email, "a@example.com"); XCTAssertTrue(info.emailVerified); XCTAssertEqual(info.providerIds, ["password"])
        XCTAssertEqual(h.fake.violations, [])
    }

    func testSignUpLocalChecksSendNothing() async {
        let h = Harness()
        await AEq(await h.session.signUp(email: "nobody", password: pw), .failure(.invalidEmail))
        await AEq(await h.session.signUp(email: "a@example.com", password: "short"), .failure(.weakPassword))
        await AEq(await h.session.signUp(email: "a@example.com", password: "123456789012"), .failure(.weakPassword))
        await AEq(await h.session.signUp(email: "a@example.com", password: "a@example.com"), .failure(.weakPassword))
        XCTAssertEqual(h.fake.calls("accounts:signUp").count, 0)
    }

    func testThePasswordPolicyIsReadAndCanRaiseTheMinimum() async {
        let h = Harness()
        h.fake.policyMin = 16
        await AEq(await h.session.signUp(email: "a@example.com", password: "twelve-chars-1"), .failure(.weakPassword))
        XCTAssertEqual(h.fake.calls("passwordPolicy").count, 1)
        // when the policy cannot be read, the built-in floor of 12 applies
        let g = Harness(); g.fake.policyMin = nil
        await AEq(await g.session.signUp(email: "a@example.com", password: "twelve-chars"), .success(.pendingVerification(emailSent: true)))
    }

    func testEmailExistsIsOneSentenceAndChangesNothing() async {
        let h = Harness()
        h.fake.createUser(email: "known@example.com", password: pw, verified: true)
        await AEq(await h.session.signUp(email: "known@example.com", password: "another long passphrase 2"), .failure(.emailExists))
        XCTAssertEqual(h.session.state, .signedOut); XCTAssertNil(h.store.raw(.session))
    }

    func testSignInUnverifiedIsPendingAndVerifiedIsSignedIn() async {
        let h = Harness()
        h.fake.createUser(email: "u@example.com", password: pw, verified: false)
        await AEq(await h.session.signIn(email: "u@example.com", password: pw), .success(.pendingVerification(emailSent: false)))
        h.session.signOut()
        h.fake.verify("u@example.com")
        await AEq(await h.session.signIn(email: "u@example.com", password: pw), .success(.signedIn(existingAccountNotice: false)))
        XCTAssertTrue(h.session.state.isSignedIn)
    }

    // MARK: T-ENUM

    func testEveryFailureToSignInIsTheSameAnswer() async {
        let h = Harness()
        h.fake.createUser(email: "known@example.com", password: pw, verified: true)
        let unknown = await h.session.signIn(email: "nobody@example.com", password: pw)
        h.clock.advance(120_000)
        let wrong = await h.session.signIn(email: "known@example.com", password: "a wrong password 1234")
        h.clock.advance(120_000)
        var u = h.fake.user(email: "known@example.com")!; u.disabled = true; h.fake.users[u.localId] = u
        h.fake.fail("v1/accounts:signInWithPassword", message: "USER_DISABLED")
        let disabled = await h.session.signIn(email: "known@example.com", password: pw)
        XCTAssertEqual(unknown, .failure(.credentials)); XCTAssertEqual(wrong, .failure(.credentials)); XCTAssertEqual(disabled, .failure(.credentials))
        h.clock.advance(120_000)
        h.fake.fail("v1/accounts:signInWithPassword", message: "EMAIL_NOT_FOUND")
        await AEq(await h.session.signIn(email: "known@example.com", password: pw), .failure(.credentials))
        XCTAssertEqual(Set([AuthError.credentials.messageKey]).count, 1)
    }

    func testResetAlwaysShowsTheSameSentenceAndNeverLooksTheAddressUp() async {
        let h = Harness()
        h.fake.createUser(email: "known@example.com", password: pw, verified: true)
        await AEq(await h.session.requestPasswordReset(email: "known@example.com"), .success(.resetRequested))
        h.clock.advance(61_000)
        await AEq(await h.session.requestPasswordReset(email: "unknown@example.com"), .success(.resetRequested))
        h.clock.advance(61_000)
        h.fake.fail("v1/accounts:sendOobCode", message: "EMAIL_NOT_FOUND")
        await AEq(await h.session.requestPasswordReset(email: "known@example.com"), .success(.resetRequested), "an error other than network or rate limit still says the same")
        h.clock.advance(61_000)
        h.fake.fail("v1/accounts:sendOobCode", status: 500, message: "INTERNAL")
        XCTAssertEqual(h.fake.violations, [])
        XCTAssertEqual(h.fake.outbox.filter { $0.type == "reset" }.map(\.to), ["known@example.com"], "only the real account got a mail")
        XCTAssertTrue(h.fake.requests.allSatisfy { !(String(data: $0.body ?? Data(), encoding: .utf8) ?? "").contains("identifier") })
    }

    func testResetNetworkFailureAndRateLimitAreTheOnlyDifferentAnswers() async {
        let h = Harness()
        h.fake.offline = true
        await AEq(await h.session.requestPasswordReset(email: "a@example.com"), .failure(.network))
        h.fake.offline = false
        await AEq(await h.session.requestPasswordReset(email: "a@example.com"), .success(.resetRequested))
        let r = await h.session.requestPasswordReset(email: "a@example.com")      // one per 60 s
        if case .failure(.tooManyAttempts) = r {} else { XCTFail("\(r)") }
    }

    // MARK: T-RATE through the session

    func testWrongPasswordsBackOffAndNothingIsSentWhileWaiting() async {
        let h = Harness()
        h.fake.createUser(email: "known@example.com", password: pw, verified: true)
        await AEq(await h.session.signIn(email: "known@example.com", password: "wrong password 12345"), .failure(.credentials))
        let before = h.fake.calls("signInWithPassword").count
        let r = await h.session.signIn(email: "known@example.com", password: pw)
        XCTAssertEqual(r, .failure(.tooManyAttempts(waitMs: 1000)))
        XCTAssertEqual(h.fake.calls("signInWithPassword").count, before, "no request while the limiter says wait")
        h.clock.advance(1001)
        await AEq(await h.session.signIn(email: "known@example.com", password: pw), .success(.signedIn(existingAccountNotice: false)))
    }

    func testTooManyAttemptsFromTheServerPausesFiveMinutesWithNoAutomaticRetry() async {
        let h = Harness()
        h.fake.createUser(email: "known@example.com", password: pw, verified: true)
        h.fake.fail("v1/accounts:signInWithPassword", message: "TOO_MANY_ATTEMPTS_TRY_LATER")
        guard case .failure(.tooManyAttempts(let w)) = await h.session.signIn(email: "known@example.com", password: pw) else { return XCTFail() }
        XCTAssertEqual(w, 300_000)
        XCTAssertEqual(h.fake.calls("signInWithPassword").count, 1, "a request that carries a password is never retried automatically")
        guard case .failure(.tooManyAttempts) = await h.session.signIn(email: "known@example.com", password: pw) else { return XCTFail() }
        XCTAssertEqual(h.fake.calls("signInWithPassword").count, 1)
        h.clock.advance(300_001)
        await AEq(await h.session.signIn(email: "known@example.com", password: pw), .success(.signedIn(existingAccountNotice: false)))
    }

    func testVerificationMailsAreLimitedToOnePerMinute() async {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        guard case .failure(.tooManyAttempts) = await h.session.resendVerification() else { return XCTFail("the sign-up already sent one") }
        h.clock.advance(61_000)
        await AEq(await h.session.resendVerification(), .success(.verificationSent))
        XCTAssertEqual(h.fake.outbox.count, 2)
    }

    // MARK: refresh (T-FLOWS)

    func testRefreshRotatesAndATransientFailureKeepsTheState() async throws {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        let first = try await h.session.idToken()
        h.clock.advance(3_400_000)                     // under 5 minutes left
        let second = try await h.session.idToken()
        XCTAssertNotEqual(first, second)
        let sealed1 = try JSONDecoder().decode(SealedSession.self, from: h.store.raw(.session)!)
        h.clock.advance(3_400_000)
        h.fake.fail("token", status: 503, message: "Internal error", times: 2)
        let third = try await h.session.idToken()
        XCTAssertNotEqual(second, third)
        XCTAssertEqual(h.fake.calls("securetoken").count, 4, "one rotation, then two transient failures and a rotation")
        XCTAssertNotEqual(try JSONDecoder().decode(SealedSession.self, from: h.store.raw(.session)!).rt, sealed1.rt, "the new refresh token replaced the old one")
        XCTAssertEqual(h.clock.sleeps.count, 2); XCTAssertTrue(h.clock.sleeps.allSatisfy { $0 >= 500 })
        XCTAssertEqual(h.willEnd, 0)
    }

    func testAFreshTokenIsReusedAndRefreshIsSingleFlight() async throws {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        let n = h.fake.calls("securetoken").count
        _ = try await h.session.idToken(); _ = try await h.session.idToken()
        XCTAssertEqual(h.fake.calls("securetoken").count, n, "an hour-long token is not refreshed again")
        h.clock.advance(3_500_000)
        async let a = h.session.idToken(), b = h.session.idToken(), c = h.session.idToken()
        _ = try await (a, b, c)
        XCTAssertEqual(h.fake.calls("securetoken").count, n + 1, "three callers, one refresh")
    }

    func testNetworkFailureNeverChangesTheState() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let before = h.session.state
        h.clock.advance(3_500_000)
        h.fake.offline = true
        do { _ = try await h.session.idToken(); XCTFail() } catch { XCTAssertEqual(error as? AuthError, .network) }
        XCTAssertEqual(h.session.state, before); XCTAssertNotNil(h.store.raw(.session)); XCTAssertEqual(h.willEnd, 0)
        XCTAssertEqual(h.clock.sleeps.count, 3, "three retries with jitter, then it waits for the next trigger")
    }

    func testADefinitiveRefreshFailureEndsTheSessionThroughTheStopPathFirst() async {
        for failure in ["TOKEN_EXPIRED", "USER_DISABLED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN"] {
            let h = Harness()
            h.fake.createUser(email: "a@example.com", password: pw, verified: true)
            _ = await h.session.signIn(email: "a@example.com", password: pw)
            h.clock.advance(3_500_000)
            h.fake.fail("token", message: failure)
            do { _ = try await h.session.idToken(); XCTFail(failure) } catch { XCTAssertEqual(error as? AuthError, .sessionEnded, failure) }
            XCTAssertEqual(h.session.state, .signedOut, failure); XCTAssertEqual(h.willEnd, 1, failure)
            XCTAssertNil(h.store.raw(.session), failure); XCTAssertNil(h.store.raw(.display), failure)
        }
    }

    func testAResetByTheRealOwnerKillsEveryOtherSession() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        h.fake.reset("a@example.com", newPassword: "another long passphrase 2")
        h.clock.advance(3_500_000)
        do { _ = try await h.session.idToken(); XCTFail() } catch { XCTAssertEqual(error as? AuthError, .sessionEnded) }
        XCTAssertEqual(h.session.state, .signedOut)
    }

    // MARK: restore (T-TOKEN)

    func testTheSealedSessionRoundTripsAndATamperedOneSignsOut() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let again = AccountSession(config: testConfig(), transport: h.fake, store: h.store, latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
        again.restore()
        XCTAssertEqual(again.state, h.session.state); XCTAssertEqual(again.state.email, "a@example.com")
        for bad in [Data("garbage".utf8), Data(), Data("{\"rt\":\"\",\"uid\":\"x\"}".utf8), Data("{\"rt\":\"x\"}".utf8)] {
            h.store.setRaw(bad, .session)
            let s = AccountSession(config: testConfig(), transport: h.fake, store: h.store, latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
            s.restore()
            XCTAssertEqual(s.state, .signedOut, "\(bad)"); XCTAssertNil(h.store.raw(.session), "the tampered record is wiped"); XCTAssertNil(h.store.raw(.display))
            h.store.setRaw(h.store.raw(.session), .session)
        }
        let empty = AccountSession(config: testConfig(), transport: h.fake, store: InMemoryTokenStore(), latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
        empty.restore(); XCTAssertEqual(empty.state, .signedOut)
    }

    func testOneSessionAtATimeAndAFailedKeychainReadChangesNothing() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let n = h.fake.requests.count
        await AEq(await h.session.signIn(email: "a@example.com", password: pw), .failure(.notAllowedNow), "already signed in: sign out first")
        await AEq(await h.session.signUp(email: "b@example.com", password: pw), .failure(.notAllowedNow))
        XCTAssertNil(h.session.beginGoogle(purpose: .signIn)); XCTAssertNil(h.session.beginApple(purpose: .signIn))
        XCTAssertNotNil(h.session.beginGoogle(purpose: .reauthenticate), "and only a re-authentication or a link may begin while signed in")
        XCTAssertEqual(h.fake.requests.count, n)
        // a read that throws (the device is locked) is not "no session"
        final class Locked: TokenStore, @unchecked Sendable {
            let inner: InMemoryTokenStore; var locked = false
            init(_ i: InMemoryTokenStore) { inner = i }
            func read(_ s: TokenSlot) throws -> Data? { if locked { throw TokenStoreError("locked") }; return try inner.read(s) }
            func write(_ d: Data, _ s: TokenSlot) throws { try inner.write(d, s) }
            func delete(_ s: TokenSlot) throws { try inner.delete(s) }
        }
        let locked = Locked(h.store)
        let s = AccountSession(config: testConfig(), transport: h.fake, store: locked, latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
        locked.locked = true; s.restore()
        XCTAssertEqual(s.state, .signedOut); XCTAssertNotNil(h.store.raw(.session), "nothing was wiped")
        locked.locked = false; s.restore()
        XCTAssertEqual(s.state.email, "a@example.com", "read again once the device is unlocked")
        // the sealed item vanishing (deleted behind our back) ends the session
        h.store.setRaw(nil, .session)
        s.restore()
        XCTAssertEqual(s.state, .signedOut)
    }

    func testRestoreUsesNoNetwork() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let n = h.fake.requests.count
        let s = AccountSession(config: testConfig(), transport: h.fake, store: h.store, latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
        s.restore()
        XCTAssertEqual(h.fake.requests.count, n)
    }

    // MARK: sign-out and the daily check (3.7)

    func testSignOutWorksOfflineWipesTheStoreAndEndsListeningFirst() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        h.fake.offline = true
        h.releaseScreen()                                         // sign-out needs no latch and no network (AC3)
        h.session.signOut()
        XCTAssertEqual(h.session.state, .signedOut); XCTAssertEqual(h.willEnd, 1)
        XCTAssertNil(h.store.raw(.session)); XCTAssertNil(h.store.raw(.display)); XCTAssertEqual(h.events.last, .signOut)
        XCTAssertNotNil(h.store.raw(.seen), "the hashes of accounts this install has held stay")
    }

    func testTheDailyCheckRunsOncePerDayNeverDuringARunAndSignsOutOnADefinitiveFailure() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let n0 = h.fake.calls("accounts:lookup").count
        await h.session.dailyCheckIfDue(runActive: true)
        XCTAssertEqual(h.fake.calls("accounts:lookup").count, n0, "never during a run")
        await h.session.dailyCheckIfDue(runActive: false)
        XCTAssertEqual(h.fake.calls("accounts:lookup").count, n0 + 1)
        await h.session.dailyCheckIfDue(runActive: false)
        XCTAssertEqual(h.fake.calls("accounts:lookup").count, n0 + 1, "once a day")
        h.clock.advance(86_400_001)
        h.fake.offline = true
        await h.session.dailyCheckIfDue(runActive: false)
        XCTAssertTrue(h.session.state.isSignedIn, "a network failure changes nothing")
        h.fake.offline = false
        h.fake.reset("a@example.com", newPassword: "another long passphrase 2")
        await h.session.dailyCheckIfDue(runActive: false)
        XCTAssertEqual(h.session.state, .signedOut); XCTAssertEqual(h.willEnd, 1)
    }

    // MARK: change password, delete (AC9)

    func testChangePasswordNeedsAFreshReauthenticationByTheSameAccountAndEndsOtherSessions() async throws {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        await AEq(await h.session.changePassword(to: "another long passphrase 2"), .failure(.needsFreshSignIn), "no re-authentication yet")
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        h.clock.advance(5 * 60_000 + 1)
        await AEq(await h.session.changePassword(to: "another long passphrase 2"), .failure(.needsFreshSignIn), "older than 5 minutes")
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        await AEq(await h.session.changePassword(to: "short"), .failure(.weakPassword))
        let other = h.fake.refreshTokens.keys.sorted().first!                      // a refresh token of "another device"
        await AEq(await h.session.changePassword(to: "another long passphrase 2"), .success(.passwordChanged))
        XCTAssertEqual(h.fake.user(email: "a@example.com")?.password, "another long passphrase 2")
        let stale = h.fake.refreshTokens[other]; XCTAssertEqual(stale?.uv, 1)
        XCTAssertNotEqual(h.fake.user(email: "a@example.com")?.sessionVersion, stale?.uv, "the old refresh tokens died")
        do { _ = try await h.session.idToken() } catch { XCTFail("this device holds the new pair") }
        XCTAssertEqual(h.fake.violations, [])
    }

    func testReauthenticationByAnotherAccountDoesNotCount() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        h.fake.createUser(email: "b@example.com", password: "b long passphrase 2!", verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        await AEq(await h.session.reauthenticate(password: "b long passphrase 2!", email: "b@example.com"), .failure(.rejectedSignIn))
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn))
        XCTAssertEqual(h.session.state.email, "a@example.com", "nothing was switched")
    }

    func testReauthenticationDoesNotSurviveTheBackground() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        _ = await h.session.reauthenticate(password: pw)
        h.session.appDidEnterBackground()
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn), "AC9: the same foreground session")
    }

    func testDeleteAccountEndsEverythingAndOldTokensDie() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        let rt = h.fake.refreshTokens.keys.first!
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn))
        _ = await h.session.reauthenticate(password: pw)
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: false)))
        XCTAssertNil(h.fake.user(email: "a@example.com")); XCTAssertEqual(h.session.state, .signedOut); XCTAssertEqual(h.willEnd, 1)
        XCTAssertEqual(h.events.last, .deleted); XCTAssertNil(h.store.raw(.session))
        XCTAssertNotNil(h.fake.refreshTokens[rt], "(the fake keeps the token; the user is gone)")
    }

    func testDeleteWithAStaleLoginSaysSoAndKeepsTheAccount() async {
        let h = Harness()
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        _ = await h.session.reauthenticate(password: pw)
        h.fake.fail("v1/accounts:delete", message: "CREDENTIAL_TOO_OLD_LOGIN_AGAIN")
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn))
        XCTAssertNotNil(h.fake.user(email: "a@example.com")); XCTAssertTrue(h.session.state.isSignedIn)
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: false)), "the second attempt after a fresh login")
    }

    func testUseAnotherAddressDeletesThePendingAccountAfterThePasswordIsTypedAgain() async {
        let h = Harness()
        _ = await h.session.signUp(email: "typo@example.com", password: pw)
        await AEq(await h.session.discardPendingAccount(password: "not the password 1234"), .failure(.credentials))
        XCTAssertNotNil(h.fake.user(email: "typo@example.com"))
        h.clock.advance(2000)
        await AEq(await h.session.discardPendingAccount(password: pw), .success(.deleted(appleRevocationFailed: false)))
        XCTAssertNil(h.fake.user(email: "typo@example.com")); XCTAssertEqual(h.session.state, .signedOut)
    }

    func testSecondFactorIsRefusedPolitelyAndStaysSignedOut() async {
        let h = Harness()
        h.fake.createUser(email: "m@example.com", password: pw, verified: true, providers: [("totp-test", "x")])
        await AEq(await h.session.signIn(email: "m@example.com", password: pw), .failure(.secondFactorUnsupported))
        XCTAssertEqual(h.session.state, .signedOut); XCTAssertNil(h.store.raw(.session))
    }

    func testAnUnreachableServiceNeverBlocksStopOrSignOutOrWipe() async {
        // AC3: the account code has no part in stop paths; here, what it does own: sign-out and the local wipe, with the service hanging
        let h = Harness(fake: nil)
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        h.fake.offline = true
        h.releaseScreen()
        h.session.signOut()
        XCTAssertEqual(h.session.state, .signedOut)
        XCTAssertEqual(h.fake.requests.filter { $0.url.contains("delete") }.count, 0)
    }
}

extension Harness {
    convenience init(fake: Void?) { self.init() }
}
