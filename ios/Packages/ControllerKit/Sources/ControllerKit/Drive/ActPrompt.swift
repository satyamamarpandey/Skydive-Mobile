import Foundation
import GuideCore
import GateKit

/// The Act prompt of the iPhone controller (docs/NATIVE-APPS-SPEC.md 4.14, 9; the PWA's `act` prompt from `shared/data/prompts.json`, plus
/// what is different on a pixel surface that is read by OCR and driven by a keyboard and a pointer). The prompt is advice: the gate is
/// the control (7.1). Nothing in it can grant anything, and the confirmation number is not in it, in any form.
public enum ActPrompt {
    /// What changes on iPhone. English, like the rest of the prompt; the user's language is a separate line (`Prompts.languageRule`).
    public static let iPhoneAddendum = """
    You are driving an iPhone through a Bluetooth keyboard and pointer. The screen is read by OCR, so the element table has only text rows (role "text"): no buttons, fields or switches are labelled, no password fields are marked, and no app name is given. A row is a place where text is, not a promise that it can be tapped.
    - Tap the row whose text names what you want (tap #N). Rows with no text near them cannot be targeted by name: you will be asked to confirm.
    - To switch app, use open "App" (from any screen) or press home. press recents shows the App Switcher. Only apps the user listed can be opened.
    - Every action asks the user first by default. Expect to be asked, and do not argue: write the command and wait.
    - Typing is slow and limited: text that needs capital letters or symbols may need the user's help. Keep typed text short.
    - You cannot see a password, a passcode, a payment sheet, Settings or a system alert: if one appears, the run is stopped for you. Do not try to get around it.
    - After open, press home or a tap that changes the screen a lot, end your turn: you get a new element table.
    - The task is done only when the screen shows it. Write done "summary" then.
    """

    /// The system prompt. Dry-run adds one line so the model plans without expecting results.
    public static func system(mode: DriveMode) -> String {
        var s = Prompts.system(.act) + "\n\n" + iPhoneAddendum
        if mode == .dryRun { s += "\n- This is a dry run: nothing you write is carried out. Plan every step you would take." }
        return s
    }

    /// What the model is told about permissions and the front app, as data (advisory; the gate decides).
    public static func access(registry: DeclaredRegistry, permissions: Permissions?, front: FrontApp) -> String {
        var parts: [String] = []
        if let p = permissions { parts.append(DeclaredPolicy(registry: registry).accessSummary(p)) } else { parts.append("Apps you may use: none.") }
        switch front {
        case .known(let id), .believed(let id): parts.append("The app in front is \(registry.label(id)).")
        case .unknown: parts.append("Which app is in front cannot be verified, so only open \"App\" and press home will run.")
        }
        return parts.joined(separator: " ")
    }

    /// The user message of one turn. A blocked screen (passcode, payment, Settings ...) is never described: the model gets the sentence
    /// that says it may only go home or open an app, and no text of the screen.
    public static func turn(task: String, frame: ScreenFrame, front: FrontApp, registry: DeclaredRegistry, permissions: Permissions?, turn: Int,
                            results: [String], notes: [String], language: String, blocked: Bool, unreadable: Bool = false, screens: SensitiveScreens = .shared) -> String {
        let label: String = {
            if blocked { return "a protected screen" }
            switch front { case .known(let id), .believed(let id): return registry.label(id); case .unknown: return "unknown" }
        }()
        // `unreadable`: no declared app is believed to be in front, or the person did not give it `read`. Like a blocked screen, it is not
        // described: no text of it reaches the model.
        let hidden = blocked || unreadable
        let info = ScreenInfo(kind: .phone, width: frame.table.frameWidth, height: frame.table.frameHeight, app: label, blocked: hidden,
                              redacted: frame.table.truncated, elements: hidden ? nil : frame.table.elements)
        return Prompts.turnMessage(TurnInput(task: task, screen: info, turn: turn, results: results, notes: notes, language: language,
                                             access: access(registry: registry, permissions: permissions, front: front)))
    }
}
