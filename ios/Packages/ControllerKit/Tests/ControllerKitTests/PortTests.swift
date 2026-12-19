import XCTest
@preconcurrency import BridgeKit
@testable import ControllerKit

/// `BridgeLinkPort`: BridgeKit's link behind the Hands' seam.
final class FakeLink: BridgeSubmitting {
    var linkState: LinkState = .ready
    var boardInfo: BoardInfo?
    var sessionPhase: SessionPhase? = .armed
    var isConfirmationPending = false
    var submitted: [BridgeCommand] = []
    var throwing: BridgeKit.CommandError?
    /// What the link reports for a command, delivered through `port.handle` inside `submit` (as BridgeSession does when a write finishes).
    var outcome: CommandOutcome = .accepted
    weak var port: BridgeLinkPort?
    private var next: CommandID = 1

    func submit(_ command: BridgeCommand) throws -> CommandID {
        if let t = throwing { throw t }
        submitted.append(command)
        let id = next; next += 1
        port?.handle(.session(.commandFinished(id, outcome)))
        return id
    }
}

func boardInfo(profile: UInt8, state: UInt8 = 1) -> BoardInfo { try! BoardInfo(parsing: [1, 1, 0, 0, profile, state] + [UInt8](repeating: 7, count: 8)) }

final class PortTests: XCTestCase {
    func make(clock: ControllerClock = SimClock()) -> (BridgeLinkPort, FakeLink) {
        let link = FakeLink()
        let port = BridgeLinkPort(link: link, clock: clock)
        link.port = port
        return (port, link)
    }

    func testAnAcceptedCommandIsAccepted() async {
        let (port, link) = make()
        let r = await port.send(.move(dx: 5, dy: 0))
        XCTAssertEqual(r, .accepted)
        XCTAssertEqual(link.submitted, [.move(dx: 5, dy: 0)])
    }

    func testEveryOutcomeOfTheSessionMapsToAResult() async {
        let (port, link) = make()
        link.outcome = .refused(.hold)
        let a = await port.send(.move(dx: 5, dy: 0))
        XCTAssertEqual(a, .refused(.hold))
        link.outcome = .dropped(.stopped)
        let b = await port.send(.move(dx: 5, dy: 0))
        XCTAssertEqual(b, .dropped(.stopped))
        link.throwing = .confirmationPending
        let c = await port.send(.move(dx: 5, dy: 0))
        XCTAssertEqual(c, .rejected(.confirmationPending))
        link.throwing = .shiftNotAllowed("A")
        let d = await port.send(.text("A"))
        XCTAssertEqual(d, .rejected(.shiftNotAllowed("A")))
    }

    func testTheStatusFollowsTheSessionPhase() {
        let (port, link) = make()
        let cases: [(SessionPhase?, Bool, PortStatus)] = [(.armed, false, .ready), (.armed, true, .confirmationPending), (.hold, false, .hold), (.stopped, false, .stopped),
                                                          (.awaitingChallenge, false, .notReady), (.arming, false, .notReady), (.disconnected, false, .notReady), (nil, false, .notReady)]
        for (phase, pending, expected) in cases {
            link.sessionPhase = phase; link.isConfirmationPending = pending
            port.handle(.state(.ready))
            XCTAssertEqual(port.status, expected, "\(String(describing: phase)) \(pending)")
        }
        link.sessionPhase = nil; link.linkState = .stopped
        port.handle(.state(.stopped))
        XCTAssertEqual(port.status, .stopped)
    }

    func testTheBoardProfileComesFromTheInfoCharacteristic() {
        let (port, link) = make()
        XCTAssertNil(port.boardProfile)
        link.boardInfo = boardInfo(profile: 4)
        port.handle(.info(link.boardInfo!))
        XCTAssertEqual(port.boardProfile, .bleKeyboardOnly)
        link.boardInfo = boardInfo(profile: 99)
        port.handle(.info(link.boardInfo!))
        XCTAssertNil(port.boardProfile, "a profile this client does not know is treated as no usable output")
    }

    func testSettleReturnsWhenTheQueueEmptyEventAlreadyCame() async {
        let (port, _) = make()
        _ = await port.send(.move(dx: 5, dy: 0))
        port.handle(.session(.queueEmpty))
        let r = await port.settle(maxMs: 1_000)
        XCTAssertEqual(r, .idle)
    }

    func testSettleWaitsForTheQueueEmptyEvent() async {
        let (port, _) = make(clock: SystemControllerClock())
        _ = await port.send(.move(dx: 5, dy: 0))
        Task { try? await Task.sleep(nanoseconds: 60_000_000); port.handle(.session(.queueEmpty)) }
        let r = await port.settle(maxMs: 5_000)
        XCTAssertEqual(r, .idle)
    }

    func testTheBoardsTimeoutErrorEndsTheWait() async {
        let (port, _) = make(clock: SystemControllerClock())
        _ = await port.send(.move(dx: 5, dy: 0))
        Task { try? await Task.sleep(nanoseconds: 60_000_000); port.handle(.session(.boardError(.timeout))) }
        let r = await port.settle(maxMs: 5_000)
        XCTAssertEqual(r, .boardTimeout)
        port.handle(.session(.boardError(.timeout)))
        let again = await port.settle(maxMs: 5_000)
        XCTAssertEqual(again, .boardTimeout, "an error that came before the wait is still reported")
    }

    func testSettleTimesOutWithoutAnEvent() async {
        let (port, _) = make(clock: SystemControllerClock())
        let r = await port.settle(maxMs: 120)
        XCTAssertEqual(r, .timedOut)
    }

    func testSettleReturnsAtOnceWhenTheSessionIsNotReady() async {
        let (port, link) = make()
        link.sessionPhase = .stopped
        port.handle(.state(.stopped))
        let r = await port.settle(maxMs: 1_000)
        XCTAssertEqual(r, .interrupted(.stopped))
    }

    func testAMotionCommandForgetsAQueueEmptyFromBefore() async {
        let (port, _) = make(clock: SystemControllerClock())
        port.handle(.session(.queueEmpty))      // an old one
        _ = await port.send(.move(dx: 5, dy: 0))
        let r = await port.settle(maxMs: 100)
        XCTAssertEqual(r, .timedOut, "the old event does not stand for this command")
    }

    func testReleaseAllRunsOnTheLinksQueue() {
        let link = FakeLink()
        var ranOnQueue = 0
        let port = BridgeLinkPort(link: link, clock: SimClock(), onQueue: { work in ranOnQueue += 1; work() })
        port.releaseAllNow()
        XCTAssertEqual(ranOnQueue, 1)
        XCTAssertEqual(link.submitted, [.releaseAll])
    }

    func testTheRealBridgeLinkConformsToTheSeam() {
        // compile-time: BridgeLink is a BridgeSubmitting
        let _: BridgeSubmitting.Type = BridgeLink.self
    }
}
