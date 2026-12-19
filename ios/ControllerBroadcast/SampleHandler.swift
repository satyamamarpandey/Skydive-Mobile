import CoreMedia
import CoreVideo
import Foundation
import GuideCore
import ReplayKit
import VideoToolbox

/// The Broadcast Upload Extension of the controller (docs/NATIVE-APPS-SPEC.md 9.2: "unchanged except for pacing"): the guide's extension, with
/// up to 5 frames a second, 720 px on the long side, and a hash policy that also sends a frame when only the pointer moved (the tracker
/// needs those). Still no model, no speech, no OCR: they are in the app. Not compiled locally; verified only by the macOS workflow.
/// (device): memory and frame latency at this rate, and how often iOS ends the broadcast (9.7 item 4).
class SampleHandler: RPBroadcastSampleHandler {
    static let intervalMs = 200.0
    static let maxEdge = 720
    private var sampler: BroadcastSampler?
    private var stopObserver: DarwinObserver?
    private var heartbeat: DispatchSourceTimer?

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        guard let root = SharedIdentity.container else {
            finishBroadcastWithError(Self.error("Updraft cannot reach its shared storage. Reinstall the app."))
            return
        }
        let clock = SystemSessionClock()
        let store = FrameStore(fileSystem: FileManagerFileSystem(), root: root.path, clock: clock)
        // small enough for a pointer: one cell in a thousand moved by 6 or more, or a mean move of 0.1
        let policy = LumaHash.ChangePolicy(cellTolerance: 6, minChangedFraction: 0.001, minMeanDifference: 0.1)
        let sampler = BroadcastSampler(store: store, notifier: DarwinNotifier(), group: SharedIdentity.appGroup, clock: clock,
                                       sampler: FrameSampler(minIntervalMs: Self.intervalMs, policy: policy), maxEdge: Self.maxEdge)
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
            let orientation = FrameOrientation(exifValue: Self.orientationValue(of: sampleBuffer))
            _ = sampler.handle(width: width, height: height, orientation: orientation,
                               hash: { Self.hash(of: pixels) },
                               encode: { plan in Self.jpeg(of: pixels, plan: plan) })
        }
    }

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
            return LumaHash.fromBGRA(base.assumingMemoryBound(to: UInt8.self), width: CVPixelBufferGetWidth(pixels), height: CVPixelBufferGetHeight(pixels), bytesPerRow: CVPixelBufferGetBytesPerRow(pixels))
        default: return nil
        }
    }

    private static func orientationValue(of sampleBuffer: CMSampleBuffer) -> Int? {
        (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.intValue
    }

    private static func jpeg(of pixels: CVPixelBuffer, plan: OrientationPlan.Plan) -> [UInt8]? {
        var image: CGImage?
        guard VTCreateCGImageFromCVPixelBuffer(pixels, options: nil, imageOut: &image) == noErr, let image else { return nil }
        return JPEGEncoder.encode(image, plan: plan, quality: ExtensionBudget.jpegQuality)
    }

    private static func error(_ text: String) -> NSError { NSError(domain: "dev.updraft.controller.broadcast", code: 1, userInfo: [NSLocalizedDescriptionKey: text]) }
}
