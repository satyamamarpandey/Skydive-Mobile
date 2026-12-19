import Foundation

// The frame hash of the broadcast extension (docs/NATIVE-APPS-SPEC.md 8.3): a 32 x 32 grid of luma values, compared with
// the previous one so an unchanged screen is never scaled, encoded or written. Pure Swift on plain bytes, so the same
// code runs on Linux in the tests and in the extension on the device.

public struct LumaHash: Equatable, Sendable {
    public static let side = 32
    public static let count = side * side
    /// 1,024 luma values (0 to 255), row by row.
    public let cells: [UInt8]

    public init?(cells: [UInt8]) {
        guard cells.count == Self.count else { return nil }
        self.cells = cells
    }

    /// How much two hashes must differ to count as a changed screen.
    public struct ChangePolicy: Equatable, Sendable {
        /// A cell counts as changed when its luma moved by more than this.
        public var cellTolerance: Int
        /// The screen changed when at least this fraction of the cells changed ...
        public var minChangedFraction: Double
        /// ... or when the average difference is at least this (a slow fade over the whole screen).
        public var minMeanDifference: Double
        public init(cellTolerance: Int = 16, minChangedFraction: Double = 0.015, minMeanDifference: Double = 3) {
            self.cellTolerance = cellTolerance; self.minChangedFraction = minChangedFraction; self.minMeanDifference = minMeanDifference
        }
        public static let `default` = ChangePolicy()
    }

    /// Samples the centre of each of the 32 x 32 cells with `luma(x, y)`. Costs 1,024 calls, never reads the whole picture.
    public static func make(width: Int, height: Int, luma: (Int, Int) -> UInt8) -> LumaHash? {
        guard width >= side, height >= side else { return nil }
        var out = [UInt8](); out.reserveCapacity(count)
        for cy in 0..<side {
            let y = Swift.min(height - 1, (cy * 2 + 1) * height / (side * 2))
            for cx in 0..<side {
                let x = Swift.min(width - 1, (cx * 2 + 1) * width / (side * 2))
                out.append(luma(x, y))
            }
        }
        return LumaHash(cells: out)
    }

    /// From an 8-bit luma plane (the first plane of a bi-planar YUV buffer). `bytesPerRow` may be larger than `width`.
    public static func fromLumaPlane(_ base: UnsafePointer<UInt8>, width: Int, height: Int, bytesPerRow: Int) -> LumaHash? {
        guard bytesPerRow >= width else { return nil }
        return make(width: width, height: height) { x, y in base[y * bytesPerRow + x] }
    }

    /// From 32-bit BGRA pixels (blue first in memory). Luma is the integer form of 0.299 R + 0.587 G + 0.114 B.
    public static func fromBGRA(_ base: UnsafePointer<UInt8>, width: Int, height: Int, bytesPerRow: Int) -> LumaHash? {
        guard bytesPerRow >= width * 4 else { return nil }
        return make(width: width, height: height) { x, y in
            let offset: Int = y * bytesPerRow + x * 4
            let b = Int(base[offset]), g = Int(base[offset + 1]), r = Int(base[offset + 2])
            let weighted: Int = 29 * b + 150 * g + 77 * r
            return UInt8(truncatingIfNeeded: weighted >> 8)
        }
    }

    public func meanDifference(from other: LumaHash) -> Double {
        var sum = 0
        for i in 0..<Self.count { sum += abs(Int(cells[i]) - Int(other.cells[i])) }
        return Double(sum) / Double(Self.count)
    }

    public func changedFraction(from other: LumaHash, tolerance: Int) -> Double {
        var n = 0
        for i in 0..<Self.count where abs(Int(cells[i]) - Int(other.cells[i])) > tolerance { n += 1 }
        return Double(n) / Double(Self.count)
    }

    /// True when there is no previous hash, or this one differs from it by more than the policy allows.
    public func differs(from previous: LumaHash?, policy: ChangePolicy = .default) -> Bool {
        guard let previous else { return true }
        return changedFraction(from: previous, tolerance: policy.cellTolerance) >= policy.minChangedFraction
            || meanDifference(from: previous) >= policy.minMeanDifference
    }
}

/// The size a picture is scaled to before it is encoded.
public enum ScalePlan {
    /// The longest side of a frame the extension writes (spec 8.3: "scale to <= 1024 px"; read as the long side).
    public static let maxEdge = 1_024

    /// Keeps the aspect ratio, never enlarges, never returns a zero side.
    public static func fit(width: Int, height: Int, maxEdge: Int = ScalePlan.maxEdge) -> (width: Int, height: Int) {
        guard width > 0, height > 0, maxEdge > 0 else { return (0, 0) }
        let long = Swift.max(width, height)
        if long <= maxEdge { return (width, height) }
        let f = Double(maxEdge) / Double(long)
        return (Swift.max(1, Int((Double(width) * f).rounded())), Swift.max(1, Int((Double(height) * f).rounded())))
    }
}

/// The numbers the extension is built around. The extension is reported to be killed above about 50 MB (device): it holds
/// one frame at a time, no model, no OCR, no history. `peakBytesEstimate` is what one frame costs while it is scaled.
public enum ExtensionBudget {
    public static let sampleIntervalMs = 1_000.0
    public static let framesKept = 3
    public static let jpegQuality = 0.6
    public static let maxJPEGBytes = 1_000_000
    /// A scaled 1,024-edge BGRA bitmap (the larger of the two phone shapes) plus the JPEG being built, in bytes.
    public static var peakBytesEstimate: Int { ScalePlan.maxEdge * 473 * 4 + maxJPEGBytes }
    /// What the design assumes the system allows the extension (to be measured on a device).
    public static let assumedCeilingBytes = 50 * 1_024 * 1_024
}

/// Decides, per video buffer, whether the extension does any work. The cheap rate check comes first; the hash is only
/// computed after it passes; the picture is only encoded when the hash changed.
public struct FrameSampler: Sendable {
    public enum Decision: Equatable, Sendable { case tooSoon, unchanged, send }

    public var minIntervalMs: Double
    public var policy: LumaHash.ChangePolicy
    private var lastLookMs: Double?
    private var lastSent: LumaHash?

    public init(minIntervalMs: Double = ExtensionBudget.sampleIntervalMs, policy: LumaHash.ChangePolicy = .default) {
        self.minIntervalMs = minIntervalMs; self.policy = policy
    }

    /// True when enough time has passed since the last look. Records the look when it says yes.
    public mutating func shouldLook(at nowMs: Double) -> Bool {
        if let last = lastLookMs, nowMs - last < minIntervalMs { return false }
        lastLookMs = nowMs
        return true
    }

    /// Compares a hash with the last one that was sent.
    public mutating func consider(_ hash: LumaHash) -> Decision {
        if hash.differs(from: lastSent, policy: policy) { lastSent = hash; return .send }
        return .unchanged
    }

    /// Forgets the last hash so the next look sends (the app asked for a fresh frame).
    public mutating func reset() { lastSent = nil; lastLookMs = nil }
}
