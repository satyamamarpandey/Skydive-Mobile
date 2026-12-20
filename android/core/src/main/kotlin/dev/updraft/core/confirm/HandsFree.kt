package dev.updraft.core.confirm

/**
 * The time-boxed hands-free session (docs/NATIVE-APPS-SPEC.md 6.3, invariant I3a). It exists only in memory: it is never written to a file, so a reboot,
 * a crash or a new process ends it. It is started by one call, [start], that the settings screen makes on a tap after the device credential
 * passed; no voice, intent, notification, tile or model can reach it (a source scan checks the callers).
 *
 * The session decides nothing about risk. It answers [active] and the answer is used in exactly one place: [ConfirmationController] may
 * skip the pill for a confirmation that [ConfirmPolicy.handsFreeMayAnswer] lists. The gate itself is untouched and can only tighten.
 */
class HandsFreeSession(private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var endsAt = 0L
    @Volatile private var lockedSince = -1L
    @Volatile private var lastTickAt = -1L

    /** Why the last session ended, for the log and the notification. */
    @Volatile var endedBy: HandsFreeEnd? = null
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(Boolean) -> Unit>()

    /** Told when the session starts (true) and ends (false): the persistent notification with "End now", and the settings screen. */
    fun addListener(l: (Boolean) -> Unit) { listeners.add(l) }

    fun removeListener(l: (Boolean) -> Unit) { listeners.remove(l) }

    private fun changed(on: Boolean) { for (l in listeners) try { l(on) } catch (_: Exception) { /* a listener cannot break the session */ } }

    /** On, and not past its end (checked at every use, so a session whose tick never came is over all the same). */
    val active: Boolean get() = endsAt > 0L && clock() < endsAt

    /** Minutes left, rounded up, or 0. */
    fun minutesLeft(): Int = if (!active) 0 else (((endsAt - clock()) + 59_999) / 60_000).toInt().coerceAtLeast(0)

    /**
     * Starts a session of [minutes] (15 to 480). Returns false and changes nothing when [credentialPassed] is false or the length is not
     * allowed. The duration is the person's pick; there is no way to extend a running session, only to end it and start a new one.
     */
    fun start(minutes: Int, credentialPassed: Boolean): Boolean {
        if (!credentialPassed || minutes !in MIN_MINUTES..MAX_MINUTES) return false
        val was = endsAt > 0L
        endsAt = clock() + minutes * 60_000L
        lockedSince = -1L
        lastTickAt = clock()
        endedBy = null
        if (!was) changed(true)
        return true
    }

    fun end(by: HandsFreeEnd) {
        if (endsAt <= 0L) return
        endsAt = 0L
        lockedSince = -1L
        lastTickAt = -1L
        endedBy = by
        changed(false)
    }

    /**
     * Called on a regular tick with whether the phone is locked or its screen is off. The session ends when its time is up, and when the phone
     * has been locked for more than [LOCK_LIMIT_MS] (a phone that sat locked is not in the hand that started the session).
     *
     * The tick is a timer of the process, and a phone whose screen is off stops running timers. So a silence between two ticks that is longer than
     * the limit is itself a phone that sat with its screen off for that long, and so is a lock that was seen before such a silence: both end the
     * session, whatever the phone looks like when the ticks come back.
     */
    fun tick(locked: Boolean) {
        if (endsAt <= 0L) return
        val now = clock()
        if (now >= endsAt) { end(HandsFreeEnd.TIME_UP); return }
        val last = lastTickAt
        lastTickAt = now
        if (last >= 0 && now - last > LOCK_LIMIT_MS) { end(HandsFreeEnd.LOCKED); return }
        if (lockedSince >= 0 && now - lockedSince > LOCK_LIMIT_MS) { end(HandsFreeEnd.LOCKED); return }
        if (!locked) { lockedSince = -1L; return }
        if (lockedSince < 0) lockedSince = now
        if (now - lockedSince > LOCK_LIMIT_MS) end(HandsFreeEnd.LOCKED)
    }

    /** "Revoke all", "End now" and the like: the session ends at once. */
    fun revoke() = end(HandsFreeEnd.REVOKED)

    fun endNow() = end(HandsFreeEnd.USER)

    companion object {
        const val MIN_MINUTES = 15
        const val MAX_MINUTES = 480
        const val LOCK_LIMIT_MS = 5 * 60_000L
    }
}

enum class HandsFreeEnd { TIME_UP, LOCKED, REVOKED, USER }
