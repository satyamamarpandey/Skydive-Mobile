package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import dev.updraft.android.AppContainer
import dev.updraft.android.overlay.PanelOpener
import dev.updraft.android.overlay.OverlayCallbacks
import dev.updraft.android.overlay.OverlayHost
import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.act.SecureWindows
import dev.updraft.core.act.ShotRefusal
import dev.updraft.core.act.UserShot
import dev.updraft.core.capture.UserScreenshotCommand
import dev.updraft.core.agent.AgentUi
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.agent.Utterance
import dev.updraft.core.audit.AuditLog
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.policy.Cap
import dev.updraft.core.voice.BargeIn
import dev.updraft.core.voice.SpokenText
import dev.updraft.core.confirm.Announcer
import dev.updraft.core.confirm.CancelCause
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.confirm.PillAgentUi
import dev.updraft.core.i18n.I18n
import dev.updraft.core.kill.GestureClock
import dev.updraft.core.kill.KillSwitch
import dev.updraft.core.kill.TouchPause
import dev.updraft.core.kill.VolumeKeyDetector
import dev.updraft.core.overlay.InkOverlay
import dev.updraft.core.overlay.LabelCommands
import dev.updraft.core.policy.Permissions
import dev.updraft.core.provider.ModelStream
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Wires the service (docs/NATIVE-APPS-SPEC.md 3.2): the reader thread (`reader`, one `HandlerThread`), the [ScreenReader] over the real
 * windows, the [ServiceCore] state machine that tells the OS which events to send, the load of the world (phase A7), the act side
 * of phase A8 (the `actor` thread, the OS actuators and the [DeviceSurface] that the planner loop is given) and, since A9, the overlay, the
 * confirmation and the kill switch. Started by `onServiceConnected`, stopped by `onDestroy`.
 */
class ServiceHost(private val service: AccessibilityService, private val container: AppContainer) : HostLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val thread = HandlerThread("updraft-reader").also { it.start() }
    private val actorThread = Executors.newSingleThreadExecutor { r -> Thread(r, "updraft-actor") }

    /** The one dispatcher the planner loop and the Actor run on: resolve, gate, confirm, execute and settle are serial (3.2). */
    val actorDispatcher: CoroutineDispatcher = actorThread.asCoroutineDispatcher()

    /** Windows the OS reported as secure by refusing a screenshot (the window info does not carry `FLAG_SECURE`). */
    val secure = SecureWindows()

    private val windows = AndroidUiWindows(service, size = { displaySize(service) }, secureProbe = secure::isSecure)
    private val screenState = AndroidScreenState(service)

    private fun strings(): I18n = container.overlayStrings()

    // ----- A9: the overlay, the number commands, the kill switch -----

    @Volatile private var activeConfirmations: ConfirmationController? = null
    @Volatile private var activeSession: DeviceSession? = null

    private val gestures = GestureClock()

    private val callbacks = object : OverlayCallbacks {
        override fun stop() { controls.stop() }
        override fun resume() { activeSession?.agent?.resume() }
        override fun confirmations(): ConfirmationController? = activeConfirmations
        override fun ownTouch(timeMs: Long) { controls.touch.ownTouch(timeMs) }
        override fun outsideTouch(timeMs: Long) { container.voice.cancelSpeech(BargeIn.TOUCH); controls.touch.onOutside(timeMs) }
        override fun mic() { container.voice.pillMic() }
        override fun openPanel() = PanelOpener.open(service)
    }

    val overlay = OverlayHost(service, ::strings, callbacks)
    val ink = InkOverlay(overlay)
    val labels = LabelCommands(overlay, rtl = { strings().isRtl })

    val reader: ScreenReader by lazy {
        ScreenReader(
            windows = windows,
            world = { container.worldFeed.world },
            state = screenState,
            labeller = NodeLabeller(profiles = AppProfiles.load()),
            dispatcher = Handler(thread.looper).asCoroutineDispatcher("reader"),
            inkWindows = overlay::inkWindowIds,
        )
    }

    val core: ServiceCore by lazy { ServiceCore(service.packageName, container.worldFeed, applier(), reader) }

    private val notifications = KillNotifications(service, ::strings)

    @Volatile private var runActive = false

    /** Running while a task or a label session is on (4.1); the key filter flag follows. */
    private fun syncState() {
        val on = runActive || labels.open
        core.setState(if (on) ServiceState.RUNNING else ServiceState.DORMANT)
        if (on) notifications.postRun() else notifications.cancelRun()
    }

    val controls: ServiceControls by lazy {
        val kill = KillSwitch(
            rejectConfirm = { activeConfirmations?.cancel(CancelCause.STOP) },
            stopHands = { activeSession?.surface?.stop() },
            stopAgent = { activeSession?.agent?.stop() },
            pauseAgent = { activeSession?.agent?.pause("touch"); container.voice.cancelSpeech(BargeIn.PAUSE) },
            stopSpeech = { container.voice.cancelSpeech(BargeIn.STOP) },
            closeMic = { container.voice.closeMic() },
            closeLabels = { labels.close(); syncState() },
            goDormant = { runActive = false; syncState() },
            endHandsFree = { container.handsFree.revoke() },
        )
        ServiceControls(
            kill = kill,
            keys = VolumeKeyDetector(kill),
            touch = TouchPause(kill, gestures) { core.state == ServiceState.RUNNING },
            gestures = gestures,
            running = { core.state == ServiceState.RUNNING },
            awake = { core.state != ServiceState.DORMANT },
        )
    }

    /**
     * A new device surface for one session. [modelMayAct] is true only for the `full` flavor's `ModelDriveSession`; everything else
     * passes false, and a command the model wrote is then never carried out (7.7).
     */
    internal fun surface(ask: () -> AskLevel, modelMayAct: Boolean): DeviceSurface = DeviceSurface(
        reader, windows, { container.worldFeed.world }, screenState, androidActuators(service, gestures), ask, modelMayAct, secure = secure,
        shots = screenshots, inkWindows = overlay::inkWindowIds,
    )

    /** Pictures of the screen for `DeviceSurface.image` (the model's frame, after its rules) and `userShot` (the person's own command), 4.12. */
    private val screenshots = AndroidScreenshots(service) { visible -> overlay.setInkVisible(visible) }

    /**
     * The window of a session to the person: the pills, the Blocked card and the status words, with the Actor told when a confirmation is up. The
     * Actor is the surface's own, so Allow is possible only while it is waiting (A5). Called by the run code of the later phases.
     */
    internal fun sessionUi(surface: DeviceSurface, base: AgentUi, speaking: () -> Boolean = { container.voice.speaking() }): AgentUi {
        val confirmations = ConfirmationController(
            sink = overlay, awaiting = { surface.actor.awaitingUser }, speaking = speaking, handsFree = container.handsFree,
            announcer = Announcer { text -> container.announce(strings().t("n.pill.handsFree", mapOf("what" to text))) }, audit = container.auditLog,
        )
        activeConfirmations = confirmations
        return surface.ui(PillAgentUi(base, confirmations, overlay, overlay))
    }

    /** A session for one run (every flavor): everything of A9 attached. [bind] makes the kill switch know it. */
    internal fun standardSession(
        surface: DeviceSurface, base: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle,
    ): DeviceSession = DeviceSessions.standard(
        surface, sessionUi(surface, base), config, model, policy, audit, settle, null, ink, labels, ::onRunState,
    ).also { activeSession = it }

    internal fun onRunState(on: Boolean) {
        runActive = on
        syncState()
        container.runEvents.each { it.running(on) }
        if (!on) container.voice.onRunEnded()
    }

    /** The kill switch and the host's own state learn of a session built by the flavor's factory. */
    internal fun bind(session: DeviceSession): DeviceSession { activeSession = session; return session }

    // ----- A10: the one way a run starts (the ask box and the microphone) -----

    private val runSession = java.util.concurrent.atomic.AtomicReference<DeviceSession?>(null)
    private val starting = java.util.concurrent.atomic.AtomicBoolean(false)

    private val runUi: AgentUi = RunUi(container.runEvents) { text ->
        if (container.settings().speakReplies) container.voice.speakSay(text, readAllowed())
    }

    private fun runConfig(): RunConfig {
        val s = container.settings()
        val langs = container.voice.grammarLangs()
        val tag = container.voice.tag()
        return RunConfig(java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale.ENGLISH), langs)
    }

    private fun session(): DeviceSession = runSession.get() ?: synchronized(runSession) {
        runSession.get() ?: RunSessions.build(
            host = this,
            ask = { container.settings().askLevel },
            base = runUi,
            config = ::runConfig,
            model = ModelStream { req -> (container.modelSource?.invoke() ?: EmptyModel).stream(req) },
            policy = { container.worldFeed.world?.permissions },
            audit = container.auditLog,
            settle = core.settle,
        ).also { runSession.set(it) }
    }

    override fun start(u: Utterance): Boolean {
        if (runActive || container.worldFeed.world == null) return false
        // "Take a screenshot" is the person's own command and is not a task: it never reaches the planner or a model (4.12).
        if (UserScreenshotCommand.matches(u.text, container.voice.grammarLangs())) return screenshot()
        if (!starting.compareAndSet(false, true)) return false
        val s = container.settings()
        container.voice.cancelSpeech(BargeIn.NEW_TASK)
        val sess = try { session() } catch (t: RuntimeException) { starting.set(false); return false }
        scope.launch(actorDispatcher) {
            try {
                sess.run(u, s.mode)
            } catch (t: Throwable) {
                runUi.error(t.message.orEmpty())
            } finally {
                starting.set(false)
            }
        }
        return true
    }

    /** The person's own screenshot: one picture of the window in front into the private cache, then Share or Delete in Updraft's own screen. */
    private fun screenshot(): Boolean {
        if (!starting.compareAndSet(false, true)) return false
        container.voice.cancelSpeech(BargeIn.NEW_TASK)
        val sess = try { session() } catch (t: RuntimeException) { starting.set(false); return false }
        scope.launch(actorDispatcher) {
            try {
                val key = when (val r = sess.surface.userShot()) {
                    is UserShot.Taken -> if (container.capture.saveScreenshot(r.png)) "n.capture.shotSaved" else "n.capture.shotFailed"
                    is UserShot.Refused -> when (r.why) {
                        ShotRefusal.LOCKED -> "n.capture.shotLocked"
                        ShotRefusal.FAILED, ShotRefusal.TOO_SOON, ShotRefusal.NO_WINDOW -> "n.capture.shotFailed"
                        else -> "n.capture.shotRefused"
                    }
                }
                val text = strings().t(key)
                runUi.answer(text)
                if (container.settings().speakReplies) container.announce(text)
            } catch (_: Throwable) {
                runUi.error("")
            } finally {
                starting.set(false)
            }
        }
        return true
    }

    override fun running(): Boolean = runActive || starting.get()
    override fun confirmations(): ConfirmationController? = activeConfirmations
    override fun stopRun() { controls.stop() }
    override fun instant(): InstantMatcher? = runSession.get()?.agent?.instant

    /** Spoken `say` text only when the app in front allows `read` (4.8). Never from a cached answer: the front app is a live query. */
    override fun readAllowed(): Boolean {
        val w = container.worldFeed.world ?: return false
        val front = reader.frontApp()
        if (front !is dev.updraft.core.driver.FrontApp.Known) return false
        return w.permissions.can(w.registry, front.id, Cap.READ)
    }

    /** Changes only what the OS lets a running service change: the event types, the package names and the key-filter flag. */
    private fun applier() = InfoSink { plan ->
        val info = service.serviceInfo
        if (info != null) service.serviceInfo = ServiceInfoApplier.apply(info, plan)
    }

    private val handsFreeListener: (Boolean) -> Unit = { on ->
        if (on) notifications.postHandsFree(container.handsFree.minutesLeft()) else notifications.cancelHandsFree()
    }

    fun start(): ServiceCore {
        val c = core
        scope.launch { container.worldFeed.load(container.scanner, container.deviceStore) }
        container.handsFree.addListener(handsFreeListener)
        container.host = this
        container.capture.controller.cleared() // the capture runtime is created now, which empties the capture folder of an earlier process
        scope.launch {
            while (true) {
                delay(TICK_MS)
                container.handsFree.tick(!screenState.awake || screenState.locked)
            }
        }
        return c
    }

    fun stop() {
        if (container.host === this) container.host = null
        container.voice.closeMic()
        container.handsFree.removeListener(handsFreeListener)
        overlay.removeAll()
        notifications.cancelRun()
        core.stop()
        scope.cancel()
        thread.quitSafely()
        actorThread.shutdown()
    }

    private companion object {
        const val TICK_MS = 30_000L
    }
}

/** A model that says nothing: a run with no provider ready still does what the instant grammars and the numbers can do, and nothing else. */
internal object EmptyModel : ModelStream {
    override fun stream(req: dev.updraft.core.provider.ModelRequest): kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.emptyFlow()
}
