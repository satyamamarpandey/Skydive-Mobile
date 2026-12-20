import Foundation
import GateKit

/// How the planner reads the pointer from a frame. `TrackerSensor` is GateKit's `PointerTracker`; the seam exists so a test can also
/// drive the planner with a sensor that has other failure modes than the tracker's.
protocol PointerSensor: AnyObject {
    /// Feeds one frame. Returns the pointer in it, or nil when it was not found in this frame.
    func read(_ frame: ScreenFrame, predicted: PixelPoint?) -> PointerObservation?
    /// True while a position is known (a frame without a match does not end that at once: the tracker waits for 3 misses).
    var isTracking: Bool { get }
    /// Spec 9.3: "No motion is sent unless a frame newer than 500 ms exists, and none while the pointer tracker is lost (except homing)."
    func motionAllowed(nowMs: Double, homing: Bool) -> Bool
    func reset()
    /// How many separate pointer-like shapes are near `p` in this frame. More than one means the frame cannot say where a click would land.
    func lookalikes(_ frame: ScreenFrame, near p: PixelPoint) -> Int
}

extension PointerSensor {
    func lookalikes(_ frame: ScreenFrame, near p: PixelPoint) -> Int { 1 }
}

final class TrackerSensor: PointerSensor {
    let tracker: PointerTracker
    init(tracker: PointerTracker) { self.tracker = tracker }
    convenience init(radius: Int) { self.init(tracker: PointerTracker(template: PointerTemplate(radius: radius))) }

    func read(_ frame: ScreenFrame, predicted: PixelPoint?) -> PointerObservation? { tracker.update(frame.luma, predicted: predicted) }
    var isTracking: Bool { if case .tracking = tracker.state { return true } else { return false } }
    func motionAllowed(nowMs: Double, homing: Bool) -> Bool { tracker.motionAllowed(nowMs: nowMs, homing: homing) }
    func reset() { tracker.reset() }
    func lookalikes(_ frame: ScreenFrame, near p: PixelPoint) -> Int { tracker.candidates(frame.luma, around: p).count }
}

/// The share of pixels that differ between two frames, for "verified by frame change" (9.3). The pointer is a few hundred pixels of a
/// million, far under the threshold the callers use.
enum FrameDiff {
    static func changedFraction(_ a: LumaFrame, _ b: LumaFrame, threshold: Int = 24) -> Double {
        guard a.width == b.width, a.height == b.height, !a.pixels.isEmpty else { return 1 }
        var n = 0
        for i in 0..<a.pixels.count where abs(Int(a.pixels[i]) - Int(b.pixels[i])) > threshold { n += 1 }
        return Double(n) / Double(a.pixels.count)
    }

    /// The screen changed: more than `minFraction` of the pixels, or different text.
    static func changed(_ a: ScreenFrame, _ b: ScreenFrame, minFraction: Double = 0.02) -> Bool {
        if a.table.texts != b.table.texts { return true }
        return changedFraction(a.luma, b.luma) >= minFraction
    }
}

extension OcrTable {
    /// The text in a box: every row whose centre is inside it, in table (reading) order, joined by one space. The click sequence hashes this
    /// before and after the move (9.5: "the OCR text in the box must hash the same").
    func textInBox(_ box: PixelRect) -> String {
        rows.filter { box.contains($0.rect.center) }.map(\.name).joined(separator: " ")
    }
}
