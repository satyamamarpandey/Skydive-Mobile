import Foundation
import GuideCore

/// A stable 64-bit hash (FNV-1a) of the folded text of a target, for the visual re-check before a click (spec 9.5). Not a security
/// primitive: it says "the text under the pointer is still the text the gate judged".
public enum TextHash {
    public static func of(_ text: String) -> UInt64 {
        var h: UInt64 = 0xcbf29ce484222325
        for b in MatchText.fold(text).utf8 { h ^= UInt64(b); h = h &* 0x100000001b3 }
        return h
    }
}

/// What the gate saw at the moment it said yes: the text hash, the box and the frame (spec 9.5).
public struct ClickToken: Equatable, Sendable {
    public var textHash: UInt64
    public var box: PixelRect
    public var frameSeq: Int
    public var issuedAtMs: Double
    public init(textHash: UInt64, box: PixelRect, frameSeq: Int, issuedAtMs: Double) { self.textHash = textHash; self.box = box; self.frameSeq = frameSeq; self.issuedAtMs = issuedAtMs }
}

/// What the first frame after the last move shows.
public struct RecheckFrame: Equatable, Sendable {
    public var seq: Int
    public var pointer: PixelPoint?
    /// The text of the OCR boxes inside the token's box in this frame.
    public var textInBox: String
    /// The blocked-screen rule matched this frame.
    public var blockedMarker: Bool
    public init(seq: Int, pointer: PixelPoint?, textInBox: String, blockedMarker: Bool) { self.seq = seq; self.pointer = pointer; self.textInBox = textInBox; self.blockedMarker = blockedMarker }
}

public enum RecheckResult: Equatable, Sendable {
    case click
    case abort(String)
}

/// The click sequence of spec 9.5 (TOCTOU on a pixel surface): the click is sent only on a frame newer than the last move, with the
/// pointer inside the box, the same text in the box, no blocked-screen marker, and a token younger than 1,500 ms. Any mismatch: no click.
public enum VisualRecheck {
    public static let maxTokenAgeMs: Double = 1_500

    public static func verify(token: ClickToken, lastMoveFrameSeq: Int, frame: RecheckFrame, nowMs: Double) -> RecheckResult {
        if nowMs - token.issuedAtMs >= maxTokenAgeMs { return .abort("the token is too old") }
        if frame.seq <= lastMoveFrameSeq { return .abort("no frame since the last move") }
        if frame.blockedMarker { return .abort("a blocked screen is showing") }
        guard let p = frame.pointer else { return .abort("the pointer is not in the frame") }
        if !token.box.contains(p) { return .abort("the pointer is not inside the target") }
        if TextHash.of(frame.textInBox) != token.textHash { return .abort("the text under the pointer changed") }
        return .click
    }
}
