import XCTest
import GuideCore
@testable import GateKit

/// Fixture frames as data: `Fixtures/pointer-frames.json` holds 48 x 32 luminance frames written as one string per row.
enum PointerFixtures {
    static let file = try! Repo.json("ios/Packages/GateKit/Tests/GateKitTests/Fixtures/pointer-frames.json")
    static func frame(_ name: String, seq: Int = 1, atMs: Double = 0) -> LumaFrame {
        let legend = Dictionary(uniqueKeysWithValues: (file["legend"]?.members ?? []).map { ($0.key, UInt8($0.value.numberValue!)) })
        let rows = file["frames"]![name]!.arrayValue!.map { $0.stringValue! }
        var px: [UInt8] = []
        for r in rows { for ch in r { px.append(legend[String(ch)]!) } }
        return LumaFrame(width: rows[0].count, height: rows.count, pixels: px, seq: seq, atMs: atMs)
    }

    /// A blank 48 x 32 frame with discs drawn in code, for cases a fixed picture cannot show.
    static func drawn(discs: [(Int, Int)], r: Int = 3, bg: UInt8 = 30, fg: UInt8 = 235, seq: Int = 1, atMs: Double = 0) -> LumaFrame {
        var px = [UInt8](repeating: bg, count: 48 * 32)
        for (cx, cy) in discs { for y in 0..<32 { for x in 0..<48 where (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r { px[y * 48 + x] = fg } } }
        return LumaFrame(width: 48, height: 32, pixels: px, seq: seq, atMs: atMs)
    }
}

final class PointerTrackerTests: XCTestCase {
    func tracker() -> PointerTracker { PointerTracker(template: PointerTemplate(radius: 3)) }

    func testItStartsLostAndRefusesMotion() {
        let t = tracker()
        XCTAssertEqual(t.state, .lost)
        XCTAssertFalse(t.motionAllowed(nowMs: 0))
    }

    func testItFindsACleanDiscInTheWholeFrame() throws {
        let t = tracker()
        let o = try XCTUnwrap(t.update(PointerFixtures.frame("disc-at-20-15", seq: 5)))
        XCTAssertEqual(o.position, PixelPoint(x: 20, y: 15))
        XCTAssertGreaterThan(o.confidence, 0.9)
        XCTAssertEqual(o.seq, 5)
        guard case .tracking(let p, let c) = t.state else { return XCTFail() }
        XCTAssertEqual(p, PixelPoint(x: 20, y: 15)); XCTAssertEqual(c, o.confidence)
    }

    func testNoiseInTheFrameDoesNotMoveTheMatch() throws {
        let o = try XCTUnwrap(tracker().update(PointerFixtures.frame("disc-with-noise-at-24-16")))
        XCTAssertEqual(o.position, PixelPoint(x: 24, y: 16))
        XCTAssertGreaterThan(o.confidence, 0.6)
    }

    func testItFollowsADiscThatMovesWithinTheWindow() throws {
        let t = tracker()
        var seen: [Double] = []
        for i in 0..<5 {
            let o = try XCTUnwrap(t.update(PointerFixtures.frame("move-\(i)", seq: i)), "frame \(i)")
            seen.append(o.position.x)
        }
        XCTAssertEqual(seen, [14, 17, 20, 23, 26])
    }

    func testAnEmptyFrameFindsNothing() {
        XCTAssertNil(tracker().update(PointerFixtures.frame("empty")))
        XCTAssertEqual(tracker().state, .lost)
    }

    func testTextStripesAndABigButtonAreNotAPointer() {
        XCTAssertNil(tracker().update(PointerFixtures.frame("text-stripes")))
        XCTAssertNil(tracker().update(PointerFixtures.frame("big-button")), "a flat bright rectangle has no ring of the other tone")
    }

    func testADarkDiscOnALightScreenIsFoundToo() throws {
        let o = try XCTUnwrap(tracker().update(PointerFixtures.frame("dark-disc-on-light")))
        XCTAssertEqual(o.position, PixelPoint(x: 30, y: 18))
    }

    func testAFaintDiscStillCountsButCleanerOnesScoreHigher() throws {
        let faint = try XCTUnwrap(tracker().update(PointerFixtures.frame("faint-disc")))
        let clean = try XCTUnwrap(tracker().update(PointerFixtures.frame("disc-at-20-15")))
        XCTAssertEqual(faint.position, PixelPoint(x: 20, y: 15))
        XCTAssertLessThan(faint.confidence, clean.confidence)
    }

    func testThePointerParkedInACornerIsFoundForHoming() throws {
        let o = try XCTUnwrap(tracker().update(PointerFixtures.frame("disc-near-corner")))
        XCTAssertEqual(o.position, PixelPoint(x: 6, y: 5))
        let clipped = try XCTUnwrap(tracker().update(PointerFixtures.drawn(discs: [(1, 1)])))
        XCTAssertLessThanOrEqual(clipped.position.distance(to: PixelPoint(x: 1, y: 1)), 2, "a quarter of the disc is outside the frame, and still found")
    }

    func testWhileTrackingItKeepsToTheDiscNearThePredictionNotAFarOne() throws {
        let t = tracker()
        _ = t.update(PointerFixtures.drawn(discs: [(10, 10)]))
        let o = try XCTUnwrap(t.update(PointerFixtures.drawn(discs: [(12, 11), (40, 25)]), predicted: PixelPoint(x: 12, y: 11)))
        XCTAssertEqual(o.position, PixelPoint(x: 12, y: 11))
    }

    func testAMissOrTwoKeepsTrackingAndThreeMakeItLost() {
        let t = tracker()
        t.update(PointerFixtures.frame("disc-at-20-15"))
        XCTAssertNil(t.update(PointerFixtures.frame("empty")))
        XCTAssertNil(t.update(PointerFixtures.frame("empty")))
        if case .tracking = t.state {} else { XCTFail("two misses: still tracking") }
        XCTAssertNil(t.update(PointerFixtures.frame("empty")))
        XCTAssertEqual(t.state, .lost, "lost tracking is a state, not an error")
        XCTAssertNil(t.lastObservation)
    }

    func testALostTrackerFindsThePointerAgainAnywhereInTheFrame() throws {
        let t = tracker()
        t.update(PointerFixtures.frame("disc-at-20-15"))
        for _ in 0..<3 { t.update(PointerFixtures.frame("empty")) }
        XCTAssertEqual(t.state, .lost)
        let o = try XCTUnwrap(t.update(PointerFixtures.drawn(discs: [(40, 25)])))
        XCTAssertEqual(o.position, PixelPoint(x: 40, y: 25))
    }

    func testAcquiringNeedsMoreConfidenceThanKeeping() {
        let c = PointerTracker.Config()
        XCTAssertGreaterThan(c.acquireConfidence, c.keepConfidence)
    }

    func testNoMotionWithoutAFreshFrameOrWhileLostExceptHoming() {
        let t = tracker()
        t.update(PointerFixtures.frame("disc-at-20-15", atMs: 1_000))
        XCTAssertTrue(t.motionAllowed(nowMs: 1_000))
        XCTAssertTrue(t.motionAllowed(nowMs: 1_500), "500 ms old is still fresh")
        XCTAssertFalse(t.motionAllowed(nowMs: 1_501), "a frame older than 500 ms")
        XCTAssertFalse(t.motionAllowed(nowMs: 1_501, homing: true), "not even homing without a fresh frame")
        for i in 0..<3 { t.update(PointerFixtures.frame("empty", seq: 2 + i, atMs: 2_000)) }
        XCTAssertFalse(t.motionAllowed(nowMs: 2_100), "lost: no motion")
        XCTAssertTrue(t.motionAllowed(nowMs: 2_100, homing: true), "homing is the one move allowed while lost")
    }

    func testTheDefaultRadiusFollowsTheFrameScale() {
        XCTAssertEqual(PointerTemplate.defaultRadius(frameWidth: 333, screenWidthPoints: 393), 8)
        XCTAssertEqual(PointerTemplate.defaultRadius(frameWidth: 393, screenWidthPoints: 393), 10)
        XCTAssertGreaterThanOrEqual(PointerTemplate(radius: 0).radius, 2)
    }

    func testResetForgetsThePointer() {
        let t = tracker()
        t.update(PointerFixtures.frame("disc-at-20-15"))
        t.reset()
        XCTAssertEqual(t.state, .lost); XCTAssertNil(t.lastObservation)
    }

    func testTheFixtureFramesAreWhatTheyClaimToBe() {
        let f = PointerFixtures.frame("disc-at-20-15")
        XCTAssertEqual(f.width, 48); XCTAssertEqual(f.height, 32)
        XCTAssertEqual(f.at(20, 15), 235); XCTAssertEqual(f.at(0, 0), 30)
        XCTAssertEqual((PointerFixtures.file["frames"]?.members ?? []).count, 13)
    }
}

final class CalibrationTests: XCTestCase {
    let key = CalibrationKey(device: "iPhone16,2", landscape: false, frameWidth: 333, frameHeight: 720)
    func lin(_ k: Double, _ counts: [Int] = [4, 8, 16, 32, 64, 127]) -> [CalibrationSample] { counts.map { CalibrationSample(counts: $0, pixels: Double($0) * k) } }
    // iOS accelerates: bigger moves travel more than proportionally further
    func accel(_ counts: [Int] = [4, 8, 16, 32, 64, 127]) -> [CalibrationSample] { counts.map { CalibrationSample(counts: $0, pixels: Double($0) * (0.6 + Double($0) / 100)) } }

    func fit(_ x: [CalibrationSample], _ y: [CalibrationSample]) throws -> Calibration { try Calibration.fit(key: key, x: x, y: y, pointerRadius: 8, measuredAtMs: 1) }

    func testALinearPointerGivesAStraightMap() throws {
        let c = try fit(lin(0.5), lin(0.5))
        XCTAssertEqual(c.x.pixels(forCounts: 10), 5, accuracy: 1e-9)
        XCTAssertEqual(c.x.counts(forPixels: 25), 50)
        XCTAssertEqual(c.counts(forDelta: 20, -10).dx, 40)
        XCTAssertEqual(c.counts(forDelta: 20, -10).dy, -20)
    }

    func testAccelerationIsPartOfTheMap() throws {
        let c = try fit(accel(), accel())
        let small = c.x.pixels(forCounts: 8) / 8, large = c.x.pixels(forCounts: 127) / 127
        XCTAssertGreaterThan(large, small, "a big move travels further per count")
        for px in [3.0, 20, 70, 150] { XCTAssertEqual(c.x.pixels(forCounts: c.x.counts(forPixels: px)), px, accuracy: max(1, px * 0.1), "round trip \(px)") }
    }

    func testTheMapIsInterpolatedBetweenSizesAndExtendedBeyondThem() throws {
        let c = try fit(lin(1), lin(2))
        XCTAssertEqual(c.x.pixels(forCounts: 12), 12, accuracy: 1e-9)
        XCTAssertEqual(c.y.pixels(forCounts: 12), 24, accuracy: 1e-9)
        XCTAssertEqual(c.x.pixels(forCounts: 200), 200, accuracy: 1e-6)
        XCTAssertEqual(c.x.pixels(forCounts: 2), 2, accuracy: 1e-9)
        XCTAssertEqual(c.x.pixels(forCounts: 0), 0)
    }

    func testNegativeCountsMoveTheOtherWay() throws {
        let c = try fit(lin(0.5), lin(0.5))
        XCTAssertEqual(c.x.pixels(forCounts: -10), -5, accuracy: 1e-9)
        XCTAssertEqual(c.x.counts(forPixels: -25), -50)
        let both = try fit(lin(0.5) + lin(0.5).map { CalibrationSample(counts: -$0.counts, pixels: -$0.pixels) }, lin(0.5))
        XCTAssertEqual(both.x.counts, [4, 8, 16, 32, 64, 127])
    }

    func testSeveralMeasurementsOfOneSizeAreAveraged() throws {
        let samples = lin(0.5) + [CalibrationSample(counts: 16, pixels: 8.4), CalibrationSample(counts: 16, pixels: 7.6)]
        let c = try fit(samples, lin(0.5))
        XCTAssertEqual(c.x.pixels(forCounts: 16), 8, accuracy: 1e-9)
        XCTAssertLessThan(c.x.worstRelativeError, 0.06)
    }

    func testTooFewSizesNoMovementNonMonotonicAndNoiseAreRefused() {
        XCTAssertThrowsError(try fit(lin(0.5, [4, 8]), lin(0.5))) { XCTAssertEqual($0 as? CalibrationError, .tooFewSamples) }
        XCTAssertThrowsError(try fit(lin(0, [4, 8, 16]), lin(0.5))) { XCTAssertEqual($0 as? CalibrationError, .noMovement) }
        XCTAssertThrowsError(try fit([CalibrationSample(counts: 4, pixels: 5), CalibrationSample(counts: 8, pixels: 4), CalibrationSample(counts: 16, pixels: 9)], lin(0.5))) { XCTAssertEqual($0 as? CalibrationError, .notMonotonic) }
        let noisy = lin(0.5) + [CalibrationSample(counts: 16, pixels: 14)]
        XCTAssertThrowsError(try fit(noisy, lin(0.5))) { if case .tooNoisy? = $0 as? CalibrationError {} else { XCTFail("\($0)") } }
        XCTAssertThrowsError(try fit([], lin(0.5)))
    }

    func testAMoveIsSplitIntoReportsOfAtMost127CountsThatAddUp() {
        for (dx, dy) in [(300, -40), (-127, 127), (0, 0), (1, 0), (500, 500), (-1000, 3)] {
            let parts = Calibration.split(dx: dx, dy: dy)
            XCTAssertEqual(parts.reduce(0) { $0 + $1.dx }, dx); XCTAssertEqual(parts.reduce(0) { $0 + $1.dy }, dy)
            for p in parts { XCTAssertLessThanOrEqual(abs(p.dx), Calibration.maxCountsPerReport); XCTAssertLessThanOrEqual(abs(p.dy), Calibration.maxCountsPerReport) }
        }
        XCTAssertTrue(Calibration.split(dx: 0, dy: 0).isEmpty)
        XCTAssertEqual(Calibration.split(dx: 127, dy: 0).count, 1)
        XCTAssertEqual(Calibration.split(dx: 128, dy: 0).count, 2)
    }

    func testItIsKeptPerDeviceAndOrientationAndComesBackAsSaved() throws {
        let store = CalibrationStore(store: InMemoryKeyValueStore())
        let c = try fit(accel(), accel())
        XCTAssertNil(store.calibration(for: key))
        store.save(c)
        XCTAssertEqual(store.calibration(for: key), c)
        XCTAssertNil(store.calibration(for: CalibrationKey(device: "iPhone16,2", landscape: true, frameWidth: 333, frameHeight: 720)), "landscape has its own")
        XCTAssertNil(store.calibration(for: CalibrationKey(device: "iPhone14,5", landscape: false, frameWidth: 333, frameHeight: 720)))
        store.forget(key)
        XCTAssertNil(store.calibration(for: key))
    }

    func testAStoredCalibrationWithTooMuchErrorIsNotUsed() throws {
        var c = try fit(lin(0.5), lin(0.5))
        c.x.worstRelativeError = 0.5
        let store = CalibrationStore(store: InMemoryKeyValueStore())
        store.save(c)
        XCTAssertNil(store.calibration(for: key))
    }

    func testItSurvivesBeingWrittenAndRead() throws {
        let c = try fit(accel(), lin(0.4))
        let back = try JSONDecoder().decode(Calibration.self, from: JSONEncoder().encode(c))
        XCTAssertEqual(back, c)
        XCTAssertEqual(back.pointerRadius, 8)
    }
}

final class FrontAppBeliefTests: XCTestCase {
    let notes = DeclaredApp(id: "notes", name: "Notes", headers: ["Notes", "All iCloud"], sensitive: false)
    func box(_ t: String, _ x: Double, _ y: Double, _ w: Double = 80) -> OcrBox { OcrBox(text: t, rect: PixelRect(x: x, y: y, w: w, h: 22), confidence: 0.9) }
    func table(_ b: [OcrBox]) -> OcrTable { OcrLayout.build(b, frameWidth: 390, frameHeight: 844) }
    var notesScreen: OcrTable { table([box("Notes", 150, 70), box("Groceries", 20, 140, 100), box("Ideas", 20, 200, 60)]) }
    func ev(_ t: OcrTable, change: Bool = false, at: Double = 0) -> FrameEvidence { FrameEvidence(table: t, fullScreenChange: change, atMs: at) }

    var homeScreen: OcrTable {
        var b: [OcrBox] = []
        for (r, y) in [120.0, 240, 360, 480].enumerated() { for (c, x) in [30.0, 120, 210, 300].enumerated() { b.append(box(["Maps", "Mail", "Photos", "Clock", "Notes", "Camera", "Wallet", "Music", "Books", "Files", "Health", "Home", "Tips", "Watch", "News", "Stocks"][r * 4 + c], x, y, 56)) } }
        return table(b)
    }

    func testNothingIsBelievedUntilUpdraftOpensAnApp() {
        let b = FrontAppBelief()
        XCTAssertEqual(b.frontApp, .unknown)
        XCTAssertEqual(b.observe(ev(notesScreen)), .unknown, "an app that was already in front is not believed")
    }

    func testOpeningAnAppIsNotEnoughTheNameOrHeaderMustBeSeen() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        XCTAssertEqual(b.frontApp, .unknown)
        XCTAssertEqual(b.observe(ev(table([box("Loading", 150, 300)]))), .unknown)
        XCTAssertEqual(b.observe(ev(notesScreen)), .believed("notes"))
        XCTAssertEqual(b.frontApp, .believed("notes"))
    }

    func testAKnownHeaderCountsLikeTheName() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        XCTAssertEqual(b.observe(ev(table([box("All iCloud", 20, 100, 100), box("Groceries", 20, 160, 100)]))), .believed("notes"))
    }

    func testTheNameCountsOnlyBetweenNonLetters() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        XCTAssertEqual(b.observe(ev(table([box("Footnotes and endnotes", 20, 160, 200)]))), .unknown)
    }

    func testTheHomeScreenMakesItUnknownAndItStaysUnknown() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        XCTAssertEqual(b.observe(ev(notesScreen)), .believed("notes"))
        XCTAssertEqual(ScreenKindDetector.classify(homeScreen), .home)
        XCTAssertEqual(b.observe(ev(homeScreen)), .unknown, "Home Screen seen: Unknown")
        XCTAssertEqual(b.observe(ev(notesScreen)), .unknown, "a Notes screen afterwards does not bring the belief back: Updraft did not open it")
        XCTAssertEqual(b.brokenBy, "the Home Screen was shown")
        b.updraftOpened(notes, atMs: 100)
        XCTAssertEqual(b.observe(ev(notesScreen)), .believed("notes"), "only opening it again does")
    }

    func testTheAppSwitcherMakesItUnknown() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        b.observe(ev(notesScreen))
        let switcher = table([box("Mail", 20, 150, 50), box("Notes", 150, 150, 50), box("Maps", 280, 150, 50)])
        XCTAssertEqual(ScreenKindDetector.classify(switcher), .appSwitcher)
        XCTAssertEqual(b.observe(ev(switcher)), .unknown)
        XCTAssertEqual(b.brokenBy, "the App Switcher was shown")
    }

    func testAnOrdinaryAppScreenIsNeitherHomeNorSwitcher() {
        XCTAssertEqual(ScreenKindDetector.classify(notesScreen), .other)
        let settingsLike = table((0..<10).map { box("Row \($0)", 20, 100 + Double($0) * 50, 80) } + (0..<10).map { box("On", 300, 100 + Double($0) * 50, 30) })
        XCTAssertEqual(ScreenKindDetector.classify(settingsLike), .other, "two columns are a list, not an icon grid")
        XCTAssertEqual(ScreenKindDetector.classify(table([])), .other)
    }

    func testAFullScreenChangeWithoutAnUpdraftActionMakesItUnknown() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        b.observe(ev(notesScreen, at: 100))
        XCTAssertEqual(b.observe(ev(notesScreen, change: true, at: 5_000)), .unknown)
        XCTAssertEqual(b.brokenBy, "the screen changed without an Updraft action")
    }

    func testAFullScreenChangeRightAfterAnActionIsExplainedButTheHeaderMustShowAgain() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        b.observe(ev(notesScreen, at: 100))
        b.updraftActed(atMs: 1_000)
        XCTAssertEqual(b.observe(ev(table([box("Other app", 150, 300)]), change: true, at: 1_400)), .unknown, "an action may have switched app: no header, no belief")
        XCTAssertNil(b.brokenBy, "explained: not broken, just not confirmed")
        XCTAssertEqual(b.observe(ev(notesScreen, at: 1_800)), .believed("notes"))
        b.updraftActed(atMs: 2_000)
        XCTAssertEqual(b.observe(ev(notesScreen, change: true, at: 2_000 + FrontAppBelief.actionGraceMs)), .believed("notes"), "the same screen and header after the action")
        b.updraftActed(atMs: 3_000)
        XCTAssertEqual(b.observe(ev(notesScreen, change: true, at: 3_000 + FrontAppBelief.actionGraceMs + 1)), .unknown, "too long after the action")
    }

    func testABlockedScreenEndsTheBelief() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        b.observe(ev(notesScreen))
        XCTAssertEqual(b.observe(ev(table([box("Enter Passcode", 120, 300, 150), box("Notes", 20, 60)]))), .unknown)
        XCTAssertEqual(b.brokenBy, "a blocked screen was shown")
    }

    func testResetEndsTheSession() {
        let b = FrontAppBelief()
        b.updraftOpened(notes, atMs: 0)
        b.observe(ev(notesScreen))
        b.reset()
        XCTAssertEqual(b.frontApp, .unknown)
        XCTAssertNil(b.opened)
    }

    func testTheBeliefFeedsTheDeviceGateWhichRefusesWhenItIsUnknown() {
        let b = FrontAppBelief()
        let reg = DeclaredRegistry().declaring("Notes").0
        let tap = GateCommand(verb: .tap, args: GateArgs(element: GateElement(id: 1, role: "text", name: "Groceries")))
        func verdict() -> Verdict { OcrDeviceGate().judge(tap, base: .run(), ctx: DeviceContext(fidelity: .ocr, frontApp: b.frontApp, registry: reg, screenText: ["Notes", "Groceries"])) }
        XCTAssertEqual(verdict().code, "perm:policy")
        b.updraftOpened(reg.apps[0], atMs: 0)
        b.observe(ev(notesScreen))
        XCTAssertEqual(verdict().action, "confirm")
        b.observe(ev(homeScreen))
        XCTAssertEqual(verdict().code, "perm:policy")
    }
}
