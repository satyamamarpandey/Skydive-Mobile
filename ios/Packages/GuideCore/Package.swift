// swift-tools-version:6.0
// GuideCore: the platform-free part of the Updraft iOS guide (docs/NATIVE-APPS-SPEC.md 2.2, 8, 12.2 phase I1).
// Imports Foundation only. No third-party package. Data comes from Sources/GuideCore/Resources, which
// scripts/native/ios-sync-resources.mjs copies from shared/data (never edit those files by hand).
import PackageDescription

let package = Package(
    name: "GuideCore",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "GuideCore", targets: ["GuideCore"]),
    ],
    targets: [
        .target(
            name: "GuideCore",
            resources: [.copy("Resources")]
        ),
        .testTarget(
            name: "GuideCoreTests",
            dependencies: ["GuideCore"]
        ),
    ],
    swiftLanguageModes: [.v5]
)
