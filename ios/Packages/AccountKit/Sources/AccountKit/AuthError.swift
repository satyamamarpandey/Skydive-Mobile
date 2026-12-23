import Foundation

/// Every way an account step can fail, as a closed set. The person is shown the catalogue sentence of `messageKey`; the server's own words are never
/// shown, logged or kept (AC6, T4), so an error can carry no token, code or address.
public enum AuthError: Error, Equatable, Sendable {
    /// No connection, a timeout or a server error (5xx). Never changes the signed-in state.
    case network
    /// 3.2: wrong password, unknown address, disabled account: one sentence for all of them.
    case credentials
    /// `TOO_MANY_ATTEMPTS_TRY_LATER` or the local limiter: try again after `waitMs`.
    case tooManyAttempts(waitMs: Double)
    case emailExists
    case invalidEmail
    case weakPassword
    case operationNotAllowed
    /// `CREDENTIAL_TOO_OLD_LOGIN_AGAIN`: sign in once more, then retry (AC9).
    case needsFreshSignIn
    /// The refresh token or the account is definitively gone (`TOKEN_EXPIRED`, `USER_DISABLED`, `USER_NOT_FOUND`, `INVALID_REFRESH_TOKEN`): sign out locally.
    case sessionEnded
    /// `FEDERATED_USER_ID_ALREADY_LINKED` or the same address on another account while linking.
    case alreadyLinked
    /// The service refused the Google or Apple token, or a token did not pass 4.3.
    case rejectedSignIn
    /// 3.8: the account has a second factor and this version does not support it yet.
    case secondFactorUnsupported
    /// 3.4 step 1: an account with this address exists and the provider is not trusted for it. Nothing was linked.
    case needsConfirmation
    case cancelled
    /// The latch was not held, the flow was not started by this app instance, or it is older than 10 minutes (AC7, AC8).
    case notAllowedNow
    /// Last sign-in method: refused locally (3.5).
    case lastMethod
    /// A step of the account that this phone cannot take (no configuration, no Apple entitlement).
    case unavailable
    case other

    public var messageKey: String {
        switch self {
        case .network: return "account.err.network"
        case .credentials: return "account.err.credentials"
        case .tooManyAttempts: return "account.err.tooMany"
        case .emailExists: return "account.err.emailExists"
        case .invalidEmail: return "account.err.invalidEmail"
        case .weakPassword: return "account.err.weakPassword"
        case .operationNotAllowed: return "account.err.notAllowed"
        case .needsFreshSignIn: return "account.err.freshSignIn"
        case .sessionEnded: return "account.err.sessionEnded"
        case .alreadyLinked: return "account.err.alreadyLinked"
        case .rejectedSignIn: return "account.err.rejected"
        case .secondFactorUnsupported: return "account.err.secondFactor"
        case .needsConfirmation: return "account.err.needsConfirmation"
        case .cancelled: return "account.err.cancelled"
        case .notAllowedNow: return "account.err.notNow"
        case .lastMethod: return "account.err.lastMethod"
        case .unavailable: return "account.err.unavailable"
        case .other: return "account.err.other"
        }
    }

    /// Maps the `error.message` of Identity Toolkit and Secure Token (the part before " : ") to the closed set. Anything unknown is `.other`.
    static func fromServer(code raw: String, status: Int) -> AuthError {
        let code = raw.components(separatedBy: " : ")[0].trimmingCharacters(in: .whitespaces)
        switch code {
        case "INVALID_LOGIN_CREDENTIALS", "EMAIL_NOT_FOUND", "INVALID_PASSWORD", "USER_DISABLED", "INVALID_EMAIL_OR_PASSWORD": return .credentials
        case "TOO_MANY_ATTEMPTS_TRY_LATER": return .tooManyAttempts(waitMs: AttemptLimiter.tooManyPauseMs)
        case "EMAIL_EXISTS": return .emailExists
        case "INVALID_EMAIL", "MISSING_EMAIL": return .invalidEmail
        case "WEAK_PASSWORD", "PASSWORD_DOES_NOT_MEET_REQUIREMENTS", "MISSING_PASSWORD": return .weakPassword
        case "OPERATION_NOT_ALLOWED", "ADMIN_ONLY_OPERATION": return .operationNotAllowed
        case "CREDENTIAL_TOO_OLD_LOGIN_AGAIN": return .needsFreshSignIn
        case "TOKEN_EXPIRED", "USER_NOT_FOUND", "INVALID_REFRESH_TOKEN": return .sessionEnded
        case "FEDERATED_USER_ID_ALREADY_LINKED", "PROVIDER_ALREADY_LINKED": return .alreadyLinked
        case "INVALID_IDP_RESPONSE", "INVALID_SESSION_ID": return .rejectedSignIn
        default: return status >= 500 ? .network : .other
        }
    }

    /// True when the failure says the account itself is gone, not that the network is: the session ends (2.2, 3.7).
    public var isDefinitiveSessionLoss: Bool { self == .sessionEnded }
}
