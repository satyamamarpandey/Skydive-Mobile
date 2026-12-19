import CoreGraphics
import GuideCore
import UIKit
import XCTest
@testable import Updraft

/// The thin Apple-framework adapters, exercised against the real frameworks on a simulator. The logic behind them is tested in
/// GuideCore on Linux. Not compiled locally; verified only by the macOS workflow.
final class PlatformTests: XCTestCase {
    func testUserDefaultsStoreRoundTrip() {
        let suite = UserDefaults(suiteName: "updraft.tests.\(UUID().uuidString)")!
        let s = UserDefaultsStore(suite)
        XCTAssertNil(s.data(forKey: "k"))
        s.set(Data([1, 2, 3]), forKey: "k"); XCTAssertEqual(s.data(forKey: "k"), Data([1, 2, 3]))
        s.set(nil, forKey: "k"); XCTAssertNil(s.data(forKey: "k"))
    }

    func testKeychainRoundTripOrSkipWhenTheBuildIsUnsigned() throws {
        let store = KeychainSecretStore(accessGroup: nil)
        let account = "tests.\(UUID().uuidString)"
        do {
            try store.write("sk-test-123456789012", account: account)
        } catch {
            throw XCTSkip("The Keychain is not available to this unsigned test build: \(error)")
        }
        XCTAssertEqual(try store.read(account: account), "sk-test-123456789012")
        try store.write("sk-test-other-12345", account: account)
        XCTAssertEqual(try store.read(account: account), "sk-test-other-12345")
        try store.delete(account: account)
        XCTAssertNil(try store.read(account: account))
    }

    func testFileSystemAndFrameStoreWorkTogetherInARealFolder() throws {
        let root = NSTemporaryDirectory() + "updraft-\(UUID().uuidString)"
        try FileManager.default.createDirectory(atPath: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(atPath: root) }
        let store = FrameStore(fileSystem: FileManagerFileSystem(), root: root, clock: SystemSessionClock())
        try store.prepare()
        for _ in 0..<5 { try store.append(jpeg: [0xFF, 0xD8, 0xFF, 0xD9], width: 10, height: 20) }
        XCTAssertEqual(store.frameFiles.count, 3)
        XCTAssertEqual(store.latestState()?.seq, 5)
        store.deleteAll()
        XCTAssertNil(store.latestState()); XCTAssertEqual(store.frameFiles, [])
    }

    func testJPEGEncoderScalesAndProducesAJPEG() throws {
        let ctx = CGContext(data: nil, width: 200, height: 400, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                            bitmapInfo: CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)!
        ctx.setFillColor(UIColor.blue.cgColor); ctx.fill(CGRect(x: 0, y: 0, width: 200, height: 400))
        let image = try XCTUnwrap(ctx.makeImage())
        let bytes = try XCTUnwrap(JPEGEncoder.encode(image, width: 100, height: 200, quality: 0.6))
        XCTAssertEqual(Array(bytes.prefix(2)), [0xFF, 0xD8])
        let decoded = try XCTUnwrap(UIImage(data: Data(bytes)))
        XCTAssertEqual(Int(decoded.size.width * decoded.scale), 100)
        XCTAssertNil(JPEGEncoder.encode(image, width: 0, height: 10, quality: 0.6))
    }

    func testImageLoadingCapsTheLongEdge() throws {
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 1200, height: 3000), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }())
        let data = renderer.jpegData(withCompressionQuality: 0.9) { c in UIColor.red.setFill(); c.fill(CGRect(x: 0, y: 0, width: 1200, height: 3000)) }
        let frame = try XCTUnwrap(ImageLoading.frame(from: data))
        XCTAssertEqual(max(frame.width, frame.height), ExplainLimits.maxEdge)
        XCTAssertEqual(Array(frame.jpeg.prefix(2)), [0xFF, 0xD8])
        XCTAssertNil(ImageLoading.frame(from: Data([1, 2, 3])))
    }

    @MainActor func testDarwinNoticeReachesAnObserver() {
        let name = "dev.updraft.tests.\(UUID().uuidString)"
        let got = expectation(description: "notice")
        let observer = DarwinObserver(name: name) { got.fulfill() }
        DarwinNotifier().post(name)
        wait(for: [got], timeout: 3)
        _ = observer
    }
}
