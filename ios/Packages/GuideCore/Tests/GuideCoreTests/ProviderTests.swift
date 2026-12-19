import Foundation
import XCTest
@testable import GuideCore

final class ProviderEncoderTests: XCTestCase {
    let req = ModelRequest(system: "SYS", messages: [ChatMessage(role: "user", content: "first"), ChatMessage(role: "assistant", content: "ok"), ChatMessage(role: "user", content: "second")],
                           image: ImageAttachment(mime: "image/jpeg", base64: "QUJD"), maxTokens: 500)

    func body(_ s: HTTPRequestSpec) throws -> JSONValue { try JSONParser.parse(data: Data(s.body)) }

    func testOpenAIRequest() throws {
        let s = try ProviderEncoder.build(ProviderConfig(provider: "openai", model: "gpt-4o-mini", key: "sk-test-key-123456"), req)
        XCTAssertEqual(s.url, "https://api.openai.com/v1/chat/completions")
        XCTAssertEqual(s.headers["authorization"], "Bearer sk-test-key-123456")
        let b = try body(s)
        XCTAssertEqual(b["model"]?.stringValue, "gpt-4o-mini")
        XCTAssertEqual(b["stream"]?.boolValue, true)
        XCTAssertEqual(b["max_completion_tokens"]?.numberValue, 500)
        XCTAssertNil(b["max_tokens"])
        let m = try XCTUnwrap(b["messages"]?.arrayValue)
        XCTAssertEqual(m.count, 4)
        XCTAssertEqual(m[0]["role"]?.stringValue, "system")
        XCTAssertEqual(m[1]["content"]?.stringValue, "first", "the image goes on the last user message only")
        let last = try XCTUnwrap(m[3]["content"]?.arrayValue)
        XCTAssertEqual(last[0]["text"]?.stringValue, "second")
        XCTAssertEqual(last[1]["image_url"]?["url"]?.stringValue, "data:image/jpeg;base64,QUJD")
    }

    func testOpenAISpeedHintsDropTemperatureAndRetryBodyKeepsIt() throws {
        let s = try ProviderEncoder.build(ProviderConfig(provider: "openai", model: "gpt-5-mini", key: "sk-test-key-123456"), req)
        let hinted = try body(s)
        XCTAssertEqual(hinted["reasoning_effort"]?.stringValue, "minimal")
        XCTAssertNil(hinted["temperature"])
        let plain = try JSONParser.parse(data: Data(s.bodyWithoutHints))
        XCTAssertNil(plain["reasoning_effort"])
        XCTAssertEqual(plain["temperature"]?.numberValue, 0.2)
        let rejected = try ProviderEncoder.build(ProviderConfig(provider: "openai", model: "gpt-5-mini", key: "sk-test-key-123456"), req, hintsRejected: true)
        XCTAssertEqual(rejected.body, s.bodyWithoutHints)
    }

    func testAnthropicRequestPutsTheImageFirstAndKeepsHaikuThinkingOff() throws {
        let s = try ProviderEncoder.build(ProviderConfig(provider: "anthropic", key: "sk-ant-api03-abcdefgh"), req)
        XCTAssertEqual(s.url, "https://api.anthropic.com/v1/messages")
        XCTAssertEqual(s.headers["x-api-key"], "sk-ant-api03-abcdefgh")
        XCTAssertEqual(s.headers["anthropic-version"], "2023-06-01")
        XCTAssertNil(s.headers["anthropic-dangerous-direct-browser-access"], "that header is for browsers only")
        let b = try body(s)
        XCTAssertEqual(b["model"]?.stringValue, "claude-haiku-5-5")
        XCTAssertEqual(b["system"]?.stringValue, "SYS")
        XCTAssertEqual(b["max_tokens"]?.numberValue, 500)
        XCTAssertEqual(b["thinking"]?["type"]?.stringValue, "disabled")
        let last = try XCTUnwrap(b["messages"]?.arrayValue?.last?["content"]?.arrayValue)
        XCTAssertEqual(last[0]["type"]?.stringValue, "image")
        XCTAssertEqual(last[0]["source"]?["media_type"]?.stringValue, "image/jpeg")
        XCTAssertEqual(last[1]["text"]?.stringValue, "second")
    }

    func testGeminiRequestEncodesTheModelAndUsesTheModelRole() throws {
        let s = try ProviderEncoder.build(ProviderConfig(provider: "gemini", model: "gemini-2.5-flash", key: "AIzaSyABCDEFGHIJKLMNOPQRSTU"), req)
        XCTAssertEqual(s.url, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse")
        XCTAssertEqual(s.headers["x-goog-api-key"], "AIzaSyABCDEFGHIJKLMNOPQRSTU")
        let b = try body(s)
        let contents = try XCTUnwrap(b["contents"]?.arrayValue)
        XCTAssertEqual(contents[1]["role"]?.stringValue, "model")
        XCTAssertEqual(contents[2]["parts"]?.arrayValue?[0]["inline_data"]?["mime_type"]?.stringValue, "image/jpeg")
        XCTAssertEqual(b["generationConfig"]?["thinkingConfig"]?["thinkingBudget"]?.numberValue, 0)
        XCTAssertEqual(b["generationConfig"]?["maxOutputTokens"]?.numberValue, 500, "the hint merges into generationConfig, it does not replace it")
        let odd = try ProviderEncoder.build(ProviderConfig(provider: "gemini", model: "my model/x", key: "AIzaSyABCDEFGHIJKLMNOPQRSTU"), req)
        XCTAssertTrue(odd.url.contains("models/my%20model%2Fx:"), odd.url)
    }

    func testOpenRouterAndLocalServers() throws {
        let or = try ProviderEncoder.build(ProviderConfig(provider: "openrouter", key: "sk-or-v1-abcdefgh"), req)
        XCTAssertEqual(or.headers["x-title"], "Updraft")
        XCTAssertNotNil(try body(or)["max_tokens"])
        let local = try ProviderEncoder.build(ProviderConfig(provider: "custom", model: "m"), req)
        XCTAssertEqual(local.url, "http://localhost:1234/v1/chat/completions")
        XCTAssertNil(local.headers["authorization"])
    }

    func testAddressRules() {
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "openai", key: "sk-test-key-123456", baseUrl: "https://evil.example/v1"), req))
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "custom", baseUrl: "http://192.168.1.5:1234/v1"), req))
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "custom", baseUrl: "https://localhost/v1"), req))
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "custom", baseUrl: "http://localhost.evil.test/v1"), req))
        XCTAssertNoThrow(try ProviderEncoder.build(ProviderConfig(provider: "custom", baseUrl: "http://127.0.0.1:8080/v1/"), req))
        XCTAssertNoThrow(try ProviderEncoder.build(ProviderConfig(provider: "openai", key: "sk-test-key-123456", baseUrl: "https://api.openai.com/v1/"), req))
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "nano"), req))
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "nope"), req))
    }

    func testMissingKeyMessageNamesTheProviderAndNeverTheKey() {
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "openai"), req)) { e in
            XCTAssertEqual("\(e)", "OpenAI needs an API key. Add one in Settings, or pick Demo.")
        }
        let key = "sk-live-abcdefghijklmnop"
        XCTAssertThrowsError(try ProviderEncoder.build(ProviderConfig(provider: "openai", key: key, baseUrl: "https://x.example/\(key)"), req)) { e in
            XCTAssertFalse("\(e)".contains(key), "\(e)")
        }
    }

    func testFailureMessageReadsTheServersReasonAndRedactsTheKey() {
        let key = "sk-live-abcdefghijklmnop"
        let body = Array(#"{"error":{"message":"Incorrect API key provided: sk-live-abcdefghijklmnop."}}"#.utf8)
        let m = ProviderEncoder.failureMessage(status: 401, host: "api.openai.com", body: body, key: key)
        XCTAssertEqual(m, "api.openai.com answered 401: Incorrect API key provided: [redacted].. Check the key in Settings." /* the JS writes the server's own full stop and then its own */)
        XCTAssertTrue(ProviderEncoder.failureMessage(status: 429, host: "h", body: [], key: nil).hasSuffix("Rate limited; try again shortly."))
        XCTAssertEqual(ProviderEncoder.failureMessage(status: 500, host: "h", body: Array("oops".utf8), key: nil), "h answered 500: oops.")
    }

    func testRedactCatchesCredentialShapesAndTheExactKey() {
        XCTAssertEqual(Providers.redact("a sk-ant-abcdefgh1234 b", nil), "a [redacted] b")
        XCTAssertEqual(Providers.redact("key AIzaSyABCDEFGHIJKLMNOPQRSTUVWX end", nil), "key [redacted] end")
        XCTAssertEqual(Providers.redact("BEARER abcdefghijklmnop", nil), "[redacted]")
        XCTAssertEqual(Providers.redact("secret-value-xyz in text", "secret-value-xyz"), "[redacted] in text")
        XCTAssertEqual(Providers.redact("short", "abc"), "short", "a key under 8 characters is not searched for")
        XCTAssertEqual(Providers.redact("x-api-key: abcdefghijkl1234", nil), "[redacted]")
        XCTAssertEqual(Providers.redact("K\u{212A}EY sk", nil), "K\u{212A}EY sk", "JavaScript's i flag is ASCII-only; so is this")
    }

    func testPunycodeAndHostRules() {
        XCTAssertEqual(Providers.safeHost("https://bücher.example/path"), "xn--bcher-kva.example")
        XCTAssertEqual(Providers.safeHost("https://API.OpenAI.com:443/v1"), "api.openai.com")
        XCTAssertEqual(Providers.safeHost("http://localhost:80/"), "localhost")
        XCTAssertEqual(Providers.safeHost("https://a b.example/"), "https://a b.example/", "an invalid host gives back the text")
        XCTAssertEqual(Providers.safeHost("http://"), "http://")
        XCTAssertFalse(Providers.isLocalUrl("http://localhost:99999"))
    }
}

final class SSETests: XCTestCase {
    func feedAll(_ chunks: [String]) -> [String] {
        var p = SSEParser()
        var out: [String] = []
        for c in chunks { out += p.feed(Array(c.utf8)) }
        return out + p.finish()
    }

    func testEventsSplitAcrossChunks() {
        XCTAssertEqual(feedAll(["data: {\"a\":1}\n", "\ndata: two\n\n"]), ["{\"a\":1}", "two"])
    }

    func testCRLFAndMultipleDataLinesAreJoinedWithANewline() {
        XCTAssertEqual(feedAll(["event: x\r\ndata: a\r\ndata: b\r\n\r\n"]), ["a\nb"])
    }

    func testOnlyOneLeadingSpaceIsRemoved() {
        XCTAssertEqual(feedAll(["data:  two spaces\n\n", "data:none\n\n"]), [" two spaces", "none"])
    }

    func testCommentsAndEmptyEventsAreIgnored() {
        XCTAssertEqual(feedAll([": keep-alive\n\n", "data:\n\n", "event: ping\n\n"]), [])
    }

    func testAnEventWithoutItsBlankLineIsReadAtTheEnd() {
        XCTAssertEqual(feedAll(["data: tail  "]), ["tail"])
    }

    func testAMultiByteCharacterSplitAcrossChunksSurvives() {
        var p = SSEParser()
        let bytes = Array("data: héllo 😀\n\n".utf8)
        var out: [String] = []
        for b in bytes { out += p.feed([b]) }
        XCTAssertEqual(out, ["héllo 😀"])
    }

    func testOpenAIDecoder() throws {
        var d = StreamDecoder(provider: "openai", key: "sk-test-key-123456")
        XCTAssertEqual(try d.decode(#"{"choices":[{"delta":{"content":"Hi"}}]}"#), "Hi")
        XCTAssertNil(try d.decode(#"{"choices":[{"delta":{}}]}"#))
        XCTAssertNil(try d.decode("not json"))
        XCTAssertNil(try d.decode("[DONE]"))
        XCTAssertNil(try d.decode(#"{"choices":[{"delta":{"content":"late"}}]}"#), "nothing after [DONE]")
        var e = StreamDecoder(provider: "openai", key: "sk-test-key-123456")
        XCTAssertThrowsError(try e.decode(#"{"error":{"message":"bad key sk-test-key-123456"}}"#)) { XCTAssertEqual("\($0)", "bad key [redacted]") }
    }

    func testAnthropicDecoder() throws {
        var d = StreamDecoder(provider: "anthropic")
        XCTAssertEqual(try d.decode(#"{"type":"content_block_delta","delta":{"type":"text_delta","text":"say"}}"#), "say")
        XCTAssertNil(try d.decode(#"{"type":"message_start"}"#))
        XCTAssertThrowsError(try d.decode(#"{"type":"error","error":{"message":"overloaded"}}"#)) { XCTAssertEqual("\($0)", "overloaded") }
        XCTAssertThrowsError(try d.decode(#"{"type":"error"}"#)) { XCTAssertEqual("\($0)", "Anthropic stream error") }
    }

    func testGeminiDecoderJoinsParts() throws {
        var d = StreamDecoder(provider: "gemini")
        XCTAssertEqual(try d.decode(#"{"candidates":[{"content":{"parts":[{"text":"a"},{"text":"b"}]}}]}"#), "ab")
        XCTAssertNil(try d.decode(#"{"candidates":[]}"#))
    }

    func testStreamedAnswerIsParsedLineByLineIntoCommands() throws {
        // end to end: SSE bytes -> text pieces -> LineParser -> Guide commands, as the session will do it
        var sse = SSEParser()
        var dec = StreamDecoder(provider: "openai")
        let parser = LineParser(ParseOptions(bounds: Bounds(width: 360, height: 720)))
        var cmds: [ParsedLine] = []
        let body = """
        data: {"choices":[{"delta":{"content":"say \\"Open Settin"}}]}

        data: {"choices":[{"delta":{"content":"gs\\"\\npoint 40 90 \\"Settings\\"\\n"}}]}

        data: [DONE]


        """
        for chunk in stride(from: 0, to: body.utf8.count, by: 7).map({ Array(Array(body.utf8)[$0..<min($0 + 7, body.utf8.count)]) }) {
            for payload in sse.feed(chunk) { if let t = try dec.decode(payload) { cmds += parser.feed(t) } }
        }
        cmds += parser.flush()
        XCTAssertEqual(cmds.count, 2)
        guard case .command(let a) = cmds[0], case .command(let b) = cmds[1] else { return XCTFail() }
        XCTAssertEqual(a.args.text, "Open Settings")
        XCTAssertEqual(b.verb, .point)
        XCTAssertEqual(b.args.label, "Settings")
    }
}
