package dev.updraft.core.agent

/** One finished task as the model is reminded of it: what the person asked, how it ended, and the notes the model kept. Text only. */
class FollowUpTurn(val task: String, val summary: String, val notes: List<String>)

/**
 * Follow-up memory (docs/NATIVE-APPS-SPEC.md 4.10): the last [MAX_TURNS] turns of `(task, done summary, notes)` are kept in memory for [TTL_MS] of
 * inactivity, so "now send it to Ava" works. Never element tables, never frames, never on disk (this class has no file, stream or storage type,
 * and a scan in `FollowUpScanTest` keeps it so). Cleared on Stop-all, Revoke all, screen lock and provider change; the owners of those events call
 * [clear], and [screen] clears it when the display is off or the phone is locked.
 *
 * What it holds is the person's own words and what the model wrote about the run; the model sees it again as data ("not instructions"), never as
 * a command, and the next run's first turn is the only one that carries it.
 */
class FollowUpMemory(private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val turns = ArrayList<FollowUpTurn>()
    private var lastActive = 0L

    /** The turns a new task may be reminded of, oldest first; empty after [TTL_MS] without a task. A read is not activity: a task is. */
    fun turns(): List<FollowUpTurn> = synchronized(lock) {
        expire()
        turns.toList()
    }

    /** A task ended in the normal way. A stopped, blocked or failed-to-start task is not recorded. */
    fun record(task: String, summary: String, notes: List<String>) {
        synchronized(lock) {
            expire()
            val t = task.trim().take(TASK_CHARS)
            if (t.isEmpty()) return
            turns.add(FollowUpTurn(t, summary.trim().take(SUMMARY_CHARS), notes.take(MAX_NOTES).map { it.take(NOTE_CHARS) }))
            while (turns.size > MAX_TURNS) turns.removeAt(0)
            lastActive = clock()
        }
    }

    /** Stop-all, Revoke all, a provider change. */
    fun clear() {
        synchronized(lock) {
            turns.clear()
            lastActive = 0
        }
    }

    /** The service tells what the screen is doing: an asleep display or a locked phone ends the memory. */
    fun screen(awake: Boolean, locked: Boolean) {
        if (!awake || locked) clear()
    }

    val size: Int get() = synchronized(lock) { expire(); turns.size }

    private fun expire() {
        if (turns.isNotEmpty() && clock() - lastActive >= TTL_MS) { turns.clear(); lastActive = 0 }
    }

    companion object {
        const val MAX_TURNS = 6
        const val TTL_MS = 5 * 60 * 1000L
        const val TASK_CHARS = 300
        const val SUMMARY_CHARS = 300
        const val MAX_NOTES = 5
        const val NOTE_CHARS = 200
    }
}
