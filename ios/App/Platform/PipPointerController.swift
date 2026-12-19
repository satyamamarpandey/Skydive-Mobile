import AVFoundation
import AVKit
import CoreMedia
import CoreVideo
import GuideCore
import SwiftUI
import UIKit

/// The optional pointer window (phase I8): the newest marked picture in a small Picture-in-Picture window, so the person can see
/// where to look without leaving the other app. Behind the setting `pipPointer`, which is off by default; the window is started
/// by a button the person taps, never automatically. Every decision is `PipPolicy`, `PipPlan` and `PipRedrawGate` in GuideCore
/// (tested on Linux); this class draws a plan into a sample buffer and hands it to AVKit.
/// Not compiled locally; verified only by the macOS workflow. (device): check the window appears over another app, stays up while
/// the guide speaks, closes at the end of the session, and that App Review accepts it (docs/NATIVE-APPS-SPEC.md 8.6).
@MainActor
final class PipPointerController: NSObject, ObservableObject, AVPictureInPictureControllerDelegate, AVPictureInPictureSampleBufferPlaybackDelegate {
    @Published private(set) var verdict: PipPolicy.Verdict = .offBySetting
    @Published private(set) var isActive = false

    let layer = AVSampleBufferDisplayLayer()
    private var pip: AVPictureInPictureController?
    private var gate = PipRedrawGate()

    static var supported: Bool { AVPictureInPictureController.isPictureInPictureSupported() }

    override init() {
        super.init()
        layer.videoGravity = .resizeAspect
        if Self.supported {
            let source = AVPictureInPictureController.ContentSource(sampleBufferDisplayLayer: layer, playbackDelegate: self)
            let c = AVPictureInPictureController(contentSource: source)
            c.delegate = self
            c.canStartPictureInPictureAutomaticallyFromInline = false
            pip = c
        }
    }

    /// Called whenever the session, its replay or the setting changes.
    func update(settings: AppSettings, snapshot: SessionSnapshot, replay: ReplayItem?) {
        if PipPolicy.mustClose(settings: settings, snapshot: snapshot) { close(); verdict = PipPolicy.verdict(settings: settings, snapshot: snapshot, hasReplay: replay != nil, supported: pip != nil); return }
        verdict = PipPolicy.verdict(settings: settings, snapshot: snapshot, hasReplay: replay != nil, supported: pip != nil)
        guard verdict == .show, let replay, let plan = PipPlan.make(replay, caption: snapshot.stepText), gate.shouldDraw(plan) else { return }
        if let buffer = Self.sampleBuffer(for: plan, frame: replay.frame) { layer.sampleBufferRenderer.enqueue(buffer) }
    }

    /// The button: start the window now. Only allowed while the policy says so.
    func start() {
        guard verdict == .show, let pip, !pip.isPictureInPictureActive else { return }
        pip.startPictureInPicture()
    }

    func close() {
        if let pip, pip.isPictureInPictureActive { pip.stopPictureInPicture() }
        layer.sampleBufferRenderer.flush()
        gate.reset()
    }

    // MARK: AVPictureInPictureControllerDelegate

    nonisolated func pictureInPictureControllerDidStartPictureInPicture(_ c: AVPictureInPictureController) { Task { @MainActor in self.isActive = true } }
    nonisolated func pictureInPictureControllerDidStopPictureInPicture(_ c: AVPictureInPictureController) { Task { @MainActor in self.isActive = false } }

    // MARK: AVPictureInPictureSampleBufferPlaybackDelegate (a live picture: never paused, nothing to skip)

    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, setPlaying playing: Bool) {}
    nonisolated func pictureInPictureControllerTimeRangeForPlayback(_ c: AVPictureInPictureController) -> CMTimeRange { CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity) }
    nonisolated func pictureInPictureControllerIsPlaybackPaused(_ c: AVPictureInPictureController) -> Bool { false }
    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}
    nonisolated func pictureInPictureController(_ c: AVPictureInPictureController, skipByInterval skipInterval: CMTime, completion completionHandler: @escaping @Sendable () -> Void) { completionHandler() }

    // MARK: drawing

    private static func sampleBuffer(for plan: PipPlan, frame: Frame) -> CMSampleBuffer? {
        guard let base = UIImage(data: Data(frame.jpeg)) else { return nil }
        let size = CGSize(width: plan.width, height: plan.height + (plan.caption.isEmpty ? 0 : 44))
        let format = UIGraphicsImageRendererFormat(); format.scale = 1; format.opaque = true
        let image = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.black.setFill(); ctx.fill(CGRect(origin: .zero, size: size))
            base.draw(in: CGRect(x: 0, y: 0, width: plan.width, height: plan.height))
            UIColor.red.setStroke(); UIColor.red.setFill()
            for m in plan.marks {
                switch m.kind {
                case .box:
                    let r = CGRect(x: m.x - m.w / 2, y: m.y - m.h / 2, width: m.w, height: m.h)
                    let p = UIBezierPath(roundedRect: r, cornerRadius: 3); p.lineWidth = 2; p.stroke()
                default:
                    UIBezierPath(ovalIn: CGRect(x: m.x - 9, y: m.y - 9, width: 18, height: 18)).fill()
                }
            }
            if !plan.caption.isEmpty {
                let style = NSMutableParagraphStyle(); style.alignment = .center
                (plan.caption as NSString).draw(in: CGRect(x: 4, y: CGFloat(plan.height) + 4, width: size.width - 8, height: 38),
                                                withAttributes: [.font: UIFont.boldSystemFont(ofSize: 12), .foregroundColor: UIColor.white, .paragraphStyle: style])
            }
        }
        guard let cg = image.cgImage else { return nil }
        var pixels: CVPixelBuffer?
        let attrs: [CFString: Any] = [kCVPixelBufferCGImageCompatibilityKey: true, kCVPixelBufferCGBitmapContextCompatibilityKey: true]
        guard CVPixelBufferCreate(kCFAllocatorDefault, cg.width, cg.height, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &pixels) == kCVReturnSuccess, let pixels else { return nil }
        CVPixelBufferLockBaseAddress(pixels, [])
        defer { CVPixelBufferUnlockBaseAddress(pixels, []) }
        guard let ctx = CGContext(data: CVPixelBufferGetBaseAddress(pixels), width: cg.width, height: cg.height, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(pixels),
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: cg.width, height: cg.height))
        var format2: CMVideoFormatDescription?
        guard CMVideoFormatDescriptionCreateForImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: pixels, formatDescriptionOut: &format2) == noErr, let format2 else { return nil }
        var timing = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()), decodeTimeStamp: .invalid)
        var buffer: CMSampleBuffer?
        guard CMSampleBufferCreateReadyWithImageBuffer(allocator: kCFAllocatorDefault, imageBuffer: pixels, formatDescription: format2, sampleTiming: &timing, sampleBufferOut: &buffer) == noErr, let buffer else { return nil }
        if let list = CMSampleBufferGetSampleAttachmentsArray(buffer, createIfNecessary: true), CFArrayGetCount(list) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(list, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return buffer
    }
}

/// Hosts the controller's display layer in the view tree (AVKit needs it on screen) as a small preview of the pointer window.
struct PipPreview: UIViewRepresentable {
    @ObservedObject var controller: PipPointerController

    func makeUIView(context: Context) -> PipLayerView {
        let v = PipLayerView()
        v.backgroundColor = .black
        v.layer.addSublayer(controller.layer)
        return v
    }
    func updateUIView(_ uiView: PipLayerView, context: Context) { controller.layer.frame = uiView.bounds }
}

final class PipLayerView: UIView {
    override func layoutSubviews() { super.layoutSubviews(); layer.sublayers?.forEach { $0.frame = bounds } }
}
