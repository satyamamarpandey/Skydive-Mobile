// The commands of section 4 and their payloads. `payload(allowShift:)` validates completely, as the board does ("a command is validated
// completely before anything is queued"), so a command the board would refuse for its content is refused here first and costs no
// counter. The board still checks everything again: this is a courtesy to the caller, not the safety.

public enum MouseButton: UInt8 { case left = 1, right = 2, middle = 3 }
public enum ButtonAction: UInt8 { case down = 1, up = 2, click = 3 }
public enum KeyAction: UInt8 { case down = 1, up = 2, tap = 3 }
public enum ConsumerUsage: UInt16 {
    case volumeUp = 0x00E9, volumeDown = 0x00EA, mute = 0x00E2, playPause = 0x00CD, nextTrack = 0x00B5, previousTrack = 0x00B6, menu = 0x0040, home = 0x0223
}

public enum CommandError: Error, Equatable {
    case range(String)          // the board's E_RANGE
    case payload(String)        // E_PAYLOAD
    case unmappedCharacter(Character)   // E_CHAR
    case shiftNotAllowed(Character?)    // E_SHIFT
    case profile                // E_PROFILE: the board has no such device (or no usable output)
    case confirmationPending    // E_HOLD while a confirmation is pending
    case held                   // E_HOLD in HOLD
    case notArmed
    case stopped
    case queueFull
    case lengthOfText
}

public enum BridgeCommand: Equatable {
    case ping
    /// `step` and `interval` 0 mean the board's defaults (10 and 8).
    case move(dx: Int, dy: Int, step: Int = 0, interval: Int = 0)
    case button(MouseButton, ButtonAction, holdMs: Int = 0)
    case wheel(dy: Int, dx: Int = 0)
    case key(modifiers: UInt8 = 0, usage: UInt8, action: KeyAction)
    case text(String)
    case consumer(ConsumerUsage)
    case home
    case hold, release, releaseAll
    case expectConfirm(requestId: UInt32, timeoutMs: Int)

    public var opcode: Opcode {
        switch self {
        case .ping: return .ping
        case .move: return .move
        case .button: return .button
        case .wheel: return .wheel
        case .key: return .key
        case .text: return .text
        case .consumer: return .consumer
        case .home: return .home
        case .hold: return .hold
        case .release: return .release
        case .releaseAll: return .releaseAll
        case .expectConfirm: return .expectConfirm
        }
    }

    /// The commands the board refuses with `E_HOLD` in HOLD and while a confirmation is pending.
    public var isMotion: Bool {
        switch self {
        case .move, .button, .wheel, .key, .text, .consumer, .home: return true
        default: return false
        }
    }
    public var needsMouse: Bool {
        switch self { case .move, .button, .wheel, .home: return true; default: return false }
    }
    public var needsKeyboard: Bool {
        switch self { case .key, .text, .consumer: return true; default: return false }
    }
    /// Safety commands go to the front of the queue.
    public var isUrgent: Bool {
        switch self { case .hold, .releaseAll: return true; default: return false }
    }

    public func payload(allowShift: Bool = false) throws -> [UInt8] {
        switch self {
        case .ping, .home, .hold, .release, .releaseAll:
            return []
        case let .move(dx, dy, step, interval):
            guard (Int(Int16.min)...Int(Int16.max)).contains(dx), (Int(Int16.min)...Int(Int16.max)).contains(dy) else { throw CommandError.range("dx and dy are 16-bit") }
            guard dx != 0 || dy != 0 else { throw CommandError.range("dx and dy are both 0") }
            guard (0...BridgeProtocol.maxStep).contains(step) else { throw CommandError.range("step is at most 127") }
            guard (0...BridgeProtocol.maxInterval).contains(interval) else { throw CommandError.range("interval is at most 50 ms") }
            guard abs(dx) + abs(dy) <= BridgeProtocol.maxMoveCounts else { throw CommandError.range("|dx| + |dy| is at most 4000") }
            guard MoveMath.durationMs(dx: dx, dy: dy, step: step, interval: interval) <= BridgeProtocol.maxMoveDurationMs else { throw CommandError.range("a move takes at most 3000 ms") }
            return putLE16(UInt16(bitPattern: Int16(dx))) + putLE16(UInt16(bitPattern: Int16(dy))) + [UInt8(step), UInt8(interval)]
        case let .button(which, action, hold):
            if action != .click, hold != 0 { throw CommandError.payload("hold_ms applies to click only") }
            guard (0...BridgeProtocol.maxHoldMs).contains(hold) else { throw CommandError.range("hold_ms is at most 2000") }
            return [which.rawValue, action.rawValue] + putLE16(UInt16(hold))
        case let .wheel(dy, dx):
            guard abs(dy) <= BridgeProtocol.maxWheel, abs(dx) <= BridgeProtocol.maxWheel else { throw CommandError.range("a wheel command is at most 30 notches") }
            guard dy != 0 || dx != 0 else { throw CommandError.range("wheel dy and dx are both 0") }
            return [UInt8(bitPattern: Int8(dy)), UInt8(bitPattern: Int8(dx))]
        case let .key(mods, usage, action):
            guard KeyMap.isValidKeyUsage(usage) else { throw CommandError.payload("not a keyboard usage") }
            if mods & 0x22 != 0, !allowShift { throw CommandError.shiftNotAllowed(nil) }
            return [mods, usage, action.rawValue]
        case let .text(s):
            let chars = Array(s)
            guard !chars.isEmpty else { throw CommandError.payload("text is empty") }
            var bytes: [UInt8] = []
            for c in chars {
                guard let k = KeyMap.usage(for: c) else { throw CommandError.unmappedCharacter(c) }
                if k.shift, !allowShift { throw CommandError.shiftNotAllowed(c) }
                bytes.append(c.unicodeScalars.first.map { UInt8($0.value) } ?? 0)
            }
            guard bytes.count <= BridgeProtocol.maxText else { throw CommandError.lengthOfText }
            return bytes
        case let .consumer(u):
            return putLE16(u.rawValue)
        case let .expectConfirm(id, t):
            guard (1...BridgeProtocol.confirmMaxMs).contains(t) else { throw CommandError.range("timeout is 1 to 24000 ms") }
            return putLE32(id) + putLE16(UInt16(t))
        }
    }
}
