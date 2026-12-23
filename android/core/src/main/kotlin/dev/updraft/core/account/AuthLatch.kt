package dev.updraft.core.account

import dev.updraft.core.act.ActionHold
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The AuthLatch (docs/ACCOUNTS-SPEC.md 5): one per process. Held while a sign-in, sign-up, reset, account, deletion or second-factor screen is composed,
 * and while a Google credential request is in flight (plus [GRACE_MS] after it returns, so that a late tap cannot land on the result).
 *
 * While it is held nothing acts: the Actor, the run entry points, a pending confirmation, realtime voice and every screen prefetch read it through
 * [ActionHold] (AC8, AC12), and a sign-in result is accepted only now (AC7). It carries no account state; it can only say "an account screen is open".
 *
 * Time is monotonic and injected ([mono], milliseconds). A grace period needs no timer: [held] is the truth and is read live by whoever asks.
 */
class AuthLatch(private val mono: () -> Long = { System.nanoTime() / 1_000_000 }) : ActionHold {
    /** What a screen or a request holds. Releasing twice does nothing. */
    inner class Handle internal constructor(val reason: String) {
        fun release(graceMs: Long = 0) = this@AuthLatch.release(this, graceMs)
    }

    private val live = LinkedHashSet<Handle>()
    private val graces = ArrayList<Long>() // monotonic end times of released handles still in their grace period
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private var last = false

    fun acquire(reason: String = "account"): Handle {
        val h = Handle(reason)
        val change = synchronized(this) { live.add(h); flip() }
        notify(change)
        return h
    }

    private fun release(h: Handle, graceMs: Long) {
        val change = synchronized(this) {
            if (!live.remove(h)) return
            if (graceMs > 0) graces.add(mono() + graceMs)
            flip()
        }
        notify(change)
    }

    @Synchronized private fun heldNow(): Boolean {
        val t = mono()
        graces.removeAll { it <= t }
        return live.isNotEmpty() || graces.isNotEmpty()
    }

    /** Recomputes [last]; returns the new value when it changed, else null. Called with the lock held. */
    private fun flip(): Boolean? {
        val now = heldNow()
        if (now == last) return null
        last = now
        return now
    }

    private fun notify(change: Boolean?) {
        if (change == null) return
        for (fn in listeners) { try { fn(change) } catch (_: RuntimeException) { /* a listener must not break the latch */ } }
    }

    /** True while any handle is held or a grace period is running. */
    override fun held(): Boolean = heldNow()

    /**
     * True while a handle other than [except] is held right now (not merely in grace). This is the AC7 test: the answer to a credential request counts
     * only if the screen that asked for it is still open. [except] is the request's own handle.
     */
    @Synchronized fun hasLiveOther(except: Handle?): Boolean = live.any { it !== except }

    /** Reasons of the handles held right now (tests and the screens' own bookkeeping; no account data). */
    @Synchronized fun reasons(): List<String> = live.map { it.reason }

    /** Called when the latch is first held or fully released (a grace period's end is not announced: read [held]). Returns what removes the listener. */
    fun onChange(fn: (Boolean) -> Unit): () -> Unit { listeners.add(fn); return { listeners.remove(fn) } }

    /** Shutdown and test helper: drops every handle and every grace period. */
    fun reset() {
        val change = synchronized(this) { live.clear(); graces.clear(); flip() }
        notify(change)
    }

    companion object {
        const val GRACE_MS: Long = 2000
    }
}
