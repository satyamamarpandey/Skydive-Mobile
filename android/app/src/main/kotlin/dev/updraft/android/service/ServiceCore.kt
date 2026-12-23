package dev.updraft.android.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import dev.updraft.core.act.EventSettle
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.screen.ScreenReader

/** What the service is doing (docs/NATIVE-APPS-SPEC.md 4.1, decision N8). Only a later phase's own code moves it, never an event or the model. */
enum class ServiceState { DORMANT, LISTENING, RUNNING }

/** What to ask the OS for in one state: event types and package names (a package filter must never be empty, or it means every app). */
data class ServicePlan(
    val state: ServiceState,
    val eventTypes: Int,
    val packages: List<String>,
    /**
     * Ask the OS for key events (`flagRequestFilterKeyEvents`): true only while Running, so the volume-key kill switch hears keys only while
     * something is running and the service sees no key at all the rest of the time (spec 4.6 rule 2).
     */
    val filterKeys: Boolean = state == ServiceState.RUNNING,
) {
    /** The package names as the OS wants them. */
    fun packageArray(): Array<String> = packages.toTypedArray()
}

object ServicePlans {
    /** Hints that a screen changed while the app is listening: a window opened or changed. */
    const val LISTENING_MASK: Int = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED

    /** While a task, workflow or label session runs: content changes, scrolling and focus too. */
    const val RUNNING_MASK: Int = LISTENING_MASK or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_FOCUSED

    /**
     * Never requested, in any state: text changes and text selection (that is watching keystrokes), notification state (the content of
     * notifications), announcements, and clicks and long clicks (what the person touched). A test checks no mask holds one.
     */
    @Suppress("DEPRECATION")
    const val NEVER_MASK: Int = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED or
        AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED or AccessibilityEvent.TYPE_ANNOUNCEMENT or AccessibilityEvent.TYPE_VIEW_CLICKED or
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED

    fun eventTypes(state: ServiceState): Int = when (state) {
        ServiceState.DORMANT -> 0
        ServiceState.LISTENING -> LISTENING_MASK
        ServiceState.RUNNING -> RUNNING_MASK
    }

    /**
     * The plan for a state. Dormant: no events, own package only. Otherwise the permitted packages (enabled apps that are not protected)
     * and the launchers, and always the own package so that the filter is never empty. Without a world nothing is permitted, so no
     * events are requested at all.
     */
    fun of(state: ServiceState, world: DeviceWorld?, own: String): ServicePlan {
        // Key events do not depend on the world: a run that is on needs its kill switch whatever the permissions say.
        if (state == ServiceState.DORMANT || world == null) return ServicePlan(state, 0, listOf(own), filterKeys = state == ServiceState.RUNNING)
        val pkgs = LinkedHashSet<String>()
        for (p in world.eventPackages().sorted()) if (p != own) pkgs.add(p)
        pkgs.add(own)
        return ServicePlan(state, eventTypes(state), pkgs.toList())
    }
}

/**
 * The second filter on events (the first is the OS, through the plan): an event of a package that is not permitted, of the app itself,
 * of a type the state did not ask for, or while dormant, is dropped before anything about it is read (spec 6.6 rule 7). It takes the
 * package name and the type only; the event object is never handed over, so nothing else of it can be looked at.
 */
class EventGate(private val own: String, private val world: () -> DeviceWorld?) {
    fun admit(state: ServiceState, type: Int, pkg: CharSequence?): Boolean {
        if (state == ServiceState.DORMANT) return false
        if ((ServicePlans.eventTypes(state) and type) == 0) return false
        val p = pkg?.toString() ?: return false
        if (p == own) return false
        val w = world() ?: return false
        return w.permittedOrHome(p)
    }
}

/**
 * Writes a plan into a service info. The event types, the package names and, since A9, the one flag of the kill switch
 * (`flagRequestFilterKeyEvents`, present only while Running). Capabilities, the other flags and the feedback stay.
 */
object ServiceInfoApplier {
    fun apply(info: AccessibilityServiceInfo, plan: ServicePlan): AccessibilityServiceInfo {
        info.eventTypes = plan.eventTypes
        info.packageNames = plan.packageArray()
        info.flags = if (plan.filterKeys) info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        else info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        return info
    }
}

fun interface InfoSink {
    fun apply(plan: ServicePlan)
}

/**
 * The state machine of the read side. It owns the current [ServiceState], tells the OS what to request ([InfoSink]) whenever the state or
 * the permissions change, and turns admitted events into a cache hint for the reader. Events are hints: the front app is always a live
 * query of the reader, never what the last event said.
 */
class ServiceCore(
    private val own: String,
    private val feed: WorldFeed,
    private val sink: InfoSink,
    val reader: ScreenReader,
    /** Told of every admitted event, so that a run can wait for the screen to go quiet after an action (4.4). */
    val settle: EventSettle = EventSettle(),
) {
    private val gate = EventGate(own) { feed.world }

    @Volatile var state: ServiceState = ServiceState.DORMANT
        private set

    @Volatile var lastPlan: ServicePlan? = null
        private set

    @Volatile var admitted: Int = 0
        private set

    @Volatile var dropped: Int = 0
        private set

    private val listener: () -> Unit = { refresh() }

    /** Told that an admitted event arrived (no argument: nothing of the event leaves this class). The screen prefetch of the voice layer listens (9.2). */
    @Volatile var onAdmitted: (() -> Unit)? = null

    init {
        feed.onChange(listener)
        refresh()
    }

    /** Dormant, Listening or Running. Called by the voice and run code of later phases; nothing reachable from outside the process. */
    fun setState(next: ServiceState) {
        state = next
        refresh()
    }

    /** Applies the plan for the current state and world, unless it is the one already applied. */
    @Synchronized fun refresh() {
        val plan = ServicePlans.of(state, feed.world, own)
        if (plan == lastPlan) return
        lastPlan = plan
        sink.apply(plan)
    }

    /** An accessibility event arrived. Only its type and package are looked at. Returns whether it was admitted. */
    fun onEvent(type: Int, pkg: CharSequence?): Boolean {
        if (!gate.admit(state, type, pkg)) {
            dropped++
            return false
        }
        admitted++
        reader.invalidate()
        settle.note()
        onAdmitted?.invoke()
        return true
    }

    fun stop() {
        feed.removeListener(listener)
        state = ServiceState.DORMANT
        lastPlan = null
    }
}
