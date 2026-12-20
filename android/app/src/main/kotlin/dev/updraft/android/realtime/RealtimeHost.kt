package dev.updraft.android.realtime

import dev.updraft.android.model.LiveUi
import dev.updraft.android.model.RealtimePort
import dev.updraft.android.model.TalkOutcome
import dev.updraft.core.driver.Frame
import dev.updraft.core.provider.ProviderException
import dev.updraft.core.provider.redact
import dev.updraft.core.realtime.ActOutcome
import dev.updraft.core.realtime.ActRunner
import dev.updraft.core.realtime.ActToolHandler
import dev.updraft.core.realtime.EndReason
import dev.updraft.core.realtime.RealtimeConfig
import dev.updraft.core.realtime.RealtimeConsent
import dev.updraft.core.realtime.RealtimeController
import dev.updraft.core.realtime.RealtimeEvent
import dev.updraft.core.realtime.RealtimeInstructions
import dev.updraft.core.realtime.RealtimeLimits
import dev.updraft.core.realtime.RealtimePlayer
import dev.updraft.core.realtime.RealtimeProviderId
import dev.updraft.core.realtime.RealtimeSession
import dev.updraft.core.realtime.RealtimeStart
import dev.updraft.core.settings.Settings
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.Speaker
import dev.updraft.core.voice.StartTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the host needs of voice: the one hub, the microphone permission and the microphone service, which a live conversation shares with listening. */
interface LiveVoice {
    val hub: AudioHub
    fun microphoneGranted(): Boolean
    val serviceReady: Boolean

    /**
     * Grants the one-time permit for a touch on "Talk live" and starts the microphone service. [done] is called once, on the main thread, with whether the
     * service came up. False (and [done] never called) when the permit or the OS refused.
     */
    fun requestService(done: (Boolean) -> Unit): Boolean

    /** Turns the service off again (only called for a service this conversation started). */
    fun releaseService()
}

/** The phone as a live conversation may use it: how the model reads the screen, and the one picture it may ask for. Null of this class means no service is connected. */
class LiveAct(val runner: ActRunner, val screen: suspend () -> String?, val frame: suspend () -> Frame?)

/**
 * The owner of the realtime conversation of the process (spec 4.9, A14): the controller, the session, the settings, the key and the consent. A conversation
 * starts only from [talk] (the button), only with a chosen provider, the consent for that provider's host, a key and the microphone permission, and in the
 * `full` flavor only does it carry the `act` tool at all ([actAllowedByFlavor]). Every end condition of [EndReason] has its entry here: [stop], [pause],
 * [screenState], [networkChanged], [settingsChanged] (provider and consent), the limits in the controller, and the person's own [end].
 *
 * The key is read when the conversation starts and given to the session; this class stores nothing and logs nothing.
 */
class RealtimeHost(
    private val voice: LiveVoice,
    private val settings: () -> Settings,
    private val actAllowedByFlavor: Boolean,
    private val act: (mode: dev.updraft.core.gate.Mode) -> LiveAct?,
    private val scope: CoroutineScope,
    private val openPlayer: () -> RealtimePlayer,
    private val closePlayer: (RealtimePlayer) -> Unit = {},
    private val newSession: (RealtimeConfig, Map<String, String>, String, Boolean) -> RealtimeSession,
    private val screenProbe: () -> Pair<Boolean, Boolean>,
    private val stopRun: () -> Unit = {},
    private val speaker: () -> Speaker? = { null },
    private val langs: () -> List<String>? = { null },
    private val language: () -> String = { "" },
    private val limits: RealtimeLimits = RealtimeLimits(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val controllerTickMs: Long = 1_000,
    private val hostTickMs: Long = 1_000,
    /**
     * Told when a conversation is on (true) and when it is over (false). The service is Running while one is, which is what gives it the volume-key
     * kill switch and the "Stop" notification (4.6): a conversation in which a model may act has every kill switch a run has.
     */
    private val onActive: (Boolean) -> Unit = {},
) : RealtimePort {
    @Volatile private var live: RealtimeController? = null
    @Volatile private var player: RealtimePlayer? = null
    @Volatile private var provider: RealtimeProviderId? = null
    @Volatile private var pending = false
    @Volatile private var startedService = false
    @Volatile private var listener: LiveUi? = null
    @Volatile private var keys: ((RealtimeProviderId) -> String)? = null
    private var tickJob: kotlinx.coroutines.Job? = null
    private var ticks = 0

    /** What the last conversation ended with, for the diagnostics. Never content. */
    @Volatile var lastEnd: EndReason? = null
        private set

    override val canAct: Boolean get() = actAllowedByFlavor
    override val active: Boolean get() = live?.active == true || pending

    /** A conversation is connected or connecting (not merely waiting for the microphone service). */
    val conversing: Boolean get() = live?.active == true

    override fun setListener(l: LiveUi?) { listener = l }
    override fun setKeySource(source: ((RealtimeProviderId) -> String)?) { keys = source }

    // ----- the start: one button -----

    @Synchronized
    override fun talk(): TalkOutcome {
        if (live != null || pending) return TalkOutcome.ALREADY_RUNNING
        val s = settings()
        val p = s.realtime() ?: return TalkOutcome.NO_PROVIDER
        if (!RealtimeConsent.isGiven(s.consented, p)) return TalkOutcome.NEEDS_CONSENT
        if (keys?.invoke(p).isNullOrEmpty()) return TalkOutcome.NEEDS_KEY
        if (!voice.microphoneGranted()) return TalkOutcome.NEEDS_PERMISSION
        startedService = !voice.serviceReady
        if (voice.serviceReady) return begin()
        pending = true
        if (!voice.requestService(::serviceAnswered)) { pending = false; startedService = false; return TalkOutcome.SERVICE_REFUSED }
        listener?.live(true)
        return TalkOutcome.STARTING
    }

    @Synchronized
    private fun serviceAnswered(up: Boolean) {
        if (!pending) return
        pending = false
        if (!up) { startedService = false; listener?.live(false); listener?.failed(TalkOutcome.SERVICE_REFUSED); return }
        val r = begin()
        if (r != TalkOutcome.STARTED) { listener?.live(false); listener?.failed(r) }
    }

    /** The settings and the key are read again here: they can have changed while the service came up. */
    private fun begin(): TalkOutcome {
        val s = settings()
        val p = s.realtime()
        val key = p?.let { keys?.invoke(it) }.orEmpty()
        if (p == null) return abandon(TalkOutcome.NO_PROVIDER)
        if (!RealtimeConsent.isGiven(s.consented, p)) return abandon(TalkOutcome.NEEDS_CONSENT)
        if (key.isEmpty()) return abandon(TalkOutcome.NEEDS_KEY)
        // Only the `full` flavor declares `act` at all; `play` still gets the screen as context, so it can explain.
        val liveAct = act(s.mode)
        val withAct = actAllowedByFlavor && liveAct != null
        val handler = ActToolHandler(withAct, liveAct?.runner ?: ActRunner { _, c -> ActOutcome("refused: there is no connected service", c, false) }, limits, key)
        val session = try {
            newSession(RealtimeConfig(p, key = key), s.consented, RealtimeInstructions.text(withAct, language()), withAct)
        } catch (e: ProviderException) {
            return abandon(TalkOutcome.FAILED, redact(e.message.orEmpty(), key))
        }
        lateinit var conversation: RealtimeController
        val watched = NetworkAwareSession(session) { conversation.networkChanged(false) }
        val out = openPlayer()
        val sendScreen = s.screenToModel
        conversation = RealtimeController(
            scope, voice.hub, out, watched, handler,
            screen = { if (sendScreen) liveAct?.screen?.invoke() else null },
            frame = { liveAct?.frame?.invoke() },
            speaker = speaker(), langs = langs, limits = limits, clock = clock, stopRun = stopRun, key = key, tickMs = controllerTickMs,
            onEnded = ::ended,
        )
        player = out
        provider = p
        live = conversation
        val r = conversation.start(StartTrigger.TALK_LIVE, uiVisible = true)
        if (r != RealtimeStart.STARTED) {
            live = null; player = null; closePlayer(out)
            return abandon(
                when (r) {
                    RealtimeStart.VOICE_BUSY -> TalkOutcome.VOICE_BUSY
                    RealtimeStart.NO_MICROPHONE -> TalkOutcome.NO_MICROPHONE
                    RealtimeStart.ALREADY_RUNNING -> TalkOutcome.ALREADY_RUNNING
                    else -> TalkOutcome.FAILED
                },
            )
        }
        startTicker()
        try { onActive(true) } catch (_: RuntimeException) { /* the service is gone; the conversation only talks */ }
        listener?.live(true)
        return TalkOutcome.STARTED
    }

    private fun abandon(outcome: TalkOutcome, message: String = ""): TalkOutcome {
        if (startedService) { startedService = false; voice.releaseService() }
        if (message.isNotEmpty()) listener?.ended(EndReason.PROVIDER_ERROR, message)
        return outcome
    }

    private fun ended(reason: EndReason, message: String) {
        lastEnd = reason
        tickJob?.cancel()
        tickJob = null
        val out = player
        player = null
        live = null
        provider = null
        pending = false
        if (out != null) try { closePlayer(out) } catch (_: RuntimeException) { /* gone */ }
        if (startedService) { startedService = false; try { voice.releaseService() } catch (_: RuntimeException) { /* gone */ } }
        try { onActive(false) } catch (_: RuntimeException) { /* gone */ }
        listener?.live(false)
        listener?.ended(reason, message)
    }

    // ----- the end conditions that come from outside -----

    /** The kill switch's `stop`, the Stop pill, the notification, the volume keys, Revoke all: every one of them ends here. */
    fun stop() { cancelPending(); live?.stop() }

    /** Touch-to-pause. */
    fun pause() { cancelPending(); live?.pause() }

    /** The person's End button. */
    override fun end() { cancelPending(); live?.userEnded() }

    /** A touch outside Updraft's windows: the model's voice stops now; the conversation goes on. */
    fun touch() { live?.touch() }

    /** The display state (the screen turned off, or the keyguard is up). */
    fun screenState(awake: Boolean, locked: Boolean) { live?.screenState(awake, locked) }

    /** The connection state: false ends the conversation. */
    fun networkChanged(available: Boolean) { live?.networkChanged(available) }

    /** The accessibility tree changed: the model is shown the new screen (debounced and de-duplicated by the controller). */
    fun onScreenChanged() { live?.onScreenChanged() }

    override fun settingsChanged(s: Settings) {
        val p = provider
        if (pending && s.realtime() == null) { cancelPending(); return }
        val l = live ?: return
        if (p == null || s.realtime() != p) l.providerChanged() else l.consentChanged(s.consented, p)
    }

    private fun cancelPending() {
        if (!pending) return
        pending = false
        if (startedService) { startedService = false; voice.releaseService() }
        listener?.live(false)
    }

    /** One look at the display and, every second look, at the screen. Public for tests; the ticker calls it. */
    fun tick() {
        val l = live ?: return
        val (awake, locked) = screenProbe()
        l.screenState(awake, locked)
        l.tick() // the two time limits
        if (++ticks % 2 == 0) l.onScreenChanged()
    }

    private fun startTicker() {
        tickJob?.cancel()
        if (hostTickMs <= 0) return
        tickJob = scope.launch { while (isActive) { delay(hostTickMs); tick() } }
    }
}

/**
 * Tells the host when the connection could not be made at all (no route, no TLS): that is how an app without the network-state permission (3.3) learns
 * the network is gone, and the conversation then ends as "network lost" rather than as a provider error.
 */
internal class NetworkAwareSession(private val inner: RealtimeSession, private val onUnreachable: () -> Unit) : RealtimeSession by inner {
    override val events: Flow<RealtimeEvent> = inner.events.onEach { if (it is RealtimeEvent.Closed && it.unreachable) onUnreachable() }
}
