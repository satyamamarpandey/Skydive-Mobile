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

    // MARK: phases I5 to I9

    /// Reads one pixel of an image, counting rows from the top.
    private func pixel(_ image: CGImage, x: Int, y: Int) -> (r: Int, g: Int, b: Int)? {
        let w = image.width, h = image.height
        guard let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue), let data = ctx.data else { return nil }
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
        let p = data.assumingMemoryBound(to: UInt8.self).advanced(by: y * w * 4 + x * 4)
        return (Int(p[0]), Int(p[1]), Int(p[2]))
    }

    /// The I3 gap: a landscape app arrives as a portrait buffer with orientation 6 (turn right). The plan from GuideCore turns it.
    func testJPEGEncoderTurnsAPortraitBufferUprightWhenReplayKitSaysSo() throws {
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 200, height: 400), format: { let f = UIGraphicsImageRendererFormat(); f.scale = 1; return f }())
        let source = renderer.image { c in
            UIColor.white.setFill(); c.fill(CGRect(x: 0, y: 0, width: 200, height: 400))
            UIColor.red.setFill(); c.fill(CGRect(x: 0, y: 0, width: 60, height: 60))          // top-left of the buffer
        }
        let cg = try XCTUnwrap(source.cgImage)
        let plan = try XCTUnwrap(OrientationPlan.make(sourceWidth: 200, sourceHeight: 400, orientation: FrameOrientation(exifValue: 6)))
        XCTAssertEqual(plan.width, 400); XCTAssertEqual(plan.height, 200)
        let bytes = try XCTUnwrap(JPEGEncoder.encode(cg, plan: plan, quality: 0.9))
        let out = try XCTUnwrap(UIImage(data: Data(bytes))?.cgImage)
        XCTAssertEqual(out.width, 400); XCTAssertEqual(out.height, 200)
        let topRight = try XCTUnwrap(pixel(out, x: 380, y: 20)), topLeft = try XCTUnwrap(pixel(out, x: 20, y: 20))
        XCTAssertGreaterThan(topRight.r, 200); XCTAssertLessThan(topRight.g, 90, "orientation 6 puts the buffer's top-left corner at the top-right")
        XCTAssertGreaterThan(topLeft.g, 200, "the rest is white")
        // a plan made for another size is refused instead of drawing garbage
        XCTAssertNil(JPEGEncoder.encode(cg, plan: try XCTUnwrap(OrientationPlan.make(sourceWidth: 10, sourceHeight: 10, orientation: .up)), quality: 0.9))
    }

    func testUserDefaultsStoreOnTheAppGroupSuiteOrNilWithoutIt() {
        // the simulator test host is unsigned, so the group may be missing: either answer is acceptable, a crash is not
        let shared = UserDefaultsStore.shared()
        if let shared { shared.set(Data([9]), forKey: "tests.shared"); XCTAssertEqual(shared.data(forKey: "tests.shared"), Data([9])); shared.set(nil, forKey: "tests.shared") }
    }

    @MainActor func testTheControlHubStopWorksWithNoSessionAndNextDoesNothing() {
        let hub = ControlHub.shared
        let saved = hub.handler
        hub.handler = nil
        let name = DarwinNotice.stop(group: SharedIdentity.appGroup)
        let got = expectation(description: "stop notice")
        let observer = DarwinObserver(name: name) { got.fulfill() }
        hub.send(.next)      // nothing happens
        hub.send(.stop)
        wait(for: [got], timeout: 3)
        hub.handler = saved
        _ = observer
    }
}
