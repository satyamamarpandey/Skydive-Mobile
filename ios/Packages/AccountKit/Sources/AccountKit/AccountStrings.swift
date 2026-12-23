import Foundation

/// The words of the account screens. English only for now: the other languages show English here until a native reviewer has translated them
/// (ios/VERIFY-ON-MAC.md). Placeholders are `{name}`. Nothing here is built from a server answer: an error shows the catalogue sentence of its `AuthError`
/// and never the service's own words (AC6). The language of the *email* (verification, reset) is a different thing: it goes in `X-Firebase-Locale`.
public enum AccountStrings {
    public static let en: [String: String] = [
        "account.title": "Account",
        "account.about": "An Updraft account only identifies you: it stores your email address with the developer's sign-in service (Google Firebase). It does not sync, back up or unlock anything. Your API keys, permissions, workflows, activity log, screen content and speech stay on this device exactly as before.",
        "account.listening": "Updraft is not listening and does not act while this screen is open.",
        "account.neverAsk": "Updraft never asks for your password anywhere else.",
        "account.settings.signedOut": "Sign in or create an account",
        "account.signedInAs": "Signed in as {email}",
        "account.notVerified": "Not verified",
        "account.working": "Working...",
        "account.mode.signIn": "Sign in",
        "account.mode.signUp": "Create account",
        "account.email": "Email",
        "account.password": "Password",
        "account.password.show": "Show password",
        "account.password.hide": "Hide password",
        "account.password.advice": "Use a long phrase or a password manager. At least {min} characters.",
        "account.signIn.button": "Sign in",
        "account.signUp.button": "Create account",
        "account.forgot": "Forgot your password?",
        "account.reset.title": "Reset your password",
        "account.reset.send": "Send reset link",
        "account.reset.sent": "If an account exists for that address, we sent a reset link.",
        "account.reset.note": "The link opens a page of the sign-in service in your browser. You choose the new password there, never in Updraft.",
        "account.google": "Continue with Google",
        "account.or": "or",
        "account.continueWithout": "Continue without an account",
        "account.useEmail": "Use email",
        "account.onboarding.title": "Account (optional)",
        "account.onboarding.body": "You do not need an account to use Updraft. It only identifies you; nothing is synced or unlocked. You can add one later in Settings.",
        "account.pending.title": "Check your email",
        "account.pending.body": "We sent a link to {email}. Open it, then come back.",
        "account.pending.verified": "I have verified",
        "account.pending.resend": "Send again",
        "account.pending.another": "Use another address",
        "account.pending.another.note": "This deletes the account that was just made. Type its password to confirm.",
        "account.pending.still": "Not verified yet. Open the link in the email first.",
        "account.pending.sent": "Sent again.",
        "account.signOut": "Sign out",
        "account.changePassword": "Change password and sign out other devices",
        "account.password.current": "Current password",
        "account.password.new": "New password",
        "account.password.changed": "Password changed. Other devices were signed out.",
        "account.methods": "Sign-in methods",
        "account.method.password": "Password",
        "account.method.google": "Google",
        "account.method.apple": "Apple",
        "account.method.other": "Other",
        "account.method.notHere": "Not set on this device",
        "account.method.usedHere": "Used just now",
        "account.add.google": "Add Google",
        "account.add.apple": "Add Sign in with Apple",
        "account.add.password": "Add a password",
        "account.remove": "Remove",
        "account.link.added": "{method} was added to your account.",
        "account.link.removed": "{method} was removed from your account.",
        "account.apple.note": "An account made with Apple can be used on other devices only after you add a password to it.",
        "account.signOutEverywhere": "Signing out here leaves other devices signed in. To end every session of an account that has no password, delete the account; you can make a new one.",
        "account.notice.title": "This account already existed",
        "account.notice.body": "It was made on {date}. These are the ways to sign in to it now. If you did not make it, start fresh.",
        "account.notice.bodyNoDate": "It was made before you signed in here. These are the ways to sign in to it now. If you did not make it, start fresh.",
        "account.notice.mine": "It is mine",
        "account.notice.fresh": "Start fresh",
        "account.notice.fresh.body": "Start fresh deletes this account and makes a new one. Nothing on this device is touched.",
        "account.notice.reset": "Send me a reset link",
        "account.delete.title": "Delete account",
        "account.delete.body": "This deletes the account record: your email address, sign-in methods, identifiers and timestamps. Nothing on this device is touched: your API keys, permissions, workflows and activity log stay as they are.",
        "account.delete.confirmWith": "Confirm it is you first.",
        "account.delete.button": "Delete my account",
        "account.delete.done": "Your account was deleted.",
        "account.delete.offline": "Deleting an account needs a connection. Nothing on this device depends on it.",
        "account.delete.appleFailed": "Updraft could not revoke Sign in with Apple. You can remove it in Settings, your name, Sign-In & Security.",
        "account.reauth.done": "Confirmed. You have five minutes.",
        "account.wall.title": "Sign in to start",
        "account.wall.body": "This build asks you to sign in once before you start a task. Stop, settings, your data and deleting your account still work without it.",
        "account.err.network": "No connection to the sign-in service. Nothing was changed. Try again.",
        "account.err.credentials": "Email or password is incorrect.",
        "account.err.tooMany": "Too many attempts. Try again in a few minutes.",
        "account.err.emailExists": "Could not create the account. If you already have one, sign in or reset your password.",
        "account.err.invalidEmail": "That does not look like an email address.",
        "account.err.weakPassword": "Choose a longer password: at least 12 characters, not your email address and not a common password.",
        "account.err.notAllowed": "This sign-in method is not turned on for this app.",
        "account.err.freshSignIn": "Confirm it is you again first.",
        "account.err.sessionEnded": "You were signed out. Sign in again.",
        "account.err.alreadyLinked": "That account already belongs to another Updraft account.",
        "account.err.rejected": "The sign-in could not be checked. Nothing was changed.",
        "account.err.secondFactor": "This account uses two-step sign-in, which this version does not support yet.",
        "account.err.needsConfirmation": "An account with this email already exists. Sign in the way you did before, then add Google from the Account screen.",
        "account.err.cancelled": "Cancelled.",
        "account.err.notNow": "That did not start here, so it was ignored. Try again.",
        "account.err.lastMethod": "That is the only way to sign in to this account. Add another first.",
        "account.err.unavailable": "That is not available in this build.",
        "account.err.other": "Something went wrong. Nothing was changed.",
    ]

    public static func text(_ key: String, _ params: [String: String] = [:]) -> String {
        var s = en[key] ?? ""
        for (k, v) in params { s = s.replacingOccurrences(of: "{\(k)}", with: v) }
        return s
    }

    public static func errorText(_ e: AuthError) -> String { text(e.messageKey) }

    /// What is said of a sign-in method (a provider id of the service).
    public static func methodName(_ providerId: String) -> String {
        switch providerId {
        case "password": return text("account.method.password")
        case "google.com": return text("account.method.google")
        case "apple.com": return text("account.method.apple")
        default: return text("account.method.other")
        }
    }
}
