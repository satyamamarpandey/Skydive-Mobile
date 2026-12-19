import Foundation
@preconcurrency import BridgeKit

/// What the board and its link say that a run cares about, from BridgeKit's `LinkEvent` (the owner of the link forwards each one to the
/// session and to `BridgeLinkPort.handle`). Pure.
public enum BoardEvent: Equatable, Sendable {
    /// The board's stop button (H2). It latches: only the board can re-arm.
    case stopPressed
    /// The link or the session ended or is being rebuilt: the run cannot go on.
    case linkLost
    /// The single press of the board's button that answers `expect_confirm`.
    case confirmed(requestId: UInt32)
    case confirmTimedOut
    /// Armed again (informational).
    case armed

    public static func map(_ event: LinkEvent) -> [BoardEvent] {
        switch event {
        case .info: return []
        case .state(let s):
            switch s {
            case .ready: return [.armed]
            case .stopped: return [.stopPressed]
            default: return [.linkLost]
            }
        case .session(let n):
            switch n {
            case .stopPressed: return [.stopPressed]
            case .confirmed(let id): return [.confirmed(requestId: id)]
            case .confirmTimedOut: return [.confirmTimedOut]
            case .phase(let p):
                switch p {
                case .stopped: return [.stopPressed]
                case .disconnected, .awaitingChallenge, .arming: return [.linkLost]
                case .armed: return [.armed]
                case .hold: return []
                }
            case .commandFinished, .queueEmpty, .boardError: return []
            }
        }
    }
}
