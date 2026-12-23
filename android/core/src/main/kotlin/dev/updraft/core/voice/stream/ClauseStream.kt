package dev.updraft.core.voice.stream

import dev.updraft.core.commands.takeQuoted
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.instant.LastScroll
import dev.updraft.core.instant.ScreenSize
import dev.updraft.core.instant.grammarOrder
import dev.updraft.core.text.fold
import dev.updraft.core.text.jsTrim

// ClauseStream: the pure state machine of the real-time voice layer (docs/REALTIME-VOICE-SPEC.md, sections 4 to 8), a port of js/stream.js.
//
// Input: timed recogniser events and feedback. Output: timed events. It holds no reference to a screen, a model or anything that can act: a
// driver turns `Commit` / `Tail` / `Control` events into the existing calls (the door that exists) and feeds `Done` back. The state is plain
// data; the JavaScript reference, this port and the Swift port pass the same fixtures (shared/fixtures/voice).
//
// Rules this file keeps (spec section 2): R2/R3 only the allowlist commits before the final; R4 taint; R5 stop and cancel win at once;
// R10 a retired recognition cannot speak again; R11 every clause text is a raw span of the person's words; R12 nothing commits while a run
// could not start; R13 device phrases are clauses that never run early. Not built (owner decisions): speculative planning, TOTP.

/** One clause of a segmentation. [role] is `local` (an instant command), `tail` (the rest, for the planner) or `skip` (a stop word, a retract). */
class Clause internal constructor(
    internal val a: Int,
    internal val b: Int,
    internal val s: Int,
    val e: Int,
    val text: String,
    val f: String,
    internal var next: Int,
    val closed: Boolean,
    val pending: Boolean,
) {
    var kind: String? = null
        internal set
    var role: String = "tail"
        internal set
    var tier: String = "none"
        internal set
    var line: String? = null
        internal set
    var i: Int = 0
        internal set
    var ctl: String? = null
        internal set
    var inv: String? = null
        internal set
    var slot: Boolean = false
        internal set
}

/** A transcript cut into clauses. */
class Segmentation internal constructor(val text: String, internal val items: List<Item>, val clauses: List<Clause>)

/** The result of classifying one span (4.3). */
private sealed class Lc {
    data object Retract : Lc()
    data object Refer : Lc()
    class Control(val c: String) : Lc()
    class Local(val kind: String, val line: String, var tier: String, val inv: String?, val slot: Boolean) : Lc()
}

private class Ctx(var mem: LastScroll?, var last: LastAction?)

private class LastAction(val kind: String, val line: String, val inv: String?, val at: Long, val app: String)

private class Cand(val type: String, val next: Int, val at: Int, val order: String)

private class Conn(val ph: List<String>, val type: String, val order: String)

private class Entry(val id: Int, val pos: Int, val kind: String, val line: String, val f: String, val text: String, var done: Boolean?, val phase: String)

private class Track(val f: String, val seen: Int, val first: Long)

private class Start(val last: LastAction?, val mem: LastScroll?)

private class Utt(val rec: Int) {
    var text = ""
    var results = 0
    var changedAt = 0L
    var track: List<Track> = emptyList()
    var seg: Segmentation? = null
    val ledger = ArrayList<Entry>()
    val deferred = HashSet<Int>()
    var diverged = false
    var fence = 0
    val ctl = HashSet<String>()
    var tainted = false
    var dead = false
    var ended = false
    val orphan = HashSet<Int>()
    var finalPrefix = 0
    var unstableFrom: Int? = null
    var start: Start? = null
}

private class Drain(val utt: Utt, val seg: Segmentation, val text: String, val remaining: ArrayDeque<Int>, val tail: Clause?) {
    var tailStarted = false
}

private class AppRule(val permitted: Boolean, val sensitive: Boolean, val names: List<String>, val phrases: List<List<String>>)

/** `'stop' | 'cancel' | null` for a whole text (at most 40 characters). A stop word wins over a cancel word in any language. */
internal fun parseControl(text: String?, active: List<StreamGrammar>): String? {
    val raw = (text ?: "").jsTrim()
    if (raw.isEmpty() || raw.length > 40) return null
    val toks = cleanTokens(raw)
    if (toks.isEmpty()) return null
    var cancel = false
    for (g in active) {
        val w = g.control
        fun same(a: List<String>, b: List<String>) = if (w.compact) a.joinToString("") == b.joinToString("") else a.joinToString(" ") == b.joinToString(" ")
        val bare = dropFill(toks, w.fill)
        if (w.stop.any { same(it, toks) || same(it, bare) }) return "stop"
        if (w.cancel.any { same(it, toks) || same(it, bare) }) cancel = true
    }
    return if (cancel) "cancel" else null
}

private fun tierOf(kind: String): String = when {
    kind in NOW_KINDS -> "now"
    kind in HOLD_KINDS -> "hold"
    kind == OPEN_KIND -> "open"
    else -> "none"
}

private val SCROLL_KINDS = setOf("scroll", "page", "again")

/** `scroll X Y 0 DY` with whole numbers, as the matcher writes it: the three numbers, or null. (No regular expression: the core keeps to the cross-platform subset.) */
private fun scrollParts(line: String): Triple<String, String, Long>? {
    val p = line.split(' ')
    if (p.size != 5 || p[0] != "scroll" || p[3] != "0") return null
    fun whole(t: String): Boolean = t.isNotEmpty() && t.removePrefix("-").let { d -> d.isNotEmpty() && d.length <= 12 && d.all { it in '0'..'9' } }
    if (!whole(p[1]) || !whole(p[2]) || !whole(p[4])) return null
    return Triple(p[1], p[2], p[4].toLong())
}

/**
 * @param langs language tags, most specific first (English is always tried last)
 * @param flavor `play` has no tail task (V9)
 * @param caps kinds the driver can do (default: everything the matcher knows)
 */
class ClauseStream(
    private val langs: List<String> = listOf("en"),
    private val flavor: StreamFlavor = StreamFlavor.FULL,
    private val cfg: StreamConfig = StreamConfig(),
    private val world: StreamWorld = StreamWorld(),
    private val caps: Set<String>? = null,
) {
    private var t = 0L
    private val screen = ScreenSize(world.width, world.height)
    private val matcher = InstantMatcher { t }
    private val active: List<StreamGrammar> = grammarOrder(langs).mapNotNull { StreamGrammars.get(it) }
    private val apps: List<AppRule> = world.apps.map { a -> AppRule(a.permitted, a.sensitive, a.names.map { fold(it) }, a.names.map { phraseOf(it) }) }
    private val connAll: List<Conn> = buildList {
        for (g in active) {
            for (ph in g.seq) add(Conn(ph, "seq", g.order))
            for (ph in g.and) add(Conn(ph, "and", g.order))
        }
    }
    private val connPhrases: List<List<String>> = connAll.map { it.ph }
    private val prefixConj: List<String> = active.flatMap { it.prefixConj }

    private val kinds = java.util.TreeSet<String>()

    /** The kinds of command any clause was classified as (the `needs` of a fixture). */
    val kindsSeen: Set<String> get() = kinds

    private var out = ArrayList<StreamEvent>()
    private var listening = false
    private var recCounter = 0

    /** The id of the current recognition (R10): a result for another id is stale. */
    var rec = 0
        private set
    private var speaking = false
    private var holdOn: String? = null
    private var app = ""
    private var last: LastAction? = null
    private var realMem: LastScroll? = null
    private var state = "OFF"
    private var drain: Drain? = null
    private var tailRunning = false
    private var utt: Utt? = null

    // ---------------------------------------------------------------------------------------------------------------------------
    // public entry

    /** Feeds one event and returns what the layer answers with (in order). */
    fun feed(ev: StreamInput): List<StreamEvent> {
        out = ArrayList()
        t = ev.t
        when (ev) {
            is StreamInput.Listen -> listen()
            is StreamInput.StopListening -> stopListening()
            is StreamInput.Partial -> result(ev.text, ev.rec, false, null, ev.finalPrefix, ev.unstableFrom)
            is StreamInput.Final -> result(ev.text, ev.rec, true, ev.conf, null, null)
            is StreamInput.Hold -> holdOn = if (ev.on) (ev.why ?: "service").ifEmpty { "service" } else null
            is StreamInput.Speaking -> speakingChanged(ev.on)
            is StreamInput.Touch -> touch()
            is StreamInput.Screen -> app = ev.app
            is StreamInput.Done -> done(ev.id, ev.ok)
            is StreamInput.TailDone -> tailDone(ev.ok)
            is StreamInput.Deferred -> deferred(ev.id)
            is StreamInput.Tick -> tick()
            is StreamInput.Restart -> if (listening) retire()
        }
        pump()
        syncState()
        return out
    }

    private fun emit(e: StreamEvent) { out.add(e) }

    // ---------------------------------------------------------------------------------------------------------------------------
    // what the driver may ask

    /** True when nothing of an utterance is queued, running or waiting for the final (the one-shot microphone may close). */
    val idle: Boolean get() = !busy() && running(utt) == 0

    /** True while a sentence is being spoken: results arrived and the utterance has not ended. */
    val inUtterance: Boolean get() = utt?.let { it.results > 0 && !it.ended } == true

    /** The live caption: the transcript with each clause and how it stands, or null when there is nothing to show. */
    fun caption(): CaptionView? {
        val u = utt
        val d = drain
        val (text, seg, owner) = when {
            u != null && u.results > 0 && !u.ended && u.text.isNotEmpty() && u.seg != null -> Triple(u.text, u.seg!!, u)
            d != null -> Triple(d.text, d.seg, d.utt)
            else -> return null
        }
        val kill = killIndex(seg.clauses)
        val last = seg.clauses.lastIndex
        val open = owner === u && !owner.ended
        val list = seg.clauses.mapIndexed { i, c ->
            val e = owner.ledger.firstOrNull { it.pos == i }
            val status = when {
                e != null -> when (e.done) { null -> CaptionStatus.RUNNING; true -> CaptionStatus.DONE; else -> CaptionStatus.FAILED }
                c.role == "skip" || i < owner.fence || i < kill -> CaptionStatus.STRUCK
                c.role == "tail" && tailRunning -> CaptionStatus.RUNNING
                open && i == last -> CaptionStatus.LISTENING
                else -> CaptionStatus.QUEUED
            }
            CaptionClause(c.s, minOf(c.e, text.length), status)
        }
        return CaptionView(text, list)
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // recognition lifecycle

    private fun newRec() {
        recCounter++
        rec = recCounter
        utt = Utt(rec)
    }

    private fun listen() {
        if (listening) return
        listening = true
        newRec()
    }

    private fun stopListening() {
        if (!listening) return
        val ids = queuedIds()
        if (ids.isNotEmpty()) emit(StreamEvent.Cancel(t, ids, "listening"))
        listening = false
        drain = null
        tailRunning = false
        utt = null
        last = null
        speaking = false
    }

    /** R10: the recognition ended; its id is retired and a new one starts. */
    private fun retire() = newRec()

    private fun speakingChanged(on: Boolean) {
        speaking = on
        val u = utt
        if (on && listening && u != null) {
            val ids = queuedIds()
            u.tainted = true
            if (ids.isNotEmpty()) emit(StreamEvent.Cancel(t, ids, "tainted"))
        }
    }

    private fun touch() {
        if (!listening) return
        val ids = queuedIds()
        if (ids.isNotEmpty()) emit(StreamEvent.Cancel(t, ids, "touch"))
        val u = utt
        val seg = u?.seg
        if (u != null && seg != null) u.fence = seg.clauses.size
        drain = null
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // a recogniser result

    private fun result(rawText: String, recId: Int?, isFinal: Boolean, conf: Double?, finalPrefix: String?, unstableFrom: Int?) {
        if (!listening) return
        val id = recId ?: rec
        if (id != rec) { emit(StreamEvent.Drop(t, "stale")); return } // R10
        val u = utt ?: return
        if (u.results == 0 && u.start == null) u.start = Start(last, realMem)
        val text = rawText.jsTrim()
        // R5: stop and cancel before anything else (taint, busy, held)
        val seg = segment(text, final = isFinal, u = u)
        val ctl = controls(u, text, seg)
        if (ctl == "stop") return // the recognition was retired
        if (u.tainted) { // R4
            if (ctl == null) emit(StreamEvent.Drop(t, "tainted"))
            if (isFinal) retire()
            return
        }
        if (busy()) {
            if (ctl == null) emit(StreamEvent.Drop(t, "busy"))
            if (isFinal) retire()
            return
        }
        if (text.isEmpty() && isFinal) { retire(); return }
        track(u, text, seg, finalPrefix, unstableFrom)
        align(u, seg)
        if (isFinal) endUtterance(u, text, conf, null)
    }

    private fun busy(): Boolean = tailRunning || drain != null

    private fun running(u: Utt?): Int = u?.ledger?.count { it.done == null } ?: 0

    private fun tick() {
        if (!listening) return
        val u = utt ?: return
        if (!u.tainted && u.results > 0 && u.text.isNotEmpty() && t - u.changedAt >= cfg.stable) { // StableText: the end of the utterance
            endUtterance(u, u.text, null, "stable")
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // seen and age per clause position (5.2)

    private fun track(u: Utt, text: String, seg: Segmentation, finalPrefix: String?, unstableFrom: Int?) {
        if (text != u.text) u.changedAt = t
        u.text = text
        u.results++
        u.seg = seg
        u.finalPrefix = finalPrefix?.jsTrim()?.length ?: 0
        u.unstableFrom = unstableFrom
        val prev = u.track
        u.track = seg.clauses.mapIndexed { i, c ->
            val p = prev.getOrNull(i)
            if (p != null && p.f == c.f) Track(c.f, p.seen + 1, p.first) else Track(c.f, 1, t)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // the ledger (5.3)

    private fun align(u: Utt, seg: Segmentation) {
        if (u.diverged || u.ledger.isEmpty()) return
        for (e in u.ledger) {
            val c = seg.clauses.getOrNull(e.pos)
            if (c != null && c.role == "local" && (c.f == e.f || c.line == e.line)) continue
            if (c != null && e.kind in SCROLL_KINDS) {
                val r = amountTail(c.f, e.f)
                if (r != null) {
                    if (r == "full" && u.orphan.add(e.id)) emit(StreamEvent.Drop(t, "orphan"))
                    continue
                }
            }
            u.diverged = true
            emit(StreamEvent.RevisedAfterRun(t, e.id))
            return
        }
    }

    /** `full` | `prefix` | null: is [cf] the ledger text followed only by amount-tail words (a scroll that is being extended)? */
    private fun amountTail(cf: String, ef: String): String? {
        if (!cf.startsWith("$ef ")) return null
        val rest = tokenize(cf.substring(ef.length + 1)).filter { !it.mark }
        if (rest.isEmpty()) return null
        val lists = active.flatMap { it.amountTail }
        var i = 0
        while (i < rest.size) {
            val n = longestAt(rest, i, lists)
            if (n == 0) break
            i += n
        }
        if (i == rest.size) return "full"
        val tail = rest.subList(i, rest.size).map { it.f }
        if (lists.any { ph -> ph.size > tail.size && tail.indices.all { k -> ph[k] == tail[k] } }) return "prefix"
        return null
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // stop, cancel (7.1)

    private class Hit(val c: String, val idx: Int)

    private fun controls(u: Utt, text: String, seg: Segmentation): String? {
        val hits = ArrayList<Hit>()
        val whole = parseControl(text, active)
        if (whole != null) {
            hits.add(Hit(whole, -1)) // form 1: the whole text
        } else if (!u.tainted) {
            // form 2: a clause that is itself a stop or cancel word. A stop word stops wherever it stands; a cancel word only ends
            // something when it is the last clause and a boundary precedes it or something already ran; elsewhere it is a retract fence.
            val cl = seg.clauses
            cl.forEachIndexed { i, c ->
                if (c.ctl == "stop") hits.add(Hit("stop", i))
                else if (c.ctl == "cancel" && i == cl.size - 1 && (i > 0 || u.ledger.isNotEmpty())) hits.add(Hit("cancel", i))
            }
        }
        if (hits.isEmpty()) return null
        val h = hits.firstOrNull { it.c == "stop" } ?: hits[0]
        val key = "${h.c}:${h.idx}"
        if (h.c == "cancel" && key in u.ctl) return "cancel" // already acted on: the utterance goes on
        u.ctl.add(key)
        emit(StreamEvent.Control(t, h.c))
        val ids = queuedIds(u, seg, true)
        if (ids.isNotEmpty()) emit(StreamEvent.Cancel(t, ids, h.c))
        drain = null
        tailRunning = false
        if (h.c == "stop") { retire(); return "stop" }
        u.fence = if (h.idx < 0) 0 else h.idx // what stood before the cancel word is cleared; what comes after is a new queue
        return "cancel"
    }

    /** Ids (position + 1) of the clauses that would still run: not committed, not dead, in the open utterance and in the queue of an ended one. */
    private fun queuedIds(u: Utt? = utt, segArg: Segmentation? = null, ignoreKill: Boolean = false): List<Int> {
        val ids = ArrayList<Int>()
        val s = segArg ?: u?.seg
        if (u != null && !u.ended && s != null) {
            val kill = if (ignoreKill) -1 else killIndex(s.clauses)
            s.clauses.forEachIndexed { i, c ->
                if (c.role == "skip" || i < u.fence || i < kill) return@forEachIndexed
                if (u.ledger.any { it.pos == i }) return@forEachIndexed
                ids.add(i + 1)
            }
        }
        val d = drain
        if (d != null && (u == null || d.utt === u || segArg == null)) {
            for (i in d.remaining) ids.add(i + 1)
            val tl = d.tail
            if (tl != null && !d.tailStarted) ids.add(tl.i + 1)
        }
        return ids.toSortedSet().toList()
    }

    /** 7.2: a retract (or a referential correction) kills every clause before it. */
    private fun killIndex(clauses: List<Clause>): Int {
        var k = -1
        clauses.forEachIndexed { i, c -> if (c.kind == "retract" || c.kind == "refer" || (c.kind == "control" && c.ctl == "cancel")) k = i }
        return k
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // feedback from the runner

    private class Found(val u: Utt, val e: Entry)

    private fun entry(id: Int): Found? {
        for (u in listOf(utt, drain?.utt)) {
            val e = u?.ledger?.firstOrNull { it.id == id }
            if (e != null) return Found(u, e)
        }
        return null
    }

    private fun tailDone(ok: Boolean) {
        tailRunning = false
        emit(StreamEvent.TailDone(t, ok))
        val d = drain
        if (d != null && d.tailStarted) drain = null
    }

    private fun done(id: Int, ok: Boolean) {
        val r = entry(id)
        emit(StreamEvent.Done(t, id, ok))
        if (r == null) return
        r.e.done = ok
        if (!ok) { // 6.1: the rest of the utterance is not run
            val ids = queuedIds(r.u).filter { it > r.e.id }
            val d = drain?.takeIf { it.utt === r.u }
            if (ids.isNotEmpty()) emit(StreamEvent.Cancel(t, ids, "failed"))
            r.u.dead = true
            if (d != null) drain = null
        }
    }

    /** 5.2 condition 5: the gate said confirm or refuse; the clause did not run and waits for the final. */
    private fun deferred(id: Int) {
        val r = entry(id)
        emit(StreamEvent.Deferred(t, id))
        if (r == null) return
        r.u.ledger.remove(r.e)
        r.u.deferred.add(r.e.pos)
        // The sentence ended before the verdict came: the clause is run again at the final in its place, in order.
        val d = drain?.takeIf { it.utt === r.u }
        if (d != null && r.e.phase == "partial" && r.e.pos !in d.remaining) {
            val at = d.remaining.indexOfFirst { it > r.e.pos }
            if (at < 0) d.remaining.addLast(r.e.pos) else d.remaining.add(at, r.e.pos)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // commits

    /** Condition 2 of 5.2 and R12 that every commit before the final needs. */
    private fun cond(u: Utt): Boolean = listening && !u.tainted && !u.diverged && !u.dead && holdOn == null && !speaking && !busy()

    private fun pump() {
        if (!listening) return
        pumpDrain()
        val u = utt ?: return
        val seg = u.seg
        if (seg == null || u.results == 0 || !cond(u)) return
        val c = nextClause(u, seg) ?: return
        if (!allowedNow(u, c)) return
        commit(u, c, "partial")
    }

    /** The first live local clause that has not run, or null when the queue is blocked (a tail, a running clause, a deferral). */
    private fun nextClause(u: Utt, seg: Segmentation): Clause? {
        val kill = killIndex(seg.clauses)
        for (i in seg.clauses.indices) {
            val c = seg.clauses[i]
            if (c.role == "skip") continue
            if (i < u.fence || i < kill) continue
            if (c.role == "tail") return null
            val e = u.ledger.firstOrNull { it.pos == i }
            if (e != null) { if (e.done != true) return null; continue }
            if (i in u.deferred) return null
            return c
        }
        return null
    }

    private fun allowedNow(u: Utt, c: Clause): Boolean {
        val tier = c.tier
        if (tier == "none") return false
        if (tier == "open" && !(cfg.stream && cfg.earlyOpen)) return false
        val tr = u.track.getOrNull(c.i) ?: return false
        val uf = u.unstableFrom
        if (uf != null && c.e > uf) return false // 5.2 condition 3 (engine reports an unstable suffix)
        val age = t - tr.first
        val inFinalPrefix = u.finalPrefix > 0 && c.e <= u.finalPrefix // web: wholly inside isFinal results
        return when (tier) {
            "now" -> if (c.closed) (inFinalPrefix || tr.seen >= SEEN_MIN || age >= CLOSE_HOLD_MS) else true
            "hold" -> inFinalPrefix || age >= HOLD_MS
            "open" -> {
                if (!c.closed) return false // B tail-open: never
                if (!openOk(c)) return false
                inFinalPrefix || (tr.seen >= SEEN_MIN && age >= OPEN_HOLD_MS)
            }
            else -> false
        }
    }

    /** Tier B: the name resolves to exactly one app that is permitted and not sensitive. */
    private fun openOk(c: Clause): Boolean {
        val line = c.line ?: return false
        if (!line.startsWith("open ")) return false
        val q = takeQuoted(line.substring(5)) ?: return false
        val name = fold(q.first)
        val hits = apps.filter { name in it.names }
        return hits.size == 1 && hits[0].permitted && !hits[0].sensitive
    }

    private fun commit(u: Utt, c: Clause, phase: String) {
        var id = c.i + 1
        if (u.ledger.any { it.id == id }) id = u.ledger.maxOf { it.id } + 1 // a diverged utterance runs a clause again at its final
        val kind = c.kind ?: return
        val line = c.line ?: return
        u.ledger.add(Entry(id, c.i, kind, line, c.f, c.text, null, phase))
        if (kind in SCROLL_KINDS) realMem = memAfter(c.text) // the memory of the matcher (the real one, for `again`)
        last = LastAction(kind, line, c.inv, t, app)
        emit(StreamEvent.Commit(t, id, c.text, kind, line, phase))
    }

    private fun memAfter(span: String): LastScroll? = matcher.peekWith(span, screen, langs, realMem).second

    // ---------------------------------------------------------------------------------------------------------------------------
    // the end of an utterance (6.2)

    private fun endUtterance(u: Utt, text: String, conf: Double?, via: String?) {
        if (u.ended) return
        u.ended = true
        val heldNow = holdOn != null
        emit(StreamEvent.Final(t, text, via, conf != null && conf < CONF_MIN))
        retire()
        if (heldNow) { emit(StreamEvent.Drop(t, "held")); return } // R12: the final is not run
        if (text.isEmpty()) return
        // a final in a diverged utterance: each ledger entry consumes, in order, the first not yet consumed final clause with the same line
        val final = segment(text, final = true, u = u)
        align(u, final)
        val kill = killIndex(final.clauses)
        val consumed = HashSet<Int>()
        if (u.diverged) {
            for (e in u.ledger) {
                val j = final.clauses.indices.firstOrNull { i -> final.clauses[i].role == "local" && i !in consumed && final.clauses[i].line == e.line }
                if (j != null) consumed.add(j)
            }
        } else for (e in u.ledger) consumed.add(e.pos)
        val remaining = ArrayDeque<Int>()
        var tail: Clause? = null
        for (i in final.clauses.indices) {
            val c = final.clauses[i]
            if (c.role == "skip" || i < u.fence || i < kill) continue
            if (c.role == "tail") { tail = c; break }
            if (i !in consumed) remaining.addLast(i)
        }
        if (u.dead) return
        if (remaining.isNotEmpty() || tail != null || running(u) > 0) drain = Drain(u, final, text, remaining, tail)
    }

    private fun pumpDrain() {
        val d = drain ?: return
        if (tailRunning || running(d.utt) > 0) return
        if (d.utt.dead) { drain = null; return }
        if (d.remaining.isNotEmpty()) {
            if (holdOn != null) return // R12: a run could not start
            val i = d.remaining.removeFirst()
            commit(d.utt, d.seg.clauses[i], "final")
            return
        }
        val tail = d.tail
        if (tail != null && !d.tailStarted) {
            if (holdOn != null) return
            d.tailStarted = true
            val prelude = d.utt.ledger.filter { it.done == true }.takeLast(PRELUDE_MAX).map { it.line.take(PRELUDE_CHARS) }
            if (flavor == StreamFlavor.PLAY) {
                emit(StreamEvent.NotUnderstood(t, tail.text, prelude, tail.kind == "refer"))
                drain = null
                return
            }
            tailRunning = true
            last = LastAction("model", "", null, t, app)
            emit(StreamEvent.Tail(t, d.text, prelude, tail.text, tail.i == 0))
            return
        }
        drain = null
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // the states of section 8

    private fun syncState() {
        val u = utt
        val d = drain
        val s = when {
            !listening -> "OFF"
            speaking -> "SPEAKING"
            holdOn == "confirm" -> "CONFIRM"
            tailRunning -> "THINKING"
            running(u) + running(d?.utt) > 0 || (d != null && (d.remaining.isNotEmpty() || (d.tail != null && !d.tailStarted))) -> "ACTING"
            u != null && u.results > 0 && u.text.isNotEmpty() && !u.tainted -> "HEARING"
            else -> "LISTENING"
        }
        if (s != state) { state = s; emit(StreamEvent.State(t, s)) }
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // segmentation (4.4)

    /**
     * Cuts a transcript into clauses. Recomputed from scratch on every result (4.4). [final] waives rule 4 (a weak connective needs no
     * command-like word to its right). The memory of the last scroll and of the last action is threaded through the clauses as if each
     * had run, so "scroll down and again" and "scroll down then undo" classify as the runner will see them.
     */
    private fun segment(text: String, final: Boolean, u: Utt?): Segmentation {
        val items = items(text)
        val n = items.size
        val clauses = ArrayList<Clause>()
        val st = u?.start // the memory as it was when the utterance began: a clause that ran must not change how it classifies
        val ctx = Ctx(if (st != null) st.mem else realMem, if (st != null) st.last else last)
        var pos = 0
        while (pos < n) {
            while (true) { // leading marks and connectives belong to neither clause
                if (pos >= n) break
                if (items[pos].mark || items[pos].conj) { pos++; continue }
                val l = longestAt(items, pos, connPhrases)
                if (l > 0 && !connIsCommand(text, items, pos, clauses.size, final, ctx, connAll)) { pos += l; continue }
                break
            }
            if (pos >= n) break
            val c = scanClause(text, items, pos, clauses.size, final, ctx, connAll)
            c.i = clauses.size
            clauses.add(c)
            pos = c.next
        }
        // "click N" keeps today's 150 ms hold only as the whole utterance (5.1)
        for (c in clauses) if (c.kind == "click") c.tier = if (clauses.size == 1 && !c.closed) "hold" else "none"
        return Segmentation(text, items, clauses)
    }

    private fun items(text: String): List<Item> {
        val items = tokenize(text)
        if (prefixConj.isEmpty()) return items
        val out = ArrayList<Item>()
        for (it in items) {
            var hit: String? = null
            if (!it.mark && it.t.length > 1) {
                for (p in prefixConj) {
                    if (it.f.startsWith(p) && it.f.length > p.length && it.t.length > p.length) {
                        val rest = it.f.substring(p.length)
                        if (active.any { g -> rest in g.starters || rest in g.instantWords }) { hit = p; break }
                    }
                }
            }
            if (hit != null) {
                out.add(Item(it.s, it.s + hit.length, it.t.substring(0, hit.length), hit, conj = true))
                out.add(Item(it.s + hit.length, it.e, it.t.substring(hit.length), it.f.substring(hit.length)))
            } else out.add(it)
        }
        return out
    }

    private fun longestConn(items: List<Item>, i: Int, conns: List<Conn>): Conn? {
        var best: Conn? = null
        for (c in conns) {
            if (phraseAt(items, i, c.ph) && (best == null || c.ph.size > best.ph.size || (c.ph.size == best.ph.size && c.type == "seq" && best.type != "seq"))) best = c
        }
        return best
    }

    private fun scanClause(text: String, items: List<Item>, start: Int, index: Int, final: Boolean, ctx: Ctx, conns: List<Conn>): Clause {
        val n = items.size
        fun mk(a: Int, b: Int, next: Int, closed: Boolean, lc: Lc?, pending: Boolean = false) = clause(text, items, a, b, next, closed, lc, ctx, pending)
        // a referential correction ("no, I mean the other one") at the start of a clause: a tail that also retracts (7.3)
        if (!cfg.stream) return mk(start, n, n, false, null)
        val rf = active.fold(0) { m, g -> maxOf(m, longestAt(items, start, g.refer)) }
        if (rf > 0) return mk(start, n, n, false, Lc.Refer)
        // a retract word at the start of a clause, followed at once by a new command: "no wait open mail" (7.2)
        val rt = active.fold(0) { m, g -> maxOf(m, longestAt(items, start, g.retract)) }
        if (rt > 0 && start + rt < n && !items[start + rt].mark && longestConn(items, start + rt, conns) == null) {
            val probe = scanClause(text, items, start + rt, index + 1, final, Ctx(ctx.mem, ctx.last), conns)
            if (probe.role == "local") return mk(start, start + rt, start + rt, true, Lc.Retract)
        }
        val limited = index >= MAX_CLAUSES - 1
        if (!limited) {
            for (p in start + 1..n) {
                for (cand in candidates(items, start, p, conns)) {
                    if (cand.at >= 0 && items.getOrNull(cand.at) != null && items[cand.at].s >= MAX_UTTERANCE_CHARS) continue
                    val keepMem = ctx.mem
                    val keepLast = ctx.last
                    fun restore() { ctx.mem = keepMem; ctx.last = keepLast }
                    val left = span(text, items, start, p)
                    val lc = classify(left, ctx)
                    if (lc == null) { restore(); continue }
                    if (lc is Lc.Local && (lc.kind == "type" || lc.slot)) { restore(); return mk(start, n, n, false, null) }
                    if (cand.type == "and" || cand.type == "seq") {
                        if (appWindow(items, cand)) { restore(); continue } // rule 3
                    }
                    if (cand.order == "ov" && (cand.type == "and" || cand.type == "verbend") && typeFinalAhead(items, cand.next)) { restore(); continue }
                    var closed = true
                    if (cand.type == "and" && cand.order == "vo") {
                        val right = items.getOrNull(cand.next)
                        if (right == null) { if (!final) closed = false } // pending: closes nothing yet
                        else if (!final && !isStarter(right.f)) { restore(); continue } // rule 4
                    }
                    if (!closed) return mk(start, p, n, false, lc, pending = true)
                    // a connective that is also the first word of a command ("再来一次", Hindi "और") starts the next clause instead of being dropped
                    val next = if ((cand.type == "seq" || cand.type == "and") && connIsCommand(text, items, cand.at, index + 1, final, ctx, conns)) cand.at else cand.next
                    return mk(start, p, next, true, lc)
                }
            }
        }
        return mk(start, n, n, false, null)
    }

    /** True when the clause that starts at the connective itself is a command (the connective is also an instant word). */
    private fun connIsCommand(text: String, items: List<Item>, at: Int, index: Int, final: Boolean, ctx: Ctx, conns: List<Conn>): Boolean {
        if (!isInstantWord(items[at].f)) return false
        val probe = scanClause(text, items, at, index, final, Ctx(ctx.mem, ctx.last), conns.filter { it.ph.isNotEmpty() && !phraseAt(items, at, it.ph) })
        return probe.role == "local"
    }

    private fun isInstantWord(f: String) = active.any { f in it.instantWords }

    private fun isStarter(f: String) = active.any { f in it.starters || f in it.instantWords }

    private fun typeFinalAhead(items: List<Item>, from: Int): Boolean {
        val fs = items.subList(minOf(from, items.size), items.size).filter { !it.mark }
        if (fs.isEmpty()) return false
        return active.any { g ->
            g.inst.typeFinal.any { p ->
                val ph = phraseOf(p).ifEmpty { listOf(p) }
                val a = fs.size - ph.size
                a >= 0 && ph.indices.all { k -> !fs[a + k].mark && fs[a + k].f == ph[k] }
            }
        }
    }

    /** Candidates at the gap before item p (the left side ends at p), in the order the spec lists them. */
    private fun candidates(items: List<Item>, start: Int, p: Int, conns: List<Conn>): List<Cand> {
        val n = items.size
        val out = ArrayList<Cand>()
        // a converb or a clause-final verb phrase ends at item p - 1 (verb-last languages)
        for (g in active) {
            for (ph in g.converb) {
                if (endsWithPhrase(items, p, ph) && p - ph.size >= start && p < n && !negAhead(items, p)) out.add(Cand("converb", p, p - 1, g.order))
            }
            if (g.order == "ov" && p < n && !items[p].mark) {
                for (ph in g.finals) {
                    if (endsWithPhrase(items, p, ph) && p - ph.size >= start) {
                        // the longest match: a longer verb phrase that starts at the same place and runs on through the next items is not ended here
                        if (g.finals.any { p2 -> p2.size > ph.size && phraseAt(items, p - ph.size, p2) }) continue
                        val rest = items.subList(p, n).filter { !it.mark }.map { it.f }
                        val polite = g.politeEnd.any { pp -> pp.size == rest.size && pp.indices.all { k -> rest[k] == pp[k] } }
                        if (!polite && !negAhead(items, p)) { out.add(Cand("verbend", p, p - 1, g.order)); break }
                    }
                }
            }
        }
        if (p < n) {
            val it = items[p]
            if (it.mark) out.add(Cand("mark", p + 1, p, "vo"))
            else if (it.conj) out.add(Cand("prefix", p + 1, p, "vo"))
            else {
                val c = longestConn(items, p, conns)
                if (c != null) out.add(Cand(c.type, p + c.ph.size, p, c.order))
            }
        }
        return out
    }

    /**
     * Verb-last languages put the negation after the verb ("स्क्रॉल मत करो", "スクロールしないで"): a cut after the verb would leave the
     * negation in the next clause and the command in front of it would run. So no verb-end or converb cut is made while a negation stands
     * in the text that follows, up to the next mark or connective. (A rule added to 4.4: the stricter reading of rule 3.)
     */
    private fun negAhead(items: List<Item>, from: Int): Boolean {
        for (i in from until items.size) {
            if (items[i].mark || longestConn(items, i, connAll) != null) return false
            if (active.any { g -> g.neg.any { ph -> phraseAt(items, i, ph) } }) return true
        }
        return false
    }

    /** Rule 3: a permitted app whose name contains the window around a connective is not cut at it. */
    private fun appWindow(items: List<Item>, cand: Cand): Boolean {
        val a = maxOf(0, cand.at - 1)
        val b = minOf(items.size, cand.next + 1)
        val win = items.subList(a, maxOf(a, b)).filter { !it.mark }.map { it.f }
        if (win.size < 2) return false
        return apps.any { app -> app.permitted && app.phrases.any { ph -> containsPhrase(ph, win) } }
    }

    private fun span(text: String, items: List<Item>, a: Int, b: Int): String = text.substring(items[a].s, items[b - 1].e).jsTrim()

    private fun clause(text: String, items: List<Item>, a: Int, b: Int, next: Int, closed: Boolean, lcIn: Lc?, ctx: Ctx, pending: Boolean): Clause {
        val s = items[a].s
        val e = items[b - 1].e
        val raw = text.substring(s, e).jsTrim()
        val c = Clause(a, b, s, s + raw.length, raw, items.subList(a, b).filter { !it.mark }.joinToString(" ") { it.f }, next, closed, pending)
        val lc = lcIn ?: classify(raw, ctx)
        when (lc) {
            null -> Unit
            Lc.Refer -> { c.kind = "refer"; c.role = "tail" }
            is Lc.Control -> { c.kind = "control"; c.role = "skip"; c.ctl = lc.c }
            Lc.Retract -> { c.kind = "retract"; c.role = "skip" }
            is Lc.Local -> {
                c.kind = lc.kind; c.role = "local"; c.line = lc.line; c.tier = lc.tier; c.inv = lc.inv
                if (lc.slot) c.slot = true
                kinds.add(lc.kind)
            }
        }
        return c
    }

    // ---------------------------------------------------------------------------------------------------------------------------
    // the classifier (4.3)

    private fun classify(span: String, ctx: Ctx): Lc? {
        val raw = span.jsTrim()
        if (raw.isEmpty()) return null
        // 1. stop and cancel
        parseControl(raw, active)?.let { return Lc.Control(it) }
        // 2. corrections: the whole span, after the polite words
        val toks = cleanTokens(raw)
        for (g in active) {
            val bare = dropFill(toks, g.control.fill)
            fun eq(ph: List<String>) = if (g.nospace) ph.joinToString("") == bare.joinToString("") else ph.joinToString(" ") == bare.joinToString(" ")
            if (g.retract.any { eq(it) }) return Lc.Retract
            if (g.undo.any { eq(it) }) return undo(ctx)
        }
        val items = tokenize(fold(raw)).filter { !it.mark }.map { it.f }
        // 3. negation: nothing local
        if (active.any { g -> g.neg.any { ph -> containsPhrase(items, ph) } }) return null
        val f = fold(raw)
        // 4. numbers (platform hook)
        world.numbers?.invoke(f)?.let { return local(it.kind, it.line, ctx, it.inv, false) }
        // 7. device phrases (R13; platform hook): asked before the instant matcher
        world.device?.invoke(f)?.let { return local("device", it.line, ctx, null, it.slot) }
        // 5. the instant matcher (a peek: the memory of the last scroll is the one threaded through this segmentation)
        val (r, after) = matcher.peekWith(raw, screen, langs, ctx.mem)
        if (r != null) {
            val line = r.out.removeSuffix("\n")
            val lc = local(r.kind, line, ctx, null, false)
            if (lc != null && r.kind in SCROLL_KINDS) ctx.mem = after
            return lc
        }
        // 6. two-part verbs (German "mach X auf")
        return frame(raw, items, ctx)
    }

    private fun local(kind: String, line: String, ctx: Ctx, inv: String?, slot: Boolean): Lc.Local? {
        if (caps != null && kind !in caps) return null
        ctx.last = LastAction(kind, line, inv, t, app)
        return Lc.Local(kind, line, tierOf(kind), inv, slot)
    }

    private fun frame(raw: String, fs: List<String>, ctx: Ctx): Lc? {
        for (g in active) {
            for (fr in g.frames) {
                if (fs.size < fr.first.size + fr.last.size) continue
                if (!fr.first.indices.all { k -> fs[k] == fr.first[k] }) continue
                if (!fr.last.indices.all { k -> fs[fs.size - fr.last.size + k] == fr.last[k] }) continue
                val mid = fs.subList(fr.first.size, fs.size - fr.last.size)
                if (fr.kind == "open") {
                    if (mid.isEmpty() || mid.any { it in g.tasky }) continue
                    val toks = tokenize(raw).filter { !it.mark }
                    var a = fr.first.size
                    val b = toks.size - fr.last.size
                    if (b - a > 1 && toks[a].f in g.articles) a++
                    if (b - a < 1) continue
                    val name = raw.substring(toks[a].s, toks[b - 1].e).jsTrim()
                    if (!nameOk(name)) continue
                    return local("open", "open \"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\"", ctx, null, false)
                }
                if ((fr.kind == "back" || fr.kind == "home") && mid.all { it in g.frameFill } && mid.size <= 2) {
                    return local(fr.kind, if (fr.kind == "back") "press back" else "press home", ctx, null, false)
                }
            }
        }
        return null
    }

    /** `/^[\p{L}\p{M}\p{N} .'&+-]{1,40}$/u`. */
    private fun nameOk(s: String): Boolean {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val ok = cp in dev.updraft.core.text.UnicodeSets.letter || cp in dev.updraft.core.text.UnicodeSets.mark ||
                cp in dev.updraft.core.text.UnicodeSets.number || (cp < 128 && " .'&+-".indexOf(cp.toChar()) >= 0)
            if (!ok) return false
            n++
        }
        return n in 1..40
    }

    /** "undo" (7.4): local only for the last streamed or instant action of this session, in the window, in the same app. */
    private fun undo(ctx: Ctx): Lc? {
        val l = ctx.last
        if (l == null || t - l.at > UNDO_WINDOW_MS || l.app != app) return null
        if (l.kind in SCROLL_KINDS) {
            val (x, y, dy) = scrollParts(l.line) ?: return null
            return local("undo", "scroll $x $y 0 ${-dy}", ctx, null, false)
        }
        if (l.kind == "numbers" && l.inv != null) return local("undo", l.inv, ctx, null, false)
        if (l.kind in setOf("open", "back", "home", "clear")) { // "I can't undo that. Say back or home.": a local answer, never early
            val lc = local("undo", "undo-none", ctx, null, false)
            lc?.tier = "none"
            return lc
        }
        return null // a tap, a type or a model run: not local
    }

    companion object {
        /** Test and tool entry: segmentation without a stream (a fresh one, the final transcript). */
        fun segmentFinal(
            text: String,
            langs: List<String> = listOf("en"),
            flavor: StreamFlavor = StreamFlavor.FULL,
            config: StreamConfig = StreamConfig(),
            world: StreamWorld = StreamWorld(),
        ): Segmentation {
            val cs = ClauseStream(langs, flavor, config, world)
            return cs.segment(text.jsTrim(), final = true, u = null)
        }
    }
}
