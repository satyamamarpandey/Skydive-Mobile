// swift-tools-version:6.0
// ControllerKit: the iPhone controller's Hands (docs/NATIVE-APPS-SPEC.md 12.4, phase I13). `HidBridgeHands` turns an allowed command
// (a `GatedAction`) into paced relative pointer moves, the click sequence of 9.5, scroll and drag, keyboard shortcuts, `open` through
// Spotlight and the typing ladder, over a `BridgePort` (BridgeKit's link behind a small seam) and a `FrameProvider` (the broadcast's
// frames with their OCR table). Everything is pure Swift with an injected clock, so it is tested on Linux against a simulated pointer.
//
// Why a package of its own: GateKit is "Foundation and GuideCore only" (perception and safety, no I/O) and BridgeKit knows nothing of the
// screen. The Hands need both, and putting them in either would give one of them a dependency it must not have (and a cycle if BridgeKit
// ever wanted the gate). This package depends on all three and nothing depends on it.
//
// Not part of the guide app: nothing in project.yml links it except the test target (scripts/native/ios-validate.mjs, check 6).
import PackageDescription

let package = Package(
    name: "ControllerKit",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "ControllerKit", targets: ["ControllerKit"]),
    ],
    dependencies: [
        .package(path: "../GuideCore"),
        .package(path: "../GateKit"),
        .package(path: "../BridgeKit"),
    ],
    targets: [
        .target(
            name: "ControllerKit",
            dependencies: [
                .product(name: "GuideCore", package: "GuideCore"),
                .product(name: "GateKit", package: "GateKit"),
                .product(name: "BridgeKit", package: "BridgeKit"),
            ]
        ),
        .testTarget(
            name: "ControllerKitTests",
            dependencies: [
                "ControllerKit",
                .product(name: "GuideCore", package: "GuideCore"),
                .product(name: "GateKit", package: "GateKit"),
                .product(name: "BridgeKit", package: "BridgeKit"),
            ]
        ),
    ],
    swiftLanguageModes: [.v5]
)
