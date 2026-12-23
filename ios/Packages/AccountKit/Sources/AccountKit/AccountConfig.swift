import Foundation

/// What the build gave this app (docs/ACCOUNTS-SPEC.md 6.3): the project id, the iOS API key, this app's own Google client id and whether Sign in with
/// Apple is offered. `scripts/native/ios-accounts.mjs` writes them as build settings, the Info.plist surfaces them as five string keys, and
/// `init(info:)` reads them back. With the keys empty (the default build) there is no `AccountConfig`, and with no `AccountConfig` no account
/// object, view, request or string is ever made (K4, AC4). Anything malformed also gives nil: a half-configured build has no accounts rather than odd ones.
public struct AccountConfig: Equatable, Sendable {
    public let projectId: String
    public let apiKey: String
    /// This app's own iOS OAuth client (each app has one, 11.2). nil: email and password only.
    public let googleClientId: String?
    /// Sign in with Apple is offered (it must be whenever Google is, App Review 4.8).
    public let apple: Bool
    public let requireSignIn: Bool
    /// The bundle id, sent as X-Ios-Bundle-Identifier (6.4) and the audience of an Apple identity token (4.3).
    public let bundleId: String
    /// The Keychain access group private to this app (11.1), nil when the build did not name one.
    public let keychainGroup: String?

    public static let infoKeys = ["UpdraftAccountProjectId", "UpdraftAccountApiKey", "UpdraftAccountGoogleClientId", "UpdraftAccountApple", "UpdraftAccountRequireSignIn"]

    private static func matches(_ pattern: String, _ s: String) -> Bool { s.range(of: pattern, options: .regularExpression) != nil }
    public static func validProjectId(_ s: String) -> Bool { matches("^[a-z][a-z0-9-]{4,28}[a-z0-9]$", s) }
    public static func validApiKey(_ s: String) -> Bool { matches("^AIza[0-9A-Za-z_-]{35}$", s) }
    public static func validClientId(_ s: String) -> Bool { matches("^[0-9]{6,20}-[0-9a-z]{6,40}\\.apps\\.googleusercontent\\.com$", s) }

    public init?(projectId: String, apiKey: String, googleClientId: String?, apple: Bool, requireSignIn: Bool, bundleId: String, keychainGroup: String? = nil) {
        guard Self.validProjectId(projectId), Self.validApiKey(apiKey), !bundleId.isEmpty else { return nil }
        let gid = (googleClientId?.isEmpty ?? true) ? nil : googleClientId
        if let gid {
            guard Self.validClientId(gid) else { return nil }
            guard apple else { return nil }          // 11.3: Google on iOS needs Sign in with Apple (the validator says the same at build time)
        }
        self.projectId = projectId; self.apiKey = apiKey; self.googleClientId = gid; self.apple = apple
        self.requireSignIn = requireSignIn; self.bundleId = bundleId
        self.keychainGroup = (keychainGroup?.isEmpty ?? true) ? nil : keychainGroup
    }

    /// From the Info.plist dictionary. nil unless both the project id and the API key are present and well formed.
    public init?(info: [String: Any], bundleId: String) {
        func text(_ k: String) -> String { (info[k] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "" }
        func flag(_ k: String) -> Bool { ["yes", "true", "1"].contains(text(k).lowercased()) }
        let group = text("UpdraftAccountKeychainGroup")
        self.init(projectId: text("UpdraftAccountProjectId"), apiKey: text("UpdraftAccountApiKey"), googleClientId: text("UpdraftAccountGoogleClientId"),
                  apple: flag("UpdraftAccountApple"), requireSignIn: flag("UpdraftAccountRequireSignIn"), bundleId: bundleId, keychainGroup: group)
    }

    /// 4.2: the session may be sealed only in a Keychain group that the build named and that is not `sharedGroup`, the one the share extension (and the
    /// other Updraft app) reads. With no group named, the Keychain would pick the app's first group by itself, and for the guide that is the shared one:
    /// the refresh token would then be readable by an extension. A build like that gets no accounts at all (a half-configured build has none, K4).
    public func sealsPrivately(sharedGroup: String) -> Bool {
        guard let g = keychainGroup else { return false }
        return g != sharedGroup.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// `com.googleusercontent.apps.<the part of the client id before .apps.googleusercontent.com>`: the callback scheme of 11.2.
    public var googleRedirectScheme: String? {
        guard let id = googleClientId, let r = id.range(of: ".apps.googleusercontent.com") else { return nil }
        return "com.googleusercontent.apps." + id[id.startIndex..<r.lowerBound]
    }
    public var googleRedirectURI: String? { googleRedirectScheme.map { "\($0):/oauth2redirect" } }
}
