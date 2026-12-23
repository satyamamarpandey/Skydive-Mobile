import Foundation
import GuideCore

// ClauseStream: the pure core of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md sections 4 to 8), a port of js/stream.js.
//
// Input: timed recogniser events and feedback. Output: timed events. It holds no reference to a screen, a model or anything that can act:
// a driver turns `commit`, `tail` and `control` events into the existing calls (the door that exists) and feeds `done` back.
//
// Rules this file keeps: R2/R3 only the allowlist commits before the final; R4 taint; R5 stop and cancel win at once; R10 a retired
// recognition cannot speak again; R11 every clause text is a raw span of the person's words; R12 nothing commits while a run could not
// start; R13 device phrases are clauses that never run early. Not built (owner decisions): speculative planning, TOTP.
//
// The fixtures in shared/fixtures/voice are exact: the order of the steps below is the order of the reference, on purpose.

private let scrollKinds: Set<String> = ["scroll", "page", "again"]

private enum ClauseRole { case local, skip, tail }

private struct StreamClause {
    var a = 0, b = 0, s = 0, e = 0
    var text = ""
    var f = ""
    var next = 0
    var closed = false
    var pending = false
    var kind: String?
    var role: ClauseRole = .tail
    var tier = "none"
    var line: String?
    var inv: String?
    var slot = false
    var ctl: StreamControl?
    var i = 0
}

private struct StreamSeg {
    var text: String
    var items: [StreamItem]
    var clauses: [StreamClause]
}

private struct LastAction {
    var kind: String
    var line: String
    var inv: String?
    var at: Double
    var app: String
}

private struct LocalHit {
    var kind: String
    var line: String
    var tier: String
    var inv: String?
    var slot: Bool
}

private enum Classified {
    case control(StreamControl)
    case retract
    case refer
    case local(LocalHit)
}

/// The memory a classification threads through the clauses as if each had run (the last scroll for "again", the last action for "undo").
private final class Ctx {
    var mem: LastScroll?
    var last: LastAction?
    init(mem: LastScroll?, last: LastAction?) { self.mem = mem; self.last = last }
    func copy() -> Ctx { Ctx(mem: mem, last: last) }
}

private final class LedgerEntry {
    let id: Int
    let pos: Int
    let kind: String
    let line: String
    let f: String
    let text: String
    var done: Bool?
    let phase: StreamPhase
    init(id: Int, pos: Int, kind: String, line: String, f: String, text: String, phase: StreamPhase) {
        self.id = id; self.pos = pos; self.kind = kind; self.line = line; self.f = f; self.text = text; self.phase = phase
    }
}

private struct Track { var f: String; var seen: Int; var first: Double }

private final class Utt {
    let rec: Int
    var text = ""
    var results = 0
    var changedAt = 0.0
    var track: [Track] = []
    var seg: StreamSeg?
    var ledger: [LedgerEntry] = []
    var deferred: Set<Int> = []
    var diverged = false
    var fence = 0
    var ctl: Set<String> = []
    var tainted = false
    var dead = false
    var ended = false
    var orphan: Set<Int> = []
    var finalPrefix = 0
    var unstableFrom: Int?
    var started = false
    var startLast: LastAction?
    var startMem: LastScroll?
    init(rec: Int) { self.rec = rec }
}

private final class Drain {
    let utt: Utt
    let seg: StreamSeg
    let text: String
    var remaining: [Int]
    let tail: StreamClause?
    var tailStarted = false
    init(utt: Utt, seg: StreamSeg, text: String, remaining: [Int], tail: StreamClause?) {
        self.utt = utt; self.seg = seg; self.text = text; self.remaining = remaining; self.tail = tail
    }
}

private struct Candidate {
    var type: String
    var next: Int
    var at: Int
    var order: String
}

private struct Conn {
    var ph: [String]
    var type: String
    var order: String
}

private final class Clock { var t = 0.0 }

public final class ClauseStream {
    public let langs: [String]
    public let flavor: StreamFlavor
    private let stream: Bool
    private let earlyOpen: Bool
    private let stableMs: Double
    private let world: StreamWorld
    private let screen: ScreenSize
    private let caps: Set<String>?
    private let clock = Clock()
    private var t: Double { get { clock.t } set { clock.t = newValue } }
    private let matcher: InstantMatcher
    private let active: [StreamGrammar]
    private let apps: [(permitted: Bool, sensitive: Bool, names: [String], phrases: [[String]])]
    private var seenKinds: Set<String> = []
    private var out: [TimedStreamEvent] = []
    private var listening = false
    private var recCounter = 0
    /// The id of the current recognition (R10).
    public private(set) var rec = 0
    private var speaking = false
    private var holdOn: String?
    private var app = ""
    private var last: LastAction?
    private var realMem: LastScroll?
    public private(set) var state: StreamState = .off
    private var drain: Drain?
    private var tailRunning = false
    private var utt: Utt?

    /// - Parameters:
    ///   - langs: language tags, most specific first (English is always tried last).
    ///   - caps: the kinds the driver can do (default: everything the matcher knows).
    public init(langs: [String] = ["en"], flavor: StreamFlavor = .full, config: StreamConfig = StreamConfig(), world: StreamWorld = StreamWorld(), caps: Set<String>? = nil) {
        self.langs = langs
        self.flavor = flavor
        self.stream = config.stream
        self.earlyOpen = config.earlyOpen
        let ms = config.stableMs.isNaN || config.stableMs == 0 ? StreamConstants.stableMs : config.stableMs
        self.stableMs = min(StreamConstants.stableMaxMs, max(StreamConstants.stableMinMs, ms))
        self.world = world
        self.screen = ScreenSize(width: world.screenWidth, height: world.screenHeight)
        self.caps = caps
        let clock = self.clock
        self.matcher = InstantMatcher(now: { clock.t })
        self.active = grammarOrder(langs).compactMap { StreamGrammars.get($0) }
        self.apps = world.apps.map { a in (a.permitted, a.sensitive, a.names.map { MatchText.fold($0) }, a.names.map(streamPhrase)) }
    }

    /// The kinds of command any classification named so far (sorted): what a fixture's `needs` lists.
    public var kindsSeen: [String] { seenKinds.sorted { Array($0.utf16).lexicographicallyPrecedes(Array($1.utf16)) } }

    // MARK: public entry

    /// Delivers one input at time `t` (ms) and returns what the layer answers with, in order.
    public func feed(_ t: Double, _ input: StreamInput) -> [TimedStreamEvent] {
        out = []
        self.t = t
        switch input {
        case .listen: doListen()
        case .stopListening: doStopListening()
        case .partial(let text, let finalPrefix, let unstableFrom, let rec): result(text: text, isFinal: false, finalPrefix: finalPrefix, unstableFrom: unstableFrom, rec: rec, conf: nil)
        case .final(let text, let conf, let rec): result(text: text, isFinal: true, finalPrefix: nil, unstableFrom: nil, rec: rec, conf: conf)
        case .hold(let on, let why): holdOn = on ? (why ?? "service") : nil
        case .speaking(let on): doSpeaking(on)
        case .touch: doTouch()
        case .screen(let a): app = a
        case .done(let id, let ok): doDone(id, ok)
        case .deferred(let id): doDeferred(id)
        case .tick: doTick()
        }
        pump()
        syncState()
        return out
    }

    private func emit(_ e: StreamEvent) { out.append(TimedStreamEvent(t: t, event: e)) }

    // MARK: recognition lifecycle

    private func newRec() {
        recCounter += 1
        rec = recCounter
        utt = Utt(rec: rec)
    }

    private func doListen() {
        if listening { return }
        listening = true
        newRec()
    }

    private func doStopListening() {
        if !listening { return }
        let ids = queuedIds(utt)
        if !ids.isEmpty { emit(.cancel(ids: ids, why: "listening")) }
        listening = false
        drain = nil
        tailRunning = false
        utt = nil
        last = nil
        speaking = false
    }

    /// R10: the recognition ended; its id is retired and a new one starts.
    private func retire() { newRec() }

    private func doSpeaking(_ on: Bool) {
        speaking = on
        if on, listening, let u = utt {
            let ids = queuedIds(u)
            u.tainted = true
            if !ids.isEmpty { emit(.cancel(ids: ids, why: "tainted")) }
        }
    }

    private func doTouch() {
        if !listening { return }
        let ids = queuedIds(utt)
        if !ids.isEmpty { emit(.cancel(ids: ids, why: "touch")) }
        if let u = utt, let s = u.seg { u.fence = s.clauses.count }
        drain = nil
    }

    // MARK: a recogniser result

    private func result(text raw: String, isFinal: Bool, finalPrefix: String?, unstableFrom: Int?, rec evRec: Int?, conf: Double?) {
        if !listening { return }
        if (evRec ?? rec) != rec { emit(.drop(why: "stale")); return } // R10
        guard let u = utt else { return }
        if u.results == 0 && !u.started { u.started = true; u.startLast = last; u.startMem = realMem }
        let text = JS.trim(raw)
        // R5: stop and cancel before anything else (taint, busy, held)
        let seg = segment(text, final: isFinal, u: u)
        let ctl = controls(u, text, seg)
        if ctl == .stop { return } // the recognition was retired
        if u.tainted { // R4
            if ctl == nil { emit(.drop(why: "tainted")) }
            if isFinal { retire() }
            return
        }
        if busy {
            if ctl == nil { emit(.drop(why: "busy")) }
            if isFinal { retire() }
            return
        }
        if text.isEmpty && isFinal { retire(); return }
        track(u, text, seg, finalPrefix: finalPrefix, unstableFrom: unstableFrom)
        align(u, seg)
        if isFinal { endUtterance(u, text, conf: conf, via: nil) }
    }

    private var busy: Bool { tailRunning || drain != nil }

    private func running(_ u: Utt?) -> Int { u?.ledger.filter { $0.done == nil }.count ?? 0 }

    private func doTick() {
        if !listening { return }
        guard let u = utt else { return }
        if !u.tainted && u.results > 0 && !u.text.isEmpty && t - u.changedAt >= stableMs { // StableText: the end of the utterance
            endUtterance(u, u.text, conf: nil, via: "stable")
        }
    }

    // MARK: seen and age per clause position (5.2)

    private func track(_ u: Utt, _ text: String, _ seg: StreamSeg, finalPrefix: String?, unstableFrom: Int?) {
        if !JS.same(text, u.text) { u.changedAt = t }
        u.text = text
        u.results += 1
        u.seg = seg
        u.finalPrefix = finalPrefix.map { JS.trim($0).utf16.count } ?? 0
        u.unstableFrom = unstableFrom
        let prev = u.track
        u.track = seg.clauses.enumerated().map { i, c in
            i < prev.count && prev[i].f == c.f ? Track(f: c.f, seen: prev[i].seen + 1, first: prev[i].first) : Track(f: c.f, seen: 1, first: t)
        }
    }

    // MARK: the ledger (5.3)

    private func align(_ u: Utt, _ seg: StreamSeg) {
        if u.diverged || u.ledger.isEmpty { return }
        for e in u.ledger {
            let c = e.pos < seg.clauses.count ? seg.clauses[e.pos] : nil
            if let c, c.role == .local, c.f == e.f || c.line == e.line { continue }
            if let c, scrollKinds.contains(e.kind) {
                if let r = amountTail(c.f, e.f) {
                    if r == .full && !u.orphan.contains(e.id) { u.orphan.insert(e.id); emit(.drop(why: "orphan")) }
                    continue
                }
            }
            u.diverged = true
            emit(.revisedAfterRun(e.id))
            return
        }
    }

    private enum AmountTail { case full, prefix }

    /// Is `cf` the ledger text followed only by amount-tail words (a scroll that is being extended)?
    private func amountTail(_ cf: String, _ ef: String) -> AmountTail? {
        let c16 = Array(cf.utf16), e16 = Array(ef.utf16)
        if c16.count < e16.count + 1 || Array(c16[0..<e16.count]) != e16 || c16[e16.count] != 0x20 { return nil }
        let rest = streamTokenize(utf16String(c16[(e16.count + 1)...])).filter { !$0.mark }
        if rest.isEmpty { return nil }
        let lists = active.flatMap { $0.amountTail }
        var i = 0
        while i < rest.count {
            let n = longestAt(rest, i, lists)
            if n == 0 { break }
            i += n
        }
        if i == rest.count { return .full }
        let tail = rest[i...].map { $0.f }
        if lists.contains(where: { ph in ph.count > tail.count && tail.indices.allSatisfy { tail[$0] == ph[$0] } }) { return .prefix }
        return nil
    }

    // MARK: stop, cancel (7.1)

    private func controls(_ u: Utt, _ text: String, _ seg: StreamSeg) -> StreamControl? {
        var hits: [(c: StreamControl, idx: Int)] = []
        if let whole = streamParseControl(text, active) { hits.append((whole, -1)) }
        else if !u.tainted {
            // form 2: a clause that is itself a stop or cancel word. A stop word stops wherever it stands; a cancel word only ends
            // something when it is the last clause and a boundary precedes it or something already ran; elsewhere it is a retract fence.
            let cl = seg.clauses
            for (i, c) in cl.enumerated() {
                if c.ctl == .stop { hits.append((.stop, i)) }
                else if c.ctl == .cancel, i == cl.count - 1, i > 0 || !u.ledger.isEmpty { hits.append((.cancel, i)) }
            }
        }
        if hits.isEmpty { return nil }
        let h = hits.first(where: { $0.c == .stop }) ?? hits[0]
        let key = "\(h.c.rawValue):\(h.idx)"
        if h.c == .cancel && u.ctl.contains(key) { return .cancel } // already acted on: the utterance goes on
        u.ctl.insert(key)
        emit(.control(h.c))
        let ids = queuedIds(u, seg, ignoreKill: true)
        if !ids.isEmpty { emit(.cancel(ids: ids, why: h.c.rawValue)) }
        drain = nil
        tailRunning = false
        if h.c == .stop { retire(); return .stop }
        u.fence = h.idx < 0 ? 0 : h.idx // what stood before the cancel word is cleared; what comes after is a new queue (the word itself never runs)
        return .cancel
    }

    /// Ids (position + 1) of the clauses that would still run: not committed, not dead, in the open utterance and in the queue of an ended one.
    private func queuedIds(_ u: Utt?, _ seg: StreamSeg? = nil, ignoreKill: Bool = false) -> [Int] {
        var ids: [Int] = []
        if let u, !u.ended, let s = seg ?? u.seg {
            let kill = ignoreKill ? -1 : killIndex(s.clauses)
            for (i, c) in s.clauses.enumerated() {
                if c.role == .skip || i < u.fence || i < kill { continue }
                if u.ledger.contains(where: { $0.pos == i }) { continue }
                ids.append(i + 1)
            }
        }
        if let d = drain, u == nil || d.utt === u || seg == nil {
            for i in d.remaining { ids.append(i + 1) }
            if let tl = d.tail, !d.tailStarted { ids.append(tl.i + 1) }
        }
        return Array(Set(ids)).sorted()
    }

    /// 7.2: a retract (or a referential correction) kills every clause before it.
    private func killIndex(_ clauses: [StreamClause]) -> Int {
        var k = -1
        for (i, c) in clauses.enumerated() where c.kind == "retract" || c.kind == "refer" || (c.kind == "control" && c.ctl == .cancel) { k = i }
        return k
    }

    // MARK: feedback from the runner

    private func entry(_ id: Int) -> (u: Utt, e: LedgerEntry)? {
        for u in [utt, drain?.utt] {
            if let u, let e = u.ledger.first(where: { $0.id == id }) { return (u, e) }
        }
        return nil
    }

    private func doDone(_ id: StreamRunID, _ ok: Bool) {
        if id == .tail {
            tailRunning = false
            emit(.done(.tail, ok: ok))
            if let d = drain, d.tailStarted { drain = nil }
            return
        }
        guard case .clause(let n) = id else { return }
        let r = entry(n)
        emit(.done(id, ok: ok))
        guard let r else { return }
        r.e.done = ok
        if !ok { // 6.1: the rest of the utterance is not run
            let ids = queuedIds(r.u).filter { $0 > r.e.id }
            let d = drain.flatMap { $0.utt === r.u ? $0 : nil }
            if !ids.isEmpty { emit(.cancel(ids: ids, why: "failed")) }
            r.u.dead = true
            if d != nil { drain = nil }
        }
    }

    /// 5.2 condition 5: the gate said confirm or refuse; the clause did not run and waits for the final.
    private func doDeferred(_ id: Int) {
        let r = entry(id)
        emit(.deferred(id))
        guard let r else { return }
        r.u.ledger.removeAll { $0 === r.e }
        r.u.deferred.insert(r.e.pos)
    }

    // MARK: commits

    /// Condition 2 of 5.2 and R12 that every commit before the final needs.
    private func cond(_ u: Utt) -> Bool { listening && !u.tainted && !u.diverged && !u.dead && holdOn == nil && !speaking && !busy }

    private func pump() {
        if !listening { return }
        pumpDrain()
        guard let u = utt, let seg = u.seg, u.results > 0, cond(u) else { return }
        guard let c = nextClause(u, seg) else { return }
        if !allowedNow(u, c) { return }
        commit(u, c, .partial)
    }

    /// The first live local clause that has not run, or nil when the queue is blocked (a tail, a running clause, a deferral).
    private func nextClause(_ u: Utt, _ seg: StreamSeg) -> StreamClause? {
        let kill = killIndex(seg.clauses)
        for (i, c) in seg.clauses.enumerated() {
            if c.role == .skip { continue }
            if i < u.fence || i < kill { continue }
            if c.role == .tail { return nil }
            if let e = u.ledger.first(where: { $0.pos == i }) { if e.done != true { return nil }; continue }
            if u.deferred.contains(i) { return nil }
            return c
        }
        return nil
    }

    private func allowedNow(_ u: Utt, _ c: StreamClause) -> Bool {
        let tier = c.tier
        if tier == "none" { return false }
        if tier == "open" && !(stream && earlyOpen) { return false }
        guard c.i < u.track.count else { return false }
        let tr = u.track[c.i]
        if let uf = u.unstableFrom, c.e > uf { return false } // 5.2 condition 3 (engine reports an unstable suffix)
        let age = t - tr.first
        let inFinalPrefix = u.finalPrefix > 0 && c.e <= u.finalPrefix // web: wholly inside isFinal results
        if tier == "now" { return c.closed ? (inFinalPrefix || tr.seen >= StreamConstants.seenMin || age >= StreamConstants.closeHoldMs) : true }
        if tier == "hold" { return inFinalPrefix || age >= StreamConstants.holdMs }
        if tier == "open" {
            if !c.closed { return false } // B tail-open: never
            if !openOk(c) { return false }
            return inFinalPrefix || (tr.seen >= StreamConstants.seenMin && age >= StreamConstants.openHoldMs)
        }
        return false
    }

    /// Tier B: the name resolves to exactly one app that is permitted and not sensitive.
    private func openOk(_ c: StreamClause) -> Bool {
        guard let line = c.line, line.hasPrefix("open "), let q = takeQuoted(String(line.dropFirst(5))) else { return false }
        let name = MatchText.fold(q.text)
        let hits = apps.filter { $0.names.contains(name) }
        return hits.count == 1 && hits[0].permitted && !hits[0].sensitive
    }

    private func commit(_ u: Utt, _ c: StreamClause, _ phase: StreamPhase) {
        var id = c.i + 1
        if u.ledger.contains(where: { $0.id == id }) { id = (u.ledger.map { $0.id }.max() ?? 0) + 1 } // a diverged utterance runs a clause again at its final
        let kind = c.kind ?? "", line = c.line ?? ""
        u.ledger.append(LedgerEntry(id: id, pos: c.i, kind: kind, line: line, f: c.f, text: c.text, phase: phase))
        if scrollKinds.contains(kind) { realMem = memAfter(c.text) } // the matcher's memory (the real one, for `again`)
        last = LastAction(kind: kind, line: line, inv: c.inv, at: t, app: app)
        emit(.commit(id: id, text: c.text, kind: kind, line: line, phase: phase))
    }

    private func memAfter(_ span: String) -> LastScroll? {
        let keep = matcher.lastScroll
        matcher.lastScroll = realMem
        _ = matcher.run(span, screen, langs, false)
        let after = matcher.lastScroll
        matcher.lastScroll = keep
        return after
    }

    // MARK: the end of an utterance (6.2)

    private func endUtterance(_ u: Utt, _ text: String, conf: Double?, via: String?) {
        if u.ended { return }
        u.ended = true
        let heldNow = holdOn != nil
        emit(.final(text: text, via: via, lowConfidence: conf.map { $0 < StreamConstants.confMin } ?? false))
        retire()
        if heldNow { emit(.drop(why: "held")); return } // R12: the final is not run
        if text.isEmpty { return }
        // a final in a diverged utterance: each ledger entry consumes, in order, the first not yet consumed final clause with the same line
        let final = segment(text, final: true, u: u)
        align(u, final)
        let kill = killIndex(final.clauses)
        var consumed: Set<Int> = []
        if u.diverged {
            for e in u.ledger {
                if let j = final.clauses.indices.first(where: { final.clauses[$0].role == .local && !consumed.contains($0) && final.clauses[$0].line == e.line }) { consumed.insert(j) }
            }
        } else { for e in u.ledger { consumed.insert(e.pos) } }
        var remaining: [Int] = []
        var tail: StreamClause?
        for (i, c) in final.clauses.enumerated() {
            if c.role == .skip || i < u.fence || i < kill { continue }
            if c.role == .tail { tail = c; break }
            if !consumed.contains(i) { remaining.append(i) }
        }
        if u.dead { return }
        if !remaining.isEmpty || tail != nil || running(u) > 0 { drain = Drain(utt: u, seg: final, text: text, remaining: remaining, tail: tail) }
    }

    private func pumpDrain() {
        guard let d = drain, !tailRunning, running(d.utt) == 0 else { return }
        if d.utt.dead { drain = nil; return }
        if !d.remaining.isEmpty {
            if holdOn != nil { return } // R12: a run could not start
            let i = d.remaining.removeFirst()
            commit(d.utt, d.seg.clauses[i], .final)
            return
        }
        if let tl = d.tail, !d.tailStarted {
            if holdOn != nil { return }
            d.tailStarted = true
            let prelude = d.utt.ledger.filter { $0.done == true }.suffix(StreamConstants.preludeMax).map { streamPrefix($0.line, StreamConstants.preludeChars) }
            if flavor == .play {
                emit(.notUnderstood(text: tl.text, done: prelude, refer: tl.kind == "refer"))
                drain = nil
                return
            }
            tailRunning = true
            last = LastAction(kind: "model", line: "", inv: nil, at: t, app: app)
            emit(.tail(task: d.text, prelude: prelude))
            return
        }
        drain = nil
    }

    // MARK: the states of section 8

    private func syncState() {
        let s: StreamState
        let u = utt
        if !listening { s = .off }
        else if speaking { s = .speaking }
        else if holdOn == "confirm" { s = .confirm }
        else if tailRunning { s = .thinking }
        else if running(u) + running(drain?.utt) > 0 || (drain.map { !$0.remaining.isEmpty || ($0.tail != nil && !$0.tailStarted) } ?? false) { s = .acting }
        else if let u, u.results > 0, !u.text.isEmpty, !u.tainted { s = .hearing }
        else { s = .listening }
        if s != state { state = s; emit(.state(s)) }
    }

    // MARK: segmentation (4.4)

    /// Cuts a transcript into clauses. Recomputed from scratch on every result (4.4). `final` waives rule 4 (a weak connective needs no
    /// command-like word to its right). The memory of the last scroll and of the last action is threaded through the clauses as if each
    /// had run, so "scroll down and again" and "scroll down then undo" classify as the runner will see them.
    private func segment(_ text: String, final: Bool, u: Utt?) -> StreamSeg {
        let u16 = Array(text.utf16)
        let items = makeItems(text)
        let n = items.count
        var clauses: [StreamClause] = []
        let ctx: Ctx
        if let u, u.started { ctx = Ctx(mem: u.startMem, last: u.startLast) } else { ctx = Ctx(mem: realMem, last: last) }
        let connAll = connectives()
        var pos = 0
        while pos < n {
            while true { // leading marks and connectives belong to neither clause
                if pos >= n { break }
                if items[pos].mark || items[pos].conj { pos += 1; continue }
                let L = longestAt(items, pos, connAll.map { $0.ph })
                if L > 0 && !connIsCommand(u16, items, pos, clauses.count, final, ctx, connAll) { pos += L; continue }
                break
            }
            if pos >= n { break }
            var c = scanClause(u16, items, pos, clauses.count, final, ctx, connAll)
            c.i = clauses.count
            clauses.append(c)
            pos = c.next
        }
        // "click N" keeps today's 150 ms hold only as the whole utterance (5.1)
        for i in clauses.indices where clauses[i].kind == "click" { clauses[i].tier = clauses.count == 1 && !clauses[i].closed ? "hold" : "none" }
        return StreamSeg(text: text, items: items, clauses: clauses)
    }

    private func makeItems(_ text: String) -> [StreamItem] {
        let items = streamTokenize(text)
        let conj = active.flatMap { $0.prefixConj }
        if conj.isEmpty { return items }
        var out: [StreamItem] = []
        for it in items {
            var hit: String?
            let f16 = Array(it.f.utf16)
            if !it.mark && it.t.count > 1 {
                for p in conj {
                    let p16 = Array(p.utf16)
                    if f16.count > p16.count && it.t.count > p16.count && Array(f16[0..<p16.count]) == p16 {
                        let rest = utf16String(f16[p16.count...])
                        if active.contains(where: { $0.starters.contains(rest) || $0.instantWords.contains(rest) }) { hit = p; break }
                    }
                }
            }
            if let hit {
                let n = hit.utf16.count
                out.append(StreamItem(s: it.s, e: it.s + n, t: Array(it.t[0..<n]), f: hit, mark: false, conj: true))
                out.append(StreamItem(s: it.s + n, e: it.e, t: Array(it.t[n...]), f: utf16String(f16[n...])))
            } else { out.append(it) }
        }
        return out
    }

    private func connectives() -> [Conn] {
        var list: [Conn] = []
        for g in active {
            for ph in g.seq { list.append(Conn(ph: ph, type: "seq", order: g.order)) }
            for ph in g.and { list.append(Conn(ph: ph, type: "and", order: g.order)) }
        }
        return list
    }

    private func longestConn(_ items: [StreamItem], _ i: Int, _ connAll: [Conn]) -> Conn? {
        var best: Conn?
        for c in connAll where phraseAt(items, i, c.ph) {
            if best == nil || c.ph.count > best!.ph.count || (c.ph.count == best!.ph.count && c.type == "seq" && best!.type != "seq") { best = c }
        }
        return best
    }

    private func span(_ u16: [UInt16], _ items: [StreamItem], _ a: Int, _ b: Int) -> String { JS.trim(utf16String(u16[items[a].s..<items[b - 1].e])) }

    private func scanClause(_ u16: [UInt16], _ items: [StreamItem], _ start: Int, _ index: Int, _ final: Bool, _ ctx: Ctx, _ connAll: [Conn]) -> StreamClause {
        let n = items.count
        func mk(_ a: Int, _ b: Int, _ next: Int, _ closed: Bool, _ lc: Classified?, pending: Bool = false) -> StreamClause {
            makeClause(u16, items, a, b, next, closed, lc, ctx, pending: pending)
        }
        // a referential correction ("no, I mean the other one") at the start of a clause: a tail that also retracts (7.3)
        if !stream { return mk(start, n, n, false, nil) }
        let rf = active.reduce(0) { max($0, longestAt(items, start, $1.refer)) }
        if rf > 0 { return mk(start, n, n, false, .refer) }
        // a retract word at the start of a clause, followed at once by a new command: "no wait open mail" (7.2)
        let rt = active.reduce(0) { max($0, longestAt(items, start, $1.retract)) }
        if rt > 0, start + rt < n, !items[start + rt].mark, longestConn(items, start + rt, connAll) == nil {
            let probe = scanClause(u16, items, start + rt, index + 1, final, ctx.copy(), connAll)
            if probe.role == .local { return mk(start, start + rt, start + rt, true, .retract) }
        }
        let limited = index >= StreamConstants.maxClauses - 1
        if !limited {
            var p = start + 1
            while p <= n {
                defer { p += 1 }
                for cand in candidates(items, start, p, final, connAll) {
                    if cand.at >= 0, cand.at < items.count, items[cand.at].s >= StreamConstants.maxUtteranceChars { continue }
                    let keepMem = ctx.mem, keepLast = ctx.last
                    func restore() { ctx.mem = keepMem; ctx.last = keepLast }
                    let left = span(u16, items, start, p)
                    guard let lc = classify(left, ctx) else { restore(); continue }
                    if case .local(let h) = lc, h.kind == "type" || h.slot { restore(); return mk(start, n, n, false, nil) }
                    if cand.type == "and" || cand.type == "seq" {
                        if appWindow(items, cand) { restore(); continue } // rule 3
                    }
                    if cand.order == "ov", cand.type == "and" || cand.type == "verbend", typeFinalAhead(items, cand.next) { restore(); continue }
                    var closed = true
                    if cand.type == "and" && cand.order == "vo" {
                        if cand.next < items.count {
                            let right = items[cand.next]
                            if !final && !isStarter(right.f) { restore(); continue } // rule 4
                        } else if !final { closed = false } // pending: closes nothing yet
                    }
                    if !closed { return mk(start, p, n, false, lc, pending: true) }
                    // a connective that is also the first word of a command ("再来一次", Hindi "और") starts the next clause instead of being dropped
                    let next = (cand.type == "seq" || cand.type == "and") && connIsCommand(u16, items, cand.at, index + 1, final, ctx, connAll) ? cand.at : cand.next
                    return mk(start, p, next, true, lc)
                }
            }
        }
        return mk(start, n, n, false, nil)
    }

    /// True when the clause that starts at the connective itself is a command (the connective is also an instant word).
    private func connIsCommand(_ u16: [UInt16], _ items: [StreamItem], _ at: Int, _ index: Int, _ final: Bool, _ ctx: Ctx, _ connAll: [Conn]) -> Bool {
        if !active.contains(where: { $0.instantWords.contains(items[at].f) }) { return false }
        let probe = scanClause(u16, items, at, index, final, ctx.copy(), connAll.filter { !$0.ph.isEmpty && !phraseAt(items, at, $0.ph) })
        return probe.role == .local
    }

    private func isStarter(_ f: String) -> Bool { active.contains { $0.starters.contains(f) || $0.instantWords.contains(f) } }

    private func typeFinalAhead(_ items: [StreamItem], _ from: Int) -> Bool {
        let fs = from < items.count ? items[from...].filter { !$0.mark } : []
        if fs.isEmpty { return false }
        return active.contains { g in g.typeFinal.contains { endsWithPhrase(fs, fs.count, $0) } }
    }

    /// Candidates at the gap before item p, in the order the spec lists them.
    private func candidates(_ items: [StreamItem], _ start: Int, _ p: Int, _ final: Bool, _ connAll: [Conn]) -> [Candidate] {
        let n = items.count
        var out: [Candidate] = []
        // a converb or a clause-final verb phrase ends at item p - 1 (verb-last languages)
        for g in active {
            for ph in g.converb where endsWithPhrase(items, p, ph) && p - ph.count >= start && p < n && !negAhead(items, p) {
                out.append(Candidate(type: "converb", next: p, at: p - 1, order: g.order))
            }
            if g.order == "ov", p < n, !items[p].mark {
                for ph in g.finals where endsWithPhrase(items, p, ph) && p - ph.count >= start {
                    // the longest match: a longer verb phrase that starts at the same place and runs on through the next items is not ended here
                    if g.finals.contains(where: { $0.count > ph.count && phraseAt(items, p - ph.count, $0) }) { continue }
                    let rest = items[p...].filter { !$0.mark }.map { $0.f }
                    var polite = false
                    for pp in g.politeEnd where pp.count == rest.count && pp.indices.allSatisfy({ rest[$0] == pp[$0] }) { polite = true; break }
                    if !polite && !negAhead(items, p) { out.append(Candidate(type: "verbend", next: p, at: p - 1, order: g.order)); break }
                }
            }
        }
        if p < n {
            let it = items[p]
            if it.mark { out.append(Candidate(type: "mark", next: p + 1, at: p, order: "vo")) }
            else if it.conj { out.append(Candidate(type: "prefix", next: p + 1, at: p, order: "vo")) }
            else if let c = longestConn(items, p, connAll) { out.append(Candidate(type: c.type, next: p + c.ph.count, at: p, order: c.order)) }
        }
        return out
    }

    /// Verb-last languages put the negation after the verb: a cut after the verb would leave the negation in the next clause and the
    /// command in front of it would run. So no verb-end or converb cut is made while a negation stands in the text that follows, up to
    /// the next mark or connective. (A rule added to 4.4: the stricter reading of rule 3.)
    private func negAhead(_ items: [StreamItem], _ from: Int) -> Bool {
        let connAll = connectives()
        var i = from
        while i < items.count {
            if items[i].mark || longestConn(items, i, connAll) != nil { return false }
            if active.contains(where: { g in g.neg.contains { phraseAt(items, i, $0) } }) { return true }
            i += 1
        }
        return false
    }

    /// Rule 3: a permitted app whose name contains the window around a connective is not cut at it.
    private func appWindow(_ items: [StreamItem], _ cand: Candidate) -> Bool {
        let a = max(0, cand.at - 1)
        let b = min(items.count, cand.next + 1)
        if a >= b { return false }
        let win = items[a..<b].filter { !$0.mark }.map { $0.f }
        if win.count < 2 { return false }
        return apps.contains { app in app.permitted && app.phrases.contains { containsPhrase($0, win) } }
    }

    private func makeClause(_ u16: [UInt16], _ items: [StreamItem], _ a: Int, _ b: Int, _ next: Int, _ closed: Bool, _ lcIn: Classified?, _ ctx: Ctx, pending: Bool) -> StreamClause {
        let s = items[a].s
        let e = items[b - 1].e
        let raw = JS.trim(utf16String(u16[s..<e]))
        var c = StreamClause()
        c.a = a; c.b = b; c.s = s; c.e = s + raw.utf16.count; c.text = raw
        c.f = items[a..<b].filter { !$0.mark }.map { $0.f }.joined(separator: " ")
        c.next = next; c.closed = closed; c.pending = pending
        let lc = lcIn ?? classify(raw, ctx)
        guard let lc else { return c }
        switch lc {
        case .refer: c.kind = "refer"; c.role = .tail
        case .control(let k): c.kind = "control"; c.role = .skip; c.ctl = k
        case .retract: c.kind = "retract"; c.role = .skip
        case .local(let h):
            c.kind = h.kind; c.role = .local; c.line = h.line; c.tier = h.tier; c.inv = h.inv
            if h.slot { c.slot = true }
            seenKinds.insert(h.kind)
        }
        return c
    }

    fileprivate func finalView(_ text: String) -> StreamSegmentView {
        let seg = segment(JS.trim(text), final: true, u: nil)
        return StreamSegmentView(clauses: seg.clauses.map { c in
            StreamSegmentView.Clause(kind: c.kind, role: c.role == .local ? "local" : c.role == .skip ? "skip" : "tail", line: c.line, ctl: c.ctl, text: c.text)
        })
    }

    // MARK: the classifier (4.3)

    private func tierOf(_ kind: String) -> String {
        if StreamAllowlist.now.contains(kind) { return "now" }
        if StreamAllowlist.hold.contains(kind) { return "hold" }
        if kind == StreamAllowlist.open { return "open" }
        return "none"
    }

    private func local(_ kind: String, _ line: String, _ ctx: Ctx, inv: String? = nil, slot: Bool = false) -> LocalHit? {
        if let caps, !caps.contains(kind) { return nil }
        ctx.last = LastAction(kind: kind, line: line, inv: inv, at: t, app: app)
        return LocalHit(kind: kind, line: line, tier: tierOf(kind), inv: inv, slot: slot)
    }

    private func classify(_ span: String, _ ctx: Ctx) -> Classified? {
        let raw = JS.trim(span)
        if raw.isEmpty { return nil }
        // 1. stop and cancel
        if let c = streamParseControl(raw, active) { return .control(c) }
        // 2. corrections: the whole span, after the polite words
        let toks = streamCleanTokens(raw)
        for g in active {
            let bare = streamDropFill(toks, g.control.fill)
            func eq(_ ph: [String]) -> Bool { g.nospace ? ph.joined() == bare.joined() : ph.joined(separator: " ") == bare.joined(separator: " ") }
            if g.retract.contains(where: eq) { return .retract }
            if g.undo.contains(where: eq) { return undo(ctx).map { .local($0) } }
        }
        let fs = streamTokenize(MatchText.fold(raw)).filter { !$0.mark }.map { $0.f }
        // 3. negation: nothing local
        if active.contains(where: { g in g.neg.contains { containsPhrase(fs, $0) } }) { return nil }
        let f = MatchText.fold(raw)
        // 4. numbers (platform hook; the PWA has none)
        if let num = world.numbers?(f) { return local(num.kind, num.line, ctx, inv: num.inv).map { .local($0) } }
        // 7. device phrases (R13; platform hook): asked before the instant matcher
        if let dev = world.device?(f) { return local("device", dev.line, ctx, slot: dev.slot).map { .local($0) } }
        // 5. the instant matcher (a peek: the memory of the last scroll is the one threaded through this segmentation)
        let keep = matcher.lastScroll
        matcher.lastScroll = ctx.mem
        let r = matcher.run(raw, screen, langs, false)
        let after = matcher.lastScroll
        matcher.lastScroll = keep
        if let r {
            var line = r.out
            if line.hasSuffix("\n") { line.removeLast() }
            let lc = local(r.kind, line, ctx)
            if lc != nil, scrollKinds.contains(r.kind) { ctx.mem = after }
            return lc.map { .local($0) }
        }
        // 6. two-part verbs (German "mach X auf")
        return frame(raw, fs, ctx).map { .local($0) }
    }

    private func isNameChar(_ u: Unicode.Scalar) -> Bool {
        JS.isLetterMarkNumber(u) || u == " " || u == "." || u == "'" || u == "&" || u == "+" || u == "-"
    }

    private func frame(_ raw: String, _ fs: [String], _ ctx: Ctx) -> LocalHit? {
        for g in active {
            for fr in g.frames {
                if fs.count < fr.first.count + fr.last.count { continue }
                if !fr.first.indices.allSatisfy({ fs[$0] == fr.first[$0] }) { continue }
                if !fr.last.indices.allSatisfy({ fs[fs.count - fr.last.count + $0] == fr.last[$0] }) { continue }
                let mid = Array(fs[fr.first.count..<(fs.count - fr.last.count)])
                if fr.kind == "open" {
                    if mid.isEmpty || mid.contains(where: { g.tasky.contains($0) }) { continue }
                    let toks = streamTokenize(raw).filter { !$0.mark }
                    var a = fr.first.count
                    let b = toks.count - fr.last.count
                    if b - a > 1, a < toks.count, g.articles.contains(toks[a].f) { a += 1 }
                    if b - a < 1 || a >= toks.count || b > toks.count { continue }
                    let u16 = Array(raw.utf16)
                    let name = JS.trim(utf16String(u16[toks[a].s..<toks[b - 1].e]))
                    let sc = name.unicodeScalars
                    if sc.isEmpty || sc.count > 40 || !sc.allSatisfy(isNameChar) { continue }
                    var esc = String.UnicodeScalarView()
                    for u in sc { if u == "\\" || u == "\"" { esc.append("\\") }; esc.append(u) }
                    return local("open", "open \"\(String(esc))\"", ctx)
                }
                if fr.kind == "back" || fr.kind == "home", mid.allSatisfy({ g.frameFill.contains($0) }), mid.count <= 2 {
                    return local(fr.kind, fr.kind == "back" ? "press back" : "press home", ctx)
                }
            }
        }
        return nil
    }

    /// "undo" (7.4): local only for the last streamed or instant action of this session, in the window, in the same app.
    private func undo(_ ctx: Ctx) -> LocalHit? {
        guard let l = ctx.last, t - l.at <= StreamConstants.undoWindowMs, l.app == app else { return nil }
        if scrollKinds.contains(l.kind) {
            // ^scroll (-?\d+) (-?\d+) 0 (-?\d+)$
            let p = l.line.split(separator: " ", omittingEmptySubsequences: false).map(String.init)
            func isInt(_ s: String) -> Bool {
                let d = s.hasPrefix("-") ? s.dropFirst() : Substring(s)
                return !d.isEmpty && d.unicodeScalars.allSatisfy { $0.value >= 0x30 && $0.value <= 0x39 }
            }
            guard p.count == 5, p[0] == "scroll", isInt(p[1]), isInt(p[2]), p[3] == "0", isInt(p[4]), let dy = Int64(p[4]) else { return nil }
            return local("undo", "scroll \(p[1]) \(p[2]) 0 \(-dy)", ctx)
        }
        if l.kind == "numbers", let inv = l.inv, !inv.isEmpty { return local("undo", inv, ctx) }
        if ["open", "back", "home", "clear"].contains(l.kind) { // "I can't undo that. Say back or home.": a local answer, never early
            guard var lc = local("undo", "undo-none", ctx) else { return nil }
            lc.tier = "none"
            return lc
        }
        return nil // a tap, a type or a model run: not local
    }
}

/// The first `n` UTF-16 units of `s` (`s.slice(0, n)`), never cutting a surrogate pair in a way Swift cannot hold.
func streamPrefix(_ s: String, _ n: Int) -> String {
    let u = Array(s.utf16)
    if u.count <= n { return s }
    return utf16String(u[0..<n])
}

/// A view of a segmentation for the equivalence test of spec 11.3 (the final-only runner): internal, never used by a driver.
struct StreamSegmentView {
    struct Clause { var kind: String?; var role: String; var line: String?; var ctl: StreamControl?; var text: String }
    var clauses: [Clause]
}

extension ClauseStream {
    /// Segmentation of a final transcript by a fresh stream (`segmentFinal` of js/stream.js).
    static func segmentFinal(_ text: String, langs: [String], flavor: StreamFlavor = .full, config: StreamConfig = StreamConfig(), world: StreamWorld = StreamWorld()) -> StreamSegmentView {
        let cs = ClauseStream(langs: langs, flavor: flavor, config: config, world: world)
        return cs.finalView(text)
    }
}

/// Stop and cancel for a text heard on its own (a driver that has no stream open, such as a run that is going): the whole text, and the
/// last clause when a boundary precedes it (spec 7.1, forms 1 and 2). It can only end something. Form 2 is not applied while tainted
/// (Updraft's own sentence may end in such a word).
public enum SpokenControls {
    public static func parse(_ text: String, langs: [String], lastClause: Bool = true) -> StreamControl? {
        let active = grammarOrder(langs).compactMap { StreamGrammars.get($0) }
        let raw = JS.trim(text)
        if let whole = streamParseControl(raw, active) { return whole }
        if !lastClause || raw.isEmpty { return nil }
        let view = ClauseStream.segmentFinal(raw, langs: langs)
        var found: StreamControl?
        for (i, c) in view.clauses.enumerated() {
            if c.ctl == .stop { return .stop }
            if c.ctl == .cancel, i == view.clauses.count - 1, i > 0 { found = .cancel }
        }
        return found
    }
}
