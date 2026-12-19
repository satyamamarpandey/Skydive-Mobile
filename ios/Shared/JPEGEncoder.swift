import CoreGraphics
import Foundation
import ImageIO
import GuideCore
import UniformTypeIdentifiers

/// Scales a `CGImage` and encodes it as JPEG. Used by the app (a picked screenshot) and by the broadcast extension (each frame).
/// It allocates one bitmap of the target size and one JPEG, and nothing else, because the extension's memory is small.
/// Not compiled locally; verified only by the macOS workflow.
enum JPEGEncoder {
    static func encode(_ image: CGImage, width: Int, height: Int, quality: Double) -> [UInt8]? {
        guard width > 0, height > 0 else { return nil }
        let bitmap: CGImageAlphaInfo = .noneSkipFirst
        guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: bitmap.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        ctx.interpolationQuality = .medium
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let scaled = ctx.makeImage() else { return nil }
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, scaled, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return [UInt8](data as Data)
    }

    /// Turns, scales and encodes in one pass: the output bitmap is `plan.width` x `plan.height` and the source image is drawn
    /// through `plan.yUp` (computed in GuideCore, tested on Linux), so a landscape frame is never held in a second bitmap.
    static func encode(_ image: CGImage, plan: OrientationPlan.Plan, quality: Double) -> [UInt8]? {
        guard plan.width > 0, plan.height > 0, image.width == plan.sourceWidth, image.height == plan.sourceHeight else { return nil }
        let bitmap: CGImageAlphaInfo = .noneSkipFirst
        guard let ctx = CGContext(data: nil, width: plan.width, height: plan.height, bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: bitmap.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        ctx.interpolationQuality = .medium
        let m = plan.yUp
        ctx.concatenate(CGAffineTransform(a: m.a, b: m.b, c: m.c, d: m.d, tx: m.tx, ty: m.ty))
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: plan.sourceWidth, height: plan.sourceHeight))
        guard let upright = ctx.makeImage() else { return nil }
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, upright, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { return nil }
        return [UInt8](data as Data)
    }
}
