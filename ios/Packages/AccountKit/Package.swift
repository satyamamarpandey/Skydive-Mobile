// swift-tools-version:6.0
// AccountKit: the optional sign-in of Updraft on iOS (docs/ACCOUNTS-SPEC.md section 11, phases IA1 to IA4).
// Foundation only, no Firebase SDK, no AuthenticationServices, no Security framework, no UIKit: the configuration, the REST client for
// Identity Toolkit and Secure Token, token checks, the password rules, the attempt limiter, the PKCE and Google authorization-code
// request, the Apple nonce, the AuthLatch and the session state machine. Everything platform-specific (the Keychain, URLSession,
// ASWebAuthenticationSession, Sign in with Apple) lives in ios/App/Platform and is injected through the protocols here, so all of this
// runs on Linux against the recorded fixtures of shared/fixtures/accounts (the fake identity service).
//
// It has its own SHA256 (checked against the FIPS vectors) and does not depend on BridgeKit, GuideCore, GateKit or ControllerKit: the guide
// app never links bridge code, and the safety layer must not import account code (AC1). The only data file, the common-password list,
// is copied from shared/data by scripts/native/ios-sync-resources.mjs.
import PackageDescription

let package = Package(
    name: "AccountKit",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "AccountKit", targets: ["AccountKit"]),
    ],
    targets: [
        .target(
            name: "AccountKit",
            resources: [.copy("Resources")]
        ),
        .testTarget(name: "AccountKitTests", dependencies: ["AccountKit"]),
    ],
    swiftLanguageModes: [.v5]
)
