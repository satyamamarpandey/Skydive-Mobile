import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

// The confirmation of the iPhone controller (docs/NATIVE-APPS-SPEC.md 6.4, 9.4; invariants A5 and H6). Three ways to say yes, and the
// agent can produce none of them:
//   * the unspoken two-digit number: it is shown on the Live Activity and in the app and is never put in speech, a prompt or the log;
//     what the recogniser hears while Updraft itself is speaking is thrown away; three wrong numbers cancel;
//   * the board's physical button, one press while its light pulses white (`expect_confirm`; the board's own rule makes the next press a stop);
//   * a touch in the app, only where iOS tells a finger from the pointer (a device item, 9.7 item 7), after an arm delay.
// While one is pending `isPending` is true, which `Sender` reads before every command: the Hands send nothing (A5, H6).

public struct ConfirmationRequest: Equatable, Sendable {
    public var description: String
    public var reasons: [String]
    public var channels: Set<ConfirmationChannel>
    public var modelWritten: Bool
    public var preview: String
    public init(description: String, reasons: [String], channels: Set<ConfirmationChannel>, modelWritten: Bool = false, preview: String = "") {
        self.description = description; self.reasons = reasons; self.channels = channels; self.modelWritten = modelWritten; self.preview = preview
    }
}

public enum ConfirmationAnswer: Equatable, Sendable {
    case allowed(ConfirmationChannel)
    /// The person said no, or said three wrong numbers.
    case declined(String)
    /// Nobody answered in 24 s: never "allow" (I4).
    case timedOut
    /// A stop or a pause ended it.
    case cancelled
}

/// Where two-digit numbers come from. Tests give a fixed list.
public protocol ConfirmationCodes: Sendable {
    /// 10 to 99, never `avoiding`.
    func next(avoiding: Int?) -> Int
}

public struct RandomConfirmationCodes: ConfirmationCodes {
    public init() {}
    public func next(avoiding: Int?) -> Int {
        var g = SystemRandomNumberGenerator()
        while true { let n = Int.random(in: 10...99, using: &g); if n != avoiding { return n } }
    }
}

public final class ConfirmationBroker: ConfirmationState, @unchecked Sendable {
    public static let timeoutMs = 24_000.0
    public static let maxWrongNumbers = 3
    /// A touch counts only this long after the confirmation appeared (6.4 rule 4).
    public static let armDelayMs = 700.0

    public struct Pending: Equatable, Sendable {
        public var request: ConfirmationRequest
        public var code: Int
        /// The id of the `expect_confirm` request, when the board's button may answer.
        public var boardRequestId: UInt32?
        public var startedMs: Double
        public var deadlineMs: Double
        public var wrongNumbers: Int
        /// The two-digit numbers that can be read out of what this confirmation shows and says (a target named "Gate 47", a text to type
        /// with a phone number in it). The code is never one of them, and hearing one of them is not an answer: Updraft's own voice reading
        /// the confirmation aloud can then neither allow it nor use up the three wrong numbers.
        public var mentioned: Set<Int> = []
        public var display: ConfirmationDisplay {
            ConfirmationDisplay(description: request.description, reasons: request.reasons, code: String(code), channels: request.channels, modelWritten: request.modelWritten,
                                preview: request.preview, deadlineMs: deadlineMs)
        }
    }

    private let clock: ControllerClock
    private let codes: ConfirmationCodes
    private let lock = NSLock()
    private var pending: Pending?
    private var result: ConfirmationAnswer?
    private var waiter: CheckedContinuation<ConfirmationAnswer, Never>?
    private var lastCode: Int?
    /// The recogniser's text of the utterance in progress as it was when it could not count: before this confirmation opened, or while
    /// Updraft was speaking. A recogniser reports one utterance as a growing text, so those words come back in every later report of it;
    /// they are taken off the front before anything is read as an answer. Cleared by `utteranceEnded`.
    private var unanswerable = ""
    private var nextRequestId: UInt32
    /// Told whenever a confirmation opens or closes (the Live Activity).
    public var onChange: (@Sendable (Pending?) -> Void)?
    /// While an account screen is open no confirmation can be answered "allow" (ACCOUNTS-SPEC 5, AC8): it is cancelled instead. Declining stays possible.
    public var actionHold: ActionHold?

    public init(clock: ControllerClock, codes: ConfirmationCodes = RandomConfirmationCodes(), firstRequestId: UInt32 = 1) {
        self.clock = clock; self.codes = codes; self.nextRequestId = firstRequestId
    }

    public var isPending: Bool { lock.lock(); defer { lock.unlock() }; return pending != nil }
    public var current: Pending? { lock.lock(); defer { lock.unlock() }; return pending }

    // MARK: opening and closing

    /// Opens a confirmation: from this line on `isPending` is true. The caller then freezes the boards, waits, and closes. At most one at a time.
    @discardableResult
    public func open(_ request: ConfirmationRequest) -> Pending? {
        lock.lock()
        guard pending == nil else { lock.unlock(); return nil }
        let mentioned = SpokenNumber.mentioned(in: ([request.description, request.preview] + request.reasons).joined(separator: " "))
        var code = codes.next(avoiding: lastCode)
        var tries = 0
        while mentioned.contains(code), tries < 400 { code = codes.next(avoiding: code); tries += 1 }
        lastCode = code
        let id = nextRequestId; nextRequestId = nextRequestId &+ 1 == 0 ? 1 : nextRequestId &+ 1
        let now = clock.nowMs
        var request = request
        // No number is left that the confirmation does not itself say: the number cannot answer this one (the board's button still can).
        if mentioned.contains(code) { request.channels.remove(.spokenNumber) }
        let p = Pending(request: request, code: code, boardRequestId: request.channels.contains(.boardButton) ? id : nil, startedMs: now, deadlineMs: now + Self.timeoutMs, wrongNumbers: 0, mentioned: mentioned)
        pending = p; result = nil
        lock.unlock()
        onChange?(p)
        return p
    }

    /// Waits for the answer. Returns at once when one has been given already.
    public func wait() async -> ConfirmationAnswer {
        await withCheckedContinuation { (c: CheckedContinuation<ConfirmationAnswer, Never>) in
            lock.lock()
            if let r = result { lock.unlock(); c.resume(returning: r); return }
            if pending == nil { lock.unlock(); c.resume(returning: .cancelled); return }
            waiter = c
            lock.unlock()
        }
    }

    /// Ends the confirmation (after `wait`, or when the boards would not freeze).
    public func close() {
        lock.lock()
        let had = pending != nil
        pending = nil; result = nil
        let w = waiter; waiter = nil
        lock.unlock()
        w?.resume(returning: .cancelled)
        if had { onChange?(nil) }
    }

    private func resolve(_ a: ConfirmationAnswer) {
        lock.lock()
        guard pending != nil, result == nil else { lock.unlock(); return }
        var a = a
        if case .allowed = a, actionHold?.isHeld == true { a = .cancelled }
        result = a
        let w = waiter; waiter = nil
        lock.unlock()
        w?.resume(returning: a)
    }

    // MARK: the answers

    /// A stop or a pause: the confirmation is cancelled (it is not a refusal).
    public func cancel() { resolve(.cancelled) }

    /// Call on a timer while a confirmation is pending (about every 250 ms). Past the deadline the answer is "timed out", never "allow".
    public func tick() {
        lock.lock(); let p = pending; lock.unlock()
        if let p, clock.nowMs >= p.deadlineMs { resolve(.timedOut) }
    }

    /// What the recogniser heard. `duringSpeech`: Updraft was speaking, so the result may be its own voice or a video: discarded (6.4 rule 5).
    public func heard(_ utterance: String, duringSpeech: Bool) {
        lock.lock()
        // Words that cannot count are remembered, because the recogniser repeats them at the front of every later report of this utterance.
        guard !duringSpeech, var p = pending, result == nil else { unanswerable = utterance; lock.unlock(); return }
        let stale = unanswerable
        lock.unlock()
        guard p.request.channels.contains(.spokenNumber) else { return }
        let utterance = SpokenNumber.dropping(wordsOf: stale, fromTheFrontOf: utterance)
        // a number that could be the code, and that the confirmation itself does not say
        let numbers = SpokenNumber.numbers(in: utterance).filter { (10...99).contains($0) && !p.mentioned.contains($0) }
        if !numbers.isEmpty {
            if numbers == [p.code] { resolve(.allowed(.spokenNumber)); return }
            // a number was said and it is not the one on the screen
            lock.lock()
            if var q = pending { q.wrongNumbers += 1; pending = q; p = q }
            lock.unlock()
            if p.wrongNumbers >= Self.maxWrongNumbers { resolve(.declined("three wrong numbers")) }
            return
        }
        if SpokenNumber.isNo(utterance) { resolve(.declined("you said no")) }
    }

    /// The recogniser finished an utterance (its final result was delivered): the next report starts a new text, and nothing of the old one
    /// rides along in it.
    public func utteranceEnded() { lock.lock(); unanswerable = ""; lock.unlock() }

    /// The board's `confirm` event. Counts only for the request id this app issued (BridgeKit checks it too).
    public func boardConfirmed(requestId: UInt32) {
        lock.lock(); let p = pending; lock.unlock()
        guard let p, p.boardRequestId == requestId, p.request.channels.contains(.boardButton) else { return }
        resolve(.allowed(.boardButton))
    }

    /// The board's `confirm_timeout` event: its window (the same length as ours) is over.
    public func boardTimedOut() {
        lock.lock(); let p = pending; lock.unlock()
        if p?.boardRequestId != nil { resolve(.timedOut) }
    }

    /// A touch in the app, from a finger (never from the pointer): `fromFinger` is what iOS says about the event, and is false when iOS
    /// does not say (then the channel is not offered at all, see `OcrDeviceGate.channels`). `heldMs` is how long it was held.
    public func touch(fromFinger: Bool, allow: Bool, heldMs: Double) {
        lock.lock(); let p = pending; lock.unlock()
        guard let p, p.request.channels.contains(.touch), fromFinger else { return }
        if !allow { resolve(.declined("you said no")); return }
        guard clock.nowMs - p.startedMs >= Self.armDelayMs, heldMs >= 80 else { return }
        resolve(.allowed(.touch))
    }

    /// "Cancel" on screen: always allowed, from any source (declining is the safe direction).
    public func decline() { resolve(.declined("you said no")) }
}

/// Reads the numbers a recogniser may produce for "forty-seven": digits (any script, `asciiDigits`), two single digits that follow each
/// other ("4 7") and English words. The unspoken-number rule is about secrecy, not about the form of the number.
public enum SpokenNumber {
    public static func numbers(in text: String) -> [Int] {
        let t = asciiDigits(MatchText.fold(text))
        var out: [Int] = []
        var tokens: [String] = []
        var cur = ""
        for u in t.unicodeScalars {
            if (u.value >= 0x30 && u.value <= 0x39) || (u.value >= 0x61 && u.value <= 0x7A) { cur.unicodeScalars.append(u) }
            else if u == "-" && !cur.isEmpty { continue }   // "forty-seven" is one phrase
            else { if !cur.isEmpty { tokens.append(cur); cur = "" } }
        }
        if !cur.isEmpty { tokens.append(cur) }
        // forty-seven arrives folded without the hyphen ("fortyseven"): split a tens word and a units word
        var words: [String] = []
        for w in tokens {
            if let (a, b) = splitCompound(w) { words.append(a); words.append(b) } else { words.append(w) }
        }
        var i = 0
        while i < words.count {
            let w = words[i]
            if w.allSatisfy({ $0.isASCII && $0.isNumber }) {
                if w.count == 2 { out.append(Int(w)!); i += 1; continue }
                if w.count == 1, i + 1 < words.count, words[i + 1].count == 1, words[i + 1].allSatisfy({ $0.isASCII && $0.isNumber }) { out.append(Int(w)! * 10 + Int(words[i + 1])!); i += 2; continue }
                if w.count == 1 { out.append(Int(w)!); i += 1; continue }
                out.append(Int(w.prefix(9)) ?? 0); i += 1; continue
            }
            if let tens = tensWords[w] {
                if i + 1 < words.count, let u = unitWords[words[i + 1]], u >= 1 { out.append(tens + u); i += 2 } else { out.append(tens); i += 1 }
                continue
            }
            if let teen = teenWords[w] { out.append(teen); i += 1; continue }
            if let u = unitWords[w] {
                // "four seven": two units in a row make a two-digit number
                if i + 1 < words.count, let v = unitWords[words[i + 1]], u >= 1 || w == "zero" || w == "oh" { out.append(u * 10 + v); i += 2 } else { out.append(u); i += 1 }
                continue
            }
            i += 1
        }
        return out
    }

    /// Every two-digit number a voice reading `text` aloud could be heard to say: the numbers `numbers(in:)` finds, and every pair of
    /// neighbouring digits (a phone number is read digit by digit, and "5 5 0 1 4 7" can be heard as 55, 50, 01, 14 or 47). Wide on purpose:
    /// it only takes codes out of the draw.
    public static func mentioned(in text: String) -> Set<Int> {
        var out = Set(numbers(in: text).filter { (10...99).contains($0) })
        let digits = asciiDigits(MatchText.fold(text)).unicodeScalars.filter { $0.value >= 0x30 && $0.value <= 0x39 }.map { Int($0.value - 0x30) }
        if digits.count >= 2 { for i in 0..<(digits.count - 1) where digits[i] != 0 { out.insert(digits[i] * 10 + digits[i + 1]) } }
        // number words next to each other, in every pairing ("five five zero": 55 and 50)
        let words = MatchText.fold(text).split(whereSeparator: { !$0.isLetter }).map(String.init)
        var units: [Int?] = words.map { unitWords[$0] }
        units.append(nil)
        if units.count >= 2 { for i in 0..<(units.count - 1) { if let a = units[i], let b = units[i + 1], a >= 1 { out.insert(a * 10 + b) } } }
        return out
    }

    /// `utterance` without the words it shares, from the front, with `stale` (compared folded, word by word). A recogniser reports an
    /// utterance as a growing text; what was heard when it could not count is at the front of every later report.
    public static func dropping(wordsOf stale: String, fromTheFrontOf utterance: String) -> String {
        let old = stale.split(whereSeparator: { $0 == " " || $0 == "\n" || $0 == "\t" }).map { MatchText.fold(String($0)) }
        if old.isEmpty { return utterance }
        let new = utterance.split(whereSeparator: { $0 == " " || $0 == "\n" || $0 == "\t" })
        var i = 0
        while i < old.count, i < new.count, MatchText.fold(String(new[i])) == old[i] { i += 1 }
        return new.dropFirst(i).joined(separator: " ")
    }

    private static let unitWords: [String: Int] = ["zero": 0, "oh": 0, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9]
    private static let teenWords: [String: Int] = ["ten": 10, "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14, "fifteen": 15, "sixteen": 16, "seventeen": 17, "eighteen": 18, "nineteen": 19]
    private static let tensWords: [String: Int] = ["twenty": 20, "thirty": 30, "forty": 40, "fifty": 50, "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90]

    private static func splitCompound(_ w: String) -> (String, String)? {
        for (t, _) in tensWords where w.hasPrefix(t) && w.count > t.count {
            let rest = String(w.dropFirst(t.count))
            if unitWords[rest] != nil { return (t, rest) }
        }
        return nil
    }

    private static let noWords: Set<String> = ["no", "cancel", "dont", "don't", "nope", "decline", "never"]

    /// "no" or "cancel", as a whole utterance or its first word.
    public static func isNo(_ text: String) -> Bool {
        let f = MatchText.fold(text).split(separator: " ").map(String.init)
        guard let first = f.first else { return false }
        return noWords.contains(first) || (first == "do" && f.dropFirst().first == "not")
    }
}
