import Foundation

// Finds the AssistiveTouch pointer in a frame (docs/NATIVE-APPS-SPEC.md 9.2): "a fixed-size round cursor, by template match in a small
// window around its predicted position; publishes position and confidence. Lost tracking is a state, not an error: the planner homes
// and re-acquires." The logic here works on a plain luminance grid, so it is tested on fixture frames written as data. How the frame
// becomes a luminance grid is the app's thin part.

/// A frame as luminance, row by row, 0 (black) to 255 (white). Frame pixels, y down.
public struct LumaFrame: Equatable, Sendable {
    public let width: Int
    public let height: Int
    public let pixels: [UInt8]
    /// The broadcast frame this is (spec 9.5 compares sequence numbers).
    public var seq: Int
    public var atMs: Double

    public init(width: Int, height: Int, pixels: [UInt8], seq: Int = 0, atMs: Double = 0) {
        precondition(pixels.count == width * height, "a luma frame needs width x height pixels")
        self.width = width; self.height = height; self.pixels = pixels; self.seq = seq; self.atMs = atMs
    }

    @inline(__always) func at(_ x: Int, _ y: Int) -> Int { Int(pixels[y * width + x]) }
}

/// What the pointer looks like: a filled disc of one tone, in a ring of another, `radius` frame pixels wide.
public struct PointerTemplate: Equatable, Sendable {
    public var radius: Int
    public init(radius: Int) { self.radius = max(2, radius) }

    /// The default for a frame: AssistiveTouch's pointer is about 10 points in radius at its normal size.
    public static func defaultRadius(frameWidth: Double, screenWidthPoints: Double, pointerRadiusPoints: Double = 10) -> Int {
        max(2, Int((pointerRadiusPoints * frameWidth / max(1, screenWidthPoints)).rounded()))
    }
}

public struct PointerObservation: Equatable, Sendable {
    public var position: PixelPoint
    /// 0 (nothing like a pointer) to 1 (a clean disc).
    public var confidence: Double
    public var seq: Int
}

public enum TrackingState: Equatable, Sendable {
    /// No pointer is known. The planner homes or waits; no motion is sent (except homing).
    case lost
    /// The pointer is known at this position.
    case tracking(PixelPoint, confidence: Double)
}

/// The tracker. It holds the last position, searches a small window around the prediction in each frame and falls back to a search of
/// the whole frame while lost.
public final class PointerTracker {
    public struct Config: Equatable, Sendable {
        /// The confidence a windowed match needs to keep tracking.
        public var keepConfidence = 0.55
        /// The confidence a whole-frame match needs to start tracking (higher: a false catch is worse than a late one).
        public var acquireConfidence = 0.7
        /// The search window is this many radii on each side of the prediction.
        public var windowRadii = 4.0
        /// Frames without a match before the state becomes lost.
        public var lostAfterMisses = 3
        /// A level difference between the disc and its ring below this is not a pointer.
        public var minContrast = 28.0
        /// Motion is refused when the newest frame is older than this (spec 9.3).
        public var maxFrameAgeMs = 500.0
        public init() {}
    }

    public let template: PointerTemplate
    public var config: Config
    public private(set) var state: TrackingState = .lost
    public private(set) var misses = 0
    public private(set) var lastObservation: PointerObservation?
    /// The `atMs` of the newest frame the tracker saw.
    public private(set) var lastFrameAtMs: Double?

    public init(template: PointerTemplate, config: Config = Config()) { self.template = template; self.config = config }

    public func reset() { state = .lost; misses = 0; lastObservation = nil }

    /// Feeds one frame. `predicted` is where the move planner expects the pointer (after the counts it just sent); without it the last
    /// position is used. Returns what was found, or nil.
    @discardableResult
    public func update(_ frame: LumaFrame, predicted: PixelPoint? = nil) -> PointerObservation? {
        lastFrameAtMs = frame.atMs
        if case .tracking(let p, _) = state {
            let centre = predicted ?? p
            let r = Double(template.radius)
            let half = Int((config.windowRadii * r).rounded(.up))
            if let hit = search(frame, around: centre, half: half, stride: 1), hit.confidence >= config.keepConfidence {
                misses = 0
                let o = PointerObservation(position: hit.position, confidence: hit.confidence, seq: frame.seq)
                state = .tracking(o.position, confidence: o.confidence)
                lastObservation = o
                return o
            }
            misses += 1
            if misses < config.lostAfterMisses { return nil }
            state = .lost
            lastObservation = nil
        }
        // lost: search the whole frame, coarsely, then refine
        if let hit = searchWholeFrame(frame), hit.confidence >= config.acquireConfidence {
            misses = 0
            let o = PointerObservation(position: hit.position, confidence: hit.confidence, seq: frame.seq)
            state = .tracking(o.position, confidence: o.confidence)
            lastObservation = o
            return o
        }
        return nil
    }

    /// Whether a move may be sent now (spec 9.3): not while tracking is lost (except homing), and only with a frame newer than 500 ms.
    public func motionAllowed(nowMs: Double, homing: Bool = false) -> Bool {
        guard let at = lastFrameAtMs, nowMs - at <= config.maxFrameAgeMs else { return false }
        if homing { return true }
        if case .tracking = state { return true }
        return false
    }

    // MARK: matching

    struct Hit { var position: PixelPoint; var confidence: Double }

    private lazy var discOffsets: [(Int, Int)] = {
        let r = template.radius
        var o: [(Int, Int)] = []
        for dy in -r...r { for dx in -r...r where dx * dx + dy * dy <= r * r { o.append((dx, dy)) } }
        return o
    }()

    private lazy var ringOffsets: [(Int, Int)] = {
        let r = template.radius
        let outer = Int((Double(r) * 1.7).rounded(.up))
        var o: [(Int, Int)] = []
        for dy in -outer...outer { for dx in -outer...outer {
            let d2 = dx * dx + dy * dy
            if d2 > (r + 1) * (r + 1) && d2 <= outer * outer { o.append((dx, dy)) }
        } }
        return o
    }()

    /// The score of a disc centred on (cx, cy): the contrast between the disc and its ring, discounted by how uneven the disc is and how
    /// many ring pixels are not on the ring's side of the middle tone. A disc at the edge of the frame (the pointer parked in a corner
    /// when homing) is scored on the part that is inside, which must be at least 60% of the disc and 30% of the ring. Nil when it is not
    /// a pointer: too little of it in the frame, or too little contrast.
    func score(_ f: LumaFrame, _ cx: Int, _ cy: Int) -> Double? {
        var n = 0, sum = 0, sumSq = 0
        for (dx, dy) in discOffsets {
            let x = cx + dx, y = cy + dy
            if x < 0 || y < 0 || x >= f.width || y >= f.height { continue }
            let v = f.at(x, y); sum += v; sumSq += v * v; n += 1
        }
        if Double(n) < 0.6 * Double(discOffsets.count) { return nil }
        let mIn = Double(sum) / Double(n)
        let varIn = max(0, Double(sumSq) / Double(n) - mIn * mIn)
        var ring: [Int] = []
        ring.reserveCapacity(ringOffsets.count)
        for (dx, dy) in ringOffsets {
            let x = cx + dx, y = cy + dy
            if x < 0 || y < 0 || x >= f.width || y >= f.height { continue }
            ring.append(f.at(x, y))
        }
        if Double(ring.count) < 0.3 * Double(ringOffsets.count) { return nil }
        let mOut = Double(ring.reduce(0, +)) / Double(ring.count)
        let contrast = abs(mIn - mOut)
        if contrast < config.minContrast { return nil }
        let mid = (mIn + mOut) / 2
        let agree = ring.filter { mOut > mIn ? Double($0) >= mid : Double($0) <= mid }.count
        let ringAgreement = Double(agree) / Double(ring.count)
        let base = contrast / (contrast + 2 * varIn.squareRoot() + 4)
        return base * (0.4 + 0.6 * ringAgreement)
    }

    func search(_ f: LumaFrame, around c: PixelPoint, half: Int, stride: Int) -> Hit? {
        let cx = Int(c.x.rounded()), cy = Int(c.y.rounded())
        var best: Hit?
        var y = max(0, cy - half)
        while y <= min(f.height - 1, cy + half) {
            var x = max(0, cx - half)
            while x <= min(f.width - 1, cx + half) {
                if let s = score(f, x, y), s > (best?.confidence ?? 0) { best = Hit(position: PixelPoint(x: Double(x), y: Double(y)), confidence: s) }
                x += stride
            }
            y += stride
        }
        guard let b = best, stride > 1 else { return best }
        // refine around the coarse hit
        return search(f, around: b.position, half: stride, stride: 1) ?? b
    }

    /// The separate pointer-like shapes in the square around `c` (by default the tracking window and half as much again): every place that
    /// scores at least `keepConfidence`, strongest first, each at least two radii from the ones before it. The tracker itself follows the
    /// best match; this is for the caller that must know the match was the only one before it clicks (a page can draw a disc).
    public func candidates(_ f: LumaFrame, around c: PixelPoint, half: Int? = nil) -> [PointerObservation] {
        let r = Double(template.radius)
        let h = half ?? Int((1.5 * config.windowRadii * r).rounded(.up))
        let cx = Int(c.x.rounded()), cy = Int(c.y.rounded())
        var hits: [Hit] = []
        var y = max(0, cy - h)
        while y <= min(f.height - 1, cy + h) {
            var x = max(0, cx - h)
            while x <= min(f.width - 1, cx + h) {
                if let s = score(f, x, y), s >= config.keepConfidence { hits.append(Hit(position: PixelPoint(x: Double(x), y: Double(y)), confidence: s)) }
                x += 1
            }
            y += 1
        }
        hits.sort { $0.confidence > $1.confidence }
        var out: [PointerObservation] = []
        for hit in hits where !out.contains(where: { $0.position.distance(to: hit.position) < 2 * r }) {
            out.append(PointerObservation(position: hit.position, confidence: hit.confidence, seq: f.seq))
        }
        return out
    }

    func searchWholeFrame(_ f: LumaFrame) -> Hit? {
        let stride = max(1, template.radius / 2)
        return search(f, around: PixelPoint(x: Double(f.width / 2), y: Double(f.height / 2)), half: max(f.width, f.height), stride: stride)
    }
}
