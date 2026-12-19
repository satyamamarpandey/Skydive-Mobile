import Foundation

// Rotating broadcast frames (the I3 gap, closed in I9). ReplayKit hands the extension a pixel buffer in the device's
// portrait shape and attaches RPVideoSampleOrientationKey: a CGImagePropertyOrientation value (1 to 8, as in EXIF) that says
// how the buffer must be turned to look upright. A landscape app therefore arrives as a portrait buffer with 6 or 8 attached.
// `SampleHandler` reads the attachment and passes the number here; this file decides the output size and the transform, with
// no Apple framework, so the maths is tested on Linux. `JPEGEncoder` applies the transform with Core Graphics.

public enum FrameOrientation: Int, CaseIterable, Sendable {
    case up = 1, upMirrored, down, downMirrored, leftMirrored, right, rightMirrored, left

    /// A missing, non-numeric or out-of-range attachment means "already upright": the picture is then used as it is.
    public init(exifValue: Int?) {
        if let v = exifValue, let o = FrameOrientation(rawValue: v) { self = o } else { self = .up }
    }

    /// True for the four orientations that turn the picture a quarter turn, so width and height trade places.
    public var swapsAxes: Bool { rawValue >= 5 }

    public func orientedSize(width: Int, height: Int) -> (width: Int, height: Int) {
        swapsAxes ? (height, width) : (width, height)
    }
}

/// `x' = a x + c y + tx`, `y' = b x + d y + ty`: the layout of `CGAffineTransform`, so the app can copy the six numbers across.
public struct AffineMap: Equatable, Sendable {
    public var a, b, c, d, tx, ty: Double
    public init(a: Double = 1, b: Double = 0, c: Double = 0, d: Double = 1, tx: Double = 0, ty: Double = 0) {
        self.a = a; self.b = b; self.c = c; self.d = d; self.tx = tx; self.ty = ty
    }
    public func apply(_ x: Double, _ y: Double) -> (x: Double, y: Double) { (a * x + c * y + tx, b * x + d * y + ty) }
    /// The map that does `self` first and `next` second.
    public func then(_ next: AffineMap) -> AffineMap {
        AffineMap(a: next.a * a + next.c * b, b: next.b * a + next.d * b, c: next.a * c + next.c * d, d: next.b * c + next.d * d,
                  tx: next.a * tx + next.c * ty + next.tx, ty: next.b * tx + next.d * ty + next.ty)
    }
    static func scale(_ sx: Double, _ sy: Double) -> AffineMap { AffineMap(a: sx, d: sy) }
    /// Turns a y-down coordinate into a y-up one in a space `height` tall, and back (the same map both ways).
    static func flipY(height: Double) -> AffineMap { AffineMap(d: -1, ty: height) }
}

public enum OrientationPlan {
    public struct Plan: Equatable, Sendable {
        public var sourceWidth: Int
        public var sourceHeight: Int
        /// The size of the picture that is written: upright, and at most `maxEdge` on the long side.
        public var width: Int
        public var height: Int
        public var orientation: FrameOrientation
        /// Source pixel to output pixel, both measured from the top-left with y down.
        public var yDown: AffineMap
        /// The same map for a Core Graphics bitmap context (origin bottom-left, y up). Draw the source image in
        /// `CGRect(0, 0, sourceWidth, sourceHeight)` after `concatenate`-ing this.
        public var yUp: AffineMap
    }

    /// The upright map from a `w` x `h` source, before any scaling, measured with y down.
    static func upright(_ o: FrameOrientation, _ w: Double, _ h: Double) -> AffineMap {
        switch o {
        case .up: return AffineMap()
        case .upMirrored: return AffineMap(a: -1, tx: w)
        case .down: return AffineMap(a: -1, d: -1, tx: w, ty: h)
        case .downMirrored: return AffineMap(d: -1, ty: h)
        case .leftMirrored: return AffineMap(a: 0, b: 1, c: 1, d: 0)
        case .right: return AffineMap(a: 0, b: 1, c: -1, d: 0, tx: h)
        case .rightMirrored: return AffineMap(a: 0, b: -1, c: -1, d: 0, tx: h, ty: w)
        case .left: return AffineMap(a: 0, b: -1, c: 1, d: 0, ty: w)
        }
    }

    /// Output size and transforms for a source buffer and the orientation ReplayKit attached. Nil for a source with no size.
    public static func make(sourceWidth: Int, sourceHeight: Int, orientation: FrameOrientation, maxEdge: Int = ScalePlan.maxEdge) -> Plan? {
        guard sourceWidth > 0, sourceHeight > 0 else { return nil }
        let oriented = orientation.orientedSize(width: sourceWidth, height: sourceHeight)
        let out = ScalePlan.fit(width: oriented.width, height: oriented.height, maxEdge: maxEdge)
        guard out.width > 0, out.height > 0 else { return nil }
        let sx = Double(out.width) / Double(oriented.width), sy = Double(out.height) / Double(oriented.height)
        let down = upright(orientation, Double(sourceWidth), Double(sourceHeight)).then(.scale(sx, sy))
        let up = AffineMap.flipY(height: Double(sourceHeight)).then(down).then(.flipY(height: Double(out.height)))
        return Plan(sourceWidth: sourceWidth, sourceHeight: sourceHeight, width: out.width, height: out.height, orientation: orientation, yDown: down, yUp: up)
    }
}
