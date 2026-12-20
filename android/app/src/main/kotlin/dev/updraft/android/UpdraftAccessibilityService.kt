package dev.updraft.android

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import dev.updraft.android.service.ServiceControls
import dev.updraft.android.service.ServiceCore
import dev.updraft.android.service.ServiceHost

/**
 * The root of trust (docs/NATIVE-APPS-SPEC.md 3.2). Phase A7 is the read side: it connects dormant (no events asked for), keeps the
 * state machine of 4.1 in [ServiceCore], and lets the reader build the element table. It acts on nothing; acting is phase A8.
 * Events are hints that clear a cache. Only the type and the package of an event are looked at, and only after the gate of
 * [ServiceCore.onEvent] has admitted it.
 */
class UpdraftAccessibilityService : AccessibilityService() {
    private var host: ServiceHost? = null

    public override fun onServiceConnected() {
        super.onServiceConnected()
        val h = ServiceHost(this, (application as UpdraftApplication).container)
        host = h
        current = h.start()
        controls = h.controls
    }

    /**
     * The volume-key kill switch (docs/NATIVE-APPS-SPEC.md 4.6 rule 2). The OS delivers keys here only while the filter flag is set, and the flag
     * is set only while Running. This looks at the two volume keys and nothing else: every other key is `false` at once, and nothing is kept
     * but the time of the last volume-down.
     */
    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val c = controls ?: return false
        return c.keys.onKey(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount, event.eventTime, c.running())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        host?.core?.onEvent(event.eventType, event.packageName)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        current = null
        controls = null
        host?.stop()
        host = null
        super.onDestroy()
    }

    companion object {
        /** The running read side, for the code of later phases in this process. Null while the service is not connected. */
        @Volatile var current: ServiceCore? = null
            private set

        /**
         * What can stop or pause the agent, for the tile and the notification actions of this process. Three verbs, no way to start anything
         * (A14). Null while the service is not connected.
         */
        @Volatile var controls: ServiceControls? = null
            private set
    }
}
