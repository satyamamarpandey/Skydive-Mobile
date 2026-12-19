import CoreGraphics
import Foundation
import GuideCore
import ImageIO
import UIKit

/// Turns a picked or pasted picture into the JPEG `Frame` the explain screen sends: orientation applied, long edge at most
/// `ExplainLimits.maxEdge`, nothing written to disk. Not compiled locally; verified only by the macOS workflow.
enum ImageLoading {
    static func frame(from data: Data) -> Frame? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                        kCGImageSourceCreateThumbnailWithTransform: true,
                                        kCGImageSourceThumbnailMaxPixelSize: ExplainLimits.maxEdge]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        guard let jpeg = JPEGEncoder.encode(image, width: image.width, height: image.height, quality: ExplainLimits.jpegQuality) else { return nil }
        return Frame(jpeg: jpeg, width: image.width, height: image.height)
    }

    static func frameFromPasteboard() -> Frame? {
        guard let image = UIPasteboard.general.image, let data = image.jpegData(compressionQuality: 0.9) else { return nil }
        return frame(from: data)
    }
}
