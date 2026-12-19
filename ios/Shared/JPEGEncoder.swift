import CoreGraphics
import Foundation
import ImageIO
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
}
