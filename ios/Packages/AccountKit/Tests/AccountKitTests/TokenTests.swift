import XCTest
@testable import AccountKit

/// T-TOKEN: the 4.3 table, one failing case per check.
final class TokenTests: XCTestCase {
    let now = startMs / 1000
    let nonce = "nonce-0123456789"

    func firebase(_ o: [String: Any?] = [:], header: [String: Any] = ["alg": "RS256"]) -> String {
        var c: [String: Any] = ["iss": "https://securetoken.google.com/\(testProject)", "aud": testProject, "sub": "uid1", "iat": now, "exp": now + 3600, "auth_time": now]
        for (k, v) in o { if let v { c[k] = v } else { c[k] = nil } }
        return makeJWT(c, header: header)
    }
    func firebaseProblem(_ t: String, id: String = "uid1") -> TokenProblem? {
        do { try TokenValidator.firebase(t, projectId: testProject, expectedLocalId: id, nowSec: now); return nil } catch { return error as? TokenProblem }
    }

    func testFirebaseTokenPassesAndEachCheckFails() {
        XCTAssertNil(firebaseProblem(firebase()))
        XCTAssertEqual(firebaseProblem(firebase(["iss": "https://securetoken.google.com/other"])), .issuer)
        XCTAssertEqual(firebaseProblem(firebase(["aud": "other"])), .audience)
        XCTAssertEqual(firebaseProblem(firebase(["aud": [testProject, "x"]])), .audience)
        XCTAssertEqual(firebaseProblem(firebase(["sub": ""])), .subject)
        XCTAssertEqual(firebaseProblem(firebase(["sub": nil])), .subject)
        XCTAssertEqual(firebaseProblem(firebase(["sub": String(repeating: "a", count: 129)]), id: String(repeating: "a", count: 129)), .subject)
        XCTAssertEqual(firebaseProblem(firebase(["sub": "uid2"])), .subject, "sub must equal the response's localId")
        XCTAssertEqual(firebaseProblem(firebase(["exp": now - 3600])), .expired)
        XCTAssertEqual(firebaseProblem(firebase(["exp": nil])), .expired)
        XCTAssertEqual(firebaseProblem(firebase(["iat": now + 3600])), .issuedInFuture)
        XCTAssertEqual(firebaseProblem(firebase(["auth_time": now + 3600])), .issuedInFuture)
    }

    func testClockSkewOf300SecondsIsAllowedAndNoMore() {
        XCTAssertNil(firebaseProblem(firebase(["exp": now - 299])))
        XCTAssertEqual(firebaseProblem(firebase(["exp": now - 301])), .expired)
        XCTAssertNil(firebaseProblem(firebase(["iat": now + 299])))
        XCTAssertEqual(firebaseProblem(firebase(["iat": now + 301])), .issuedInFuture)
    }

    func testAlgorithmNoneAndOtherAlgorithmsAreRefused() {
        XCTAssertEqual(firebaseProblem(firebase(header: ["alg": "none"])), .algorithm)
        XCTAssertEqual(firebaseProblem(firebase(header: ["alg": "HS256"])), .algorithm)
        XCTAssertEqual(firebaseProblem(firebase(header: ["alg": "rs256"])), .algorithm)
        XCTAssertEqual(firebaseProblem(firebase(header: [:])), .algorithm)
    }

    func testMalformedTokensAreRefused() {
        let good = firebase()
        XCTAssertEqual(firebaseProblem(good + ".extra"), .malformed)                 // four segments
        XCTAssertEqual(firebaseProblem(String(good.split(separator: ".")[0])), .malformed)
        XCTAssertEqual(firebaseProblem(""), .malformed)
        XCTAssertEqual(firebaseProblem("a.b.c"), .malformed)
        XCTAssertEqual(firebaseProblem(good.replacingOccurrences(of: ".", with: "..")), .malformed)
        let parts = good.split(separator: ".", omittingEmptySubsequences: false)
        XCTAssertEqual(firebaseProblem("\(parts[0]).!!!!.\(parts[2])"), .malformed, "bad base64url")
        XCTAssertEqual(firebaseProblem("\(parts[0]).\(parts[1])="), .malformed)
        XCTAssertEqual(firebaseProblem("\(parts[0]).\(Base64URL.encode(Array("[1,2]".utf8))).sig"), .malformed, "a payload that is not an object")
        XCTAssertEqual(firebaseProblem("\(parts[0]).\(Base64URL.encode(Array("{nope".utf8))).sig"), .malformed)
        XCTAssertEqual(firebaseProblem("\(parts[0]).\(parts[1]).+++"), .malformed, "a signature that is not base64url")
        let big = firebase(["pad": String(repeating: "x", count: 9000)])
        XCTAssertGreaterThan(big.utf8.count, AuthLimits.maxJWTBytes)
        XCTAssertEqual(firebaseProblem(big), .malformed, "oversized")
    }

    func googleProblem(_ o: [String: Any?] = [:], clientId: String = guideClientId, nonce n: String? = nil) -> TokenProblem? {
        let t = googleToken(nonce: nonce, nowSec: now, overrides: o)
        do { try TokenValidator.googleIOS(t, clientId: clientId, nonce: n ?? nonce, nowSec: now); return nil } catch { return error as? TokenProblem }
    }

    func testGoogleIOSTokenChecks() {
        XCTAssertNil(googleProblem())
        XCTAssertNil(googleProblem(["iss": "accounts.google.com"]))
        XCTAssertEqual(googleProblem(["iss": "https://evil.example"]), .issuer)
        XCTAssertEqual(googleProblem(["aud": controllerClientId]), .audience, "the other app's client is not this app's")
        XCTAssertEqual(googleProblem(clientId: controllerClientId), .audience)
        XCTAssertEqual(googleProblem(["azp": controllerClientId]), .authorizedParty)
        XCTAssertNil(googleProblem(["azp": nil]), "azp is optional")
        XCTAssertEqual(googleProblem(nonce: "other-nonce"), .nonce)
        XCTAssertEqual(googleProblem(["nonce": nil]), .nonce)
        XCTAssertEqual(googleProblem(["exp": now - 4000]), .expired)
        XCTAssertEqual(googleProblem(["email_verified": nil]), .missingEmailVerified)
        XCTAssertEqual(googleProblem(["iat": now + 4000]), .issuedInFuture)
    }

    func testAppleTokenChecks() {
        func problem(_ o: [String: Any?] = [:], bundle: String = guideBundle, raw: String = "raw-nonce-1") -> TokenProblem? {
            let t = appleToken(rawNonce: "raw-nonce-1", nowSec: now, overrides: o)
            do { try TokenValidator.apple(t, bundleId: bundle, rawNonce: raw, nowSec: now); return nil } catch { return error as? TokenProblem }
        }
        XCTAssertNil(problem())
        XCTAssertEqual(problem(["iss": "https://accounts.google.com"]), .issuer)
        XCTAssertEqual(problem(bundle: "dev.updraft.ios.controller"), .audience)
        XCTAssertEqual(problem(["aud": "dev.updraft.ios.controller"]), .audience)
        XCTAssertEqual(problem(raw: "raw-nonce-2"), .nonce, "the nonce claim is the hex SHA-256 of the raw nonce")
        XCTAssertEqual(problem(["nonce": "raw-nonce-1"]), .nonce, "the raw nonce itself is not the claim")
        XCTAssertEqual(problem(["exp": now - 4000]), .expired)
    }

    func testTokensNeverPrintAndAreNeverDescribed() {
        let t = SessionTokens(idToken: "SECRET-ID", refreshToken: "SECRET-RT", expiresInSec: 3600)
        for s in ["\(t)", String(describing: t), String(reflecting: t), t.description, t.debugDescription] { XCTAssertFalse(s.contains("SECRET"), s) }
        let g = GoogleAuthRequest(clientId: guideClientId, state: "STATESECRET", nonce: "NONCESECRET", verifier: "VERIFIERSECRET", startedAtMs: 1)
        XCTAssertFalse("\(g)".contains("SECRET")); XCTAssertFalse("\(AppleAuthRequest(rawNonce: "RAWSECRET", startedAtMs: 1))".contains("SECRET"))
        for e in [AuthError.network, .credentials, .tooManyAttempts(waitMs: 1), .rejectedSignIn, .other] { XCTAssertTrue(e.messageKey.hasPrefix("account.err."), "\(e)") }
    }
}
