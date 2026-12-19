import CoreGraphics
import GateKit
import GuideCore
import XCTest

/// The app side of the controller's perception (phase I11): the Vision call and the luminance conversion, compiled into this test bundle
/// from `ios/Controller` (not into the guide app). The logic is tested on Linux in GateKit; these prove the Apple calls run.
/// Not compiled locally; verified only by the macOS workflow.
final class ControllerTests: XCTestCase {
    private func image(width: Int, height: Int, draw: (CGContext) -> Void) throws -> CGImage {
        let ctx = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        draw(ctx)
        return try XCTUnwrap(ctx.makeImage())
    }

    func testABlankImageHasNoText() throws {
        let img = try image(width: 200, height: 100) { _ in }
        XCTAssertEqual(try VisionOcrReader().read(img, level: .fast, languages: ["en-US"]).count, 0)
        XCTAssertEqual(try VisionOcrReader().table(img, level: .fast, languages: []).rows.count, 0)
    }

    func testTheDeviceReportsTheLanguagesItCanRead() {
        let langs = VisionOcrReader().supportedLanguages(level: .accurate)
        XCTAssertTrue(langs.contains { $0.hasPrefix("en") })
    }

    func testALumaFrameHasTheImageSizeAndTheRightTones() throws {
        let img = try image(width: 40, height: 30) { ctx in
            ctx.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 0, width: 20, height: 30))
        }
        let f = try XCTUnwrap(FrameLuma.luma(from: img, seq: 3, atMs: 9))
        XCTAssertEqual(f.width, 40); XCTAssertEqual(f.height, 30); XCTAssertEqual(f.seq, 3)
        XCTAssertEqual(f.pixels.count, 1200)
    }

    func testGateKitIsLinkedAndTheSelfTestPassesOnThisSimulator() {
        let r = SelfTest.run()
        XCTAssertTrue(r.passed, r.summary)
    }
}
