package dev.updraft.core.voice

/** The voice stages of the budget table (spec 5.1). Each is a duration in milliseconds. A stage carries no content: no text, no app, no key. */
enum class VoiceStage(val id: String, val medianMs: Int, val p95Ms: Int, val jvm: Boolean) {
    WAKE_TO_LISTENING("wakeToListening", 120, 250, false),
    MIC_TO_LISTENING("micToListening", 80, 200, false),
    LISTEN_OWN_MIC("listenOwnMic", 400, 700, false),
    EARLY_DECISION_TO_ACTION("earlyToAction", 60, 150, true),
    END_OF_SPEECH("endOfSpeech", 350, 600, false),
    END_OF_SPEECH_TO_FIRST_ACTION_INSTANT("endToActionInstant", 150, 300, true),
    SPEAK_TO_FIRST_AUDIO("speakToAudio", 250, 600, false),

    /** A count, not a time: the recogniser changed text that had already run (REALTIME-VOICE-SPEC 5.3). Each entry is 1. */
    REVISED_AFTER_RUN("revisedAfterRun", 1, 1, false),

    /** From a clause committed before the end of the sentence to its start through the door (the early-command budget). */
    STREAM_COMMIT_TO_START("streamCommitToStart", 60, 150, true),
}

data class PerfEntry(val stage: VoiceStage, val ms: Long, val atMs: Long)

data class StageSummary(val stage: VoiceStage, val count: Int, val medianMs: Long, val p95Ms: Long, val withinBudget: Boolean)

/**
 * The local ring of timings (the ported perflog: a ring of 200, numbers and fixed words only). Nothing is sent anywhere and nothing derived from
 * speech or the screen is stored: [record] takes a stage and a duration.
 */
class VoicePerf(private val capacity: Int = RING, private val clock: () -> Long = System::currentTimeMillis) {
    private val entries = ArrayDeque<PerfEntry>()
    private val marks = HashMap<VoiceStage, Long>()

    /** Starts a stage at [nowMs]; [end] closes it. A second [begin] of the same stage restarts it. */
    @Synchronized
    fun begin(stage: VoiceStage, nowMs: Long = clock()) { marks[stage] = nowMs }

    @Synchronized
    fun end(stage: VoiceStage, nowMs: Long = clock()): Long? {
        val t0 = marks.remove(stage) ?: return null
        val ms = (nowMs - t0).coerceIn(0L, MAX_MS)
        add(PerfEntry(stage, ms, nowMs))
        return ms
    }

    /** Forgets a stage that began but will not end (the language was not available, so there is no listening time). */
    @Synchronized
    fun drop(stage: VoiceStage) { marks.remove(stage) }

    @Synchronized
    fun record(stage: VoiceStage, ms: Long, nowMs: Long = clock()) { add(PerfEntry(stage, ms.coerceIn(0L, MAX_MS), nowMs)) }

    private fun add(e: PerfEntry) {
        entries.addLast(e)
        while (entries.size > capacity) entries.removeFirst()
    }

    @Synchronized
    fun list(): List<PerfEntry> = entries.toList()

    @Synchronized
    fun clear() { entries.clear(); marks.clear() }

    /** Per stage that has entries: count, median, p95 and whether both are inside the budget. */
    @Synchronized
    fun summary(): List<StageSummary> = VoiceStage.entries.mapNotNull { st ->
        val xs = entries.filter { it.stage == st }.map { it.ms }.sorted()
        if (xs.isEmpty()) null else {
            val med = xs[(xs.size - 1) / 2]
            val p95 = xs[minOf(xs.size - 1, Math.ceil(xs.size * 0.95).toInt() - 1).coerceAtLeast(0)]
            StageSummary(st, xs.size, med, p95, med <= st.medianMs && p95 <= st.p95Ms)
        }
    }

    companion object {
        const val RING = 200
        const val MAX_MS = 600_000L
    }
}
