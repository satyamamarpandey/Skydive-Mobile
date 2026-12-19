// swift-tools-version:6.0
// BridgeKit: the iPhone controller's client for the HID bridge board (docs/NATIVE-APPS-SPEC.md 12.4, phase I12).
// Protocol codec, HMAC-SHA-256 (behind a protocol: CryptoKit on device, a small pure-Swift implementation here and in the tests),
// the session (hello, counter, MAC, strikes, heartbeat), the pairing flow and the reconnect state machine. All of it is pure Swift
// with an injected clock and an injected transport, so it is tested on Linux with a fake peripheral. No CoreBluetooth, no Security
// framework: those live in ios/Controller/Bridge (the thin layer, compiled in the test bundle only until phase I14).
//
// Not part of the guide app: nothing in project.yml links it except the test target (scripts/native/ios-validate.mjs, check 6).
// The normative protocol is shared/spec/hid-bridge-protocol.md; the tests read shared/spec/hid-bridge-vectors.json.
import PackageDescription

let package = Package(
    name: "BridgeKit",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "BridgeKit", targets: ["BridgeKit"]),
    ],
    targets: [
        .target(name: "BridgeKit"),
        .testTarget(name: "BridgeKitTests", dependencies: ["BridgeKit"]),
    ],
    swiftLanguageModes: [.v5]
)
