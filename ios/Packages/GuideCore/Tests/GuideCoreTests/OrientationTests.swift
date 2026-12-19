import XCTest
@testable import GuideCore

// The I3 gap, closed: ReplayKit's RPVideoSampleOrientationKey turns a portrait buffer upright (landscape apps arrive with 6 or 8).
final class OrientationTests: XCTestCase {
    func testMissingOrNonsenseAttachmentMeansUpright() {
        XCTAssertEqual(FrameOrientation(exifValue: nil), .up)
        XCTAssertEqual(FrameOrientation(exifValue: 0), .up)
        XCTAssertEqual(FrameOrientation(exifValue: 9), .up)
        XCTAssertEqual(FrameOrientation(exifValue: -3), .up)
        XCTAssertEqual(FrameOrientation(exifValue: 6), .right)
        XCTAssertEqual(FrameOrientation(exifValue: 8), .left)
    }

    func testQuarterTurnsTradeWidthAndHeightAndOthersDoNot() {
        for o in FrameOrientation.allCases {
            let s = o.orientedSize(width: 1170, height: 2532)
            if [5, 6, 7, 8].contains(o.rawValue) { XCTAssertEqual(s.width, 2532, "\(o)"); XCTAssertEqual(s.height, 1170) }
            else { XCTAssertEqual(s.width, 1170, "\(o)"); XCTAssertEqual(s.height, 2532) }
        }
    }

    func testALandscapeAppIsWrittenLandscapeNotOnItsSide() throws {
        // a portrait buffer of a landscape app: 6 (turn right) or 8 (turn left)
        for v in [6, 8] {
            let p = try XCTUnwrap(OrientationPlan.make(sourceWidth: 1170, sourceHeight: 2532, orientation: FrameOrientation(exifValue: v)))
            XCTAssertEqual(p.width, 1024); XCTAssertEqual(p.height, 473, "orientation \(v)")
        }
        let portrait = try XCTUnwrap(OrientationPlan.make(sourceWidth: 1170, sourceHeight: 2532, orientation: .up))
        XCTAssertEqual(portrait.width, 473); XCTAssertEqual(portrait.height, 1024)
        XCTAssertEqual(portrait.yDown, AffineMap(a: Double(473) / 1170, d: Double(1024) / 2532), "upright and scaled only")
    }

    func testEveryOrientationMapsTheSourceCornersOntoTheOutputCornersOneToOne() throws {
        for o in FrameOrientation.allCases {
            let p = try XCTUnwrap(OrientationPlan.make(sourceWidth: 300, sourceHeight: 200, orientation: o, maxEdge: 10_000))
            var seen = Set<String>()
            for (x, y) in [(0.0, 0.0), (300.0, 0.0), (0.0, 200.0), (300.0, 200.0)] {
                let q = p.yDown.apply(x, y)
                XCTAssertTrue(q.x > -1e-9 && q.x < Double(p.width) + 1e-9 && q.y > -1e-9 && q.y < Double(p.height) + 1e-9, "\(o) \(q)")
                XCTAssertTrue(abs(q.x) < 1e-9 || abs(q.x - Double(p.width)) < 1e-9); XCTAssertTrue(abs(q.y) < 1e-9 || abs(q.y - Double(p.height)) < 1e-9)
                seen.insert("\(Int(q.x.rounded())),\(Int(q.y.rounded()))")
            }
            XCTAssertEqual(seen.count, 4, "\(o) is a bijection on the corners")
        }
    }

    func testTheSixAndTheEightTurnTheTopLeftCornerWhereExifSaysTheyDo() throws {
        let six = try XCTUnwrap(OrientationPlan.make(sourceWidth: 200, sourceHeight: 400, orientation: .right, maxEdge: 10_000))
        let topLeft6 = six.yDown.apply(0, 0)
        XCTAssertEqual(topLeft6.x, 400, accuracy: 1e-9); XCTAssertEqual(topLeft6.y, 0, accuracy: 1e-9)       // top-left goes to top-right
        let eight = try XCTUnwrap(OrientationPlan.make(sourceWidth: 200, sourceHeight: 400, orientation: .left, maxEdge: 10_000))
        let topLeft8 = eight.yDown.apply(0, 0)
        XCTAssertEqual(topLeft8.x, 0, accuracy: 1e-9); XCTAssertEqual(topLeft8.y, 200, accuracy: 1e-9)       // top-left goes to bottom-left
        let down = try XCTUnwrap(OrientationPlan.make(sourceWidth: 200, sourceHeight: 400, orientation: .down, maxEdge: 10_000))
        XCTAssertEqual(down.yDown.apply(0, 0).x, 200, accuracy: 1e-9); XCTAssertEqual(down.yDown.apply(0, 0).y, 400, accuracy: 1e-9)
    }

    func testTheCoreGraphicsMapIsTheSameTurnWithTheYAxisFlipped() throws {
        for o in FrameOrientation.allCases {
            let p = try XCTUnwrap(OrientationPlan.make(sourceWidth: 1170, sourceHeight: 2532, orientation: o))
            for (x, y) in [(0.0, 0.0), (1170.0, 0.0), (300.0, 900.0), (1170.0, 2532.0)] {
                let d = p.yDown.apply(x, y)                                   // y down in, y down out
                let u = p.yUp.apply(x, 2532 - y)                              // y up in, y up out
                XCTAssertEqual(u.x, d.x, accuracy: 1e-6, "\(o)"); XCTAssertEqual(u.y, Double(p.height) - d.y, accuracy: 1e-6, "\(o)")
            }
        }
    }

    func testTheSamplerWritesTheUprightSizeAndHandsTheEncoderThePlan() throws {
        let fs = InMemoryFileSystem(), clock = FakeClock(0), notifier = RecordingNotifier()
        let store = FrameStore(fileSystem: fs, root: "/g", clock: clock)
        let sampler = BroadcastSampler(store: store, notifier: notifier, group: "g", clock: clock)
        try sampler.start()
        var planSeen: OrientationPlan.Plan?
        let o = sampler.handle(width: 1170, height: 2532, orientation: FrameOrientation(exifValue: 8), hash: { LumaHash(cells: [UInt8](repeating: 10, count: 1024)) },
                               encode: { planSeen = $0; return TestJPEG.bytes() })
        guard case .wrote(let st) = o else { return XCTFail("\(o)") }
        XCTAssertEqual(st.w, 1024); XCTAssertEqual(st.h, 473)
        XCTAssertEqual(planSeen?.sourceWidth, 1170); XCTAssertEqual(planSeen?.orientation, .left)
        XCTAssertEqual(store.latestState()?.w, 1024)
    }

    func testASourceWithNoSizeHasNoPlan() {
        XCTAssertNil(OrientationPlan.make(sourceWidth: 0, sourceHeight: 100, orientation: .up))
        XCTAssertNil(OrientationPlan.make(sourceWidth: 100, sourceHeight: -1, orientation: .right))
    }
}
