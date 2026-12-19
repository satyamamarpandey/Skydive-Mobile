import Foundation
import GuideCore

// Frame pixels to pointer counts (docs/NATIVE-APPS-SPEC.md 9.2: "per device and orientation, measured once by moving known counts and
// observing the pointer; stored locally"). iOS applies pointer acceleration, so the map is not a straight line: it is a table of what a
// move of N counts did, measured at several sizes, with the points in between interpolated.

/// What a calibration is valid for. A different device, orientation or frame size needs its own.
public struct CalibrationKey: Codable, Hashable, Sendable {
    public var device: String
    public var landscape: Bool
    public var frameWidth: Int
    public var frameHeight: Int
    public init(device: String, landscape: Bool, frameWidth: Int, frameHeight: Int) { self.device = device; self.landscape = landscape; self.frameWidth = frameWidth; self.frameHeight = frameHeight }
    var storageName: String { "\(device)|\(landscape ? "l" : "p")|\(frameWidth)x\(frameHeight)" }
}

/// One measurement: a move of `counts` along one axis made the pointer travel `pixels` in the frame (a signed distance).
public struct CalibrationSample: Codable, Equatable, Sendable {
    public var counts: Int
    public var pixels: Double
    public init(counts: Int, pixels: Double) { self.counts = counts; self.pixels = pixels }
}

public enum CalibrationError: Error, Equatable, Sendable {
    case tooFewSamples
    case notMonotonic
    case noMovement
    case tooNoisy(Double)
}

/// A map from counts to pixels on one axis, as a monotone table of positive steps.
public struct AxisMap: Codable, Equatable, Sendable {
    /// Counts and the pixels they moved the pointer, both ascending, magnitudes only.
    public var counts: [Int]
    public var pixels: [Double]
    /// The largest relative difference between a measurement and the table (0 for a single measurement per size).
    public var worstRelativeError: Double

    /// Pixels moved by `c` counts (signed). Below the smallest measured size the first slope is used; above the largest, the last.
    public func pixels(forCounts c: Int) -> Double {
        let m = abs(c)
        if m == 0 { return 0 }
        let v = interpolate(Double(m), xs: counts.map(Double.init), ys: pixels)
        return c < 0 ? -v : v
    }

    /// Counts needed to move `px` pixels (signed, rounded). Zero when `px` is below half of one count's travel.
    public func counts(forPixels px: Double) -> Int {
        let m = abs(px)
        let c = interpolate(m, xs: pixels, ys: counts.map(Double.init))
        let r = Int(c.rounded())
        return px < 0 ? -r : r
    }

    private func interpolate(_ x: Double, xs: [Double], ys: [Double]) -> Double {
        guard xs.count >= 2 else { return xs.isEmpty ? 0 : ys[0] * x / max(xs[0], 1e-9) }
        if x <= xs[0] { return ys[0] * x / max(xs[0], 1e-9) }
        for i in 1..<xs.count where x <= xs[i] {
            let t = (x - xs[i - 1]) / max(xs[i] - xs[i - 1], 1e-9)
            return ys[i - 1] + t * (ys[i] - ys[i - 1])
        }
        let n = xs.count
        let slope = (ys[n - 1] - ys[n - 2]) / max(xs[n - 1] - xs[n - 2], 1e-9)
        return ys[n - 1] + slope * (x - xs[n - 1])
    }
}

public struct Calibration: Codable, Equatable, Sendable {
    public var key: CalibrationKey
    public var x: AxisMap
    public var y: AxisMap
    public var measuredAtMs: Double
    /// The radius of the pointer in frame pixels, measured while calibrating (feeds `PointerTemplate`).
    public var pointerRadius: Int

    /// The largest move a single report may carry (the HID report holds a signed byte).
    public static let maxCountsPerReport = 127
    /// A calibration whose worst relative error is above this is not used (the move planner would chase noise).
    public static let maxRelativeError = 0.2

    /// Builds a calibration from measurements on each axis. Several samples per size are averaged. Needs at least three sizes per axis,
    /// every size must move the pointer, and the travel must grow with the counts.
    public static func fit(key: CalibrationKey, x: [CalibrationSample], y: [CalibrationSample], pointerRadius: Int, measuredAtMs: Double) throws -> Calibration {
        Calibration(key: key, x: try axis(x), y: try axis(y), measuredAtMs: measuredAtMs, pointerRadius: pointerRadius)
    }

    static func axis(_ samples: [CalibrationSample]) throws -> AxisMap {
        let by = Dictionary(grouping: samples.filter { $0.counts != 0 }, by: { abs($0.counts) })
        if by.count < 3 { throw CalibrationError.tooFewSamples }
        var counts: [Int] = [], pixels: [Double] = [], worst = 0.0
        for c in by.keys.sorted() {
            // a negative count moves the other way: use the travel in the direction of the count
            let travel = by[c]!.map { $0.counts < 0 ? -$0.pixels : $0.pixels }
            let mean = travel.reduce(0, +) / Double(travel.count)
            if mean <= 0 { throw CalibrationError.noMovement }
            for t in travel { worst = max(worst, abs(t - mean) / mean) }
            counts.append(c); pixels.append(mean)
        }
        for i in 1..<pixels.count where pixels[i] <= pixels[i - 1] { throw CalibrationError.notMonotonic }
        if worst > maxRelativeError { throw CalibrationError.tooNoisy(worst) }
        return AxisMap(counts: counts, pixels: pixels, worstRelativeError: worst)
    }

    /// Counts for a move of (`dx`, `dy`) frame pixels.
    public func counts(forDelta dx: Double, _ dy: Double) -> (dx: Int, dy: Int) { (x.counts(forPixels: dx), y.counts(forPixels: dy)) }

    /// Frame pixels moved by (`dx`, `dy`) counts.
    public func pixels(forCounts dx: Int, _ dy: Int) -> (dx: Double, dy: Double) { (x.pixels(forCounts: dx), y.pixels(forCounts: dy)) }

    /// The reports that make one move: each at most `maxCountsPerReport` per axis, as many as needed, the same on both axes at once.
    public static func split(dx: Int, dy: Int) -> [(dx: Int, dy: Int)] {
        let steps = max(1, Int((Double(max(abs(dx), abs(dy))) / Double(maxCountsPerReport)).rounded(.up)))
        if dx == 0 && dy == 0 { return [] }
        var out: [(Int, Int)] = []
        var rx = dx, ry = dy
        for i in 0..<steps {
            let left = steps - i
            let sx = rx / left, sy = ry / left
            out.append((sx, sy)); rx -= sx; ry -= sy
        }
        return out
    }
}

/// Where calibrations are kept: on this iPhone only, in the app's own store, one per device and orientation.
public final class CalibrationStore: @unchecked Sendable {
    public static let storageKey = "updraft.calibration.v1"
    private let store: KeyValueStore
    private let lock = NSLock()

    public init(store: KeyValueStore) { self.store = store }

    private func load() -> [String: Calibration] {
        guard let d = store.data(forKey: Self.storageKey), let m = try? JSONDecoder().decode([String: Calibration].self, from: d) else { return [:] }
        return m
    }

    public func calibration(for key: CalibrationKey) -> Calibration? {
        lock.lock(); defer { lock.unlock() }
        guard let c = load()[key.storageName], c.key == key, c.x.worstRelativeError <= Calibration.maxRelativeError, c.y.worstRelativeError <= Calibration.maxRelativeError else { return nil }
        return c
    }

    public func save(_ c: Calibration) {
        lock.lock(); defer { lock.unlock() }
        var all = load()
        all[c.key.storageName] = c
        store.set(try? JSONEncoder().encode(all), forKey: Self.storageKey)
    }

    public func forget(_ key: CalibrationKey) {
        lock.lock(); defer { lock.unlock() }
        var all = load()
        all[key.storageName] = nil
        store.set(all.isEmpty ? nil : try? JSONEncoder().encode(all), forKey: Self.storageKey)
    }
}
