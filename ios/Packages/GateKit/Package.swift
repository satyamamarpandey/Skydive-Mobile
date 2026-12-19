// swift-tools-version:6.0
// GateKit: the iPhone controller's safety layer and perception logic (docs/NATIVE-APPS-SPEC.md 12.4, phases I10 and I11).
// I10: the complete Swift port of text matching, risk words, the gate, permissions, the instant matcher, `DeclaredRegistry`
// and `deviceGate` for an OCR surface. I11: the pure parts of perception (OCR layout and table, pointer tracker, calibration,
// front-app belief). Foundation and GuideCore only; no Vision, no UIKit, no CoreBluetooth. Data comes from Sources/GateKit/Resources,
// which scripts/native/ios-sync-resources.mjs copies from shared/data (never edit by hand).
//
// Not part of the guide app: nothing in project.yml links it except the test target (ios/VERIFY-ON-MAC.md, "GateKit").
import PackageDescription

let package = Package(
    name: "GateKit",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "GateKit", targets: ["GateKit"]),
    ],
    dependencies: [
        .package(path: "../GuideCore"),
    ],
    targets: [
        .target(
            name: "GateKit",
            dependencies: [.product(name: "GuideCore", package: "GuideCore")],
            resources: [.copy("Resources")]
        ),
        .testTarget(
            name: "GateKitTests",
            dependencies: ["GateKit", .product(name: "GuideCore", package: "GuideCore")]
        ),
    ],
    swiftLanguageModes: [.v5]
)
