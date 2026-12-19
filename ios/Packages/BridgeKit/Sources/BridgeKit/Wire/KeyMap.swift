// Section 12: the text command's key map, and section 4.2's move splitter and 4.8's homing sequence. The firmware is the authority; the
// client has them so it can refuse a text the board would refuse, and know how long a move will take. The vectors file carries all
// 97 characters, the move splits and the homing reports, and `VectorTests` compares each of them.

public enum KeyMap {
    private static let shiftedDigits: [Character: UInt8] = ["!": 0x1E, "@": 0x1F, "#": 0x20, "$": 0x21, "%": 0x22, "^": 0x23, "&": 0x24, "*": 0x25, "(": 0x26, ")": 0x27]
    private static let punctuation: [Character: UInt8] = ["-": 0x2D, "=": 0x2E, "[": 0x2F, "]": 0x30, "\\": 0x31, ";": 0x33, "'": 0x34, "`": 0x35, ",": 0x36, ".": 0x37, "/": 0x38]
    private static let shiftedPunctuation: [Character: UInt8] = ["_": 0x2D, "+": 0x2E, "{": 0x2F, "}": 0x30, "|": 0x31, ":": 0x33, "\"": 0x34, "~": 0x35, "<": 0x36, ">": 0x37, "?": 0x38]

    /// The usage and whether Shift is needed; nil for a character that has no key (the board answers `E_CHAR`).
    public static func usage(for c: Character) -> (usage: UInt8, shift: Bool)? {
        guard c.unicodeScalars.count == 1, let s = c.unicodeScalars.first, s.value < 0x80 else { return nil }
        let v = UInt8(s.value)
        switch v {
        case 0x61...0x7A: return (0x04 + (v - 0x61), false)
        case 0x41...0x5A: return (0x04 + (v - 0x41), true)
        case 0x31...0x39: return (0x1E + (v - 0x31), false)
        case 0x30: return (0x27, false)
        case 0x0A: return (0x28, false)
        case 0x09: return (0x2B, false)
        case 0x20: return (0x2C, false)
        default:
            if let u = punctuation[c] { return (u, false) }
            if let u = shiftedDigits[c] { return (u, true) }
            if let u = shiftedPunctuation[c] { return (u, true) }
            return nil
        }
    }

    public static func isValidKeyUsage(_ u: UInt8) -> Bool { (0x04...0x73).contains(u) || (0xE0...0xE7).contains(u) }
    public static let consumerUsages: Set<UInt16> = [0x00E9, 0x00EA, 0x00E2, 0x00CD, 0x00B5, 0x00B6, 0x0040, 0x0223]
}

public enum MoveMath {
    public static func reportCount(dx: Int, dy: Int, step: Int) -> Int {
        let m = max(abs(dx), abs(dy))
        return (m + step - 1) / step
    }
    /// Component of report `i` (0-based) of `n`: trunc(d*(i+1)/n) - trunc(d*i/n). Swift's `/` truncates toward zero, as the C code's does.
    public static func delta(_ d: Int, n: Int, i: Int) -> Int { d * (i + 1) / n - d * i / n }
    public static func reports(dx: Int, dy: Int, step: Int) -> [(Int, Int)] {
        let n = reportCount(dx: dx, dy: dy, step: step)
        return (0..<n).map { (delta(dx, n: n, i: $0), delta(dy, n: n, i: $0)) }
    }
    /// How long the board takes to play a move (n reports, one every `interval` ms), after its defaults are applied.
    public static func durationMs(dx: Int, dy: Int, step: Int, interval: Int) -> Int {
        reportCount(dx: dx, dy: dy, step: step == 0 ? BridgeProtocol.defaultStep : step) * (interval == 0 ? BridgeProtocol.defaultInterval : interval)
    }
}

public enum Homing {
    /// 4.8: 25 reports of (-127, 0), then 25 of (0, -127), 8 ms apart (about 400 ms).
    public static let reports: [(Int, Int)] = Array(repeating: (-127, 0), count: 25) + Array(repeating: (0, -127), count: 25)
    public static let durationMs = 50 * 8
}
