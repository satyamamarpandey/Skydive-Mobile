package dev.updraft.android.service

import dev.updraft.core.driver.FrontApp
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ScreenReader

/*
 * ScreenPrefetch (docs/REALTIME-VOICE-SPEC.md 9.2, phase A-S3b): while the person is speaking, the table of the screen in front is built ahead, so a run that
 * starts at the end of the sentence finds it warm instead of reading the tree then. It is a cache of what a run would build anyway, in memory only, built
 * under the rules a run reads the screen with (the reader's own: nothing is parsed for a protected surface, a credential screen or an app that is not
 * permitted), and it never takes a frame: this file has no way to ask for one. A run never trusts it. The reader hands a built table out again only while
 * no accessibility event said the screen changed, the world is the same object, the same window of the same package is still in front and it is under
 * 250 ms old; anything else is rebuilt on the live screen, and the Actor re-resolves and re-checks every row on the live screen before it acts (6.6) as it
 * always did.
 */

/** What one prefetch build found. Only [OK] is kept; anything else drops what was built at once. */
enum class Built { OK, CREDENTIAL, UNREAD }

/** What the prefetch needs of the phone. Every answer is live. */
interface PrefetchPorts {
    /** The display is on and the phone is not locked. */
    fun awake(): Boolean

    /** R12: a confirmation is up, a run is going, or the service, the account hold or a call says nothing may start. Nothing is built while it is true. */
    fun held(): Boolean

    /** The app in front is the launcher or an app the person permitted that is not a protected surface. */
    fun frontPermitted(): Boolean

    /** Builds the table now, under the reader's rules; reports what it was. */
    fun build(): Built

    /** Forgets what was built. */
    fun drop()
}

/**
 * The scheduling of the prefetch: a build is asked for by an event, waits [DEBOUNCE_MS] for the next one, and at most [MAX_PER_SECOND] are made in any second.
 * [post] runs a block after a delay and returns the way to cancel it; tests give a clock they move by hand.
 */
class ScreenPrefetch(
    private val ports: PrefetchPorts,
    private val clock: () -> Long,
    private val post: (delayMs: Long, block: () -> Unit) -> (() -> Unit),
) {
    @Volatile var active = false
        private set

    /** A table built ahead is held now. */
    @Volatile var held = false
        private set

    @Volatile var builds = 0
        private set

    @Volatile var drops = 0
        private set

    private var cancel: (() -> Unit)? = null
    private val recent = ArrayDeque<Long>()

    /** Listening, hearing or acting: build ahead. Anything else (listening stopped, the service going away): drop. */
    @Synchronized fun setActive(on: Boolean) {
        if (on == active) return
        active = on
        if (on) request() else drop()
    }

    /** An accessibility event said a screen may have changed (only that it did: nothing of the event is passed). */
    @Synchronized fun onScreenEvent() { if (active) request() }

    /** The phone locked or went to sleep, or the app in front changed to one that is not permitted: what was built goes. */
    @Synchronized fun drop() = dropLocked()

    private fun dropLocked() {
        cancel?.invoke()
        cancel = null
        if (held) drops++
        held = false
        ports.drop()
    }

    private fun request() {
        cancel?.invoke()
        var wait = DEBOUNCE_MS
        val now = clock()
        while (recent.isNotEmpty() && now - recent.first() >= 1000) recent.removeFirst()
        if (recent.size >= MAX_PER_SECOND) wait = maxOf(wait, recent.first() + 1000 - now)
        cancel = post(wait) { fire() }
    }

    private fun fire() {
        synchronized(this) {
            cancel = null
            if (!active) return
            if (!ports.awake() || ports.held() || !ports.frontPermitted()) { dropLocked(); return }
            recent.addLast(clock())
        }
        val built = ports.build() // the walk of the tree is not done under the lock: a screen event must never wait for it
        synchronized(this) {
            if (active && built == Built.OK) { held = true; builds++ } else dropLocked()
        }
    }

    companion object {
        const val DEBOUNCE_MS = 100L
        const val MAX_PER_SECOND = 5
    }
}

/** The ports over the real reader and world. Everything is read live; nothing is cached here. */
internal class ReaderPrefetchPorts(
    private val reader: ScreenReader,
    private val world: () -> DeviceWorld?,
    private val awake: () -> Boolean,
    private val held: () -> Boolean,
) : PrefetchPorts {
    override fun awake(): Boolean = awake.invoke()
    override fun held(): Boolean = held.invoke()

    override fun frontPermitted(): Boolean {
        val w = world() ?: return false
        val front = reader.frontApp() as? FrontApp.Known ?: return false
        return front.id == "home" || w.permitted(front.id)
    }

    override fun build(): Built {
        val snap = reader.read()
        return when {
            snap.unread != null -> Built.UNREAD
            snap.screen.credential -> Built.CREDENTIAL
            else -> Built.OK
        }
    }

    override fun drop() = reader.invalidate()
}
