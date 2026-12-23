import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

// The vocabulary of a drive session on the iPhone (docs/NATIVE-APPS-SPEC.md 9.4, 12.4 phase I14): the modes, every way a run stops, what
// the screens show, and what has to be true before a run may start.

/// Dry-run plans every action and runs none; Drive runs them through the gate, the device gate, the confirmation and the Actor. Guide is
/// the other app's job (GuideCore); a run here is never in Guide mode.
public enum DriveMode: String, Sendable, Equatable {
    case dryRun = "dry-run"
    case drive
    var gateMode: Mode { self == .dryRun ? .dryRun : .drive }
}

/// Every way a run ends because somebody or something said stop. Each one reaches `DriveSession.stop(_:)`, needs no network and no
/// model, and takes effect mid-gesture (A9, H2). The first reason wins; later ones are ignored.
public enum StopReason: String, Sendable, Equatable, CaseIterable {
    /// The Stop button in Updraft.
    case appStop
    /// The Stop button on the Live Activity.
    case liveActivityStop
    /// The Control Center control turned off.
    case controlCenter
    /// The board's own button (H2): it latches, and only the board can re-arm.
    case boardButton
    /// The Bluetooth link or the board's session ended while the run needed it.
    case linkLoss
    /// The broadcast ended (the user stopped it, or iOS did).
    case broadcastEnded
    /// The safety self-test of this install failed (A13).
    case selfTestFailed
    /// The persistent kill switch was engaged.
    case killSwitch
    /// The person said "stop".
    case spokenStop
    /// An account screen or a Google or Apple sign-in sheet opened (ACCOUNTS-SPEC 5, AC8): the run is stopped before the latch is granted.
    case accountScreen

    public var message: String {
        switch self {
        case .appStop: return "you pressed Stop"
        case .liveActivityStop: return "you pressed Stop on the Lock Screen"
        case .controlCenter: return "the Control Center control was turned off"
        case .boardButton: return "the board's stop button was pressed"
        case .linkLoss: return "the link to the board was lost"
        case .broadcastEnded: return "the screen broadcast ended"
        case .selfTestFailed: return "the safety check failed on this device"
        case .killSwitch: return "the kill switch is on"
        case .spokenStop: return "you said stop"
        case .accountScreen: return "an account screen opened"
        }
    }

    /// The audit log's `code`.
    public var auditCode: String { "stop:\(rawValue)" }
}

public struct DriveBlock: Equatable, Sendable {
    public var app: String
    public var code: String
    public var reason: String
    public init(app: String, code: String, reason: String) { self.app = app; self.code = code; self.reason = reason }
}

public struct DriveResult: Equatable, Sendable {
    public var ok = true
    public var summary = ""
    public var turns = 0
    public var commands = 0
    /// The task was the person's own words and matched an instant command.
    public var instant = false
    public var blocked: DriveBlock?
    public var stopped: StopReason?
    public init() {}
}

public enum DrivePhase: Equatable, Sendable {
    case idle
    case thinking
    case working
    case awaitingConfirmation
    case paused(String)
    case done
    case stopped(StopReason)
    case blocked
    case error(String)

    public var isRunning: Bool {
        switch self { case .thinking, .working, .awaitingConfirmation, .paused: return true; default: return false }
    }
}

/// What a confirmation shows, on the Live Activity and in the app. `code` is the unspoken two-digit number: it is written on the screen and
/// is never put in a sentence that is spoken, in a prompt or in the audit log.
public struct ConfirmationDisplay: Equatable, Sendable {
    public var description: String
    public var reasons: [String]
    public var code: String
    public var channels: Set<ConfirmationChannel>
    public var modelWritten: Bool
    /// What would be typed, exactly (cut at 200 characters), or empty.
    public var preview: String
    public var deadlineMs: Double
    /// Only the board's button may answer (pay and credentials, H6).
    public var boardButtonOnly: Bool { channels == [.boardButton] }
    public init(description: String, reasons: [String], code: String, channels: Set<ConfirmationChannel>, modelWritten: Bool, preview: String, deadlineMs: Double) {
        self.description = description; self.reasons = reasons; self.code = code; self.channels = channels; self.modelWritten = modelWritten; self.preview = preview; self.deadlineMs = deadlineMs
    }
}

public struct DriveSnapshot: Equatable, Sendable {
    public var phase: DrivePhase = .idle
    public var mode: DriveMode = .dryRun
    public var task = ""
    /// Commands handled so far in this run.
    public var step = 0
    public var stepText = ""
    public var confirmation: ConfirmationDisplay?
    public init() {}
}

/// One step as the steps list shows it.
public struct DriveStep: Equatable, Sendable {
    public var status: String
    public var desc: String
    public var detail: String
}

/// What the run tells the person. The app implements it (the Live Activity, the speaker, the steps list). Defaults do nothing.
public protocol DriveUI: AnyObject, Sendable {
    func snapshotChanged(_ s: DriveSnapshot)
    func step(_ s: DriveStep)
    /// Text for the speaker. Never contains the confirmation number.
    func speak(_ text: String)
    func answer(_ text: String)
}

public extension DriveUI {
    func snapshotChanged(_ s: DriveSnapshot) {}
    func step(_ s: DriveStep) {}
    func speak(_ text: String) {}
    func answer(_ text: String) {}
}

// MARK: before a run

/// What `DrivePreflight` reads. The app fills it from the link, the frame store, the self-test guard, the calibration store and the
/// kill switch, at the moment the person asks.
public struct DriveReadiness: Equatable, Sendable {
    public var killSwitchEngaged = false
    public var selfTestPassed = false
    /// The broadcast extension is running (`FrameStore.isLive`).
    public var broadcastLive = false
    /// How old the newest frame is (nil: none has arrived).
    public var frameAgeMs: Double?
    /// nil: there is no link object at all.
    public var link: LinkState?
    public var sessionPhase: BridgeKit.SessionPhase?
    public var boardProfile: BoardProfile?
    /// A calibration exists for this phone and orientation.
    public var calibrated = false
    /// The person read and accepted the controller disclosure (CONSENT-COPY.md, controller section).
    public var disclosureAccepted = false
    /// The model provider's host is one the person allowed by name (`ConsentLedger`): the text of the screen goes to it (spec 8.5).
    public var providerAllowed = false
    public init() {}
}

public enum DriveBlocker: Equatable, Sendable {
    case killSwitch
    case selfTest
    case disclosure
    case providerNotAllowed
    case noBroadcast
    case staleFrames
    case notPaired
    case notConnected
    case notArmed(String)
    case boardHasNoMouse
    case notCalibrated

    public var code: String {
        switch self {
        case .killSwitch: return "start:kill-switch"
        case .selfTest: return "start:self-test"
        case .disclosure: return "start:disclosure"
        case .providerNotAllowed: return "start:provider-consent"
        case .noBroadcast: return "start:no-broadcast"
        case .staleFrames: return "start:no-frames"
        case .notPaired: return "start:not-paired"
        case .notConnected: return "start:not-connected"
        case .notArmed: return "start:not-armed"
        case .boardHasNoMouse: return "start:no-mouse"
        case .notCalibrated: return "start:not-calibrated"
        }
    }

    public var message: String {
        switch self {
        case .killSwitch: return "The controller is switched off. Turn it on in Updraft first."
        case .selfTest: return "Updraft's safety check has not passed on this device, so nothing runs."
        case .disclosure: return "Read and accept what the controller can do before the first run."
        case .providerNotAllowed: return "Allow the model provider in Settings first: the text of your screen goes to it during a run."
        case .noBroadcast: return "Start the screen broadcast first: Updraft reads the screen from it."
        case .staleFrames: return "The broadcast has sent no recent picture of the screen. Wake the phone and try again."
        case .notPaired: return "No board is paired with this phone yet."
        case .notConnected: return "The board is not connected."
        case .notArmed(let why): return "The board is not armed (\(why))."
        case .boardHasNoMouse: return "The board has no pointer, so Updraft cannot tap."
        case .notCalibrated: return "Calibrate the pointer first (one time, on the setup screen)."
        }
    }
}

public enum DrivePreflight {
    /// The newest frame must be at most this old for a run to start.
    public static let maxFrameAgeMs = 5_000.0

    /// nil when the run may start. A **Drive** run needs a paired, connected and armed board, a calibration, a live broadcast with a recent
    /// frame, a passed self-test, the accepted disclosure and the kill switch off. A **Dry-run** moves nothing, so it needs no board and no
    /// calibration, but still the broadcast (the plan is about the real screen), the self-test, the disclosure and the kill switch off.
    public static func check(mode: DriveMode, _ r: DriveReadiness) -> DriveBlocker? {
        if r.killSwitchEngaged { return .killSwitch }
        if !r.selfTestPassed { return .selfTest }
        if !r.disclosureAccepted { return .disclosure }
        if !r.providerAllowed { return .providerNotAllowed }
        if !r.broadcastLive { return .noBroadcast }
        guard let age = r.frameAgeMs, age <= maxFrameAgeMs else { return .staleFrames }
        guard mode == .drive else { return nil }
        guard let link = r.link else { return .notPaired }
        switch link {
        case .needsPairing, .secretRejected, .boardInPairingMode, .pairing: return .notPaired
        case .ready: break
        case .stopped: return .notArmed("its stop button was pressed; release it on the board, then arm it")
        default: return .notConnected
        }
        switch r.sessionPhase {
        case .armed?: break
        case .hold?: return .notArmed("it is holding")
        case .stopped?: return .notArmed("its stop button was pressed")
        default: return .notArmed("the session has not started")
        }
        if r.boardProfile?.hasMouse != true { return .boardHasNoMouse }
        if !r.calibrated { return .notCalibrated }
        return nil
    }
}
