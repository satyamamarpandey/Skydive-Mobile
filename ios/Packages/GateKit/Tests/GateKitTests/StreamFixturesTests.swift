import Foundation
import XCTest
import GuideCore
@testable import GateKit

// I-S1: ClauseStream (Sources/GateKit/Stream) against shared/fixtures/voice/*.json, the same files the JS reference (tests/unit/
// stream-fixtures.test.mjs) and the Kotlin port replay. The harness below is the one of shared/fixtures/voice/README.md: the clock is the
// trace's, a tick every 50 ms, the fake world answers `commit` and `tail` by itself. Expected lists must match exactly.

// MARK: harness

private let streamLangs = ["ar", "bn", "de", "en", "es", "fr", "hi", "id", "ja", "pt", "ru", "tr", "ur", "zh"]

/// Pinned: a silent loss of cases fails. These are the counts of the JS test; raised there first.
private let pinned: [String: Int] = ["core": 59, "ar": 18, "bn": 17, "de": 19, "en": 19, "es": 17, "fr": 17, "hi": 17, "id": 17, "ja": 18, "pt": 17, "ru": 17, "tr": 18, "ur": 17, "zh": 18]

/// Kinds this platform can classify (the Swift matchers and the fake world know them all): a case that needs another is skipped and counted.
private let platformKinds: Set<String> = ["scroll", "page", "again", "clear", "undo", "back", "home", "numbers", "open", "click", "device", "type", "press"]

struct StreamCase {
    let json: JSONValue
    var id: String { json["id"]?.stringValue ?? "" }
    var langs: [String] { (json["langs"]?.arrayValue ?? []).compactMap { $0.stringValue } }
    var flavor: StreamFlavor { json["flavor"]?.stringValue == "play" ? .play : .full }
    var config: StreamConfig {
        let c = json["config"]
        return StreamConfig(stream: c?["stream"]?.boolValue ?? true, earlyOpen: c?["earlyOpen"]?.boolValue ?? true, stableMs: c?["stableMs"]?.numberValue ?? 350)
    }
    var needs: [String] { (json["needs"]?.arrayValue ?? []).compactMap { $0.stringValue } }
    var inputs: [JSONValue] { json["in"]?.arrayValue ?? [] }
    var out: [JSONValue] { json["out"]?.arrayValue ?? [] }
    func with(inputs: [JSONValue]) -> StreamCase {
        guard case .object(var m) = json else { return self }
        m.removeAll { $0.key == "in" }
        m.append(JSONMember(key: "in", value: .array(inputs)))
        return StreamCase(json: .object(m))
    }
}

enum StreamFixtures {
    static func file(_ name: String) throws -> JSONValue { try Repo.json("shared/fixtures/voice/\(name).json") }
    static let world: JSONValue = try! file("world")
    static let files: [String: [StreamCase]] = {
        var out: [String: [StreamCase]] = [:]
        for f in streamLangs + ["core"] { out[f] = ((try! file(f))["cases"]?.arrayValue ?? []).map { StreamCase(json: $0) } }
        return out
    }()
    static var all: [StreamCase] { (["core"] + streamLangs).flatMap { files[$0]! } }

    static func apps() -> [StreamApp] {
        (world["apps"]?.arrayValue ?? []).map { a in
            StreamApp(names: (a["names"]?.arrayValue ?? []).compactMap { $0.stringValue }, permitted: a["permitted"]?.boolValue ?? true, sensitive: a["sensitive"]?.boolValue == true)
        }
    }

    /// The fake NumberCommands and DeviceMatcher of world.json, on the folded span.
    static func streamWorld(apps: Bool = true, hooks: Bool = true) -> StreamWorld {
        let n = world["numbers"]!
        let show = MatchText.fold(n["show"]?.stringValue), hide = MatchText.fold(n["hide"]?.stringValue), click = MatchText.fold(n["click"]?.stringValue)
        let showLine = n["showLine"]!.stringValue!, hideLine = n["hideLine"]!.stringValue!, clickLine = n["clickLine"]!.stringValue!
        let dev = (world["device"]?.arrayValue ?? []).map { (f: MatchText.fold($0["phrase"]?.stringValue), line: $0["line"]!.stringValue!, slot: $0["slot"]?.boolValue == true) }
        var w = StreamWorld(screenWidth: world["screen"]?["width"]?.numberValue ?? 360, screenHeight: world["screen"]?["height"]?.numberValue ?? 800, apps: apps ? Self.apps() : [])
        if hooks {
            w.numbers = { f in
                if f == show { return StreamNumberHit(kind: "numbers", line: showLine, inv: hideLine) }
                if f == hide { return StreamNumberHit(kind: "numbers", line: hideLine, inv: showLine) }
                if f.hasPrefix(click + " ") {
                    let d = String(f.dropFirst(click.count + 1))
                    if (1...3).contains(d.count), d.unicodeScalars.allSatisfy({ $0.value >= 0x30 && $0.value <= 0x39 }) { return StreamNumberHit(kind: "click", line: clickLine.replacingOccurrences(of: "{n}", with: d)) }
                }
                return nil
            }
            w.device = { f in
                for d in dev {
                    if !d.slot && f == d.f { return StreamDeviceHit(line: d.line, slot: false) }
                    if d.slot && f.hasPrefix(d.f + " ") { return StreamDeviceHit(line: d.line, slot: true) }
                }
                return nil
            }
        }
        return w
    }
}

extension StreamEvent {
    /// The JSON of the fixtures: `{ t, e, ... }`.
    func json(_ t: Double) -> JSONValue {
        func o(_ e: String, _ rest: [(String, JSONValue)] = []) -> JSONValue {
            .object([JSONMember(key: "t", value: .number(t)), JSONMember(key: "e", value: .string(e))] + rest.map { JSONMember(key: $0.0, value: $0.1) })
        }
        func id(_ r: StreamRunID) -> JSONValue { if case .clause(let n) = r { return .number(Double(n)) }; return .string("tail") }
        switch self {
        case .state(let s): return o("state", [("s", .string(s.rawValue))])
        case .commit(let i, let text, let kind, let line, let phase): return o("commit", [("id", .number(Double(i))), ("text", .string(text)), ("kind", .string(kind)), ("line", .string(line)), ("phase", .string(phase.rawValue))])
        case .deferred(let i): return o("deferred", [("id", .number(Double(i)))])
        case .done(let r, let ok): return o("done", [("id", id(r)), ("ok", .bool(ok))])
        case .cancel(let ids, let why): return o("cancel", [("ids", .array(ids.map { .number(Double($0)) })), ("why", .string(why))])
        case .revisedAfterRun(let i): return o("revisedAfterRun", [("id", .number(Double(i)))])
        case .drop(let why): return o("drop", [("why", .string(why))])
        case .control(let c): return o("control", [("c", .string(c.rawValue))])
        case .final(let text, let via, let low): return o("final", [("text", .string(text))] + (via.map { [("via", .string($0))] } ?? []) + (low ? [("lowConfidence", .bool(true))] : []))
        case .tail(let task, let prelude): return o("tail", [("task", .string(task)), ("prelude", .array(prelude.map { .string($0) }))])
        case .notUnderstood(let text, let done, let refer): return o("notUnderstood", [("text", .string(text)), ("done", .array(done.map { .string($0) }))] + (refer ? [("refer", .bool(true))] : []))
        }
    }
}

struct StreamRun {
    var out: [JSONValue]
    var events: [TimedStreamEvent]
    var needs: [String]
}

func streamInput(_ ev: JSONValue) -> StreamInput {
    let text = ev["text"]?.stringValue ?? ""
    let rec = ev["rec"]?.numberValue.map { Int($0) }
    switch ev["k"]?.stringValue ?? "" {
    case "listen": return .listen
    case "stopListening": return .stopListening
    case "touch": return .touch
    case "tick": return .tick
    case "partial": return .partial(text, finalPrefix: ev["finalPrefix"]?.stringValue, unstableFrom: ev["unstableFrom"]?.numberValue.map { Int($0) }, rec: rec)
    case "final": return .final(text, conf: ev["conf"]?.numberValue, rec: rec)
    case "hold": return .hold(on: ev["on"]?.boolValue == true, why: ev["why"]?.stringValue)
    case "speaking": return .speaking(ev["on"]?.boolValue == true)
    case "screen": return .screen(app: ev["app"]?.stringValue ?? "")
    case "deferred": return .deferred(Int(ev["id"]?.numberValue ?? 0))
    case "done": return .done(ev["id"]?.stringValue == "tail" ? .tail : .clause(Int(ev["id"]?.numberValue ?? 0)), ok: ev["ok"]?.boolValue != false)
    default: preconditionFailure("unknown input \(ev.serialized())")
    }
}

/// README rules 1 and 2. `tickTail` is the silence after the last input (1000 ms); `onFeed(input index or -1, stream)` runs before each feed.
func runStreamCase(_ c: StreamCase, tickTail: Double = 1000, onFeed: ((Int, ClauseStream) -> Void)? = nil) -> StreamRun {
    let world = StreamFixtures.world
    let cs = ClauseStream(langs: c.langs, flavor: c.flavor, config: c.config, world: StreamFixtures.streamWorld())
    var dur: [String: Double] = [:]
    for m in world["durations"]?.members ?? [] { dur[m.key] = m.value.numberValue }
    for m in c.json["world"]?["durations"]?.members ?? [] { dur[m.key] = m.value.numberValue }
    var verdicts: [Int: String] = [:]
    for m in c.json["world"]?["verdicts"]?.members ?? [] { if let k = Int(m.key) { verdicts[k] = m.value.stringValue } }
    let tailMs = c.json["world"]?["tailMs"]?.numberValue

    struct Item { var t: Double; var o: Int; var i: Int; var ev: StreamInput; var index: Int }
    var inputs: [Item] = c.inputs.enumerated().map { Item(t: $1["t"]?.numberValue ?? 0, o: 1, i: $0, ev: streamInput($1), index: $0) }
    var feedback: [Item] = []
    var seq = 0
    let t0 = inputs.first?.t ?? 0
    let tEnd = (inputs.map { $0.t }.max() ?? 0) + tickTail
    var nextTick = t0
    var out: [JSONValue] = []
    var events: [TimedStreamEvent] = []
    func before(_ a: Item, _ b: Item) -> Bool { a.t != b.t ? a.t < b.t : a.o != b.o ? a.o < b.o : a.i < b.i }
    while true {
        var best: Item?
        var from = 0 // 0 feedback, 1 input, 2 tick
        var bi = -1
        for (k, f) in feedback.enumerated() where best == nil || before(f, best!) { best = f; from = 0; bi = k }
        for (k, x) in inputs.enumerated() where best == nil || before(x, best!) { best = x; from = 1; bi = k }
        if nextTick <= tEnd {
            let tk = Item(t: nextTick, o: 2, i: 0, ev: .tick, index: -1)
            if best == nil || before(tk, best!) { best = tk; from = 2 }
        }
        guard let x = best else { break }
        if from == 2 { nextTick += 50 } else if from == 0 { feedback.remove(at: bi) } else { inputs.remove(at: bi) }
        onFeed?(from == 1 ? x.index : -1, cs)
        for te in cs.feed(x.t, x.ev) {
            events.append(te)
            out.append(te.event.json(te.t))
            switch te.event {
            case .commit(let id, _, let kind, _, let phase):
                let v = verdicts[id]
                let d = dur[kind] ?? dur["default"] ?? 300
                if (v == "confirm" || v == "refuse") && phase == .partial { feedback.append(Item(t: te.t, o: 0, i: seq, ev: .deferred(id), index: -1)); seq += 1 }
                else if v == "refuse" { feedback.append(Item(t: te.t, o: 0, i: seq, ev: .done(.clause(id), ok: false), index: -1)); seq += 1 }
                else { feedback.append(Item(t: te.t + d, o: 0, i: seq, ev: .done(.clause(id), ok: v != "fail"), index: -1)); seq += 1 }
            case .tail:
                if let ms = tailMs { feedback.append(Item(t: te.t + ms, o: 0, i: seq, ev: .done(.tail, ok: true), index: -1)); seq += 1 }
            default: break
            }
        }
    }
    return StreamRun(out: out, events: events, needs: cs.kindsSeen)
}

// MARK: tests

final class StreamFixturesTests: XCTestCase {
    func testCaseCountsArePinnedAndEveryCaseIsAsciiAndHasWholeConfig() throws {
        for (f, n) in pinned { XCTAssertEqual(StreamFixtures.files[f]?.count, n, "\(f): case count") }
        let all = StreamFixtures.all
        XCTAssertGreaterThanOrEqual(all.count, 168 + 36)
        XCTAssertEqual(Set(all.map { $0.id }).count, all.count, "ids are unique")
        for c in all {
            XCTAssertEqual(c.json["config"]?["speculate"]?.boolValue, false, "\(c.id): speculation is not built")
            XCTAssertEqual((c.json["config"]?.members ?? []).map { $0.key }.sorted(), ["earlyOpen", "speculate", "stableMs", "stream"], "\(c.id): the whole config")
        }
    }

    func testEveryFixtureReplaysExactly() throws {
        var n = 0, skipped = 0
        var failures: [String] = []
        for c in StreamFixtures.all {
            if !Set(c.needs).isSubset(of: platformKinds) { skipped += 1; continue } // a platform without a kind skips the case and counts it
            let r = runStreamCase(c)
            n += 1
            if r.out != c.out {
                let i = zip(r.out, c.out).enumerated().first { $1.0 != $1.1 }?.offset ?? min(r.out.count, c.out.count)
                failures.append("\(c.id): event \(i): expected \(i < c.out.count ? c.out[i].serialized() : "none") got \(i < r.out.count ? r.out[i].serialized() : "none")")
            }
            if r.needs != c.needs { failures.append("\(c.id): needs \(r.needs) != \(c.needs)") }
        }
        XCTAssertTrue(failures.isEmpty, "\(failures.count) cases differ:\n" + failures.prefix(12).joined(separator: "\n"))
        XCTAssertEqual(skipped, 0, "the skip count of this platform is pinned at 0 (a silent skip of everything must fail)")
        XCTAssertEqual(n, StreamFixtures.all.count)
    }

    // 11.3 prefix safety (R2, R3)
    func testPrefixSafety() throws {
        let allow: Set<String> = ["scroll", "page", "again", "clear", "undo", "back", "home", "numbers"]
        var prefixes = 0
        for c in StreamFixtures.all {
            let ins = c.inputs
            let stop = ins.firstIndex { $0["k"]?.stringValue == "final" } ?? ins.count
            for cut in 0..<stop where ins[cut]["k"]?.stringValue == "partial" {
                let r = runStreamCase(c.with(inputs: Array(ins[0...cut])), tickTail: 0) // no silence after the prefix: StableText must not end it
                prefixes += 1
                for e in r.events {
                    switch e.event {
                    case .tail, .notUnderstood: XCTFail("\(c.id): a tail from a prefix")
                    case .commit(_, let text, let kind, _, let phase):
                        XCTAssertEqual(phase, .partial, "\(c.id): a commit with phase final inside a prefix")
                        let clickWhole = kind == "click" && ins.contains { $0["text"]?.stringValue == text }
                        XCTAssertTrue(allow.contains(kind) || (kind == "open" && c.config.earlyOpen) || clickWhole, "\(c.id): \(kind) committed before the final (earlyOpen \(c.config.earlyOpen))")
                        if kind == "open" { XCTAssertTrue(c.config.stream, c.id) }
                    default: break
                    }
                }
            }
        }
        XCTAssertGreaterThan(prefixes, 1000, "only \(prefixes) prefixes were checked")
    }

    // 11.3 own words (R11)
    func testOwnWords() throws {
        for c in StreamFixtures.all {
            let said = c.inputs.filter { ["partial", "final"].contains($0["k"]?.stringValue) }.compactMap { $0["text"]?.stringValue }
            for e in runStreamCase(c).events {
                let text: String?
                switch e.event {
                case .commit(_, let t, _, _, _): text = t
                case .tail(let task, _): text = task
                case .notUnderstood(let t, _, _): text = t
                default: text = nil
                }
                guard let text else { continue }
                XCTAssertTrue(said.contains { $0.contains(text) }, "\(c.id): \"\(text)\" was not said (at \(e.t))")
            }
        }
    }

    // 11.3 once (V4, R10)
    func testOnce() throws {
        func acts(_ r: StreamRun) -> [String] {
            r.events.compactMap { e in
                switch e.event {
                case .commit(let id, _, _, _, _): return "\(e.t):commit:\(id)"
                case .tail: return "\(e.t):tail:"
                case .notUnderstood: return "\(e.t):notUnderstood:"
                default: return nil
                }
            }
        }
        for c in StreamFixtures.all {
            let base = runStreamCase(c)
            var rec: [Int: Int] = [:]
            _ = runStreamCase(c, onFeed: { i, cs in if i >= 0 { rec[i] = cs.rec } })
            func withRec(_ ev: JSONValue, _ i: Int) -> JSONValue {
                guard ["partial", "final"].contains(ev["k"]?.stringValue), case .object(var m) = ev else { return ev }
                if ev["rec"] == nil { m.append(JSONMember(key: "rec", value: .number(Double(rec[i] ?? 1)))) }
                return .object(m)
            }
            // (a) every final twice
            var twice: [JSONValue] = []
            for (i, e) in c.inputs.enumerated() { twice.append(withRec(e, i)); if e["k"]?.stringValue == "final" { twice.append(withRec(e, i)) } }
            XCTAssertEqual(acts(runStreamCase(c.with(inputs: twice))), acts(base), "\(c.id): a second final changed what ran")
            // (b) all the results appended again, later, with the ids they had
            let last = c.inputs.compactMap { $0["t"]?.numberValue }.max() ?? 0
            var again: [JSONValue] = []
            for (i, e) in c.inputs.enumerated() where ["partial", "final"].contains(e["k"]?.stringValue) {
                guard case .object(var m) = withRec(e, i) else { continue }
                m.removeAll { $0.key == "t" }
                m.append(JSONMember(key: "t", value: .number((e["t"]?.numberValue ?? 0) + last + 3000)))
                again.append(.object(m))
            }
            XCTAssertEqual(acts(runStreamCase(c.with(inputs: c.inputs.enumerated().map { withRec($1, $0) } + again))), acts(base), "\(c.id): a replay changed what ran")
        }
    }

    // 11.3 equivalence (R6)
    func testEquivalenceWithTheFinalOnlyRunner() throws {
        var strict = 0, subset = 0
        func subsequence(_ a: [String], _ b: [String]) -> Bool { var i = 0; for l in b where i < a.count && a[i] == l { i += 1 }; return i == a.count }
        for c in StreamFixtures.all {
            let out = runStreamCase(c).events.map { $0.event }
            let kinds = Set(c.needs)
            if kinds.contains("again") || kinds.contains("undo") { continue } // these read the memory of the session, not only the text
            var finals: [String] = out.compactMap { if case .final(let t, _, _) = $0, !t.isEmpty { return t }; return nil }
            if finals.isEmpty { finals = c.inputs.filter { $0["k"]?.stringValue == "partial" }.suffix(1).compactMap { $0["text"]?.stringValue } }
            var runner: [String] = [], runnerAll: [String] = []
            var corrected = false
            for f in finals {
                let seg = ClauseStream.segmentFinal(f, langs: c.langs, flavor: c.flavor, config: c.config, world: StreamFixtures.streamWorld(apps: true, hooks: false))
                var kill = -1
                for (i, cl) in seg.clauses.enumerated() where cl.kind == "retract" || cl.kind == "refer" || (cl.kind == "control" && cl.ctl == .cancel) { kill = i }
                if kill >= 0 { corrected = true }
                for (i, cl) in seg.clauses.enumerated() { if cl.role == "tail" { break }; if cl.role == "local", let l = cl.line { runnerAll.append(l); if i > kill { runner.append(l) } } }
            }
            var ran: [String] = []
            let timed = runStreamCase(c).events
            for e in timed {
                if case .commit(let id, _, _, let line, _) = e.event {
                    let wasDeferred = timed.contains { if case .deferred(let d) = $0.event { return d == id && $0.t == e.t }; return false }
                    if !wasDeferred { ran.append(line) }
                }
            }
            let exotic = kinds.contains("numbers") || kinds.contains("device") || kinds.contains("click") || out.contains { if case .drop(let w) = $0 { return w == "orphan" }; return false }
            let clean = !out.contains { switch $0 { case .revisedAfterRun, .control, .cancel, .drop: return true; default: return false } }
            let revised = out.contains { if case .revisedAfterRun = $0 { return true }; return false }
            if clean && !corrected && !exotic { XCTAssertEqual(ran, runner, "\(c.id): streaming ran something else than the final-only runner"); strict += 1 }
            else if !revised && !exotic { XCTAssertTrue(subsequence(ran, runnerAll), "\(c.id): \(ran) is not part of \(runnerAll)"); subset += 1 }
        }
        XCTAssertTrue(strict > 150 && subset > 5, "\(strict) strict, \(subset) subset")
    }

    func testLowConfidenceAndStableEnd() throws {
        func mk(_ conf: Double?, final: Bool = true) -> StreamCase {
            var ins: [JSONValue] = [.obj(["t": .number(0), "k": .string("listen")]), .obj(["t": .number(300), "k": .string("partial"), "text": .string("turn on wifi")])]
            if final {
                var m: [JSONMember] = [JSONMember(key: "t", value: .number(550)), JSONMember(key: "k", value: .string("final")), JSONMember(key: "text", value: .string("turn on wifi"))]
                if let conf { m.append(JSONMember(key: "conf", value: .number(conf))) }
                ins.append(.object(m))
            }
            return StreamCase(json: .obj(["id": .string("x"), "langs": .array([.string("en")]), "flavor": .string("full"),
                                          "config": .obj(["stream": .bool(true), "earlyOpen": .bool(true), "stableMs": .number(350), "speculate": .bool(false)]), "in": .array(ins)]))
        }
        func final(_ r: StreamRun) -> (via: String?, low: Bool, t: Double)? {
            for e in r.events { if case .final(_, let via, let low) = e.event { return (via, low, e.t) } }
            return nil
        }
        XCTAssertEqual(final(runStreamCase(mk(0.3)))?.low, true)
        XCTAssertEqual(final(runStreamCase(mk(0.5)))?.low, false)
        XCTAssertEqual(final(runStreamCase(mk(nil)))?.low, false)
        let stable = final(runStreamCase(mk(nil, final: false)))
        XCTAssertEqual(stable?.via, "stable")
        XCTAssertEqual(stable?.t, 650)
    }

    func testRulesWithATestOfTheirOwn() throws {
        // tokens: marks are items of their own; Han and kana are one item per code point; spaced text is words
        XCTAssertEqual(streamTokenize("open mail, then scroll.").map { utf16String($0.t) }, ["open", "mail", ",", "then", "scroll", "."])
        XCTAssertEqual(streamTokenize("\u{30E1}\u{30FC}\u{30EB}\u{3092}\u{958B}\u{3044}\u{3066}\u{3001}\u{4E0B}\u{306B}").map { utf16String($0.t) }.count, 10)
        XCTAssertEqual(streamTokenize("open  mail\n  maps").map { "\(utf16String($0.t)):\($0.s)" }, ["open:0", "mail:6", "\n:10", "maps:13"])
        // stop and cancel: the whole text only, polite words dropped, 40 characters at most, a stop word wins
        let en = [StreamGrammars.get("en")!]
        XCTAssertEqual(streamParseControl("Stop, please!", en), .stop)
        XCTAssertEqual(streamParseControl("don't", en), .cancel)
        XCTAssertNil(streamParseControl("please stop that now", en), "only the listed phrases")
        XCTAssertNil(streamParseControl("stop the music", en))
        XCTAssertNil(streamParseControl(String(repeating: "x", count: 41), en))
        // limits
        XCTAssertEqual(StreamConstants.maxClauses, 6)
        XCTAssertEqual(StreamConstants.maxUtteranceChars, 300)
        let seven = Array(repeating: "scroll up", count: 7).joined(separator: " then ")
        XCTAssertEqual(ClauseStream.segmentFinal(seven, langs: ["en"]).clauses.count, 6)
        // rule 3: an app whose name contains the connective is not cut at it (and the same sentence without such an app is)
        let radio = StreamWorld(apps: [StreamApp(names: ["Rock and Roll Radio"])])
        XCTAssertEqual(ClauseStream.segmentFinal("open rock and roll radio", langs: ["en"], world: radio).clauses.count, 1)
        XCTAssertEqual(ClauseStream.segmentFinal("open rock and roll radio", langs: ["en"]).clauses.count, 2, "without rule 3 the final would cut")
        // verb-last languages: no cut after the verb while a negation follows (one clause, and that clause is not a command)
        let hi = ClauseStream.segmentFinal("\u{0928}\u{0940}\u{091A}\u{0947} \u{0938}\u{094D}\u{0915}\u{094D}\u{0930}\u{0949}\u{0932} \u{092E}\u{0924} \u{0915}\u{0930}\u{094B}", langs: ["hi"])
        XCTAssertEqual(hi.clauses.count, 1)
        XCTAssertEqual(hi.clauses.first?.role, "tail")
        let ja = ClauseStream.segmentFinal("\u{4E0B}\u{306B}\u{30B9}\u{30AF}\u{30ED}\u{30FC}\u{30EB}\u{3057}\u{306A}\u{3044}\u{3067}", langs: ["ja"])
        XCTAssertEqual(ja.clauses.count, 1)
        XCTAssertEqual(ja.clauses.first?.role, "tail")
        // a connective that is also a command word starts the next clause
        let zh = ClauseStream.segmentFinal("\u{5411}\u{4E0B}\u{6EDA}\u{52A8}\u{518D}\u{6765}\u{4E00}\u{6B21}", langs: ["zh"])
        XCTAssertEqual(zh.clauses.map { $0.kind ?? "" }, ["scroll", "again"])
        // the longest verb phrase wins
        XCTAssertEqual(ClauseStream.segmentFinal("\u{4E0B}\u{306B}\u{30B9}\u{30AF}\u{30ED}\u{30FC}\u{30EB}\u{3057}\u{3066}\u{623B}\u{308B}", langs: ["ja"]).clauses.map { $0.kind ?? "" }, ["scroll", "back"])
    }

    /// The whole fixture set replays inside a generous wall-clock bound (spec 10.2 asks "under 3 s" on Node; a debug build on a shared
    /// runner gets a wide margin). The exact CPU budgets of the algorithm are asserted by the JS and JVM harnesses.
    func testReplayOfTheWholeSetIsFast() throws {
        let t0 = Date()
        for c in StreamFixtures.all { _ = runStreamCase(c) }
        XCTAssertLessThan(Date().timeIntervalSince(t0), 60)
    }

    // R1: the stream code has no Surface, Hands, ActionExecutor or GateToken in scope; it imports Foundation and GuideCore only; it is pure.
    func testSourceRules() throws {
        let dir = Repo.root.appendingPathComponent("ios/Packages/GateKit/Sources/GateKit/Stream")
        let files = try FileManager.default.contentsOfDirectory(atPath: dir.path).filter { $0.hasSuffix(".swift") }
        XCTAssertGreaterThanOrEqual(files.count, 3)
        for f in files {
            var src = try String(contentsOf: dir.appendingPathComponent(f), encoding: .utf8)
            src = src.replacingOccurrences(of: "(?m)//.*$", with: "", options: .regularExpression).replacingOccurrences(of: "(?s)/\\*.*?\\*/", with: "", options: .regularExpression)
            for bad in ["Surface", "Hands", "ActionExecutor", "GateToken", "GatedAction", "URLSession", "Timer", "Date()", "Date.now", "DispatchQueue", "Task {", "random", "UserDefaults", "FileManager", "print("] {
                XCTAssertFalse(src.contains(bad), "\(f) mentions \(bad)")
            }
            XCTAssertNil(src.range(of: "\\bUtterance\\b", options: .regularExpression), "\(f) names the Utterance type (the door is the driver's)")
            let imports = src.split(separator: "\n").filter { $0.hasPrefix("import ") }.map { String($0) }.sorted()
            XCTAssertTrue(Set(imports).isSubset(of: ["import Foundation", "import GuideCore"]), "\(f) imports \(imports)")
        }
    }
}
