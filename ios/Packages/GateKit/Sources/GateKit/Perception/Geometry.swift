import Foundation

/// A point in frame pixels (y down). Coordinates everywhere in the controller are frame pixels (spec 9.2).
public struct PixelPoint: Equatable, Sendable {
    public var x: Double
    public var y: Double
    public init(x: Double, y: Double) { self.x = x; self.y = y }
    public func distance(to o: PixelPoint) -> Double { ((x - o.x) * (x - o.x) + (y - o.y) * (y - o.y)).squareRoot() }
}

/// A rectangle in frame pixels: top-left corner and size.
public struct PixelRect: Equatable, Sendable {
    public var x: Double
    public var y: Double
    public var w: Double
    public var h: Double
    public init(x: Double, y: Double, w: Double, h: Double) { self.x = x; self.y = y; self.w = w; self.h = h }

    public var maxX: Double { x + w }
    public var maxY: Double { y + h }
    public var midX: Double { x + w / 2 }
    public var midY: Double { y + h / 2 }
    public var center: PixelPoint { PixelPoint(x: midX, y: midY) }
    public var isEmpty: Bool { w <= 0 || h <= 0 }

    public func contains(_ p: PixelPoint) -> Bool { p.x >= x && p.x <= maxX && p.y >= y && p.y <= maxY }

    public func union(_ o: PixelRect) -> PixelRect {
        let nx = min(x, o.x), ny = min(y, o.y)
        return PixelRect(x: nx, y: ny, w: max(maxX, o.maxX) - nx, h: max(maxY, o.maxY) - ny)
    }

    /// The overlap length of the vertical extents.
    public func verticalOverlap(_ o: PixelRect) -> Double { max(0, min(maxY, o.maxY) - max(y, o.y)) }

    /// The gap between the two rectangles (0 when they touch or overlap), along each axis.
    public func gap(to o: PixelRect) -> (dx: Double, dy: Double) {
        (max(0, max(x - o.maxX, o.x - maxX)), max(0, max(y - o.maxY, o.y - maxY)))
    }

    /// The shortest distance between the two rectangles (0 when they touch or overlap).
    public func distance(to o: PixelRect) -> Double { let g = gap(to: o); return (g.dx * g.dx + g.dy * g.dy).squareRoot() }
}
