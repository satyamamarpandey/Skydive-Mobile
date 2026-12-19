import Foundation
import GuideCore
import GateKit
@preconcurrency import BridgeKit

/// Which rung of the typing ladder (spec 9.3) a text takes.
public enum TypingRoute: Equatable, Sendable {
    /// Rung 1: unshifted keys as key reports.
    case keys
    /// Rung 3: a keyboard-only profile the owner verified types Shift correctly; rung 2 is not used.
    case keysWithShift
    /// Rung 2: a local-only pasteboard item with a 10 s expiry, pasted with Cmd-V, then cleared. Needs a clearance (H5).
    case pasteboard
    /// Rung 4: the person types or dictates it.
    case user
}

public enum TypingLadder {
    /// The route for `text` given what is known about the setup. The session calls this before the gate, so that `DeviceContext.pasted` is
    /// true exactly for `.pasteboard` (pasted text always asks).
    public static func route(for text: String, profile: HidProfile, keyboardBoard: BoardProfile?, pasteboardAvailable: Bool = true) -> TypingRoute {
        guard !text.isEmpty, let kb = keyboardBoard, kb.hasKeyboard else { return .user }
        if allKeys(text, allowShift: false) { return .keys }
        if profile.typesShift(keyboardBoard: kb), allKeys(text, allowShift: true) { return .keysWithShift }
        if profile.pasteboardVerified, pasteboardAvailable { return .pasteboard }
        return .user
    }

    /// Every character is a key on the board's map, and (unless `allowShift`) none needs Shift. Enter and Tab are keys but never part of
    /// typed text: a newline can submit a form, and the gate judged a `type`, not a keypress.
    static func allKeys(_ text: String, allowShift: Bool) -> Bool {
        for c in text {
            if c == "\n" || c == "\t" || c == "\r" { return false }
            guard let k = KeyMap.usage(for: c) else { return false }
            if k.shift && !allowShift { return false }
        }
        return true
    }

    /// The `text` commands of at most 64 characters each.
    static func chunks(_ text: String) -> [String] {
        let chars = Array(text)
        return stride(from: 0, to: chars.count, by: BridgeProtocol.maxText).map { String(chars[$0..<min($0 + BridgeProtocol.maxText, chars.count)]) }
    }
}

/// `type "text"`. H5: never on a screen with a passcode, password or payment marker (9.4), and the pasteboard only for text the user
/// cleared. A failure at any step stops the typing where it is: nothing more is sent, and what was put on the pasteboard is cleared.
final class TypeAction {
    static let pasteSettleMs = 300.0
    let sender: Sender
    let planner: MovePlanner
    let frames: FrameProvider
    let clock: ControllerClock
    let screens: SensitiveScreens
    let pasteboard: PasteboardWriting?
    let clearance: PasteClearance
    var profile: HidProfile

    init(sender: Sender, planner: MovePlanner, frames: FrameProvider, clock: ControllerClock, screens: SensitiveScreens, pasteboard: PasteboardWriting?, clearance: PasteClearance, profile: HidProfile) {
        self.sender = sender; self.planner = planner; self.frames = frames; self.clock = clock; self.screens = screens
        self.pasteboard = pasteboard; self.clearance = clearance; self.profile = profile
    }

    var keyboardBoard: BoardProfile? { (sender.keyboard ?? sender.pointer).boardProfile }

    func run(text: String, scope: ActionScope) async -> ControllerFailure? {
        guard !text.isEmpty else { return .notSupported("nothing to type") }
        guard let frame = await planner.freshFrame(minSeq: -1, notBeforeMs: clock.nowMs - planner.config.maxFrameAgeMs) else { return .noFreshFrame }
        if screens.blocked(ocrText: frame.table.texts) != nil { return .screenChanged("a blocked screen is showing, so nothing is typed") }
        var route = TypingLadder.route(for: text, profile: profile, keyboardBoard: keyboardBoard, pasteboardAvailable: pasteboard != nil)
        if route == .keysWithShift {
            let fail = await typeKeys(text, scope: scope)
            // The board is built without `allow_shift`: it refused the whole text before typing anything. Next rung.
            guard case .rejected(let e)? = fail, case .shiftNotAllowed = e else { return fail }
            route = profile.pasteboardVerified && pasteboard != nil ? .pasteboard : .user
        }
        switch route {
        case .keys, .keysWithShift: return await typeKeys(text, scope: scope)
        case .pasteboard: return await paste(text, scope: scope)
        case .user: return .needsUser("Updraft cannot type this text on this setup (it needs Shift or characters with no key, and no verified route exists). Type it, or dictate it into the field.")
        }
    }

    private func typeKeys(_ text: String, scope: ActionScope) async -> ControllerFailure? {
        for (i, chunk) in TypingLadder.chunks(text).enumerated() {
            if i > 0, let f = frames.newest(), screens.blocked(ocrText: f.table.texts) != nil { return .screenChanged("a blocked screen appeared while typing") }
            if let fail = await sender.play(.text(chunk), scope: scope, settleMaxMs: Double(chunk.count * 20) + 1_000) { return fail }
        }
        return nil
    }

    private func paste(_ text: String, scope: ActionScope) async -> ControllerFailure? {
        guard let writer = pasteboard else { return .needsUser("the pasteboard is not available; type or dictate the text") }
        guard clearance.consume(text: text, nowMs: clock.nowMs) else {
            return .needsUser("this text was not confirmed for pasting; type or dictate it, or confirm it first")
        }
        guard let before = frames.newest() else { return .noFreshFrame }
        if let b = sender.blocker(for: Keys.tap(Keys.v, modifiers: Keys.leftGUI), scope: scope) { return b }
        guard writer.write(PasteboardItem(text: text)) else {
            return .needsUser("the system did not let Updraft write the pasteboard; type or dictate the text")
        }
        defer { writer.clear() }
        if let fail = await sender.play(Keys.tap(Keys.v, modifiers: Keys.leftGUI), scope: scope, settleMaxMs: 800) { return fail }
        await clock.sleep(ms: Self.pasteSettleMs)
        writer.clear()
        guard let after = await frames.next(after: before.seq, capturedAtOrAfterMs: clock.nowMs - Self.pasteSettleMs, timeoutMs: planner.config.frameWaitMs) else { return .noFreshFrame }
        if !FrameDiff.changed(before, after, minFraction: 0.001) { return .noEffect("the paste changed nothing on the screen") }
        return nil
    }
}
