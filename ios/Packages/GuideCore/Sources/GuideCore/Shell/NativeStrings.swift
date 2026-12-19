import Foundation

// The text of the native app: the 14 PWA catalogs (validated, unchanged), with the "browser" strings replaced for each
// language (`NativeOverrides`), plus the keys that only the iOS app has (`ios.*`, English here; the other languages show
// English for these until a native reviewer has translated them, see VERIFY-ON-MAC.md).

public enum NativeStrings {
    /// Keys the iOS app adds. Placeholders are `{name}`; `count` picks a plural form where the value is a plural (none yet).
    public static let added: [String: String] = [
        // onboarding
        "ios.onboarding.welcome.title": "Updraft Guide",
        "ios.onboarding.welcome.body": "Ask how to do something on your iPhone. Updraft looks at your screen while you broadcast it and tells you, by voice and in words, what to tap next. It never taps, types or opens anything for you.",
        "ios.onboarding.privacy.title": "What leaves your iPhone",
        "ios.onboarding.privacy.body": "Screen pictures go to the AI provider you choose, only during a session you start, and are deleted when it ends. Nothing is sent to the developer of Updraft. There is no analytics.",
        "ios.onboarding.provider.title": "Choose an AI provider",
        "ios.onboarding.provider.body": "The demo works offline with no key. For real answers pick a provider and paste your own key; it stays in the iOS Keychain on this iPhone.",
        "ios.onboarding.ready.title": "Ready",
        "ios.onboarding.ready.body": "Try it on a screenshot first, or start a guide session. You can change everything later in Settings.",
        "ios.onboarding.next": "Continue",
        "ios.onboarding.back": "Back",
        "ios.onboarding.finish": "Start using Updraft",
        // consent
        "ios.consent.title": "Send to {host}?",
        "ios.consent.body": "Updraft will send your question and screen pictures to {host}. A broadcast shows everything on your screen, including notifications and other people's messages. Turn on a Focus mode first if that matters.",
        "ios.consent.bodyLocalServer": "Updraft will send your question and screen pictures to {host}, a server on this iPhone. Whichever app is listening at that address receives them, so use this only with a server app you trust and keep it running. A broadcast shows everything on your screen, including notifications and other people's messages.",
        "ios.consent.allow": "Allow {host}",
        // said in place of a web address the guide was not asked about (LinkGuard)
        "ios.guide.linkWord": "a web address",
        "ios.consent.decline": "Not now",
        "ios.consent.broadcast.title": "Start this session?",
        "ios.consent.broadcast.body": "While the broadcast runs, everything on your screen can be sent to {host}: notifications, messages from other people, passwords you type. A Focus mode helps. You can stop at any time from the red status bar, Control Center, or this app.",
        "ios.consent.broadcast.bodyLocal": "While the broadcast runs, Updraft can see everything on your screen: notifications, messages from other people, passwords you type. With this provider nothing leaves your iPhone. A Focus mode helps. You can stop at any time from the red status bar, Control Center, or this app.",
        "ios.consent.broadcast.start": "I understand, start",
        // settings
        "ios.settings.title": "Settings",
        "ios.settings.provider": "AI provider",
        "ios.settings.model": "Model (optional)",
        "ios.settings.key": "API key",
        "ios.settings.keyPlaceholder": "Paste your key",
        "ios.settings.saveKey": "Save key",
        "ios.settings.forgetKey": "Forget key",
        "ios.settings.keySaved": "A key is saved on this iPhone.",
        "ios.settings.keyForgotten": "Key forgotten.",
        "ios.settings.keyEmpty": "Paste a key first.",
        "ios.settings.keyInvalid": "That does not look like a key. Check for spaces or line breaks.",
        "ios.settings.keychainFailed": "The Keychain refused the change. Unlock the iPhone and try again.",
        "ios.settings.needsNoKey": "This provider needs no key.",
        "ios.settings.baseUrl": "Server address",
        "ios.settings.baseUrlInvalid": "Only a server on this device is allowed: http://localhost or http://127.0.0.1.",
        "ios.settings.language": "Language",
        "ios.settings.languageAuto": "Same as the iPhone",
        "ios.settings.pacing": "How often to look",
        "ios.settings.pacing.onRequest": "When I ask (default)",
        "ios.settings.pacing.followMe": "Follow me: look when the screen settles",
        "ios.settings.voice": "Voice in the session",
        "ios.settings.consents": "Allowed hosts",
        "ios.settings.noConsents": "No host is allowed yet. You are asked before the first picture is sent.",
        "ios.settings.revoke": "Stop allowing {host}",
        "ios.settings.resetAll": "Forget all keys and allowed hosts",
        // explain a screenshot
        "ios.explain.title": "Explain a screenshot",
        "ios.explain.pick": "Choose a screenshot",
        "ios.explain.paste": "Paste",
        "ios.explain.question": "What do you want to know?",
        "ios.explain.defaultQuestion": "What should I do on this screen?",
        "ios.explain.ask": "Explain",
        "ios.explain.cancel": "Cancel",
        "ios.explain.thinking": "Looking at the screenshot…",
        "ios.explain.needKey": "Add a key for {provider} in Settings first.",
        "ios.explain.noImage": "Choose or paste a screenshot first.",
        "ios.explain.imageTooBig": "That picture is too large to send. Try a smaller one.",
        "ios.explain.noAnswer": "The model did not give an answer. Try asking again.",
        "ios.explain.failed": "Could not get an answer: {reason}",
        "ios.explain.save": "Save this answer",
        "ios.explain.saved": "Saved",
        "ios.explain.refusedLines": "Some lines were ignored because Updraft Guide only explains.",
        "ios.explain.step": "Step {n}",
        // saved answers
        "ios.saved.title": "Saved answers",
        "ios.saved.empty": "Nothing saved yet. Saved answers keep the words only, never the screenshot.",
        "ios.saved.delete": "Delete",
        "ios.saved.deleteAll": "Delete all",
        // where the thing is (spoken and written; 3 x 3 grid)
        "ios.where.topLeft": "at the top left",
        "ios.where.top": "near the top",
        "ios.where.topRight": "at the top right",
        "ios.where.left": "on the left",
        "ios.where.middle": "in the middle of the screen",
        "ios.where.right": "on the right",
        "ios.where.bottomLeft": "at the bottom left",
        "ios.where.bottom": "near the bottom",
        "ios.where.bottomRight": "at the bottom right",
        "ios.where.withNoun": "the {label} {noun}, {place}",
        "ios.where.withLabel": "{label}, {place}",
        "ios.where.placeOnly": "That spot is {place}",
        // a guide session
        "ios.session.title": "Guide session",
        "ios.session.goal": "What do you want to do?",
        "ios.session.start": "Start",
        "ios.session.stop": "Stop",
        "ios.session.next": "Next",
        "ios.session.repeat": "Repeat",
        "ios.session.state.idle": "Ready",
        "ios.session.state.awaitingConsent": "Waiting for your permission",
        "ios.session.state.readyToBroadcast": "Start the broadcast, then switch to the other app",
        "ios.session.state.waiting": "Waiting for the next screen",
        "ios.session.state.thinking": "Looking at your screen…",
        "ios.session.state.speaking": "Speaking",
        "ios.session.state.paused": "Paused",
        "ios.session.state.ended": "Finished",
        "ios.session.end.done": "Done.",
        "ios.session.end.user": "Stopped.",
        "ios.session.end.frameCap": "That was {count} screens, the most one session sends. I am stopping here.",
        "ios.session.end.timeCap": "That was {count} minutes, the longest one session runs. I am stopping here.",
        "ios.session.end.broadcast": "The broadcast ended, so the session ended too.",
        "ios.session.end.error": "The session stopped: {reason}",
        "ios.session.openToContinue": "Open Updraft to continue",
        "ios.session.focusTip": "Tip: turn on a Focus mode so notifications do not appear in the pictures.",
        "ios.session.noReply": "I could not see an answer on that screen. Say next to try again.",
        "ios.session.stepNumber": "Step {n}",
        // saying things to the session
        "ios.voice.phrases.next": "next|what now|what next|continue|go on|done that",
        "ios.voice.phrases.repeat": "repeat|say that again|again|what did you say|repeat that",
        "ios.voice.phrases.stop": "stop|cancel|end|quit|that is all|that's all|stop guide",
        // speech recognition
        "ios.speech.disclosure.title": "Use Apple's speech service?",
        "ios.speech.disclosure.body": "Your language cannot be recognised on this iPhone alone. If you allow it, iOS sends the audio of what you say to Apple to turn it into text. Updraft does not receive the audio. You can type instead.",
        "ios.speech.allow": "Allow for voice input",
        "ios.speech.decline": "Type instead",
        // the Live Activity and the Dynamic Island
        "ios.activity.needsHost": "Open Updraft to allow {host}",
        "ios.activity.needsStart": "Open Updraft to start",
        "ios.activity.listening": "Listening",
        // Shortcuts, Siri and the Action Button
        "ios.intent.needsOnboarding": "Open Updraft once to set it up, then try again.",
        "ios.intent.needsConsent": "Open Updraft and allow {host} first. Nothing was sent.",
        "ios.intent.start.title": "Start a guide with this goal?",
        "ios.intent.start.body": "A Shortcut or Siri asked Updraft to guide you with the goal below. Nothing has started and the microphone is off. Updraft starts only when you tap Start.",
        "ios.intent.start.allow": "Start",
        "ios.intent.noSession": "No guide session is running.",
        "ios.intent.emptyGoal": "Say what you want to do first.",
        "ios.intent.explainFailed": "Updraft could not explain that picture.",
        // Control Center
        "ios.control.title": "Updraft Guide",
        "ios.control.on": "Guide is on",
        "ios.control.off": "Start a guide",
        // the share sheet
        "ios.share.title": "Explain with Updraft",
        "ios.share.needsOnboarding": "Open Updraft once to set it up, then share the picture again.",
        "ios.share.close": "Close",
        "ios.share.loading": "Reading the picture…",
        "ios.share.notAnImage": "That is not a picture Updraft can read.",
        "ios.share.noteConsent": "Nothing is sent until you allow this host.",
        // the floating pointer window
        "ios.settings.pip": "Pointer window (Picture in Picture)",
        "ios.settings.pip.note": "Shows the marked picture in a small floating window while a session runs, so you can see where to look without leaving the other app. Off by default.",
    ]

    /// English as the native app has it: the PWA catalog, then the `ios.*` keys, then the English overrides.
    public static let english: [String: CatalogValue] = {
        var out = I18n.english
        for (k, v) in added { out[k] = .text(v) }
        for (k, v) in NativeOverrides.byLanguage["en"] ?? [:] { out[k] = .text(v) }
        return out
    }()

    /// The text keys of `added` that a native translation may replace later.
    public static let addedKeys: Set<String> = Set(added.keys)
}

extension Localizer {
    /// The localizer the iOS app uses for `tag`: the validated PWA catalog, then the validated native overrides on top;
    /// anything missing falls back to the native English. Never throws; an unsupported tag gives English.
    public static func native(_ tag: String) -> Localizer {
        let t = I18n.supported.contains(tag) ? tag : "en"
        let base = I18n.loadLocale(t)
        var catalog = base.catalog
        var dropped = base.dropped
        for (k, v) in NativeOverrides.byLanguage[t] ?? [:] {
            // validate against the English reference the override replaces, so a lost {host} cannot slip through
            let one = JSONValue.object([JSONMember(key: k, value: .string(v))])
            let r = I18n.validateCatalog(one, against: NativeStrings.english)
            if let c = r.catalog[k] { catalog[k] = c } else { dropped.append(k) }
        }
        return Localizer(tag: t, catalog: catalog, dropped: dropped, fallback: NativeStrings.english)
    }
}
