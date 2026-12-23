import XCTest
@testable import AccountKit

final class PrimitivesTests: XCTestCase {
    // FIPS 180-4 / NIST vectors
    func testSHA256MatchesTheFIPSVectors() {
        XCTAssertEqual(SHA256.hex(SHA256.hash("")), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        XCTAssertEqual(SHA256.hex(SHA256.hash("abc")), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        XCTAssertEqual(SHA256.hex(SHA256.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq")), "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1")
        XCTAssertEqual(SHA256.hex(SHA256.hash([UInt8](repeating: 0x61, count: 1_000_000))), "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0")
        // block boundaries: 55, 56, 63, 64, 65 bytes
        for n in [55, 56, 63, 64, 65] { XCTAssertEqual(SHA256.hash([UInt8](repeating: 0x41, count: n)).count, 32) }
        XCTAssertEqual(SHA256.hex(SHA256.hash([UInt8](repeating: 0x61, count: 64))), "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb")
    }

    func testBase64URLRoundTripsAndIsStrict() {
        for n in 0...40 {
            let bytes = (0..<n).map { UInt8(($0 * 37 + 11) & 255) }
            XCTAssertEqual(Base64URL.decode(Base64URL.encode(bytes)), bytes)
        }
        XCTAssertEqual(Base64URL.encode([0xFB, 0xFF, 0xFE]), "-__-")
        for bad in ["a", "ab=", "ab==", "ab cd", "a+b/", "ab\n", "YQ=", "é", "YR", "YWJ=", "Y"] { XCTAssertNil(Base64URL.decode(bad), "\(bad)") }
        XCTAssertNil(Base64URL.decode("YR"), "non-canonical trailing bits")
        XCTAssertEqual(Base64URL.decode("YQ"), [0x61])
    }

    func testConstantTimeEquals() {
        XCTAssertTrue(constantTimeEquals("abc", "abc")); XCTAssertFalse(constantTimeEquals("abc", "abd")); XCTAssertFalse(constantTimeEquals("abc", "abcd")); XCTAssertFalse(constantTimeEquals("", "a"))
        XCTAssertTrue(constantTimeEquals("", ""))
    }

    // RFC 7636 appendix B
    func testPKCEChallengeMatchesRFC7636() {
        XCTAssertEqual(PKCE.challenge(forVerifier: "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"), "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        let v = PKCE.newVerifier(random: FixedRandom(byte: 0x55))
        XCTAssertEqual(v.count, 43); XCTAssertNotNil(Base64URL.decode(v))
    }

    func testTheCommonPasswordListIsBundled() {
        XCTAssertEqual(CommonPasswords.shared.count, 200)
        XCTAssertTrue(CommonPasswords.shared.contains("123456789012"))
    }

    func testConfigFromInfoIsNilUnlessCompleteAndWellFormed() {
        func info(_ o: [String: Any] = [:]) -> [String: Any] {
            var d: [String: Any] = ["UpdraftAccountProjectId": testProject, "UpdraftAccountApiKey": testApiKey, "UpdraftAccountGoogleClientId": guideClientId, "UpdraftAccountApple": "YES", "UpdraftAccountRequireSignIn": ""]
            for (k, v) in o { d[k] = v }
            return d
        }
        let c = AccountConfig(info: info(), bundleId: guideBundle)
        XCTAssertEqual(c?.googleClientId, guideClientId); XCTAssertEqual(c?.apple, true); XCTAssertEqual(c?.requireSignIn, false)
        XCTAssertEqual(c?.googleRedirectScheme, "com.googleusercontent.apps.100000000002-iosguidefake1")
        XCTAssertEqual(c?.googleRedirectURI, "com.googleusercontent.apps.100000000002-iosguidefake1:/oauth2redirect")
        // T-ABSENT: the committed defaults are empty strings, and nothing is configured
        XCTAssertNil(AccountConfig(info: [:], bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: Dictionary(uniqueKeysWithValues: AccountConfig.infoKeys.map { ($0, "") }), bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountApiKey": ""]), bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountProjectId": ""]), bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountProjectId": "Bad Id"]), bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountApiKey": "AIza-short"]), bundleId: guideBundle))
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountGoogleClientId": "not-a-client-id"]), bundleId: guideBundle))
        // 4.8: Google without Apple is no configuration at all
        XCTAssertNil(AccountConfig(info: info(["UpdraftAccountApple": ""]), bundleId: guideBundle))
        // email + password only
        let e = AccountConfig(info: info(["UpdraftAccountGoogleClientId": "", "UpdraftAccountApple": ""]), bundleId: guideBundle)
        XCTAssertNotNil(e); XCTAssertNil(e?.googleClientId); XCTAssertNil(e?.googleRedirectScheme)
        XCTAssertNil(AccountConfig(info: info(), bundleId: ""))
        XCTAssertEqual(AccountConfig(info: info(["UpdraftAccountRequireSignIn": "true"]), bundleId: guideBundle)?.requireSignIn, true)
    }

    /// 4.2 (security review): the sealed session needs a Keychain group that is named and is not the one the share extension reads.
    func testTheSessionIsSealedOnlyInANamedGroupThatIsNotTheSharedOne() {
        let shared = "TEAMFAKE00.dev.updraft.ios.shared"
        func cfg(_ group: String?) -> AccountConfig { AccountConfig(projectId: testProject, apiKey: testApiKey, googleClientId: nil, apple: false, requireSignIn: false, bundleId: guideBundle, keychainGroup: group)! }
        XCTAssertFalse(cfg(nil).sealsPrivately(sharedGroup: shared), "no group named: the Keychain would choose the app's first group, the shared one in the guide")
        XCTAssertFalse(cfg("").sealsPrivately(sharedGroup: shared))
        XCTAssertFalse(cfg(shared).sealsPrivately(sharedGroup: shared))
        XCTAssertFalse(cfg(shared).sealsPrivately(sharedGroup: " \(shared)\n"))
        XCTAssertTrue(cfg("TEAMFAKE00.dev.updraft.ios").sealsPrivately(sharedGroup: shared))
        XCTAssertTrue(cfg("TEAMFAKE00.dev.updraft.ios").sealsPrivately(sharedGroup: ""), "a build with no shared group at all still has its own")
        // from the Info.plist the same way: an empty key is no group
        let info: [String: Any] = ["UpdraftAccountProjectId": testProject, "UpdraftAccountApiKey": testApiKey, "UpdraftAccountKeychainGroup": " "]
        XCTAssertEqual(AccountConfig(info: info, bundleId: guideBundle)?.sealsPrivately(sharedGroup: shared), false)
    }

    func testHostsAreFixedAndTheCheckIsStrict() {
        XCTAssertEqual(AuthHosts.all, ["identitytoolkit.googleapis.com", "securetoken.googleapis.com", "oauth2.googleapis.com"])
        XCTAssertTrue(AuthHosts.isAllowed("https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=x"))
        for bad in ["http://identitytoolkit.googleapis.com/v1/x", "https://accounts.google.com/o/oauth2/v2/auth", "https://identitytoolkit.googleapis.com.evil.test/v1/x",
                    "https://user@identitytoolkit.googleapis.com/v1/x", "https://identitytoolkit.googleapis.com:8443/v1/x", "https://appleid.apple.com/", "not a url", ""] {
            XCTAssertFalse(AuthHosts.isAllowed(bad), bad)
        }
    }
}
