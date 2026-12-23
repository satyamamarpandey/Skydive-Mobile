package dev.updraft.core.act

/**
 * A yes/no "something holds every action" (docs/ACCOUNTS-SPEC.md AC1, AC8, section 5). Today the one holder is the account's sign-in latch: while
 * a sign-in, sign-up, reset, account or deletion screen is open, or a Google credential request is in flight, nothing acts.
 *
 * It carries no account state and can only refuse. `act` declares it so that `act` never imports `account`: the account code implements it and
 * the app attaches it to the [Actor] and to the run entry points.
 */
fun interface ActionHold {
    /** True while nothing may be dispatched, no run may start and no confirmation may be answered. A hold that fails must answer true. */
    fun held(): Boolean

    companion object {
        /** No hold: builds with no accounts, and every test that has no latch. */
        val NONE: ActionHold = ActionHold { false }
    }
}
