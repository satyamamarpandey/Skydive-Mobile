import Foundation
import XCTest
@testable import AccountKit

/// Security review (docs/ACCOUNTS-SPEC.md 3.4, 3.7, 4.1): an answer of the identity service that was asked for before a sign-out belongs to a
/// session that is gone. It is never adopted, never sealed, and it never ends or changes a session that began afterwards.
@MainActor
final class SignOutRaceTests: XCTestCase {
    let pw = "correct horse battery staple 1"
    let pw2 = "another long passphrase 22"

    /// Runs `action` once, while the first request whose URL contains `route` is on its way.
    private func during(_ h: Harness, _ route: String, _ action: @escaping @MainActor () async -> Void) {
        var done = false
        h.fake.onRequest = { r in
            guard !done, r.url.contains(route) else { return }
            done = true
            await action()
        }
    }
    private func signOutDuring(_ h: Harness, _ route: String) { during(h, route) { h.session.signOut() } }

    private func signedIn(_ h: Harness, _ email: String = "a@example.com") async {
        h.fake.createUser(email: email, password: pw, verified: true)
        _ = await h.session.signIn(email: email, password: pw)
        XCTAssertTrue(h.session.state.isSignedIn)
    }

    private func assertSignedOutForGood(_ h: Harness, file: StaticString = #filePath, line: UInt = #line) async {
        XCTAssertEqual(h.session.state, .signedOut, file: file, line: line)
        XCTAssertEqual(h.session.currentEmail, "", file: file, line: line)
        XCTAssertNil(h.session.notice, file: file, line: line)
        XCTAssertNil(h.store.raw(.session), "no refresh token is sealed after a sign-out", file: file, line: line)
        XCTAssertNil(h.store.raw(.display), "no address is kept after a sign-out", file: file, line: line)
        let restarted = Harness(store: h.store)
        restarted.session.restore()
        XCTAssertEqual(restarted.session.state, .signedOut, file: file, line: line)
    }

    func testARefreshAnsweredAfterASignOutDoesNotSignThePersonBackIn() async {
        let h = Harness()
        await signedIn(h)
        h.clock.advance(AccountSession.dailyMs + 1)
        signOutDuring(h, "securetoken.googleapis.com")
        await h.session.dailyCheckIfDue(runActive: false)
        XCTAssertEqual(h.fake.calls("securetoken").count, 1, "the refresh was sent and answered")
        await assertSignedOutForGood(h)
        XCTAssertEqual(h.events, [.signIn, .signOut])
    }

    func testSignOutWhileIHaveVerifiedIsOnItsWayStaysSignedOut() async {
        let h = Harness()
        _ = await h.session.signUp(email: "a@example.com", password: pw)
        h.fake.verify("a@example.com")
        signOutDuring(h, "securetoken.googleapis.com")
        if case .success = await h.session.checkVerification() { XCTFail("the answer is nobody's") }
        await assertSignedOutForGood(h)
    }

    func testAPasswordChangeAnsweredAfterASignOutIsNotTakenAsANewSession() async {
        let h = Harness()
        await signedIn(h)
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        signOutDuring(h, "accounts:update")
        await AEq(await h.session.changePassword(to: pw2), .failure(.notAllowedNow))
        await assertSignedOutForGood(h)
    }

    func testAPasswordIsNeverChangedOnTheAccountThatSignedInMeanwhile() async {
        let h = Harness()
        await signedIn(h)
        h.fake.createUser(email: "b@example.com", password: pw, verified: true)
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        during(h, "passwordPolicy") {
            h.session.signOut()
            _ = await h.session.signIn(email: "b@example.com", password: self.pw)
        }
        await AEq(await h.session.changePassword(to: pw2), .failure(.notAllowedNow))
        XCTAssertEqual(h.fake.calls("accounts:update").count, 0, "nothing is sent for the newer account")
        XCTAssertEqual(h.fake.user(email: "b@example.com")?.password, pw)
    }

    func testAPasswordAddedAfterASignOutSealsNothing() async {
        let h = Harness()
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com"), .success(.signedIn(existingAccountNotice: false)))
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", purpose: .reauthenticate), .success(.reauthenticated))
        signOutDuring(h, "accounts:signUp")
        await AEq(await h.session.addPassword(pw), .failure(.notAllowedNow))
        await assertSignedOutForGood(h)
    }

    func testAMethodRemovedAfterASignOutWritesNothingBack() async {
        let h = Harness()
        await signedIn(h, "a@gmail.com")
        h.fake.linkProvider(email: "a@gmail.com", id: "google.com", raw: "g-1")
        await h.session.loadAccount()
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        signOutDuring(h, "accounts:update")
        await AEq(await h.session.unlink(providerId: "google.com"), .failure(.notAllowedNow))
        await assertSignedOutForGood(h)
        XCTAssertEqual(h.events, [.signIn, .signOut])
    }

    func testAMethodLinkedAfterASignOutSealsNothing() async {
        let h = Harness()
        await signedIn(h, "a@gmail.com")
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        signOutDuring(h, "accounts:signInWithIdp")
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", purpose: .link), .failure(.notAllowedNow))
        await assertSignedOutForGood(h)
    }

    func testAGoogleExchangeAnsweredAfterASignOutLinksNothingToTheNextAccount() async {
        let h = Harness()
        await signedIn(h, "a@gmail.com")
        h.fake.createUser(email: "b@example.com", password: pw, verified: true)
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        during(h, "oauth2.googleapis.com") {
            h.session.signOut()
            _ = await h.session.signIn(email: "b@example.com", password: self.pw)
            _ = await h.session.reauthenticate(password: self.pw)
        }
        await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com", purpose: .link), .failure(.notAllowedNow))
        XCTAssertEqual(h.fake.user(email: "b@example.com")?.providers.map(\.id), ["password"])
    }

    func testALookupAnsweredAfterASignOutAndASignInToTheSameAccountChangesNothing() async {
        let h = Harness()
        await signedIn(h)
        var later = false
        during(h, "accounts:lookup") {
            h.session.signOut()
            _ = await h.session.signIn(email: "a@example.com", password: self.pw)
            h.fake.linkProvider(email: "a@example.com", id: "google.com", raw: "g-1")
            later = true
        }
        let r = await h.session.loadAccount()
        XCTAssertTrue(later)
        XCTAssertEqual(r.map(\.providerIds), .failure(.notAllowedNow))
        guard case .signedIn(let info) = h.session.state else { return XCTFail("\(h.session.state)") }
        XCTAssertEqual(info.providerIds, ["password"])
    }

    func testAnAnswerForTheOldAccountDoesNotSignOutTheOneThatSignedInMeanwhile() async {
        for route in ["securetoken.googleapis.com", "accounts:lookup"] {
            let h = Harness()
            await signedIn(h, "first@example.com")
            h.fake.createUser(email: "second@example.com", password: pw2, verified: true)
            if route.hasPrefix("securetoken") { h.clock.advance(AccountSession.dailyMs + 1) }
            during(h, route) {
                h.session.signOut()
                _ = await h.session.signIn(email: "second@example.com", password: self.pw2)
                // the service then says the old account is gone
                h.fake.fail(route.hasPrefix("securetoken") ? "token" : "v1/accounts:lookup", message: route.hasPrefix("securetoken") ? "TOKEN_EXPIRED" : "USER_NOT_FOUND")
            }
            await h.session.loadAccount()
            XCTAssertEqual(h.session.state.email, "second@example.com", route)
            XCTAssertTrue(h.session.state.isSignedIn, route)
            XCTAssertNotNil(h.store.raw(.session), route)
        }
    }

    func testADeletionAnsweredAfterASignOutDoesNotEndTheNewerSession() async {
        let h = Harness()
        await signedIn(h, "first@example.com")
        h.fake.createUser(email: "second@example.com", password: pw2, verified: true)
        await AEq(await h.session.reauthenticate(password: pw), .success(.reauthenticated))
        during(h, "accounts:delete") {
            h.session.signOut()
            _ = await h.session.signIn(email: "second@example.com", password: self.pw2)
        }
        await AEq(await h.session.deleteAccount(), .success(.deleted(appleRevocationFailed: false)))
        XCTAssertNil(h.fake.user(email: "first@example.com"))
        XCTAssertEqual(h.session.state.email, "second@example.com")
        XCTAssertNotNil(h.store.raw(.session))
        XCTAssertEqual(h.events, [.signIn, .signOut, .signIn, .deleted])
    }

    func testAReauthenticationAnsweredAfterASignOutDoesNotCountForTheNextSession() async {
        let h = Harness()
        await signedIn(h)
        during(h, "accounts:signInWithPassword") {
            h.session.signOut()
            _ = await h.session.signIn(email: "a@example.com", password: self.pw)
        }
        await AEq(await h.session.reauthenticate(password: pw), .failure(.notAllowedNow))
        await AEq(await h.session.deleteAccount(), .failure(.needsFreshSignIn))
        XCTAssertNotNil(h.fake.user(email: "a@example.com"))
    }

    func testASignInOrSignUpAnsweredAfterASignOutIsDropped() async {
        for route in ["accounts:signInWithPassword", "accounts:signUp"] {
            let h = Harness()
            if route.hasSuffix("Password") { h.fake.createUser(email: "a@example.com", password: pw, verified: true) }
            signOutDuring(h, route)
            let r = route.hasSuffix("Password") ? await h.session.signIn(email: "a@example.com", password: pw) : await h.session.signUp(email: "a@example.com", password: pw)
            XCTAssertEqual(r, .failure(.notAllowedNow), route)
            await assertSignedOutForGood(h)
            XCTAssertEqual(h.events, [], route)
        }
    }

    func testAGoogleSignInAnsweredAfterASignOutIsDropped() async {
        for route in ["oauth2.googleapis.com", "accounts:signInWithIdp"] {
            let h = Harness()
            signOutDuring(h, route)
            await AEq(await h.googleFlow(sub: "g-1", email: "a@gmail.com"), .failure(.notAllowedNow), route)
            await assertSignedOutForGood(h)
        }
    }

    func testASignOutDuringTheRequestsThatFollowAGoogleSignInIsFinal() async {
        for route in ["accounts:update", "accounts:lookup"] {
            let h = Harness()
            h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: false)
            signOutDuring(h, route)
            await AEq(await h.googleFlow(sub: "g-v", email: "victim@gmail.com"), .failure(.notAllowedNow), route)
            await assertSignedOutForGood(h)
            XCTAssertEqual(h.events, [.signIn, .signOut], route)
        }
    }

    /// 3.4 step 4: the notice is part of the first record of the sign-in, so a process that ends before the lookup answers cannot lose it.
    func testTheExistingAccountNoticeSurvivesAProcessThatEndsBeforeTheLookupAnswers() async {
        let h = Harness()
        h.fake.createUser(email: "victim@gmail.com", password: "attackers own passphrase 1", verified: false)
        let crashed = InMemoryTokenStore()
        during(h, "accounts:update") {
            for slot in TokenSlot.allCases { crashed.setRaw(h.store.raw(slot), slot) }      // what a restart would find
        }
        await AEq(await h.googleFlow(sub: "g-v", email: "victim@gmail.com"), .success(.signedIn(existingAccountNotice: true)))
        XCTAssertNotNil(crashed.raw(.seen), "the id is already remembered: a later sign-in would show no notice")
        let restarted = Harness(store: crashed)
        restarted.session.restore()
        XCTAssertEqual(restarted.session.state.email, "victim@gmail.com")
        XCTAssertTrue(restarted.session.state.isSignedIn)
        XCTAssertEqual(restarted.session.notice?.methods.map(\.providerId), ["google.com"])
        XCTAssertNotNil(h.session.notice?.createdAtMs, "the finished flow still names the date")
    }
}
