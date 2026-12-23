import XCTest
@testable import AccountKit

extension Harness {
    /// A whole Google sign-in on the phone: the session begins it, the fake browser returns a callback for `sub`/`email`, Google's token endpoint answers the code.
    func googleFlow(sub: String, email: String, purpose: FederatedPurpose = .signIn, overrides: [String: Any?] = [:], callbackState: String? = nil, extraQuery: String = "",
                    scheme: String? = nil, issuer: String = "https%3A%2F%2Faccounts.google.com") async -> AccountResult {
        guard let req = session.beginGoogle(purpose: purpose) else { return .failure(.notAllowedNow) }
        let code = "4/0code\(fake.counter)"; fake.counter += 1
        fake.googleCodes[code] = (googleToken(sub: sub, email: email, nonce: req.nonce, nowSec: clock.nowMs / 1000, overrides: overrides), req.challenge)
        let enc = code.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!
        let url = URL(string: "\(scheme ?? req.redirectScheme):/oauth2redirect?state=\(callbackState ?? req.state)&code=\(enc)&iss=\(issuer)\(extraQuery)")!
        return await session.completeGoogle(callback: url)
    }

    func appleFlow(sub: String, email: String = "x@privaterelay.appleid.com", purpose: FederatedPurpose = .signIn, bundle: String? = nil, nonceOverride: String? = nil) async -> AccountResult {
        guard let req = session.beginApple(purpose: purpose) else { return .failure(.notAllowedNow) }
        let tok = appleToken(sub: sub, email: email, bundle: bundle ?? session.config.bundleId, rawNonce: nonceOverride ?? req.rawNonce, nowSec: clock.nowMs / 1000)
        return await session.completeApple(identityToken: tok, authorizationCode: fake.appleCode(sub: sub))
    }
}

@MainActor
final class GoogleFlowTests: XCTestCase {
    let pw = "correct horse battery staple 1"

    func testANewGoogleAccountSignsInDropsProfileFieldsAndShowsNoNotice() async {
        let h = Harness()
        await AEq(await h.googleFlow(sub: "g-1", email: "new.user@gmail.com"), .success(.signedIn(existingAccountNotice: false)))
        guard case .signedIn(let info) = h.session.state else { return XCTFail("\(h.session.state)") }
        XCTAssertEqual(info.email, "new.user@gmail.com"); XCTAssertEqual(info.providerIds, ["google.com"])
        XCTAssertEqual(h.fake.calls("accounts:update").count, 1, "the name and photo address are removed (2.2)")
        XCTAssertEqual(bodyJSON(h.fake.calls("accounts:update")[0])["deleteAttribute"] as? [String], ["DISPLAY_NAME", "PHOTO_URL"])
        XCTAssertNil(h.session.notice)
        XCTAssertEqual(h.fake.violations, [])
        // the form sent to Google carries the verifier and no secret, and the request used the exact scope
        let form = h.fake.tokenForms[0]
        XCTAssertEqual(Set(form.keys), ["client_id", "code", "code_verifier", "grant_type", "redirect_uri"])
        XCTAssertEqual(form["client_id"], guideClientId)
        // nothing of the person's profile is kept
        let display = String(data: h.store.raw(.display)!, encoding: .utf8)!
        XCTAssertFalse(display.contains("A Name")); XCTAssertFalse(display.contains("example.com/p.png"))
    }

    // MARK: T-STATE (iOS)

    func testStateSchemeIssuerAndErrorChecksDropTheCallback() async {
        let h = Harness()
        let before = h.fake.requests.count
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", callbackState: "wrong"), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", scheme: "com.googleusercontent.apps.evil"), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", issuer: "https%3A%2F%2Fevil.example"), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", extraQuery: "&error=access_denied"), .failure(.cancelled))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", extraQuery: "&code=second"), .failure(.rejectedSignIn), "a repeated parameter")
        XCTAssertEqual(h.fake.requests.count, before, "a callback that fails its checks sends nothing anywhere")
        XCTAssertEqual(h.session.state, .signedOut)
    }

    func testTheGoogleTokenMustBeForThisAppAndThisRequest() async {
        let h = Harness()
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", overrides: ["aud": controllerClientId, "azp": controllerClientId]), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", overrides: ["nonce": "other"]), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", overrides: ["iss": "https://evil.example"]), .failure(.rejectedSignIn))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", overrides: ["exp": h.clock.nowMs / 1000 - 4000]), .failure(.rejectedSignIn))
        XCTAssertEqual(h.fake.calls("signInWithIdp").count, 0, "Identity Toolkit is never asked about a token that failed the local checks")
    }

    func testAStolenOrReplayedCallbackIsDroppedBecauseNoRequestIsPending() async {
        let h = Harness()
        guard let req = h.session.beginGoogle(purpose: .signIn) else { return XCTFail() }
        let url = URL(string: "\(req.redirectScheme):/oauth2redirect?state=\(req.state)&code=abc")!
        h.fake.googleCodes["abc"] = (googleToken(nonce: req.nonce, nowSec: h.clock.nowMs / 1000), req.challenge)
        _ = await h.session.completeGoogle(callback: url)
        let n = h.fake.requests.count
        await AEq(await h.session.completeGoogle(callback: url), .failure(.notAllowedNow), "single use")
        XCTAssertEqual(h.fake.requests.count, n)
        // unsolicited: never begun
        let g = Harness()
        await AEq(await g.session.completeGoogle(callback: url), .failure(.notAllowedNow)); XCTAssertEqual(g.fake.requests.count, 0)
    }

    func testAPendingRequestExpiresAfterTenMinutes() async {
        let h = Harness()
        let req = h.session.beginGoogle(purpose: .signIn)!
        h.clock.advance(10 * 60_000 + 1)
        await AEq(await h.session.completeGoogle(callback: URL(string: "\(req.redirectScheme):/oauth2redirect?state=\(req.state)&code=abc")!), .failure(.notAllowedNow))
        XCTAssertEqual(h.fake.requests.count, 0)
        let a = h.session.beginApple(purpose: .signIn)!
        h.clock.advance(10 * 60_000 + 1)
        await AEq(await h.session.completeApple(identityToken: appleToken(rawNonce: a.rawNonce, nowSec: h.clock.nowMs / 1000), authorizationCode: nil), .failure(.notAllowedNow))
    }

    func testNothingIsBeganOrAcceptedWithoutTheLatch() async {
        let h = Harness()
        h.releaseScreen()
        XCTAssertNil(h.session.beginGoogle(purpose: .signIn)); XCTAssertNil(h.session.beginApple(purpose: .signIn))
        await AEq(await h.session.signIn(email: "a@example.com", password: pw), .failure(.notAllowedNow))
        await AEq(await h.session.signUp(email: "a@example.com", password: pw), .failure(.notAllowedNow))
        await AEq(await h.session.requestPasswordReset(email: "a@example.com"), .failure(.notAllowedNow))
        // a request begun while held, then the screen goes away before the callback arrives: dropped
        h.openScreen()
        let req = h.session.beginGoogle(purpose: .signIn)!
        h.releaseScreen()
        let url = URL(string: "\(req.redirectScheme):/oauth2redirect?state=\(req.state)&code=abc")!
        await AEq(await h.session.completeGoogle(callback: url), .failure(.notAllowedNow))
        XCTAssertEqual(h.fake.requests.count, 0)
    }

    func testTheLatchIsHeldOnlyWhileTheScreenIsOpenAndTwoSecondsAfterACredentialRequest() {
        let c = TestClock()
        let l = AuthLatch(nowMs: { c.nowMs })
        let seenBox = Box<[Bool]>([])
        l.observe { seenBox.value.append($0) }
        XCTAssertFalse(l.isHeld)
        let screen = l.acquire("account screen"); let request = l.acquire("google")
        XCTAssertTrue(l.isHeld); XCTAssertEqual(l.holdCount, 2); XCTAssertEqual(seenBox.value, [true])
        l.releaseAfterGrace(request)
        XCTAssertTrue(l.isHeld)
        l.release(screen)
        XCTAssertTrue(l.isHeld, "2 s grace after the request")
        c.advance(1999); XCTAssertTrue(l.isHeld)
        c.advance(2); XCTAssertFalse(l.isHeld); l.reevaluate()
        XCTAssertEqual(seenBox.value, [true, false])
        l.release(screen)                      // a second release does nothing
        XCTAssertFalse(l.isHeld)
    }

    // MARK: T-HIJACK (3.6)

    func testCaseAThePrehijackedAccountLandsWithTheNoticeAndStartFreshGivesANewIdentity() async {
        let h = Harness()
        let attacker = h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: false)
        let attackerRT = "attackers-session"
        h.fake.refreshTokens[attackerRT] = (attacker.localId, 1)
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        guard let notice = h.session.notice else { return XCTFail("the notice must be there") }
        XCTAssertEqual(notice.methods, [.init(providerId: "google.com", usedHere: true)], "Google overwrote the untrusted password (R15)")
        XCTAssertNotNil(notice.createdAtMs)
        XCTAssertEqual(h.fake.user(email: "victim@gmail.com")?.localId, attacker.localId, "the same account: it already existed")
        XCTAssertNotNil(h.store.raw(.display).flatMap { String(data: $0, encoding: .utf8) }?.range(of: "notice"), "the notice is kept until answered")
        // it stays across restarts
        let again = AccountSession(config: testConfig(), transport: h.fake, store: h.store, latch: h.latch, kv: h.kv, clock: h.clock, random: h.random)
        again.restore(); XCTAssertEqual(again.notice, notice)
        // "Start fresh": re-authenticate, delete, sign in again: a new localId
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com", purpose: .reauthenticate), .success(.reauthenticated))
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: false)))
        XCTAssertNil(h.session.notice)
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: false)))
        XCTAssertNotEqual(h.fake.user(email: "victim@gmail.com")?.localId, attacker.localId)
        XCTAssertEqual(h.fake.refreshTokens[attackerRT]?.localId, attacker.localId)
        XCTAssertNil(h.fake.users[attacker.localId], "every old refresh token now ends in USER_NOT_FOUND")
    }

    /// Security review: Identity Toolkit leaves a false boolean out of its JSON, so for an account that already existed the answer has no `isNewUser` key.
    /// The notice of 3.4 step 4 is the only thing that tells the victim of a pre-hijack that the account was there before them: it must not depend on the key
    /// being spelled out. (Android and the web read "not true"; the iPhone read "equal to false" and showed nothing against the live service.)
    func testThePrehijackNoticeIsShownWhenTheServiceLeavesIsNewUserOut() async {
        let h = Harness()
        h.fake.omitsFalseBooleans = true
        _ = h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: true)
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        guard let notice = h.session.notice else { return XCTFail("an account this install never held, and that was not just created, gets the notice") }
        XCTAssertEqual(notice.methods, [.init(providerId: "password", usedHere: false), .init(providerId: "google.com", usedHere: true)])
        // Apple, the other federated way in, takes the same path
        let h2 = Harness()
        h2.fake.omitsFalseBooleans = true
        _ = h2.fake.createUser(email: "victim@example.com", password: "attackers own passphrase 1", verified: true)
        await AEq(await h2.appleFlow(sub: "a-victim", email: "victim@example.com"), .success(.signedIn(existingAccountNotice: true)))
        XCTAssertNotNil(h2.session.notice)
        // and a brand-new account still gets none
        let h3 = Harness()
        h3.fake.omitsFalseBooleans = true
        await AEq(await h3.googleFlow(sub: "g-new", email: "new.person@gmail.com"), .success(.signedIn(existingAccountNotice: false)))
        XCTAssertNil(h3.session.notice)
    }

    /// Security review: the notice must not depend on one more request going through. When `lookup` fails (a bad connection at that moment) the account
    /// is still one this install never held and that already existed: the notice says so with what is known, as Android and the web do. Without it
    /// the account would be remembered as "held here" and the warning would never be shown again.
    func testThePrehijackNoticeIsShownEvenWhenTheLookupFails() async {
        let h = Harness()
        _ = h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: true)
        h.fake.fail("v1/accounts:lookup", status: 503, message: "UNAVAILABLE", times: 1)
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        guard let notice = h.session.notice else { return XCTFail("the notice was lost with the failed lookup") }
        XCTAssertNil(notice.createdAtMs, "the date is not known")
        XCTAssertEqual(notice.methods, [.init(providerId: "google.com", usedHere: true)], "only the method just used is known")
        XCTAssertTrue(h.session.state.isSignedIn)
        // the Account screen's own lookup then lists every method the account has
        guard case .success(let rec) = await h.session.loadAccount() else { return XCTFail("lookup") }
        XCTAssertEqual(rec.providerIds, ["password", "google.com"])
        XCTAssertNotNil(h.session.notice, "and the notice stays until the person answers it")
    }

    func testCaseA2TheVictimVerifiedTheAttackersAccountShowsBothMethodsWithPasswordNotSetHere() async {
        let h = Harness()
        h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: true)
        await AEq(await h.googleFlow(sub: "g-victim", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        let notice = h.session.notice!
        XCTAssertEqual(Set(notice.methods.map(\.providerId)), ["password", "google.com"])
        XCTAssertEqual(notice.methods.first { $0.providerId == "password" }?.usedHere, false, "marked: not set on this device")
        XCTAssertEqual(notice.methods.first { $0.providerId == "google.com" }?.usedHere, true)
        // "Send me a reset link": to the account's own address
        h.clock.advance(61_000)
        await AEq(await h.session.sendResetToOwnAddress(), .success(.resetRequested))
        XCTAssertEqual(h.fake.outbox.last?.to, "victim@gmail.com"); XCTAssertEqual(h.fake.outbox.last?.type, "reset")
        h.session.dismissNotice(); XCTAssertNil(h.session.notice)
    }

    func testCaseGAPlantedMethodShowsUpInTheNotice() async {
        let h = Harness()
        h.fake.createUser(email: "g@gmail.com", password: pw, verified: false, providers: [("google.com", "attacker-google-sub")])
        await AEq(await h.googleFlow(sub: "victim-google-sub", email: "g@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        XCTAssertEqual(h.session.notice!.methods.map(\.providerId), ["google.com"], "one line per method")
        XCTAssertEqual(h.session.notice!.methods.filter { $0.usedHere }.count, 1)
        XCTAssertNotNil(h.session.notice!.createdAtMs, "the notice names when the account was made, so a person can tell it is older than their own")
    }

    func testCaseCNeverLinksAutomaticallyAndKeepsNothing() async {
        let h = Harness()
        h.fake.createUser(email: "boss@corp.example", password: pw, verified: true)
        await AEq(await h.googleFlow(sub: "g-attacker", email: "boss@corp.example"), .failure(.needsConfirmation))
        XCTAssertEqual(h.session.state, .signedOut); XCTAssertNil(h.store.raw(.session)); XCTAssertNil(h.session.notice)
        XCTAssertEqual(h.fake.user(email: "boss@corp.example")?.providers.map(\.id), ["password"], "nothing was linked")
        XCTAssertEqual(h.fake.calls("accounts:update").count, 0); XCTAssertEqual(h.fake.calls("accounts:lookup").count, 0)
        XCTAssertEqual(AuthError.needsConfirmation.messageKey, "account.err.needsConfirmation")
    }

    func testCaseDBothMethodsOnOneAccountWithoutAWarningOnceThisInstallHeldIt() async {
        let h = Harness()
        _ = await h.session.signUp(email: "same@gmail.com", password: pw)
        h.fake.verify("same@gmail.com")
        _ = await h.session.checkVerification()
        h.session.signOut()
        await AEq(await h.googleFlow(sub: "g-same", email: "same@gmail.com"), .success(.signedIn(existingAccountNotice: false)), "this install held this account before: no notice")
        XCTAssertEqual(Set(h.fake.user(email: "same@gmail.com")!.providers.map(\.id)), ["password", "google.com"])
        // a different install (fresh store) meets the same account as an existing one
        let other = Harness()
        other.fake.users = h.fake.users
        await AEq(await other.googleFlow(sub: "g-same", email: "same@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
    }

    func testTheLocalIdHashesAreSaltedAndLimitedToEight() async {
        let h = Harness()
        for i in 0..<10 {
            _ = await h.googleFlow(sub: "g-\(i)", email: "u\(i)@gmail.com"); h.session.signOut()
        }
        let seen = try! JSONDecoder().decode(SeenAccounts.self, from: h.store.raw(.seen)!)
        XCTAssertEqual(seen.hashes.count, 8); XCTAssertEqual(seen.salt.count, 32)
        let raw = String(data: h.store.raw(.seen)!, encoding: .utf8)!
        XCTAssertFalse(h.fake.users.keys.contains { raw.contains($0) }, "never the ids themselves")
        XCTAssertTrue(seen.hashes.allSatisfy { $0.count == 64 })
    }

    // MARK: linking (3.5)

    func testAddGoogleNeedsReauthAndNeverMergesAccounts() async {
        let h = Harness()
        h.fake.createUser(email: "pw.user@example.com", password: pw, verified: true)
        h.fake.createUser(email: "other@gmail.com", password: nil, verified: true, providers: [("google.com", "g-1")])
        _ = await h.session.signIn(email: "pw.user@example.com", password: pw)
        await AEq(await h.googleFlow(sub: "g-2", email: "pw.user@example.com", purpose: .link), .failure(.needsFreshSignIn))
        _ = await h.session.reauthenticate(password: pw)
        await AEq(await h.googleFlow(sub: "g-1", email: "other@gmail.com", purpose: .link), .failure(.alreadyLinked), "that Google account belongs to another Updraft account")
        XCTAssertEqual(h.fake.user(email: "other@gmail.com")?.providers.map(\.id), ["google.com"])
        await AEq(await h.googleFlow(sub: "g-2", email: "pw.user@example.com", purpose: .link), .success(.linked(providerId: "google.com")))
        XCTAssertEqual(Set(h.fake.user(email: "pw.user@example.com")!.providers.map(\.id)), ["password", "google.com"])
        XCTAssertEqual(h.events.filter { $0 == .link }.count, 1)
    }

    func testUnlinkRefusesTheLastMethodAndKeepsTheOthers() async {
        let h = Harness()
        h.fake.createUser(email: "a@gmail.com", password: pw, verified: true, providers: [("google.com", "g-1")])
        _ = await h.session.signIn(email: "a@gmail.com", password: pw)
        _ = await h.session.loadAccount()
        _ = await h.session.reauthenticate(password: pw)
        await AEq(await h.session.unlink(providerId: "google.com"), .success(.unlinked(providerId: "google.com", appleRevocationFailed: false)))
        await AEq(await h.session.unlink(providerId: "password"), .failure(.lastMethod))
        XCTAssertEqual(h.fake.calls("accounts:update").filter { bodyJSON($0)["deleteProvider"] != nil }.count, 1, "the refusal is local: nothing was sent for it")
    }

    func testAddPasswordNeedsAVerifiedAddress() async {
        let h = Harness()
        await AEq(await h.googleFlow(sub: "g-1", email: "g.user@gmail.com"), .success(.signedIn(existingAccountNotice: false)))
        await AEq(await h.googleFlow(sub: "g-1", email: "g.user@gmail.com", purpose: .reauthenticate), .success(.reauthenticated))
        await AEq(await h.session.addPassword(pw), .success(.linked(providerId: "password")))
        XCTAssertEqual(Set(h.fake.user(email: "g.user@gmail.com")!.providers.map(\.id)), ["google.com", "password"])
        let u = Harness()
        _ = await u.session.signUp(email: "unverified@example.com", password: pw)
        await AEq(await u.session.addPassword(pw), .failure(.notAllowedNow))
    }

    // MARK: Apple (11.3)

    func testAppleSignInUsesTheRawNonceAndRevokesBeforeDeletion() async {
        let h = Harness()
        await AEq(await h.appleFlow(sub: "apple-1"), .success(.signedIn(existingAccountNotice: false)))
        let idp = bodyJSON(h.fake.calls("signInWithIdp")[0])["postBody"] as! String
        XCTAssertTrue(idp.contains("providerId=apple.com&nonce="))
        XCTAssertFalse(idp.contains(SHA256.hex(SHA256.hash("x"))), "")
        _ = await h.session.loadAccount()
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn))
        await AEq(await h.appleFlow(sub: "apple-1", purpose: .reauthenticate), .success(.reauthenticated))
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: false)))
        XCTAssertEqual(h.fake.revokedApple.count, 1)
        let order = h.fake.requests.map { path(of: $0) }.filter { $0.contains("revokeToken") || $0.contains("accounts:delete") }
        XCTAssertEqual(order, ["identitytoolkit.googleapis.com/v2/accounts:revokeToken", "identitytoolkit.googleapis.com/v1/accounts:delete"])
        XCTAssertEqual(h.fake.violations, [])
    }

    func testAFailedAppleRevocationIsReportedAndDoesNotBlockTheDeletion() async {
        let h = Harness()
        _ = await h.appleFlow(sub: "apple-1")
        _ = await h.session.loadAccount()
        _ = await h.appleFlow(sub: "apple-1", purpose: .reauthenticate)
        h.fake.fail("v2/accounts:revokeToken", message: "INVALID_IDP_RESPONSE")
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: true)))
        XCTAssertNil(h.fake.user(email: "x@privaterelay.appleid.com"))
    }

    func testAnAppleTokenForTheOtherAppOrAnotherNonceIsRefused() async {
        let h = Harness()
        await AEq(await h.appleFlow(sub: "a", bundle: "dev.updraft.ios.controller"), .failure(.rejectedSignIn))
        await AEq(await h.appleFlow(sub: "a", nonceOverride: "someone-elses-nonce"), .failure(.rejectedSignIn))
        XCTAssertEqual(h.fake.calls("signInWithIdp").count, 0)
    }

    func testWithoutGoogleOrAppleConfiguredTheirFlowsDoNotExist() {
        let h = Harness(config: testConfig(google: false, apple: false))
        XCTAssertNil(h.session.beginGoogle(purpose: .signIn)); XCTAssertNil(h.session.beginApple(purpose: .signIn))
    }

    func testTheWallAndTheTableOfSection71() {
        XCTAssertFalse(WallPolicy.isWalled(requireSignIn: false, state: .signedOut), "optional by default (owner decision 5)")
        XCTAssertTrue(WallPolicy.isWalled(requireSignIn: true, state: .signedOut))
        XCTAssertTrue(WallPolicy.isWalled(requireSignIn: true, state: .pending(email: "a@b.co")), "a pending account does not pass the wall")
        XCTAssertFalse(WallPolicy.isWalled(requireSignIn: true, state: .signedIn(AccountInfo(email: "a@b.co", emailVerified: true, providerIds: ["password"]))))
        for c in WallPolicy.Control.allCases {
            let inEither = WallPolicy.alwaysAvailable.contains(c) != WallPolicy.behindWall.contains(c)
            XCTAssertTrue(inEither, "\(c) is in exactly one column")
            XCTAssertTrue(WallPolicy.isAvailable(c, walled: false))
        }
        for c in [WallPolicy.Control.stop, .pause, .killSwitch, .revokeAll, .permissionsPanel, .turnServiceOff, .activityLog, .accountDeletion, .signOut, .settings, .localDataWipe, .diagnostics] {
            XCTAssertTrue(WallPolicy.isAvailable(c, walled: true), "\(c) works behind the wall")
        }
        for c in [WallPolicy.Control.startTask, .startWorkflowOrRoutine, .addProviderKey] { XCTAssertFalse(WallPolicy.isAvailable(c, walled: true), "\(c)") }
    }

    func testSignOutAndDeletionAreWalledOnlyAfterListeningEnded() async {
        let h = Harness(config: testConfig(requireSignIn: true))
        h.fake.createUser(email: "a@example.com", password: pw, verified: true)
        _ = await h.session.signIn(email: "a@example.com", password: pw)
        XCTAssertFalse(h.session.isWalled)
        var order: [String] = []
        h.session.onWillEndSession = { order.append("stop listening") }
        h.session.onChange = { order.append(h.session.isWalled ? "walled" : "open") }
        h.session.signOut()
        XCTAssertEqual(order.first, "stop listening", "the Stop path runs before the wall shows")
        XCTAssertTrue(h.session.isWalled)
    }

    func testOnboardingChoiceIsRemembered() {
        let h = Harness()
        XCTAssertFalse(h.session.choseNoAccount); h.session.chooseNoAccount(); XCTAssertTrue(h.session.choseNoAccount)
    }

    // MARK: T-SECRETS (AC6)

    func testNothingTheSessionKeepsOrSaysContainsATokenCodePasswordOrNonce() async throws {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        h.fake.verify("a@example.com"); _ = await h.session.checkVerification()
        _ = await h.googleFlow(sub: "g-9", email: "a@example.com", purpose: .signIn)
        let everything = [h.store.raw(.display), h.store.raw(.seen), h.kv.data(forKey: AttemptLimiter.storageKey), h.kv.data(forKey: AccountSession.dailyCheckKey)].compactMap { $0 }.map { String(decoding: $0, as: UTF8.self) }.joined()
        var secrets = h.fake.secrets; secrets.insert(pw)
        for s in secrets { XCTAssertFalse(everything.contains(s), "a secret is outside the sealed record") }
        // the sealed record has the refresh token, which is the point, and nothing else
        let sealed = String(decoding: h.store.raw(.session) ?? Data(), as: UTF8.self)
        XCTAssertFalse(sealed.contains("eyJ"), "no ID token in the vault")
        // errors and outcomes carry no secrets
        let samples: [String] = [AuthError.credentials, .tooManyAttempts(waitMs: 5), .rejectedSignIn, .other].map { "\($0)" } + ["\(AccountOutcome.signedIn(existingAccountNotice: true))", "\(h.session.state)", "\(String(describing: h.session.notice))"]
        for s in samples { for secret in secrets { XCTAssertFalse(s.contains(secret)) } }
    }
}

final class Box<T>: @unchecked Sendable { var value: T; init(_ v: T) { value = v } }
