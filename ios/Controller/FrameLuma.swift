import CoreGraphics
import Foundation
import GateKit

/// A frame as the luminance grid the pointer tracker works on (`GateKit.LumaFrame`). The only Core Graphics in the controller's
/// perception path; the matching itself is `GateKit.PointerTracker`. Not compiled locally; verified only by the macOS workflow.
enum FrameLuma {
    static func luma(from image: CGImage, seq: Int, atMs: Double) -> LumaFrame? {
        let w = image.width, h = image.height
        guard w > 0, h > 0 else { return nil }
        var pixels = [UInt8](repeating: 0, count: w * h)
        let drawn: Bool = pixels.withUnsafeMutableBytes { raw in
            guard let ctx = CGContext(data: raw.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        return drawn ? LumaFrame(width: w, height: h, pixels: pixels, seq: seq, atMs: atMs) : nil
    }
}
