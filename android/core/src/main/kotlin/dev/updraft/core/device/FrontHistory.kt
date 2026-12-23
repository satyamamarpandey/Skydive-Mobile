package dev.updraft.core.device

/**
 * The apps that were in front earlier in this listening session, for `device previous` (docs/PHONE-COVERAGE-SPEC.md 5.3): at most [max], newest last,
 * only apps the person switched on, kept in memory and forgotten when the service goes Dormant. It stores package names and nothing else, and it
 * cannot see what the person did while Updraft was Dormant (A6). The launch of the app it names goes through the registry like `open`.
 */
class FrontHistory(private val max: Int = MAX, private val clock: () -> Long = System::currentTimeMillis, private val maxAgeMs: Long = MAX_AGE_MS) {
    private class Seen(val app: String, var at: Long)

    private val seen = ArrayList<Seen>()

    private fun prune() {
        val t = clock()
        seen.removeAll { t - it.at > maxAgeMs }
    }

    /** [app] is in front now. Anything that is not a switched-on app (the launcher, unknown, a protected or off app) is not kept: the caller says so. */
    @Synchronized fun note(app: String) {
        if (app.isEmpty()) return
        prune()
        if (seen.lastOrNull()?.app == app) { seen.last().at = clock(); return }
        seen.removeAll { it.app == app }
        seen.add(Seen(app, clock()))
        while (seen.size > max) seen.removeAt(0)
    }

    /** The newest app that is not [current], or null when there is none (or it was too long ago to be this listening session). */
    @Synchronized fun previous(current: String): String? {
        prune()
        return seen.lastOrNull { it.app != current }?.app
    }

    @Synchronized fun clear() = seen.clear()

    @Synchronized fun size(): Int { prune(); return seen.size }

    companion object {
        const val MAX = 5

        /** An app that was in front longer ago than this is forgotten, as the Dormant state would forget it (that state itself is not wired to the history; the service's lifetime and this age are). */
        const val MAX_AGE_MS = 30 * 60_000L
    }
}
