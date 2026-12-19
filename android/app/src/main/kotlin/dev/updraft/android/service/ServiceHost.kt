package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import dev.updraft.android.AppContainer
import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.act.SecureWindows
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.settings.AskLevel
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Wires the service (docs/NATIVE-APPS-SPEC.md 3.2): the reader thread (`reader`, one `HandlerThread`), the [ScreenReader] over the real
 * windows, the [ServiceCore] state machine that tells the OS which events to send, the load of the world (phase A7), and the act side
 * of phase A8: the `actor` thread, the OS actuators and the [DeviceSurface] that the planner loop is given. Started by
 * `onServiceConnected`, stopped by `onDestroy`.
 */
class ServiceHost(private val service: AccessibilityService, private val container: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val thread = HandlerThread("updraft-reader").also { it.start() }
    private val actorThread = Executors.newSingleThreadExecutor { r -> Thread(r, "updraft-actor") }

    /** The one dispatcher the planner loop and the Actor run on: resolve, gate, confirm, execute and settle are serial (3.2). */
    val actorDispatcher: CoroutineDispatcher = actorThread.asCoroutineDispatcher()

    /** Windows the OS reported as secure by refusing a screenshot (the window info does not carry `FLAG_SECURE`). */
    val secure = SecureWindows()

    private val windows = AndroidUiWindows(service, size = { displaySize(service) }, secureProbe = secure::isSecure)
    private val screenState = AndroidScreenState(service)

    val reader: ScreenReader by lazy {
        ScreenReader(
            windows = windows,
            world = { container.worldFeed.world },
            state = screenState,
            labeller = NodeLabeller(profiles = AppProfiles.load()),
            dispatcher = Handler(thread.looper).asCoroutineDispatcher("reader"),
        )
    }

    val core: ServiceCore by lazy { ServiceCore(service.packageName, container.worldFeed, applier(), reader) }

    /**
     * A new device surface for one session. [modelMayAct] is true only for the `full` flavor's `ModelDriveSession`; everything else
     * passes false, and a command the model wrote is then never carried out (7.7).
     */
    internal fun surface(ask: () -> AskLevel, modelMayAct: Boolean): DeviceSurface = DeviceSurface(
        reader, windows, { container.worldFeed.world }, screenState, androidActuators(service), ask, modelMayAct, secure = secure,
    )

    /** Changes only what the OS lets a running service change: the event types and the package names. Flags and capabilities stay. */
    private fun applier() = InfoSink { plan ->
        val info = service.serviceInfo
        if (info != null) service.serviceInfo = ServiceInfoApplier.apply(info, plan)
    }

    fun start(): ServiceCore {
        val c = core
        scope.launch { container.worldFeed.load(container.scanner, container.deviceStore) }
        return c
    }

    fun stop() {
        core.stop()
        scope.cancel()
        thread.quitSafely()
        actorThread.shutdown()
    }
}
