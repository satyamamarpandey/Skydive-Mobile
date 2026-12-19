import Foundation
import ReplayKit

/// The Broadcast Upload Extension. It does almost nothing: it is reported to be killed above about 50 MB (device), so it
/// holds no model, no speech, no OCR and no image history. Phase I3 adds frame hashing, scaling and the App Group store.
/// Until then it drops every buffer. Audio buffers are always dropped.
class SampleHandler: RPBroadcastSampleHandler {
    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {}

    override func broadcastFinished() {
        // I3: delete frames/ in the App Group container here.
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video else { return }
        // I3: at most one frame per second, skip when the 32x32 luma hash is unchanged, scale to 1024 px, write JPEG 0.6.
    }
}
