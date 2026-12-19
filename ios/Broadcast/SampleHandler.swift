import CoreMedia
import CoreVideo
import Foundation
import GuideCore
import ReplayKit
import VideoToolbox

/// The Broadcast Upload Extension (docs/NATIVE-APPS-SPEC.md 8.3, phase I3). It does almost nothing, because it is reported
/// to be killed above about 50 MB (device): no model, no speech, no OCR, no image history, one frame at a time.
///
/// Memory rules (the numbers live in `ExtensionBudget` and `ScalePlan` in GuideCore, and are tested there):
///  - audio buffers are dropped at once; only video buffers are looked at
///  - at most one look per second; a buffer that arrives sooner costs one clock read
///  - the screen is compared as a 32 x 32 luma hash taken straight from the pixel buffer (1,024 reads), never copied
///  - only when the hash changed is the frame scaled (long edge at most 1,024 px) and encoded (JPEG 0.6), inside an autoreleasepool
///  - at most 3 frames stay on disk; `broadcastFinished` and the app's stop request delete them all
///  - a 2 s timer rewrites the small state file (about 80 bytes) so the app knows the extension is alive; it holds no picture
/// Not compiled locally; verified only by the macOS workflow. (device): measure the real ceiling and the real frame cost.
class SampleHandler: RPBroadcastSampleHandler {
    private var sampler: BroadcastSampler?
    private var stopObserver: DarwinObserver?
    /// Says "still running" every two seconds (`BroadcastSampler.heartbeat`). ReplayKit may deliver no buffer while the screen
    /// does not change, and iOS can kill this extension without calling `broadcastFinished`; the app sends a picture only while
    /// this keeps `state.json` fresh, and deletes what a dead broadcast left behind. (device): check a session survives a screen
    /// that stays still for a minute.
    private var heartbeat: DispatchSourceTimer?

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        guard let root = SharedIdentity.container else {
            finishBroadcastWithError(Self.error("Updraft cannot reach its shared storage. Reinstall the app."))
            return
        }
        let clock = SystemSessionClock()
        let store = FrameStore(fileSystem: FileManagerFileSystem(), root: root.path, clock: clock)
        let sampler = BroadcastSampler(store: store, notifier: DarwinNotifier(), group: SharedIdentity.appGroup, clock: clock)
        do { try sampler.start() } catch {
            finishBroadcastWithError(Self.error("Updraft could not prepare its storage."))
            return
        }
        self.sampler = sampler
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + .seconds(2), repeating: .seconds(2))
        timer.setEventHandler { [weak sampler] in sampler?.heartbeat() }
        timer.resume()
        heartbeat = timer
        // the app asks for the end of the broadcast this way: there is no API to stop another process's broadcast
        stopObserver = DarwinObserver(name: DarwinNotice.stop(group: SharedIdentity.appGroup)) { [weak self] in
            self?.finishBroadcastWithError(Self.error("Updraft stopped the broadcast."))
        }
    }

    override func broadcastFinished() {
        heartbeat?.cancel(); heartbeat = nil
        sampler?.finish()
        sampler = nil
        stopObserver = nil
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video, let sampler, let pixels = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let width = CVPixelBufferGetWidth(pixels), height = CVPixelBufferGetHeight(pixels)
        autoreleasepool {
            // ReplayKit always delivers the device's portrait shape and says how to turn it (landscape apps: 6 or 8).
            // The turning is decided in GuideCore (`OrientationPlan`); the buffer is turned while it is scaled, never copied.
            let orientation = FrameOrientation(exifValue: Self.orientationValue(of: sampleBuffer))
            _ = sampler.handle(width: width, height: height, orientation: orientation,
                               hash: { Self.hash(of: pixels) },
                               encode: { plan in Self.jpeg(of: pixels, plan: plan) })
        }
    }

    // MARK: pixels

    private static func hash(of pixels: CVPixelBuffer) -> LumaHash? {
        CVPixelBufferLockBaseAddress(pixels, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pixels, .readOnly) }
        switch CVPixelBufferGetPixelFormatType(pixels) {
        case kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange:
            guard let base = CVPixelBufferGetBaseAddressOfPlane(pixels, 0) else { return nil }
            return LumaHash.fromLumaPlane(base.assumingMemoryBound(to: UInt8.self), width: CVPixelBufferGetWidthOfPlane(pixels, 0),
                                          height: CVPixelBufferGetHeightOfPlane(pixels, 0), bytesPerRow: CVPixelBufferGetBytesPerRowOfPlane(pixels, 0))
        case kCVPixelFormatType_32BGRA:
            guard let base = CVPixelBufferGetBaseAddress(pixels) else { return nil }
            return LumaHash.fromBGRA(base.assumingMemoryBound(to: UInt8.self), width: CVPixelBufferGetWidth(pixels),
                                     height: CVPixelBufferGetHeight(pixels), bytesPerRow: CVPixelBufferGetBytesPerRow(pixels))
        default:
            return nil
        }
    }

    /// The CGImagePropertyOrientation number ReplayKit attaches to each video sample (`RPVideoSampleOrientationKey`), or nil.
    private static func orientationValue(of sampleBuffer: CMSampleBuffer) -> Int? {
        (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.intValue
    }

    private static func jpeg(of pixels: CVPixelBuffer, plan: OrientationPlan.Plan) -> [UInt8]? {
        var image: CGImage?
        guard VTCreateCGImageFromCVPixelBuffer(pixels, options: nil, imageOut: &image) == noErr, let image else { return nil }
        return JPEGEncoder.encode(image, plan: plan, quality: ExtensionBudget.jpegQuality)
    }

    private static func error(_ text: String) -> NSError {
        NSError(domain: "dev.updraft.broadcast", code: 1, userInfo: [NSLocalizedDescriptionKey: text])
    }
}
