import Foundation

// Model providers: where a request may go, what it looks like on the wire, and how a streamed answer is read
// (ported from js/providers.js). This file builds requests and parses bytes; it opens no connection. The app does the
// HTTPS call with `URLSession` and feeds the response bytes back in.

public struct ProviderInfo: Equatable, Sendable {
    public let id: String
    public let label: String
    public let needsKey: Bool
    public let defaultModel: String
    public let base: String?
    public let images: Bool
    public let local: Bool
    public let builtin: Bool
    public let keyUrl: String?
}

public enum Providers {
    /// The provider table of the PWA, unchanged (the golden files are recorded against it). `nano` is the Chrome built-in
    /// model: it is listed so the parity tests pass, and an iOS build never offers it. DeepSeek, Vercel and Azure are
    /// added to this table when the app shell needs them (they are OpenAI-compatible: same encoder).
    public static let table: [String: ProviderInfo] = {
        func p(_ id: String, _ label: String, needsKey: Bool, model: String, base: String? = nil, images: Bool = true, local: Bool = false, builtin: Bool = false, keyUrl: String? = nil) -> ProviderInfo {
            ProviderInfo(id: id, label: label, needsKey: needsKey, defaultModel: model, base: base, images: images, local: local, builtin: builtin, keyUrl: keyUrl)
        }
        let all = [
            p("demo", "Demo (offline, no key)", needsKey: false, model: "scripted"),
            p("openai", "OpenAI", needsKey: true, model: "gpt-4o-mini", base: "https://api.openai.com/v1", keyUrl: "https://platform.openai.com/api-keys"),
            p("anthropic", "Anthropic", needsKey: true, model: "claude-haiku-5-5", base: "https://api.anthropic.com/v1", keyUrl: "https://console.anthropic.com/settings/keys"),
            p("gemini", "Google Gemini", needsKey: true, model: "gemini-2.5-flash", base: "https://generativelanguage.googleapis.com/v1beta", keyUrl: "https://aistudio.google.com/apikey"),
            p("openrouter", "OpenRouter", needsKey: true, model: "anthropic/claude-haiku-5.5", base: "https://openrouter.ai/api/v1", keyUrl: "https://openrouter.ai/keys"),
            p("ollama", "Ollama (local)", needsKey: false, model: "qwen2.5vl", base: "http://localhost:11434/v1", local: true),
            p("nano", "On this device (Chrome built-in AI)", needsKey: false, model: "gemini-nano", images: false, local: true, builtin: true),
            p("custom", "Local OpenAI-compatible server (this device)", needsKey: false, model: "", base: "http://localhost:1234/v1", local: true),
        ]
        return Dictionary(uniqueKeysWithValues: all.map { ($0.id, $0) })
    }()

    /// The provider's name for people: hosted providers are proper nouns, the descriptive ones are translated.
    public static func label(_ id: String, _ l: Localizer = .english) -> String {
        guard let p = table[id] else { return id }
        return ["demo", "ollama", "custom", "nano"].contains(id) ? l.t("providers.\(id)") : p.label
    }

    /// Where each provider sends what, for the disclosure before the first request.
    public static func egress(_ provider: String, _ baseUrl: String, camera: Bool = false, _ l: Localizer = .english) -> String {
        guard let p = table[provider], provider != "demo" else { return l.t("egress.demo") }
        if p.builtin { return l.t("egress.nano") }
        let host = safeHost(baseUrl.isEmpty ? (p.base ?? "") : baseUrl)
        return l.t(camera ? "egress.camera" : "egress.remote", ["host": host])
    }

    /// The host (with a non-default port) of a URL, or the text itself when it is not a URL.
    public static func safeHost(_ url: String) -> String {
        if let u = ParsedURL(url) { return u.host }
        return url
    }

    /// The host a provider request would go to (what consent is bound to).
    public static func providerHost(_ provider: String, _ baseUrl: String) -> String {
        safeHost(baseUrl.isEmpty ? (table[provider]?.base ?? "") : baseUrl)
    }

    /// True when the URL is plain http to localhost or 127.0.0.1 (a server on this device).
    public static func isLocalUrl(_ base: String) -> Bool {
        guard let u = ParsedURL(base) else { return false }
        return u.scheme == "http" && (u.hostname == "localhost" || u.hostname == "127.0.0.1") && u.username.isEmpty && u.password.isEmpty
    }

    public struct AddressError: Error, Equatable, CustomStringConvertible {
        public let description: String
    }

    /// A request can only go to the fixed address of a hosted provider, or to a server on this device. Throws otherwise.
    public static func assertBaseUrl(_ provider: String, _ base: String) throws {
        guard let p = table[provider] else { throw AddressError(description: "Unknown provider \(provider)") }
        if p.local {
            if !isLocalUrl(base) { throw AddressError(description: "Only a server on this device is allowed (http://localhost or http://127.0.0.1).") }
            return
        }
        var trimmed = base
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        if p.base == nil || !exactlyEqual(trimmed, p.base!) { throw AddressError(description: "This provider's address cannot be changed.") }
    }

    /// The address rules above are decided by `ParsedURL`, but the connection is opened by Foundation's `URL`, which reads some
    /// strings differently (a backslash, a tab inside the host, user info). A request is built only when both agree on scheme,
    /// host and port and there is no user info, so no spelling can pass the check as "localhost" and connect somewhere else.
    static func assertSameTarget(_ url: String, as base: String) throws {
        let refused = AddressError(description: "The address is not written in a form Updraft accepts.")
        for u in base.unicodeScalars where u.value <= 0x20 || u.value == 0x7F || u == "\\" || u == "@" { throw refused }
        guard let want = ParsedURL(base), want.username.isEmpty, want.password.isEmpty, let got = URL(string: url) else { throw refused }
        guard got.user == nil, got.password == nil, got.scheme?.lowercased() == want.scheme, let host = got.host?.lowercased(), host == want.hostname else { throw refused }
        let defaults = ["http": 80, "https": 443]
        let gotPort = got.port.flatMap { $0 == defaults[want.scheme] ? nil : String($0) } ?? ""
        guard gotPort == want.port else { throw refused }
    }

    // MARK: redaction

    private static let space = "\\x{9}-\\x{D}\\x{20}\\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}"
    private static func ci(_ s: String) -> String {
        s.unicodeScalars.map { isASCIILetter($0) ? "[\(String($0).lowercased())\(String($0).uppercased())]" : NSRegularExpression.escapedPattern(for: String($0)) }.joined()
    }
    private static let secretPatterns: [NSRegularExpression] = {
        let w = "A-Za-z0-9_"
        let src = [
            "sk-ant-[\(w)-]{8,}",
            "sk-or-[\(w)-]{8,}",
            "sk-[\(w)-]{16,}",
            "AIza[\(w)-]{20,}",
            "\(ci("Bearer"))[\(space)]+[\(w).~+/-]{12,}",
            "(?:\(ci("api"))[_-]?\(ci("key"))|\(ci("x-api-key"))|\(ci("authorization")))[\"'=:\(space)]+[\(w).~+/-]{12,}",
        ]
        return src.map { try! NSRegularExpression(pattern: $0) }
    }()

    /// Removes the key (when long enough) and anything shaped like a credential from text. A key must never reach a message.
    public static func redact(_ text: String?, _ key: String?) -> String {
        var out = text ?? ""
        if let key, key.utf16.count >= 8 { out = replaceAll(out, key, "[redacted]") }
        for re in secretPatterns {
            let ns = out as NSString
            out = re.stringByReplacingMatches(in: out, range: NSRange(location: 0, length: ns.length), withTemplate: "[redacted]")
        }
        return out
    }

    /// `text.split(needle).join(replacement)`, exact UTF-16 comparison.
    static func replaceAll(_ text: String, _ needle: String, _ replacement: String) -> String {
        let t = Array(text.utf16), n = Array(needle.utf16), r = Array(replacement.utf16)
        if n.isEmpty { return text }
        var out: [UInt16] = []
        var i = 0
        while i < t.count {
            if i + n.count <= t.count, t[i] == n[0], Array(t[i..<i + n.count]) == n { out += r; i += n.count } else { out.append(t[i]); i += 1 }
        }
        return String(decoding: out, as: UTF16.self)
    }

    // MARK: speed hints

    /// A field the request body gets or loses. `value == nil` means "omit this field".
    public struct HintField: Equatable, Sendable {
        public let key: String
        public let value: JSONValue?
    }

    /// Extra request-body fields that make a model answer sooner, decided by model id.
    public static func speedHints(_ provider: String, _ model: String) -> [HintField] {
        let m = model
        switch provider {
        case "anthropic":
            return m.contains("haiku")
                ? [HintField(key: "thinking", value: .obj(["type": .string("disabled")]))]
                : [HintField(key: "output_config", value: .obj(["effort": .string("low")]))]
        case "gemini":
            return m.hasPrefix("gemini-2.5-flash")
                ? [HintField(key: "generationConfig", value: .obj(["thinkingConfig": .obj(["thinkingBudget": .number(0)])]))]
                : []
        case "openai":
            if m.hasPrefix("gpt-5") { return [HintField(key: "reasoning_effort", value: .string("minimal")), HintField(key: "temperature", value: nil)] }
            let u = Array(m.unicodeScalars)
            if u.count >= 2, u[0] == "o", isASCIIDigit(u[1]) { return [HintField(key: "reasoning_effort", value: .string("low")), HintField(key: "temperature", value: nil)] }
            return []
        default:
            return []
        }
    }

    static func withHints(_ body: [JSONMember], _ hints: [HintField]) -> [JSONMember] {
        var out = body
        for h in hints {
            let at = out.firstIndex(where: { $0.key == h.key })
            guard let v = h.value else { if let at { out.remove(at: at) }; continue }
            if let at, case .object(let old) = out[at].value, case .object(let add) = v {
                var merged = old
                for a in add { if let k = merged.firstIndex(where: { $0.key == a.key }) { merged[k].value = a.value } else { merged.append(a) } }
                out[at].value = .object(merged)
            } else if let at { out[at].value = v } else { out.append(JSONMember(key: h.key, value: v)) }
        }
        return out
    }
}

// MARK: - URL parsing (the part of the WHATWG URL standard the provider rules use)

/// A small, strict URL parser for host decisions: scheme, user info, host (lower case, IDN as punycode) and port.
/// It is not a general URL type. Anything it does not understand is "not a URL" (`nil`), which every caller treats as "no".
struct ParsedURL {
    let scheme: String
    let username: String
    let password: String
    let hostname: String
    let port: String
    var host: String { port.isEmpty ? hostname : "\(hostname):\(port)" }

    private static let special: [String: String] = ["ftp": "21", "file": "", "http": "80", "https": "443", "ws": "80", "wss": "443"]

    init?(_ input: String) {
        var u = Array(input.unicodeScalars)
        while let f = u.first, f.value <= 0x20 { u.removeFirst() }
        while let l = u.last, l.value <= 0x20 { u.removeLast() }
        u.removeAll { $0 == "\t" || $0 == "\n" || $0 == "\r" }
        var i = 0
        guard i < u.count, isASCIILetter(u[i]) else { return nil }
        while i < u.count, isASCIILetter(u[i]) || isASCIIDigit(u[i]) || u[i] == "+" || u[i] == "-" || u[i] == "." { i += 1 }
        guard i < u.count, u[i] == ":" else { return nil }
        let scheme = scalarString(u[0..<i]).lowercased()
        i += 1
        let isSpecial = ParsedURL.special[scheme] != nil
        var hasAuthority = false
        if isSpecial {
            while i < u.count, u[i] == "/" || u[i] == "\\" { i += 1; hasAuthority = true }
            if scheme == "file" { hasAuthority = true }
        } else if i + 1 < u.count, u[i] == "/", u[i + 1] == "/" {
            i += 2; hasAuthority = true
        }
        guard hasAuthority else {
            self.scheme = scheme; username = ""; password = ""; hostname = ""; port = ""
            return
        }
        var end = i
        while end < u.count, !(u[end] == "/" || u[end] == "?" || u[end] == "#" || (isSpecial && u[end] == "\\")) { end += 1 }
        var auth = Array(u[i..<end])
        var user = "", pass = ""
        if let at = auth.lastIndex(of: "@") {
            let info = Array(auth[0..<at])
            auth = Array(auth[(at + 1)...])
            if let c = info.firstIndex(of: ":") { user = scalarString(info[0..<c]); pass = scalarString(info[(c + 1)...]) } else { user = scalarString(info) }
        }
        var hostPart = auth
        var portText = ""
        if let first = auth.first, first == "[" {
            guard let close = auth.firstIndex(of: "]") else { return nil }
            hostPart = Array(auth[0...close])
            let after = Array(auth[(close + 1)...])
            if !after.isEmpty { guard after[0] == ":" else { return nil }; portText = scalarString(after[1...]) }
            let inner = scalarString(hostPart.dropFirst().dropLast()).lowercased()
            guard !inner.isEmpty, inner.unicodeScalars.allSatisfy({ isASCIIDigit($0) || ($0.value >= 0x61 && $0.value <= 0x66) || $0 == ":" || $0 == "." }) else { return nil }
            hostPart = Array("[\(inner)]".unicodeScalars)
        } else if let c = auth.lastIndex(of: ":") {
            hostPart = Array(auth[0..<c])
            portText = scalarString(auth[(c + 1)...])
        }
        guard portText.unicodeScalars.allSatisfy(isASCIIDigit) else { return nil }
        var port = portText
        if !port.isEmpty {
            guard let n = Int(port.count > 6 ? "999999" : port), n <= 65535 else { return nil }
            port = String(n)
            if port == ParsedURL.special[scheme] { port = "" }
        }
        var host: String
        if hostPart.first == "[" { host = scalarString(hostPart) } else {
            guard let h = ParsedURL.asciiHost(scalarString(hostPart)) else { return nil }
            host = h
        }
        if host.isEmpty && isSpecial && scheme != "file" { return nil }
        self.scheme = scheme; username = user; password = pass; hostname = host; self.port = port
    }

    /// Lower case, NFKC, labels with non-ASCII letters as punycode. `nil` for a forbidden host code point.
    private static func asciiHost(_ raw: String) -> String? {
        let decoded = raw.removingPercentEncoding ?? raw
        let mapped = decoded.precomposedStringWithCompatibilityMapping.lowercased()
        for u in mapped.unicodeScalars {
            let v = u.value
            if v <= 0x20 || v == 0x7F || "#%/:<>?@[\\]^|".unicodeScalars.contains(u) { return nil }
        }
        let labels = mapped.split(separator: ".", omittingEmptySubsequences: false).map { label -> String? in
            let l = String(label)
            if l.unicodeScalars.allSatisfy({ $0.value < 0x80 }) { return l }
            return Punycode.encode(l).map { "xn--" + $0 }
        }
        if labels.contains(where: { $0 == nil }) { return nil }
        return labels.map { $0! }.joined(separator: ".")
    }
}

/// RFC 3492 encoding of one label.
enum Punycode {
    static func encode(_ input: String) -> String? {
        let cps = input.unicodeScalars.map { $0.value }
        let base: UInt32 = 36, tMin: UInt32 = 1, tMax: UInt32 = 26, skew: UInt32 = 38, damp: UInt32 = 700
        var n: UInt32 = 128, delta: UInt32 = 0, bias: UInt32 = 72
        var out = String.UnicodeScalarView()
        for c in cps where c < 0x80 { out.append(Unicode.Scalar(c)!) }
        let b = UInt32(out.count)
        var h = b
        if b > 0 { out.append("-") }
        func digit(_ d: UInt32) -> Unicode.Scalar { Unicode.Scalar(d < 26 ? 0x61 + d : 0x30 + d - 26)! }
        func adapt(_ d0: UInt32, _ numPoints: UInt32, _ first: Bool) -> UInt32 {
            var d = first ? d0 / damp : d0 / 2
            d += d / numPoints
            var k: UInt32 = 0
            while d > ((base - tMin) * tMax) / 2 { d /= base - tMin; k += base }
            return k + (base - tMin + 1) * d / (d + skew)
        }
        while h < UInt32(cps.count) {
            guard let m = cps.filter({ $0 >= n }).min() else { return nil }
            let (inc, o1) = (m - n).multipliedReportingOverflow(by: h + 1)
            let (nd, o2) = delta.addingReportingOverflow(inc)
            if o1 || o2 { return nil }
            delta = nd
            n = m
            for c in cps {
                if c < n { delta += 1 }
                if c == n {
                    var q = delta
                    var k = base
                    while true {
                        let t = k <= bias ? tMin : (k >= bias + tMax ? tMax : k - bias)
                        if q < t { break }
                        out.append(digit(t + (q - t) % (base - t)))
                        q = (q - t) / (base - t)
                        k += base
                    }
                    out.append(digit(q))
                    bias = adapt(delta, h + 1, h == b)
                    delta = 0
                    h += 1
                }
            }
            delta += 1
            n += 1
        }
        return String(out)
    }
}

// MARK: - Wire format

public struct ChatMessage: Equatable, Sendable {
    public var role: String // "user" or "assistant"
    public var content: String
    public init(role: String, content: String) { self.role = role; self.content = content }
}

public struct ImageAttachment: Equatable, Sendable {
    public var mime: String
    public var base64: String
    public init(mime: String, base64: String) { self.mime = mime; self.base64 = base64 }
    public var dataURL: String { "data:\(mime);base64,\(base64)" }
}

public struct ModelRequest: Equatable, Sendable {
    public var system: String
    public var messages: [ChatMessage]
    /// Attached to the last user message.
    public var image: ImageAttachment?
    public var maxTokens: Int
    public init(system: String, messages: [ChatMessage], image: ImageAttachment? = nil, maxTokens: Int = 800) {
        self.system = system; self.messages = messages; self.image = image; self.maxTokens = maxTokens
    }
}

public struct ProviderConfig: Equatable, Sendable {
    public var provider: String
    public var model: String
    public var key: String
    public var baseUrl: String
    public init(provider: String, model: String = "", key: String = "", baseUrl: String = "") {
        self.provider = provider; self.model = model; self.key = key; self.baseUrl = baseUrl
    }
}

public struct HTTPRequestSpec: Equatable, Sendable {
    public var url: String
    public var method = "POST"
    public var headers: [String: String]
    public var body: [UInt8]
    /// The same request without the speed hints: send it when the server answers 400 to the first.
    public var bodyWithoutHints: [UInt8]
}

public struct ProviderError: Error, Equatable, CustomStringConvertible {
    public let description: String
}

public enum ProviderEncoder {
    /// Builds the streamed request for one reply. Throws (with the key redacted) for an unknown provider, a missing key
    /// or an address the provider rules do not allow.
    public static func build(_ cfg: ProviderConfig, _ req: ModelRequest, hintsRejected: Bool = false, _ l: Localizer = .english) throws -> HTTPRequestSpec {
        guard let p = Providers.table[cfg.provider] else { throw ProviderError(description: "Unknown provider \(cfg.provider)") }
        if p.builtin { throw ProviderError(description: "This provider runs inside a browser and is not available here.") }
        if p.needsKey && cfg.key.isEmpty { throw ProviderError(description: l.t("errors.needKey", ["provider": Providers.label(cfg.provider, l)])) }
        let model = cfg.model.isEmpty ? p.defaultModel : cfg.model
        var base = cfg.baseUrl.isEmpty ? (p.base ?? "") : cfg.baseUrl
        while base.hasSuffix("/") { base.removeLast() }
        do { try Providers.assertBaseUrl(cfg.provider, base) } catch { throw ProviderError(description: Providers.redact("\(error)", cfg.key)) }
        let hints = hintsRejected ? [] : Providers.speedHints(cfg.provider, model)
        let lastUser = req.messages.indices.last(where: { req.messages[$0].role == "user" })
        func carriesImage(_ i: Int) -> Bool { req.image != nil && i == req.messages.count - 1 && req.messages[i].role == "user" && i == lastUser }

        var url: String
        var headers: [String: String]
        var body: [JSONMember]
        switch cfg.provider {
        case "anthropic":
            url = "\(base)/messages"
            headers = ["content-type": "application/json", "x-api-key": cfg.key, "anthropic-version": "2023-06-01"]
            let messages: [JSONValue] = req.messages.enumerated().map { i, m in
                if carriesImage(i), let img = req.image {
                    return .obj(["role": .string("user"), "content": .array([
                        .obj(["type": .string("image"), "source": .obj(["type": .string("base64"), "media_type": .string(img.mime), "data": .string(img.base64)])]),
                        .obj(["type": .string("text"), "text": .string(m.content)]),
                    ])])
                }
                return .obj(["role": .string(m.role), "content": .string(m.content)])
            }
            body = [.init(key: "model", value: .string(model)), .init(key: "max_tokens", value: .number(Double(req.maxTokens))),
                    .init(key: "system", value: .string(req.system)), .init(key: "messages", value: .array(messages)), .init(key: "stream", value: .bool(true))]

        case "gemini":
            var encoded = ""
            for b in model.utf8 {
                let c = Unicode.Scalar(b)
                if isASCIILetter(c) || isASCIIDigit(c) || "-_.!~*'()".unicodeScalars.contains(c) { encoded.unicodeScalars.append(c) } else { encoded += String(format: "%%%02X", b) }
            }
            url = "\(base)/models/\(encoded):streamGenerateContent?alt=sse"
            headers = ["content-type": "application/json", "x-goog-api-key": cfg.key]
            let contents: [JSONValue] = req.messages.enumerated().map { i, m in
                var parts: [JSONValue] = [.obj(["text": .string(m.content)])]
                if carriesImage(i), let img = req.image { parts.insert(.obj(["inline_data": .obj(["mime_type": .string(img.mime), "data": .string(img.base64)])]), at: 0) }
                return .obj(["role": .string(m.role == "assistant" ? "model" : "user"), "parts": .array(parts)])
            }
            body = [.init(key: "systemInstruction", value: .obj(["parts": .array([.obj(["text": .string(req.system)])])])),
                    .init(key: "contents", value: .array(contents)),
                    .init(key: "generationConfig", value: .obj(["maxOutputTokens": .number(Double(req.maxTokens)), "temperature": .number(0.2)]))]

        default: // OpenAI, OpenRouter, Ollama, LM Studio, vLLM: Chat Completions, streamed
            url = "\(base)/chat/completions"
            headers = ["content-type": "application/json"]
            if !cfg.key.isEmpty { headers["authorization"] = "Bearer \(cfg.key)" }
            if cfg.provider == "openrouter" { headers["x-title"] = "Updraft" }
            var messages: [JSONValue] = [.obj(["role": .string("system"), "content": .string(req.system)])]
            for (i, m) in req.messages.enumerated() {
                if carriesImage(i), let img = req.image {
                    messages.append(.obj(["role": .string("user"), "content": .array([
                        .obj(["type": .string("text"), "text": .string(m.content)]),
                        .obj(["type": .string("image_url"), "image_url": .obj(["url": .string(img.dataURL)])]),
                    ])]))
                } else { messages.append(.obj(["role": .string(m.role), "content": .string(m.content)])) }
            }
            body = [.init(key: "model", value: .string(model)), .init(key: "messages", value: .array(messages)), .init(key: "stream", value: .bool(true)),
                    .init(key: "temperature", value: .number(0.2))]
            body.append(.init(key: cfg.provider == "openai" ? "max_completion_tokens" : "max_tokens", value: .number(Double(req.maxTokens))))
        }
        do { try Providers.assertSameTarget(url, as: base) } catch { throw ProviderError(description: Providers.redact("\(error)", cfg.key)) }
        let plain = Array(JSONValue.object(body).serialized().utf8)
        let hinted = hints.isEmpty ? plain : Array(JSONValue.object(Providers.withHints(body, hints)).serialized().utf8)
        return HTTPRequestSpec(url: url, headers: headers, body: hinted, bodyWithoutHints: plain)
    }

    /// The message for a non-2xx answer: host, status, the server's own explanation (cut to 200 characters), a hint; the key redacted.
    public static func failureMessage(status: Int, host: String, body: [UInt8], key: String?) -> String {
        var detail = ""
        if let j = try? JSONParser.parse(body).value {
            if let m = j["error"]?["message"]?.stringValue, !m.isEmpty { detail = m }
            else if let m = j["message"]?.stringValue, !m.isEmpty { detail = m }
            else { detail = UTF16Text.prefix(j.serialized(), 200) }
        } else {
            detail = UTF16Text.prefix(String(decoding: body, as: UTF8.self), 200)
        }
        let hint = (status == 401 || status == 403) ? " Check the key in Settings." : status == 429 ? " Rate limited; try again shortly." : ""
        return Providers.redact("\(host) answered \(status)\(detail.isEmpty ? "" : ": \(detail)").\(hint)", key)
    }
}

// MARK: - Reading the answer

/// Parses a server-sent-events body into `data:` payloads, a chunk at a time.
public struct SSEParser {
    private var buf: [UInt8] = []
    public init() {}

    /// The payloads of the events that the new bytes complete. An event's `data:` lines are joined with a newline.
    public mutating func feed(_ chunk: [UInt8]) -> [String] {
        buf += chunk
        var out: [String] = []
        while let (at, len) = Self.separator(buf) {
            let event = Array(buf[0..<at])
            buf = Array(buf[(at + len)...])
            if let d = Self.data(event, trimTail: false) { out.append(d) }
        }
        return out
    }

    /// What is left when the stream ends (a last event without its blank line).
    public mutating func finish() -> [String] {
        defer { buf = [] }
        return Self.data(buf, trimTail: true).map { [$0] } ?? []
    }

    /// The first `\r?\n\r?\n`: (offset, length). Greedy matching is exact here: the optional `\r` is followed by `\n` or the match fails.
    private static func separator(_ b: [UInt8]) -> (Int, Int)? {
        func lineEnd(_ from: Int) -> Int? {
            var j = from
            if j < b.count, b[j] == 0x0D { j += 1 }
            if j < b.count, b[j] == 0x0A { return j + 1 }
            return nil
        }
        for i in 0..<b.count {
            if let j = lineEnd(i), let k = lineEnd(j) { return (i, k - i) }
        }
        return nil
    }

    private static func data(_ event: [UInt8], trimTail: Bool) -> String? {
        var lines: [[UInt8]] = []
        var cur: [UInt8] = []
        var k = 0
        while k < event.count {
            if event[k] == 0x0A { lines.append(cur); cur = [] }
            else if event[k] == 0x0D, k + 1 < event.count, event[k + 1] == 0x0A { lines.append(cur); cur = []; k += 1 }
            else { cur.append(event[k]) }
            k += 1
        }
        lines.append(cur)
        let prefix = Array("data:".utf8)
        var payloads: [String] = []
        for l in lines where l.starts(with: prefix) {
            var v = Array(l[prefix.count...])
            if trimTail { payloads.append(jsTrim(String(decoding: v, as: UTF8.self))) } else {
                if v.first == 0x20 { v.removeFirst() }
                payloads.append(String(decoding: v, as: UTF8.self))
            }
        }
        let joined = payloads.joined(separator: "\n")
        return joined.isEmpty ? nil : joined
    }
}

/// Turns the `data:` payloads of one provider's stream into text pieces. Errors the stream reports are thrown with the key redacted.
public struct StreamDecoder {
    public let provider: String
    public let key: String?
    public private(set) var finished = false

    public init(provider: String, key: String? = nil) { self.provider = provider; self.key = key }

    public mutating func decode(_ data: String) throws -> String? {
        if finished { return nil }
        if provider != "anthropic" && provider != "gemini", data == "[DONE]" { finished = true; return nil }
        guard let j = try? JSONParser.parse(data) else { return nil }
        switch provider {
        case "anthropic":
            if j["type"]?.stringValue == "content_block_delta", let t = j["delta"]?["text"]?.stringValue, !t.isEmpty { return t }
            if j["type"]?.stringValue == "error" { throw ProviderError(description: Providers.redact(j["error"]?["message"]?.stringValue ?? "Anthropic stream error", key)) }
            return nil
        case "gemini":
            let parts = j["candidates"]?.arrayValue?.first?["content"]?["parts"]?.arrayValue ?? []
            let text = parts.map { $0["text"]?.stringValue ?? "" }.joined()
            return text.isEmpty ? nil : text
        default:
            if let e = j["error"], !e.isNull, !(e.boolValue == false) {
                throw ProviderError(description: Providers.redact(e["message"]?.stringValue ?? "stream error", key))
            }
            if let t = j["choices"]?.arrayValue?.first?["delta"]?["content"]?.stringValue, !t.isEmpty { return t }
            return nil
        }
    }
}
