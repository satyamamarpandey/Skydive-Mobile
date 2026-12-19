import XCTest
@testable import GuideCore

// Phase I3: the broadcast extension's logic (hash, scaling, pacing, frame store, notifier, eyes).
final class LumaHashTests: XCTestCase {
    func flat(_ v: UInt8) -> LumaHash { LumaHash(cells: [UInt8](repeating: v, count: LumaHash.count))! }

    func testHashNeedsExactly1024Cells() {
        XCTAssertNil(LumaHash(cells: [1, 2, 3]))
        XCTAssertEqual(flat(5).cells.count, 1024)
    }

    func testSamplesTheCentreOfEachCell() {
        var seen: [(Int, Int)] = []
        let h = LumaHash.make(width: 640, height: 640) { x, y in seen.append((x, y)); return 0 }
        XCTAssertNotNil(h); XCTAssertEqual(seen.count, 1024)
        XCTAssertEqual(seen[0].0, 10); XCTAssertEqual(seen[0].1, 10)          // (1 * 640) / 64
        XCTAssertEqual(seen[1023].0, 630); XCTAssertEqual(seen[1023].1, 630)
        XCTAssertNil(LumaHash.make(width: 16, height: 640) { _, _ in 0 })
    }

    func testIdenticalAndNearlyIdenticalScreensDoNotCount() {
        XCTAssertFalse(flat(100).differs(from: flat(100)))
        XCTAssertFalse(flat(100).differs(from: flat(102)))                    // sensor noise or a slow fade of 2
        XCTAssertTrue(flat(100).differs(from: nil))
    }

    func testASmallRegionChangeIsNoticedButOneCellIsNot() {
        var a = [UInt8](repeating: 100, count: 1024)
        a[500] = 255
        XCTAssertFalse(LumaHash(cells: a)!.differs(from: flat(100)))           // one cell: 0.1% (a blinking cursor)
        for i in 500..<520 { a[i] = 255 }                                      // 20 cells: about 2%
        XCTAssertTrue(LumaHash(cells: a)!.differs(from: flat(100)))
    }

    func testAWholeScreenShiftIsNoticedEvenWhenEachCellMovesLittle() {
        XCTAssertTrue(flat(100).differs(from: flat(104)))                      // mean difference 4 >= 3
    }

    func testBGRALumaUsesIntegerWeightsAndRowPadding() {
        let w = 64, h = 64, rowBytes = w * 4 + 8
        var px = [UInt8](repeating: 0, count: rowBytes * h)
        for y in 0..<h { for x in 0..<w { let o = y * rowBytes + x * 4; px[o] = 0; px[o + 1] = 0; px[o + 2] = 255; px[o + 3] = 255 } } // pure red
        let hash = px.withUnsafeBufferPointer { LumaHash.fromBGRA($0.baseAddress!, width: w, height: h, bytesPerRow: rowBytes) }
        XCTAssertEqual(hash?.cells.first, UInt8((77 * 255) >> 8))
        XCTAssertNil(px.withUnsafeBufferPointer { LumaHash.fromBGRA($0.baseAddress!, width: w, height: h, bytesPerRow: 10) })
    }

    func testLumaPlaneReadsThroughBytesPerRow() {
        let w = 64, h = 64, rowBytes = 80
        var plane = [UInt8](repeating: 9, count: rowBytes * h)
        for y in 0..<h { for x in 0..<w { plane[y * rowBytes + x] = UInt8(y) } }
        let hash = plane.withUnsafeBufferPointer { LumaHash.fromLumaPlane($0.baseAddress!, width: w, height: h, bytesPerRow: rowBytes) }
        XCTAssertEqual(hash?.cells[0], 1)                                        // centre of cell row 0 is y = 1
        XCTAssertEqual(hash?.cells[1023], 63)
    }

    func testScalePlanKeepsAspectNeverEnlargesAndNeverReachesZero() {
        XCTAssertEqual(ScalePlan.fit(width: 1170, height: 2532).height, 1024)
        XCTAssertEqual(ScalePlan.fit(width: 1170, height: 2532).width, 473)
        XCTAssertEqual(ScalePlan.fit(width: 2532, height: 1170).width, 1024)
        XCTAssertEqual(ScalePlan.fit(width: 390, height: 844).width, 390)       // already small
        XCTAssertEqual(ScalePlan.fit(width: 1, height: 100_000).width, 1)
        XCTAssertEqual(ScalePlan.fit(width: 0, height: 10).width, 0)
    }

    func testMemoryRulesAreWrittenAsNumbers() {
        XCTAssertEqual(ExtensionBudget.framesKept, 3)
        XCTAssertEqual(ScalePlan.maxEdge, 1024)
        XCTAssertEqual(ExtensionBudget.sampleIntervalMs, 1000)
        XCTAssertLessThan(ExtensionBudget.peakBytesEstimate, ExtensionBudget.assumedCeilingBytes / 10)  // one frame is far below the 50 MB assumption
    }
}

final class FrameSamplerTests: XCTestCase {
    func testAtMostOneLookPerSecond() {
        var s = FrameSampler()
        XCTAssertTrue(s.shouldLook(at: 0)); XCTAssertFalse(s.shouldLook(at: 400)); XCTAssertFalse(s.shouldLook(at: 999))
        XCTAssertTrue(s.shouldLook(at: 1000))
    }

    func testUnchangedScreensAreSkippedAndTheFirstAlwaysSends() {
        var s = FrameSampler()
        let a = LumaHash(cells: [UInt8](repeating: 50, count: 1024))!, b = LumaHash(cells: [UInt8](repeating: 200, count: 1024))!
        XCTAssertEqual(s.consider(a), .send); XCTAssertEqual(s.consider(a), .unchanged); XCTAssertEqual(s.consider(b), .send)
        s.reset(); XCTAssertEqual(s.consider(b), .send)
    }
}

final class FrameStoreTests: XCTestCase {
    func make(keep: Int = 3) -> (FrameStore, InMemoryFileSystem, FakeClock) {
        let fs = InMemoryFileSystem(), clock = FakeClock(5_000)
        return (FrameStore(fileSystem: fs, root: "/g", clock: clock, keep: keep), fs, clock)
    }

    func testKeepsOnlyTheNewestThreeFrames() throws {
        let (s, fs, _) = make(); try s.prepare()
        for _ in 0..<5 { try s.append(jpeg: TestJPEG.bytes(), width: 473, height: 1024) }
        XCTAssertEqual(s.frameFiles, ["00000003.jpg", "00000004.jpg", "00000005.jpg"])
        XCTAssertEqual(s.latestState()?.seq, 5)
        XCTAssertEqual(fs.allPaths.filter { $0.hasSuffix(".jpg") }.count, 3)
    }

    func testTheFrameIsWrittenBeforeTheStatePointsAtIt() throws {
        let (s, fs, _) = make(); try s.prepare()
        try s.append(jpeg: TestJPEG.bytes(), width: 10, height: 20)
        let order = fs.writeLog
        XCTAssertEqual(order, ["/g/frames/00000001.jpg", "/g/state.json"])
    }

    func testLatestReturnsTheBytesAndTheSize() throws {
        let (s, _, c) = make(); try s.prepare(); c.advance(250)
        let j = TestJPEG.bytes(100); try s.append(jpeg: j, width: 473, height: 1024)
        let (st, f) = try XCTUnwrap(s.latest())
        XCTAssertEqual(f.jpeg, j); XCTAssertEqual(f.width, 473); XCTAssertEqual(st.t, 5_250)
        XCTAssertNil(s.frame(seq: 99))
    }

    func testRejectsAnythingThatIsNotASmallJPEG() throws {
        let (s, _, _) = make(); try s.prepare()
        XCTAssertThrowsError(try s.append(jpeg: [1, 2, 3, 4, 5], width: 1, height: 1))
        XCTAssertThrowsError(try s.append(jpeg: TestJPEG.bytes(ExtensionBudget.maxJPEGBytes + 1), width: 1, height: 1))
        XCTAssertThrowsError(try s.append(jpeg: TestJPEG.bytes(), width: 0, height: 1))
        XCTAssertNil(s.latestState())
    }

    func testPrepareDeletesLeftoversAndChangesTheEpoch() throws {
        let (s, fs, c) = make(); try s.prepare()
        try s.append(jpeg: TestJPEG.bytes(), width: 1, height: 1)
        let e1 = s.latestState()?.e
        try fs.write(Data([1]), to: "/g/frames/stray.txt")
        c.advance(60_000); try s.prepare()
        XCTAssertNil(s.latestState()); XCTAssertEqual(s.frameFiles, [])
        try s.append(jpeg: TestJPEG.bytes(), width: 1, height: 1)
        XCTAssertEqual(s.latestState()?.seq, 1); XCTAssertNotEqual(s.latestState()?.e, e1)
    }

    func testDeleteAllLeavesNothingBehindNotEvenTheCrop() throws {
        let (s, fs, _) = make(); try s.prepare()
        try s.append(jpeg: TestJPEG.bytes(), width: 1, height: 1); try s.writeCrop(jpeg: TestJPEG.bytes(20))
        s.deleteAll()
        XCTAssertEqual(fs.allPaths, [])
        XCTAssertNil(s.latest())
    }

    func testCorruptStateReadsAsNoFrame() throws {
        let (s, fs, _) = make(); try s.prepare()
        try fs.write(Data("{".utf8), to: "/g/state.json")
        XCTAssertNil(s.latestState())
    }

    func testNoticeNamesDeriveFromTheGroup() {
        XCTAssertEqual(DarwinNotice.frame(group: "group.dev.updraft.ios.guide"), "group.dev.updraft.ios.guide.frame")
        XCTAssertEqual(Set([DarwinNotice.frame(group: "g"), DarwinNotice.ended(group: "g"), DarwinNotice.started(group: "g"), DarwinNotice.stop(group: "g")]).count, 4)
    }
}

final class BroadcastSamplerTests: XCTestCase {
    struct Rig {
        let sampler: BroadcastSampler, fs: InMemoryFileSystem, notifier: RecordingNotifier, clock: FakeClock, store: FrameStore
    }
    func rig() throws -> Rig {
        let fs = InMemoryFileSystem(), clock = FakeClock(0), notifier = RecordingNotifier()
        let store = FrameStore(fileSystem: fs, root: "/g", clock: clock)
        let s = BroadcastSampler(store: store, notifier: notifier, group: "g", clock: clock)
        try s.start()
        return Rig(sampler: s, fs: fs, notifier: notifier, clock: clock, store: store)
    }
    func hash(_ v: UInt8) -> LumaHash { LumaHash(cells: [UInt8](repeating: v, count: 1024))! }

    func testWritesThenNotifiesAndScalesToTheLongEdge() throws {
        let r = try rig()
        var asked: (Int, Int)?
        let o = r.sampler.handle(width: 1170, height: 2532, hash: { hash(10) }, encode: { w, h in asked = (w, h); return TestJPEG.bytes() })
        guard case .wrote(let st) = o else { return XCTFail("\(o)") }
        XCTAssertEqual(asked?.0, 473); XCTAssertEqual(asked?.1, 1024); XCTAssertEqual(st.h, 1024)
        XCTAssertEqual(r.notifier.posted, ["g.started", "g.frame"])
    }

    func testBuffersInsideTheIntervalCostNothing() throws {
        let r = try rig()
        _ = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() })
        var hashed = false, encoded = false
        r.clock.advance(300)
        let o = r.sampler.handle(width: 100, height: 100, hash: { hashed = true; return hash(200) }, encode: { _, _ in encoded = true; return TestJPEG.bytes() })
        XCTAssertEqual(o, .tooSoon); XCTAssertFalse(hashed); XCTAssertFalse(encoded)
    }

    func testAnUnchangedScreenIsHashedButNeverEncoded() throws {
        let r = try rig()
        _ = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() })
        r.clock.advance(1_000)
        var encoded = false
        let o = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in encoded = true; return TestJPEG.bytes() })
        XCTAssertEqual(o, .unchanged); XCTAssertFalse(encoded)
        XCTAssertEqual(r.notifier.posted.filter { $0 == "g.frame" }.count, 1)
        XCTAssertEqual(r.sampler.counts.unchanged, 1)
    }

    func testAFailedEncodeOrWriteIsRetriedOnTheNextLook() throws {
        let r = try rig()
        XCTAssertEqual(r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in nil }), .encodeFailed)
        r.clock.advance(1_000)
        r.fs.failWrites = true
        guard case .writeFailed = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }) else { return XCTFail() }
        r.fs.failWrites = false; r.clock.advance(1_000)
        guard case .wrote = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() }) else { return XCTFail() }
        XCTAssertFalse(r.notifier.posted.contains("g.ended"))
    }

    func testFinishDeletesEverythingAndTellsTheApp() throws {
        let r = try rig()
        _ = r.sampler.handle(width: 100, height: 100, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes() })
        r.sampler.finish()
        XCTAssertEqual(r.fs.allPaths, []); XCTAssertEqual(r.notifier.posted.last, "g.ended")
    }

    func testBroadcastEyesSeeThePicturesAndNothingElse() async throws {
        let r = try rig()
        let eyes = BroadcastEyes(store: r.store)
        XCTAssertEqual(eyes.fidelity, .pixels)
        do { _ = try await eyes.observe(); XCTFail("no frame yet") } catch { XCTAssertEqual(error as? EyesError, .noFrame) }
        _ = r.sampler.handle(width: 390, height: 844, hash: { hash(10) }, encode: { _, _ in TestJPEG.bytes(50) })
        let obs = try await eyes.observe()
        XCTAssertEqual(obs.width, 390); XCTAssertEqual(obs.frame?.jpeg.count, 50); XCTAssertTrue(obs.elements.isEmpty)
        XCTAssertEqual(obs.frontApp, .unknown); XCTAssertNil(eyes.resolve(Command(verb: .point, args: CommandArgs(), raw: "")))
    }
}
