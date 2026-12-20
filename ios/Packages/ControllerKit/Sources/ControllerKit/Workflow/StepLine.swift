import Foundation
import GuideCore
import GateKit

// The one command line of a workflow step (docs/NATIVE-APPS-SPEC.md 4.11, 4.13). The grammar of a step is the native grammar's, cut down to what
// can be repeated safely on a screen that is read by OCR:
//
//   tap "Name"  double "Name"  long "Name"  focus "Name"     a visible name, resolved on the live screen when the step runs
//   type "text"          the one place `{{key}}` may appear (4.11)
//   open "App"           press KEY (including home and recents)           scroll up|down [PIXELS]
//   wait MS              waitfor "text" MS                                  expect "text"
//
// No `#N` (element numbers belong to one screenshot), no coordinates, no `drag`, and none of the verbs that only speak or draw. A line that is not
// one of these is refused when the workflow is saved or imported, not when it runs.

public struct StepLineProblem: Error, Equatable, Sendable {
    public var message: String
    public init(_ m: String) { message = m }
}

public enum StepLine: Equatable, Sendable {
    case waitFor(text: String, ms: Int)
    case expect(text: String)
    case wait(ms: Int)
    case byName(verb: Verb, name: String)
    /// `type`, `open`, `press` (a key) and `scroll`; parsed by GuideCore's `parseLine` with the native grammar.
    case command(Command)

    /// The line in canonical form: what `parse` accepts, written one way.
    public var canonical: String {
        switch self {
        case .waitFor(let t, let ms): return "waitfor \(quote(t)) \(ms)"
        case .expect(let t): return "expect \(quote(t))"
        case .wait(let ms): return "wait \(ms)"
        case .byName(let v, let n): return "\(v.rawValue) \(quote(n))"
        case .command(let c):
            switch c.verb {
            case .type: return "type \(quote(c.args.text ?? ""))"
            case .open: return "open \(quote(c.args.name ?? ""))"
            case .press: return "press \(c.args.key ?? "")"
            case .scroll:
                let dy = c.args.dy ?? 0
                return "scroll \(dy < 0 ? "up" : "down") \(Int(abs(dy)))"
            default: return c.raw
            }
        }
    }

    /// The verb, for the audit log and the step list.
    public var verbName: String {
        switch self {
        case .waitFor: return "waitfor"
        case .expect: return "expect"
        case .wait: return "wait"
        case .byName(let v, _): return v.rawValue
        case .command(let c): return c.verb.rawValue
        }
    }

    /// An observation (it reads the screen, never acts): `wait`, `waitfor` and `expect`.
    public var isObservation: Bool {
        switch self { case .waitFor, .expect, .wait: return true; default: return false }
    }

    /// The step is allowed in whichever app is in front: the one that opens an app or leaves it.
    public var leavesTheApp: Bool {
        switch self {
        case .command(let c): return c.verb == .open || (c.verb == .press && (c.args.key == "home" || c.args.key == "recents"))
        default: return false
        }
    }

    public static func parse(_ line: String) -> Result<StepLine, StepLineProblem> {
        func fail(_ m: String) -> Result<StepLine, StepLineProblem> { .failure(StepLineProblem(m)) }
        guard WorkflowText.isCleanLine(line, max: WorkflowLimits.maxLine) else { return fail("the line is empty, longer than \(WorkflowLimits.maxLine) characters, or has characters that cannot be seen") }
        let raw = cleanLine(line)
        let scalars = Array(raw.unicodeScalars)
        var i = 0
        while i < scalars.count, (scalars[i].value >= 0x61 && scalars[i].value <= 0x7A) || (scalars[i].value >= 0x41 && scalars[i].value <= 0x5A) || scalars[i] == "_" { i += 1 }
        guard i > 0 else { return fail("a step starts with a verb") }
        if i < scalars.count, (scalars[i].value >= 0x30 && scalars[i].value <= 0x39) { return fail("a step starts with a verb") }
        let word = String(String.UnicodeScalarView(scalars[0..<i])).lowercased()
        let rest = String(String.UnicodeScalarView(scalars[i...])).trimmingCharacters(in: .whitespaces)
        let isType = (Verb.aliases[word] ?? Verb(rawValue: word)) == .type

        // `{{key}}` is for the quoted text of `type` and nowhere else: not in another verb, not in the part of the line outside the quotes.
        if raw.contains("{{") {
            guard isType else { return fail("{{input}} can only be used inside the quoted text of type") }
            guard let q = takeQuoted(rest), !rest.hasPrefix("{{"), !q.remainder.contains("{{") else { return fail("{{input}} can only be used inside the quoted text of type") }
            let head = rest.firstIndex(of: "\"").map { String(rest[..<$0]) } ?? rest
            if head.contains("{{") { return fail("{{input}} can only be used inside the quoted text of type") }
        }

        switch word {
        case "waitfor":
            guard let q = takeQuoted(rest) else { return fail("waitfor needs \"text\" MS") }
            let text = q.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty, text.utf16.count <= WorkflowLimits.maxText, WorkflowText.isClean(text) else { return fail("waitfor needs a visible text of at most \(WorkflowLimits.maxText) characters") }
            var ms = WorkflowLimits.defaultWaitForMs
            if !q.remainder.isEmpty {
                guard let n = Double(q.remainder), n.isFinite, n >= 0, n < 1e9 else { return fail("waitfor needs \"text\" MS") }
                ms = Int((n + 0.5).rounded(.down))
            }
            return .success(.waitFor(text: text, ms: min(max(0, ms), WorkflowLimits.maxWaitForMs)))
        case "expect":
            guard let q = takeQuoted(rest), q.remainder.isEmpty else { return fail("expect needs \"text\"") }
            let text = q.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty, text.utf16.count <= WorkflowLimits.maxText, WorkflowText.isClean(text) else { return fail("expect needs a visible text of at most \(WorkflowLimits.maxText) characters") }
            return .success(.expect(text: text))
        default: break
        }

        guard let verb = Verb.aliases[word] ?? Verb(rawValue: word) else { return fail("\"\(UTF16Text.prefix(word, 20))\" is not a verb Updraft knows") }
        switch verb {
        case .tap, .double, .long, .focus:
            guard rest.hasPrefix("\""), let q = takeQuoted(rest), q.remainder.isEmpty else { return fail("\(verb.rawValue) needs the visible name in quotes, like \(verb.rawValue) \"Search\" (numbers and positions are not saved)") }
            let name = q.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty, name.utf16.count <= WorkflowLimits.maxText, WorkflowText.isClean(name) else { return fail("the name is empty or too long") }
            return .success(.byName(verb: verb, name: name))
        case .wait, .type, .open, .press, .scroll:
            guard case .command(let c)? = parseLine(raw, ParseOptions(elements: nil, bounds: nil, native: true)) else {
                if case .error(let e)? = parseLine(raw, ParseOptions(elements: nil, bounds: nil, native: true)) { return fail(e.message) }
                return fail("not a command")
            }
            switch verb {
            case .wait: return .success(.wait(ms: Int(c.args.ms ?? 0)))
            case .type:
                guard c.args.element == nil, let t = c.args.text else { return fail("type needs \"text\"") }
                guard WorkflowText.isClean(t.replacingOccurrences(of: "\n", with: "").replacingOccurrences(of: "\t", with: "")) else { return fail("the text has characters that cannot be seen") }
                if let bad = Placeholders.problem(in: t) { return fail(bad) }
                return .success(.command(c))
            case .open:
                guard let n = c.args.name, !n.isEmpty, WorkflowText.isClean(n), n.utf16.count <= 60 else { return fail("open needs \"App\"") }
                return .success(.command(c))
            case .press:
                guard c.args.element == nil, let k = c.args.key else { return fail("press needs a key") }
                _ = k
                return .success(.command(c))
            case .scroll:
                let dir = rest.split(separator: " ").first.map { String($0).lowercased() } ?? ""
                guard dir == "up" || dir == "down" else { return fail("scroll up or scroll down (positions are not saved)") }
                var c2 = c
                c2.args.dy = max(1, min(4_000, abs(c.args.dy ?? 300))) * (dir == "up" ? -1 : 1)
                return .success(.command(c2))
            default: return fail("not allowed")
            }
        default:
            return fail("\(verb.rawValue) cannot be a workflow step")
        }
    }
}

/// `{{key}}`: a placeholder in the text of a `type` step.
public enum Placeholders {
    /// The keys named in `text`, in order; nil when a `{{` is not a well-formed `{{key}}` (the whole text is then refused).
    public static func keys(in text: String) -> [String]? {
        var out: [String] = []
        let s = Array(text.unicodeScalars)
        var i = 0
        while i < s.count {
            if s[i] == "{", i + 1 < s.count, s[i + 1] == "{" {
                var j = i + 2
                var key = String.UnicodeScalarView()
                while j < s.count, s[j] != "}", key.count <= 21 { key.append(s[j]); j += 1 }
                guard j + 1 < s.count, s[j] == "}", s[j + 1] == "}", WorkflowLimits.isValidKey(String(key)) else { return nil }
                out.append(String(key))
                i = j + 2
            } else { i += 1 }
        }
        return out
    }

    static func problem(in text: String) -> String? { keys(in: text) == nil ? "a {{ in the text is not {{key}} with a key of lower-case letters, digits and _" : nil }

    /// One pass over `template`: each `{{key}}` becomes the value, and what was put in is never read again. The values are not parsed as
    /// anything: this runs on the argument of an already parsed `type` command, so a value cannot add a verb, a target or a quote.
    public static func substitute(_ template: String, _ values: [String: String]) -> String {
        let s = Array(template.unicodeScalars)
        var out = String.UnicodeScalarView()
        var i = 0
        while i < s.count {
            if s[i] == "{", i + 1 < s.count, s[i + 1] == "{" {
                var j = i + 2
                var key = String.UnicodeScalarView()
                while j < s.count, s[j] != "}" { key.append(s[j]); j += 1 }
                if j + 1 < s.count, s[j] == "}", s[j + 1] == "}", let v = values[String(key)] { out.append(contentsOf: v.unicodeScalars); i = j + 2; continue }
            }
            out.append(s[i]); i += 1
        }
        return String(out)
    }
}
