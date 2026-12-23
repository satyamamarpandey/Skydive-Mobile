package dev.updraft.core.account

/** Wall-clock milliseconds, injected so that every test runs on the fake clock of the recorded fixtures. */
fun interface Clock {
    fun now(): Long

    companion object {
        val SYSTEM: Clock = Clock { System.currentTimeMillis() }
    }
}
