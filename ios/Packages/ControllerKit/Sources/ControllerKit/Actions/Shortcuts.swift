import Foundation
@preconcurrency import BridgeKit

/// The keyboard shortcuts of 9.3, the fast path for system navigation. The spec names the Full Keyboard Access ones (Fn-H, Fn-Up) and
/// Cmd-Space. The `key` command carries the USB modifier bitmap, which has no Fn, so Fn-H and Fn-Up cannot be sent; the table uses the
/// hardware-keyboard shortcuts iOS documents instead (Cmd-H, Cmd-Tab) and the consumer-page Home. Which of them work on the owner's
/// iPhone is a device item (9.7); `HidProfile.homeKey` selects.
enum Shortcut: Equatable {
    case home
    case appSwitcher
    case spotlight
    case back
}

enum Keys {
    static let leftGUI: UInt8 = 0x08
    static let enter: UInt8 = 0x28, escape: UInt8 = 0x29, backspace: UInt8 = 0x2A, tab: UInt8 = 0x2B, space: UInt8 = 0x2C
    static let right: UInt8 = 0x4F, left: UInt8 = 0x50, down: UInt8 = 0x51, up: UInt8 = 0x52
    static let h: UInt8 = 0x0B, v: UInt8 = 0x19, leftBracket: UInt8 = 0x2F

    static func tap(_ usage: UInt8, modifiers: UInt8 = 0) -> BridgeCommand { .key(modifiers: modifiers, usage: usage, action: .tap) }

    /// The key a `press` names (`validKeys` of GuideCore), as a key report; `home` and `back` are shortcuts, not plain keys.
    static func command(forKey name: String) -> BridgeCommand? {
        switch name {
        case "enter": return tap(enter)
        case "escape": return tap(escape)
        case "backspace": return tap(backspace)
        case "tab": return tap(tab)
        case "space": return tap(space)
        case "right": return tap(right)
        case "left": return tap(left)
        case "down": return tap(down)
        case "up": return tap(up)
        default: return nil
        }
    }

    static func steps(for shortcut: Shortcut, profile: HidProfile) -> [BridgeCommand] {
        switch shortcut {
        case .home: return [profile.homeKey == .consumerHome ? .consumer(.home) : tap(h, modifiers: leftGUI)]
        case .appSwitcher: return [tap(tab, modifiers: leftGUI)]
        case .spotlight: return [tap(space, modifiers: leftGUI)]
        case .back: return [tap(leftBracket, modifiers: leftGUI)]
        }
    }
}
