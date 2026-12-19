package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import dev.updraft.android.AppContainer
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ScreenReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Wires the read side of the service (phase A7): the reader thread of spec 3.2 (`reader`, one `HandlerThread`), the [ScreenReader] over
 * the real windows, the [ServiceCore] state machine that tells the OS which events to send, and the load of the world. Acting comes in
 * phase A8; nothing here can act. Started by `onServiceConnected`, stopped by `onDestroy`.
 */
class ServiceHost(private val service: AccessibilityService, private val container: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val thread = HandlerThread("updraft-reader").also { it.start() }

    val core: ServiceCore by lazy {
        val ctx = service
        val reader = ScreenReader(
            windows = AndroidUiWindows(service, size = { displaySize(ctx) }),
            world = { container.worldFeed.world },
            state = AndroidScreenState(ctx),
            labeller = NodeLabeller(profiles = AppProfiles.load()),
            dispatcher = Handler(thread.looper).asCoroutineDispatcher("reader"),
        )
        ServiceCore(ctx.packageName, container.worldFeed, applier(), reader)
    }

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
    }
}
