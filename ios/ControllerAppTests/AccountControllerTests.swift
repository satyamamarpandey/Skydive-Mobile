import AccountKit
import ControllerKit
import GuideCore
import UIKit
import XCTest
@testable import UpdraftController

/// IA4 on the device: while an account screen is open the controller reads no frame (T-CAPTURE), and the build has no account unless it was configured (T-ABSENT).
/// The Actor's refusal, the confirmation guard and the voice layer's hold are tested on Linux (ControllerKit `AccountHoldTests`). Not compiled locally; verified only by the macOS workflow.
@MainActor
final class AccountControllerTests: XCTestCase {
    func info(_ k: String) -> Any? { Bundle.main.object(forInfoDictionaryKey: k) }

    func testTheDefaultControllerBuildHasNoAccount() throws {
        let keys = AccountConfig.infoKeys + ["UpdraftAccountKeychainGroup"]
        try XCTSkipIf(keys.contains { !((info($0) as? String) ?? "").isEmpty }, "this build was configured for accounts")
        for k in keys { XCTAssertEqual(info(k) as? String, "", k) }
        XCTAssertNil(AppEnvironment.shared.account)
    }

    func jpeg() -> [UInt8] {
        let img = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 8)).image { c in UIColor.white.setFill(); c.fill(CGRect(x: 0, y: 0, width: 8, height: 8)) }
        return [UInt8](img.jpegData(compressionQuality: 0.5) ?? Data())
    }

    func testWhileAnAccountScreenIsOpenAFrameIsNeitherReadNorKept() async throws {
        let fs = InMemoryFileSystem(), wall = SystemSessionClock()
        let store = FrameStore(fileSystem: fs, root: "/g", clock: wall)
        try store.prepare()
        let provider = BroadcastFrameProvider(store: store, clock: SystemControllerClock(), wall: wall, appLanguage: { "en" })
        var frames = 0
        provider.onFrame = { _ in frames += 1 }
        provider.setDiscarding(true)
        _ = try store.append(jpeg: jpeg(), width: 8, height: 8)
        provider.frameWritten()
        try await Task.sleep(for: .milliseconds(400))
        XCTAssertEqual(frames, 0, "nothing was recognised")
        XCTAssertNil(provider.newest(), "and nothing is kept")
        XCTAssertFalse(provider.isLive, "the broadcast does not count as live while its frames are being dropped")
    }
}
