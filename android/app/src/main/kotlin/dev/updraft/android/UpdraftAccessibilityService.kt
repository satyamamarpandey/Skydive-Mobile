package dev.updraft.android

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        host?.core?.onEvent(event.eventType, event.packageName)
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        current = null
        host?.stop()
        host = null
        super.onDestroy()
    }

    companion object {
        /** The running read side, for the code of later phases in this process. Null while the service is not connected. */
        @Volatile var current: ServiceCore? = null
            private set
    }
}
