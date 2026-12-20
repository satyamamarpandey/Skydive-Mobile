package dev.updraft.core.voice

/** Everything that could try to turn the microphone service on. Only the first four may (spec 4.7, invariants A10 and A14). */
enum class StartTrigger(val userTap: Boolean, val needsVisibleUi: Boolean) {
    /** The switch in Updraft's own screen. */
    PANEL_SWITCH(userTap = true, needsVisibleUi = true),

    /** The microphone button of the ask box. */
    ASK_MIC(userTap = true, needsVisibleUi = true),

    /** The status pill's microphone: a touch the person made on Updraft's own window. */
    PILL_MIC(userTap = true, needsVisibleUi = false),

    /** The "Talk live" button in Updraft's own screen (A14, spec 4.9): a person's touch with the screen in front. */
    TALK_LIVE(userTap = true, needsVisibleUi = true),

    /** Never allowed: nothing but a person's touch starts the microphone. */
    BOOT(userTap = false, needsVisibleUi = false),
    PACKAGE_REPLACED(userTap = false, needsVisibleUi = false),
    EXTERNAL_INTENT(userTap = false, needsVisibleUi = false),
    SCHEDULE(userTap = false, needsVisibleUi = false),
    WAKE_WORD(userTap = false, needsVisibleUi = false),
    MODEL_OUTPUT(userTap = false, needsVisibleUi = false),
    WORKFLOW(userTap = false, needsVisibleUi = false),
    SYSTEM_RESTART(userTap = false, needsVisibleUi = false),
    NOTIFICATION_ACTION(userTap = false, needsVisibleUi = false),
    TILE(userTap = false, needsVisibleUi = false),
}

object VoiceStartRules {
    /** A person's touch, and for the two controls that live in the app's own screens, that screen is in front. */
    fun allowed(trigger: StartTrigger, uiVisible: Boolean): Boolean = trigger.userTap && (!trigger.needsVisibleUi || uiVisible)
}

/**
 * The one-time permit between the code that a person touched and the service that opens the microphone. The service starts only when it can
 * [consume] a permit that [grant] made a moment before, so a start that the system repeats (a restart after the process died, a stray intent
 * from the same process) finds none and stops itself. After a reboot there is no permit, so nothing starts by itself.
 */
class StartPermit(private val clock: () -> Long = System::currentTimeMillis, private val ttlMs: Long = TTL_MS) {
    private var grantedAt = Long.MIN_VALUE

    @Synchronized
    fun grant(trigger: StartTrigger, uiVisible: Boolean): Boolean {
        if (!VoiceStartRules.allowed(trigger, uiVisible)) return false
        grantedAt = clock()
        return true
    }

    @Synchronized
    fun consume(): Boolean {
        val ok = grantedAt != Long.MIN_VALUE && clock() - grantedAt in 0..ttlMs
        grantedAt = Long.MIN_VALUE
        return ok
    }

    companion object {
        const val TTL_MS = 5_000L
    }
}
