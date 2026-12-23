package dev.updraft.android.service

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import dev.updraft.android.AndroidServiceSeams
import dev.updraft.android.AppContainer
import dev.updraft.android.ServiceSeams
import dev.updraft.android.model.ModeText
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
import dev.updraft.core.gate.Mode
import dev.updraft.core.workflow.LastRun
import dev.updraft.core.workflow.SpokenWorkflow
import dev.updraft.core.workflow.WorkflowRecorder
import dev.updraft.core.workflow.WorkflowResult
import dev.updraft.core.workflow.WorkflowStart
import dev.updraft.core.workflow.WorkflowVoice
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
class ServiceHost internal constructor(
    private val service: AccessibilityService,
    private val container: AppContainer,
    /** Where the host reads and does through the OS: the Android classes, or the fakes of a test (the one place a test may stand in for the phone). */
    private val seams: ServiceSeams = container.seams.service ?: AndroidServiceSeams,
) : HostLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val thread = HandlerThread("updraft-reader").also { it.start() }
    private val actorThread = Executors.newSingleThreadExecutor { r -> Thread(r, "updraft-actor") }

    /** The one dispatcher the planner loop and the Actor run on: resolve, gate, confirm, execute and settle are serial (3.2). */
    val actorDispatcher: CoroutineDispatcher = actorThread.asCoroutineDispatcher()

    /** Windows the OS reported as secure by refusing a screenshot (the window info does not carry `FLAG_SECURE`). */
    val secure = SecureWindows()

    private val windows = seams.windows(service, secure::isSecure)
    private val screenState = seams.screenState(service)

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
        override fun outsideTouch(timeMs: Long) { container.voice.cancelSpeech(BargeIn.TOUCH); container.realtime.touch(); controls.touch.onOutside(timeMs) }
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

    /** A live (realtime) conversation is on. A model may act in it at any moment, so the service is Running for as long as it lasts. */
    @Volatile private var liveOn = false

    override fun liveState(on: Boolean) {
        liveOn = on
        syncState()
    }

    /**
     * Whether a touch outside Updraft's windows pauses (4.6 rule 4). In a live conversation that is only while the model's commands are being carried
     * out: a pause ends the conversation (4.9), and a touch while it merely talks only silences the model.
     */
    private fun touchPauses(): Boolean {
        if (core.state != ServiceState.RUNNING) return false
        if (runActive || labels.open || dictationOn) return true
        return activeSession?.agent?.running == true
    }

    /** Running while a task, a label session or a live conversation is on (4.1); the key filter flag follows. */
    private fun syncState() {
        val on = runActive || labels.open || liveOn || dictationOn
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
            goDormant = { runActive = false; liveOn = false; dictationOn = false; syncState() },
            endHandsFree = { container.handsFree.revoke() },
            forget = ::forgetFollowUp,
            stopRealtime = { container.realtime.stop() },
            pauseRealtime = { container.realtime.pause() },
        )
        ServiceControls(
            kill = kill,
            keys = VolumeKeyDetector(kill),
            touch = TouchPause(kill, gestures) { touchPauses() },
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
        reader, windows, { container.worldFeed.world }, screenState, seams.actuators(service, gestures), ask, modelMayAct, secure = secure,
        shots = screenshots, inkWindows = overlay::inkWindowIds, safetyOk = container.safetyCheck::actingAllowed, actionHold = container.actionHold,
    )

    /** Pictures of the screen for `DeviceSurface.image` (the model's frame, after its rules) and `userShot` (the person's own command), 4.12. */
    private val screenshots = seams.screenshots(
        service,
        { visible -> overlay.setInkVisible(visible) },
        { id -> dev.updraft.core.act.FrameMasks.of(windows.windows(), id, windows.displaySize(), overlay.inkWindowIds(), service.packageName) },
    )

    /**
     * The window of a session to the person: the pills, the Blocked card and the status words, with the Actor told when a confirmation is up. The
     * Actor is the surface's own, so Allow is possible only while it is waiting (A5). Called by the run code of the later phases.
     */
    internal fun sessionUi(surface: DeviceSurface, base: AgentUi, speaking: () -> Boolean = { container.voice.speaking() }): AgentUi {
        val confirmations = ConfirmationController(
            sink = overlay, awaiting = { surface.actor.awaitingUser && !container.actionHold.held() }, speaking = speaking, handsFree = container.handsFree,
            // The announcement names the control, and the name is the screen's: it is spoken whole only when the app in front allows `read` (4.8).
            announcer = Announcer { text -> container.announce(strings().t("n.pill.handsFree", mapOf("what" to Announcer.spoken(text, readAllowed())))) }, audit = container.auditLog,
        )
        activeConfirmations = confirmations
        return surface.ui(PillAgentUi(base, confirmations, overlay, overlay))
    }

    /** A session for one run (every flavor): everything of A9 attached. [bind] makes the kill switch know it. */
    internal fun standardSession(
        surface: DeviceSurface, base: AgentUi, config: () -> RunConfig, model: ModelStream, policy: () -> Permissions?, audit: AuditLog?, settle: Settle,
    ): DeviceSession = DeviceSessions.standard(
        surface, sessionUi(surface, base), config, model, policy, audit, settle, null, ink, labels, ::onRunState, container.followUp,
    ).also { activeSession = it }

    /** The follow-up memory of the process, for the flavor's session factory. */
    internal val followUp: dev.updraft.core.agent.FollowUpMemory get() = container.followUp

    /** Stop-all, Revoke all, screen lock: the follow-up memory and what the last task did are gone (4.10, 4.11). */
    override fun forgetFollowUp() {
        container.followUp.clear()
        activeSession?.agent?.forgetLastRun()
    }

    internal fun onRunState(on: Boolean) {
        runActive = on
        syncState()
        container.runEvents.each { it.running(on) }
        if (!on && !clauseRun.get()) container.voice.onRunEnded() // a clause reports its own end, with its outcome
    }

    /** The kill switch and the host's own state learn of a session built by the flavor's factory. */
    internal fun bind(session: DeviceSession): DeviceSession { activeSession = session; return session }

    // ----- A10: the one way a run starts (the ask box and the microphone) -----

    private val runSession = java.util.concurrent.atomic.AtomicReference<DeviceSession?>(null)
    private val starting = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A dictation is open (5.6): the service is Running while it is, so the kill switches work and a touch ends it. */
    @Volatile private var dictationOn = false

    override fun dictating(): Boolean = dictationOn

    /** Where the request that is being handled came from: what it asks to be told aloud depends on whether the person spoke. */
    @Volatile private var lastSource: dev.updraft.core.agent.UtteranceSource? = null

    private fun spokenBack(): Boolean = lastSource == dev.updraft.core.agent.UtteranceSource.VOICE || container.settings().speakReplies

    private val runUi: AgentUi = RunUi(
        container.runEvents,
        // The screen read aloud is asked for by the person, so it is spoken whatever "speak replies" says; with `read` off for the app in front the speaker refuses it.
        speakScreen = { text, more ->
            container.voice.speakScreen(text, readAllowed())
            if (more) container.announce(strings().t("n.read.more"))
        },
        onDictation = { on -> dictationOn = on; syncState() },
        speakSay = { text -> if (container.settings().speakReplies) container.voice.speakSay(text, readAllowed()) },
        catalog = { key -> strings().t(key).takeIf { it != key } },
        speakCatalog = { text -> if (spokenBack()) container.announce(text) },
    )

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

    /**
     * The attachment point of what may hold a sentence that is still being spoken (R12): each returns a reason ("latch" for the account's `ActionHold`,
     * "call" for a phone call) or null. Nothing is attached by this phase; the account and call phases add theirs.
     */
    val holds = java.util.concurrent.CopyOnWriteArrayList<() -> String?>()

    override fun holdReason(): String? {
        if (container.worldFeed.world == null) return "service"
        if (container.actionHold.held()) return "latch" // ACCOUNTS-SPEC AC8: an account screen is open (never held in a build with no accounts)
        for (h in holds) { val why = try { h() } catch (_: RuntimeException) { "service" }; if (why != null) return why } // a hold that fails holds
        return null
    }

    /** True from the start of a clause until its end has been reported: the end of the run is then the clause's, not a task's. */
    private val clauseRun = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun startClause(u: Utterance, streamed: Boolean, ended: (deferred: Boolean, ok: Boolean) -> Unit): Boolean {
        if (runActive || starting.get() || container.worldFeed.world == null || holdReason() != null) return false
        if (!streamed) {
            // At the final a clause is an ordinary run by today's path, with every confirmation; only its end is reported.
            if (UserScreenshotCommand.matches(u.text, container.voice.grammarLangs()) || WorkflowVoice.match(u) { container.workflows.list() } != null) return false
        }
        if (!starting.compareAndSet(false, true)) return false
        val s = container.settings()
        lastSource = u.source
        container.voice.cancelSpeech(BargeIn.NEW_TASK)
        val sess = try { session() } catch (t: RuntimeException) { starting.set(false); return false }
        clauseRun.set(true)
        scope.launch(actorDispatcher) {
            var deferred = false
            var ok = false
            try {
                // The clause runs in the mode the person chose, as any other spoken command does (4.14: a mode only narrows). Released before the outcome is
                // told, as [start] does; a deferred clause has no outcome yet (nothing was shown or done), so nothing is said for it: the final judges it again.
                val r = try { sess.run(u, s.mode, streamed = streamed) } finally { starting.set(false); clauseRun.set(false) }
                deferred = r.deferred
                ok = r.ok && !r.deferred
                if (!r.deferred) report(u, s.mode, r)
            } catch (t: Throwable) {
                runUi.error(t.message.orEmpty())
            } finally {
                starting.set(false)
                clauseRun.set(false)
                ended(deferred, ok)
            }
        }
        return true
    }

    /**
     * The table of the screen in front, built ahead while the person speaks (9.2). Reads on the reader's own thread, under the reader's rules, never takes a
     * frame, and is dropped on lock, on an app that is not permitted, on a credential screen and whenever a run or a confirmation holds (R12).
     */
    internal val prefetch: ScreenPrefetch by lazy {
        val looper = Handler(thread.looper)
        ScreenPrefetch(
            ReaderPrefetchPorts(reader, { container.worldFeed.world }, { screenState.awake && !screenState.locked }, { running() || activeConfirmations?.view != null || holdReason() != null }),
            clock = android.os.SystemClock::elapsedRealtime,
            post = { delay, block -> val r = Runnable { block() }; looper.postDelayed(r, delay); { looper.removeCallbacks(r) } },
        )
    }

    override fun prefetch(active: Boolean) { prefetch.setActive(active) }

    override fun showCaption(view: dev.updraft.core.voice.stream.CaptionView?, state: String, textShown: Boolean, note: String?) = overlay.showCaption(view, state, textShown, note)

    override fun haptic() = overlay.haptic()

    override fun start(u: Utterance, prelude: dev.updraft.core.agent.RunPrelude?): Boolean {
        if (runActive) return false
        if (container.worldFeed.world == null) { tell(notReadyText(), u); return false }
        // ACCOUNTS-SPEC AC8: an account screen is open. Nothing starts, and the person is told why (a request is never answered with silence).
        if (container.actionHold.held()) { tell(strings().t("n.account.latch.blocked"), u); return false }
        // "Take a screenshot" is the person's own command and is not a task: it never reaches the planner or a model (4.12).
        if (UserScreenshotCommand.matches(u.text, container.voice.grammarLangs())) return screenshot()
        // "Run <name>" and "save what I just did as <name>": the person's voice only (4.11). A workflow never starts from anything else.
        when (val w = WorkflowVoice.match(u) { container.workflows.list() }) {
            // A mode only narrows (4.14): "run <name>" said while the mode is Dry-run or Guide is rehearsed, as any other spoken command is.
            is SpokenWorkflow.Start -> return when (container.settings().mode) {
                Mode.DRIVE -> startWorkflow(w.start)
                Mode.DRY_RUN -> startWorkflow(w.start, dryRun = true)
                // Guide never taps, and that holds for a workflow started by voice too.
                Mode.GUIDE -> { tell(strings().t("n.run.guideNeverActs", mapOf("mode" to actingLabel())), u); container.voice.onRunEnded(); true }
            }
            is SpokenWorkflow.NeedsInputs -> return say(strings().t("n.wf.voiceNeedsInputs", mapOf("name" to w.workflow.name)))
            is SpokenWorkflow.ImportedByTouch -> return say(strings().t("n.wf.voiceImported", mapOf("name" to w.workflow.name)))
            is SpokenWorkflow.Save -> return saveLastRun(w.name)
            null -> Unit
        }
        if (!starting.compareAndSet(false, true)) return false
        val s = container.settings()
        lastSource = u.source
        container.voice.cancelSpeech(BargeIn.NEW_TASK)
        val sess = try { session() } catch (t: RuntimeException) { starting.set(false); return false }
        scope.launch(actorDispatcher) {
            try {
                // Released before the person is told the outcome: whatever they say in answer to it must start, not be dropped.
                val r = try { sess.run(u, s.mode, prelude = prelude.takeIf { RunSessions.TAIL }) } finally { starting.set(false) }
                report(u, s.mode, r)
            } catch (t: Throwable) {
                runUi.error(t.message.orEmpty())
            }
        }
        return true
    }

    /** Why a run cannot start while there is no world: the person has not agreed to the notice, or the phone's safety check has not passed. */
    private fun notReadyText(): String = strings().t(if (!container.disclosureAgreed()) "n.run.needsDisclosure" else "n.run.notReady")

    /**
     * What the person is told when a run ends without anything to see. A request is never answered with silence: a refusal says what to switch on, a
     * request nothing could carry out says what can be said instead, and a Dry-run says it was only a rehearsal. Fixed catalog sentences, shown in
     * the answer card and spoken when the person spoke (or turned spoken replies on); nothing of it comes from a model or a screen.
     */
    private fun report(u: Utterance?, mode: Mode, r: dev.updraft.core.agent.RunResult) {
        val t = strings()
        val text = when {
            r.blocked != null -> blockedText(r.blocked!!)
            r.unmatched -> unmatchedText(mode)
            // In `play` a plan a model wrote can never be carried out, in any mode: do not promise that switching the mode would do it.
            r.rehearsal && !flavorModelDrives && u != null && !r.instant -> t.t("n.run.rehearsalPlan")
            r.rehearsal -> t.t("n.run.rehearsal", mapOf("mode" to actingLabel()))
            r.refusalCode == "unresolved" -> t.t("n.run.notFound")
            // The device actions of docs/PHONE-COVERAGE-SPEC.md 5.3 and 5.4: no app can take the hand-off, or what was said was not complete.
            r.refusalCode == dev.updraft.core.act.DeviceReasons.REFUSE_NO_HANDLER -> t.t("n.run.noHandler")
            r.refusalCode == dev.updraft.core.act.DeviceReasons.REFUSE_BAD_SLOT -> t.t("n.run.badSlot")
            r.refusalCode == "mode:guide" -> t.t("n.run.guideNeverActs", mapOf("mode" to actingLabel()))
            r.refusalCode.startsWith("mode:") -> t.t("n.run.refused")
            // The person's own "no" on a confirmation, a Stop and an answer are not failures.
            !r.ok && r.summary != "stopped" && r.summary != "answered" && !r.summary.startsWith("cancelled") -> t.t("n.run.didNotWork")
            else -> null
        } ?: return
        tell(text, u)
    }

    private fun blockedText(b: dev.updraft.core.agent.Blocked): String {
        val t = strings()
        val w = container.worldFeed.world
        val anyAllowed = w != null && w.permissions.enabledIds(w.registry.ids).isNotEmpty()
        return when {
            b.code == "perm:app" && !anyAllowed -> t.t("n.run.noAppsAllowed")
            b.code == "perm:app" -> t.t("n.run.appNotAllowed")
            b.code == "perm:protected" || b.code == "perm:secure-screen" -> t.t("n.run.protected")
            // A switch of "This phone" is off (G3): it is not a permission of an app, so "Apps and permissions, that app" would send the person to the wrong place.
            b.code == dev.updraft.core.act.DeviceReasons.REFUSE_DEVICE_OFF -> t.t("n.run.deviceOff")
            b.code.startsWith("perm:") && b.code != "perm:policy" -> t.t("n.run.needsPermission")
            else -> t.t("n.run.refused")
        }
    }

    private fun unmatchedText(mode: Mode): String {
        val t = strings()
        if (!flavorModelDrives && mode == Mode.DRIVE) return t.t("n.run.cantDoPlay")
        val hasModel = container.modelSource?.invoke() != null
        // Guide never matches an instant command (it never acts), so "simple commands work without a provider" would be untrue there.
        if (mode == Mode.GUIDE) return if (hasModel) t.t("n.run.cantDo") else t.t("n.run.guideNoProvider", mapOf("mode" to actingLabel()))
        return t.t(if (hasModel) "n.run.cantDo" else "n.run.noProvider")
    }

    private val flavorModelDrives: Boolean get() = dev.updraft.android.Flavor.MODEL_PLANNED_DRIVE

    /** The name of the mode that acts, in this flavor's words. */
    private fun actingLabel(): String = ModeText.label(strings(), Mode.DRIVE, flavorModelDrives)

    /** Shows a sentence in the answer card and says it aloud when the person spoke the request or turned spoken replies on. */
    private fun tell(text: String, u: Utterance?) {
        if (u != null) lastSource = u.source
        runUi.answer(text)
        if (spokenBack()) container.announce(text)
    }

    private fun say(text: String): Boolean {
        runUi.answer(text)
        if (container.settings().speakReplies) container.announce(text)
        // No run follows, so nothing else will end a one-shot microphone that "a run started" kept open.
        container.voice.onRunEnded()
        return true
    }

    override fun startWorkflow(s: WorkflowStart, dryRun: Boolean): Boolean {
        if (runActive || container.worldFeed.world == null || container.actionHold.held()) return false
        if (!starting.compareAndSet(false, true)) return false
        // Whether the outcome is said aloud follows how this workflow was started, not how some earlier request was made.
        lastSource = if (s.source == dev.updraft.core.workflow.WorkflowStartSource.VOICE) dev.updraft.core.agent.UtteranceSource.VOICE else dev.updraft.core.agent.UtteranceSource.TYPED
        container.voice.cancelSpeech(BargeIn.NEW_TASK)
        val sess = try { session() } catch (t: RuntimeException) { starting.set(false); return false }
        scope.launch(actorDispatcher) {
            try {
                // A workflow is the person's own deterministic script: it runs in Drive (spec 4.11) in both flavors, or as a dry run when asked
                // (the Dry run button, or a spoken start while the mode does not act).
                val r = try { sess.runWorkflow(s, if (dryRun) Mode.DRY_RUN else Mode.DRIVE) } finally { starting.set(false) }
                report(null, if (dryRun) Mode.DRY_RUN else Mode.DRIVE, r)
            } catch (t: Throwable) {
                runUi.error(t.message.orEmpty())
            }
        }
        return true
    }

    /** "Save what I just did as <name>" by voice: the steps the Actor reported as run, with no inputs (inputs are made in the screen). */
    private fun saveLastRun(name: String): Boolean {
        val last = lastRun()
        if (last == null) return say(strings().t("n.wf.nothingToSave"))
        return when (val r = WorkflowRecorder.save(name, last, emptyList(), container.workflows)) {
            is WorkflowResult.Ok -> say(strings().t("n.wf.saved", mapOf("name" to r.value.name)))
            is WorkflowResult.Failed -> say(r.error.message)
        }
    }

    override fun realtimeAct(mode: Mode): dev.updraft.android.realtime.LiveAct? {
        if (container.worldFeed.world == null || container.actionHold.held()) return null
        val sess = try { session() } catch (t: RuntimeException) { return null }
        val runner = dev.updraft.core.realtime.AgentActRunner(sess.agent, mode)
        return dev.updraft.android.realtime.LiveAct(runner, { runner.screen() }, { sess.surface.image(dev.updraft.core.driver.ImageReason.LOOK) })
    }

    override fun lastRun(): LastRun? = activeSession?.agent?.lastRun()

    /** The person's own screenshot: one picture of the window in front into the private cache, then Share or Delete in Updraft's own screen. */
    private fun screenshot(): Boolean {
        if (container.actionHold.held()) return false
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
                container.voice.onRunEnded() // not a run: nothing else ends the one-shot microphone this command kept open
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
        c.onAdmitted = { prefetch.onScreenEvent() }
        scope.launch { container.worldFeed.load(container.scanner, container.deviceStore) }
        container.handsFree.addListener(handsFreeListener)
        container.host = this
        if (container.realtime.conversing) liveState(true) // a conversation that began before the service was connected
        container.capture.controller.cleared() // the capture runtime is created now, which empties the capture folder of an earlier process
        scope.launch {
            while (true) {
                delay(TICK_MS)
                container.handsFree.tick(!screenState.awake || screenState.locked)
            }
        }
        // Screen lock ends the follow-up memory (4.10). There is no receiver in this app (no manifest receiver, no dynamic one), so the screen state is polled.
        scope.launch {
            while (true) {
                delay(MEMORY_TICK_MS)
                if (!screenState.awake || screenState.locked) { forgetFollowUp(); prefetch.drop(); activeSession?.agent?.endDictation() }
                activeSession?.agent?.dictationTick() // 20 seconds of silence or 5 minutes end a dictation (5.6)
                container.realtime.screenState(screenState.awake, screenState.locked) // a live conversation ends with the display (A14)
            }
        }
        return c
    }

    fun stop() {
        if (container.host === this) container.host = null
        container.realtime.stop() // the service is going away: a conversation that acts through it ends
        container.voice.closeMic()
        prefetch.setActive(false)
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
        const val MEMORY_TICK_MS = 1_000L
    }
}

/** A model that says nothing: a run with no provider ready still does what the instant grammars and the numbers can do, and nothing else. */
internal object EmptyModel : ModelStream {
    override fun stream(req: dev.updraft.core.provider.ModelRequest): kotlinx.coroutines.flow.Flow<String> = kotlinx.coroutines.flow.emptyFlow()
}
