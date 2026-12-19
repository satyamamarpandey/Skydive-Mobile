import Foundation

// The driver seam (docs/NATIVE-APPS-SPEC.md 3.1): `Eyes` observe, `Hands` act. The guide app ships with `NullHands`.
// A `GatedAction` can only be made inside this module from a `GateToken`; no initialiser is public. The gate that
// issues tokens arrives with GateKit (phase I10) and the controller (I14); until then nothing can act, by construction.

public enum Fidelity: Sendable { case tree, ocr, pixels }

public enum HandCap: Hashable, Sendable { case tap, text, keys, scroll, global, launch }

/// The front app, as far as it is known. On iPhone it is `.unknown` (no API says which app is in front).
public enum FrontApp: Equatable, Sendable {
    case known(String)
    case believed(String)
    case unknown
}

public struct Frame: Equatable, Sendable {
    public var jpeg: [UInt8]
    public var width: Int
    public var height: Int
    public init(jpeg: [UInt8], width: Int, height: Int) { self.jpeg = jpeg; self.width = width; self.height = height }
}

public struct Observation: Equatable, Sendable {
    public var elements: [Element]
    public var width: Int
    public var height: Int
    public var frontApp: FrontApp
    /// Only when policy allows a frame to leave the screen reader.
    public var frame: Frame?
    public init(elements: [Element] = [], width: Int, height: Int, frontApp: FrontApp = .unknown, frame: Frame? = nil) {
        self.elements = elements; self.width = width; self.height = height; self.frontApp = frontApp; self.frame = frame
    }
}

public struct Target: Equatable, Sendable {
    public var x: Double
    public var y: Double
    public var element: Element?
    public init(x: Double, y: Double, element: Element? = nil) { self.x = x; self.y = y; self.element = element }
}

public protocol Eyes: Sendable {
    var fidelity: Fidelity { get }
    func observe() async throws -> Observation
    func resolve(_ cmd: Command) -> Target?
    func frontApp() -> FrontApp
    func focused() -> Target?
}

/// Proof that the gate allowed one command. Only this module can make one.
public struct GateToken: Equatable, Sendable {
    public let id: UInt64
    /// When the issuer judged the command, on the issuer's own millisecond clock; 0 when it did not say (tests). Hands that have a deadline
    /// (the iPhone's click token, 1,500 ms, docs/NATIVE-APPS-SPEC.md 9.5) count it from here.
    public let issuedAtMs: Double
    let command: Command
    init(id: UInt64, command: Command, issuedAtMs: Double = 0) { self.id = id; self.command = command; self.issuedAtMs = issuedAtMs }
}

/// A command the gate allowed, ready for `Hands`. No public initialiser.
public struct GatedAction: Equatable, Sendable {
    public let command: Command
    public let token: GateToken
    init(token: GateToken) { self.command = token.command; self.token = token }
}

public enum ActionResult: Equatable, Sendable {
    case done
    case unsupported
    case failed(String)
}

public protocol Hands: Sendable {
    var capabilities: Set<HandCap> { get }
    func perform(_ action: GatedAction) async -> ActionResult
    /// Must take effect within 100 ms, also mid-gesture.
    func stop()
}

/// The guide's hands: no capabilities, `perform` is always `unsupported`.
public struct NullHands: Hands {
    public init() {}
    public var capabilities: Set<HandCap> { [] }
    public func perform(_ action: GatedAction) async -> ActionResult { .unsupported }
    public func stop() {}
}

public struct Driver: Sendable {
    public let eyes: any Eyes
    public let hands: any Hands
    public init(eyes: any Eyes, hands: any Hands) { self.eyes = eyes; self.hands = hands }
}

/// The one door by which a driver's Actor makes a `GatedAction` outside this module (docs/NATIVE-APPS-SPEC.md 6.6 rule 1; Android's
/// `ActorBase.gated`). It is an SPI, so it is not part of the ordinary API: only a file that says `@_spi(Actor) import GuideCore` can call
/// it, and a source scan in ControllerKit's tests allows exactly one such file (the Actor). The gate's verdict must have been `run` (or
/// `confirm` and the user's yes) immediately before.
public enum ActorSupport {
    @_spi(Actor) public static func gated(_ command: Command, id: UInt64, issuedAtMs: Double) -> GatedAction {
        GatedAction(token: GateToken(id: id, command: command, issuedAtMs: issuedAtMs))
    }
}

/// A token issuer for tests inside this package only (`@testable import`). Production code gets tokens from the gate.
enum TestingSupport {
    static func action(for command: Command, id: UInt64 = 1) -> GatedAction {
        GatedAction(token: GateToken(id: id, command: command))
    }
}
