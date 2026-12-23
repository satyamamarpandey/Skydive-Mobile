package dev.updraft.android.journey

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.updraft.android.AppContainer
import dev.updraft.android.FakeAppScanner
import dev.updraft.android.FakeCredential
import dev.updraft.android.FakeStatus
import dev.updraft.android.OsSeams
import dev.updraft.android.RecordingActions
import dev.updraft.android.ServiceSeams
import dev.updraft.android.UpdraftAccessibilityService
import dev.updraft.android.UpdraftApplication
import dev.updraft.android.VoiceSeams
import dev.updraft.android.model.AppController
import dev.updraft.core.act.Acted
import dev.updraft.core.act.Actuators
import dev.updraft.core.act.FrameMask
import dev.updraft.core.act.RecordingActuators
import dev.updraft.core.act.ReplayEyes
import dev.updraft.core.act.ScreenshotSource
import dev.updraft.core.agent.Utterance
import dev.updraft.core.kill.GestureClock
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenState
import dev.updraft.core.screen.UiWindows
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.Earcon
import dev.updraft.core.voice.EarconPlayer
import dev.updraft.core.voice.EngineId
import dev.updraft.core.voice.FrameSink
import dev.updraft.core.voice.SpeechEngine
import dev.updraft.core.voice.SpeechError
import dev.updraft.core.voice.SpeechListener
import dev.updraft.core.voice.TtsEngine
import dev.updraft.core.voice.TtsListener
import dev.updraft.core.voice.VoiceInfo
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** The recogniser of the phone: a test says what the person said; nothing else about it is real. */
class FakeSpeech : SpeechEngine {
    override val id = EngineId.PLATFORM_ON_DEVICE
    override val usesNetwork = false
    @Volatile var listener: SpeechListener? = null
    var starts = 0
    override fun frameSink(): FrameSink? = null
    /** What the phone says about on-device recognition. A phone before Android 13 has none: [Availability.UNSUPPORTED]. */
    @Volatile var available: Availability = Availability.AVAILABLE
    override fun availability(tag: String) = available
    override fun start(tag: String, listener: SpeechListener) { starts++; this.listener = listener; listener.onReady() }
    override fun finish() = Unit
    override fun cancel() = Unit

    /** The person says [text] into the microphone that is open. */
    fun hear(text: String) { checkNotNull(listener) { "the microphone is not open" }.onFinal(text) }
    fun fail(e: SpeechError) { checkNotNull(listener).onError(e) }
}

/** The speech output of the phone: what Updraft says, chunk by chunk. */
class FakeSpeechOut : TtsEngine {
    val said = CopyOnWriteArrayList<String>()
    private var l: TtsListener? = null
    private val tokens = ArrayList<Long>()
    override fun voices(): List<VoiceInfo> = listOf(VoiceInfo("en-us-x-local", "en-US", true))
    override fun speak(chunk: String, voice: VoiceInfo?, lang: String, rate: Double, token: Long) { said.add(chunk); synchronized(tokens) { tokens.add(token) } }
    override fun stop() = Unit
    override fun setListener(listener: TtsListener) { l = listener }
    /** The phone finished speaking everything queued. */
    val hasPending: Boolean get() = synchronized(tokens) { tokens.isNotEmpty() }
    fun finish() { val t = synchronized(tokens) { tokens.toList().also { tokens.clear() } }; for (x in t) { l?.onStart(x); l?.onDone(x, true) } }
    fun heard(): String = said.joinToString(" ")
}

class FakeEarcons : EarconPlayer {
    val played = CopyOnWriteArrayList<Earcon>()
    override fun play(e: Earcon) { played.add(e) }
}

/** The node tree and the actuators of the service: recorded screens in, a log of what reached the OS out. */
class FakeServiceSeams(val eyes: ReplayEyes, val rec: RecordingActuators) : ServiceSeams {
    override fun windows(service: android.accessibilityservice.AccessibilityService, secureProbe: (Int) -> Boolean): UiWindows = eyes.windows
    override fun screenState(service: android.accessibilityservice.AccessibilityService): ScreenState = eyes.state
    override fun actuators(service: android.accessibilityservice.AccessibilityService, gestures: GestureClock): Actuators = rec.actuators
    override fun screenshots(service: android.accessibilityservice.AccessibilityService, hideInk: (Boolean) -> Unit, mask: (Int) -> FrameMask?): ScreenshotSource = ScreenshotSource.None
}

/**
 * A phone for the first-use journeys (docs/NATIVE-APPS-SPEC.md 7.7). The application, the container, the controller of the screens, the accessibility
 * service and its host, the voice code, the session, the gates, the Actor and the hands are the real ones. Only what the operating system provides is
 * replaced: the package list, the accessibility settings and the credential, the node tree and the actuators, the recogniser and the speech output.
 */
class JourneyRig(startScreen: String = "launcher-home", storedSettings: String? = null) {
    val app: UpdraftApplication = ApplicationProvider.getApplicationContext<Application>() as UpdraftApplication
    val container: AppContainer get() = app.container

    private val dir = File(System.getProperty("updraft.repoRoot") ?: "..", "android/screens")
    val world = RecordedScreens.world(File(dir, "context.json").readText())
    val eyes = ReplayEyes.fromDir(dir).also { it.show(startScreen) }
    val rec = RecordingActuators(eyes.log, editor = { eyes.windows.activeRoot()?.pkg?.let { dev.updraft.core.act.EditorTarget(it, 1) } })
    val status = FakeStatus()
    val actions = RecordingActions()
    val credential = FakeCredential()
    val speech = FakeSpeech()
    val speechOut = FakeSpeechOut()
    val earcons = FakeEarcons()
    val performed: List<Acted> get() = eyes.log.all

    init {
        container.seams = OsSeams(
            scanner = FakeAppScanner(world.registry.apps), launchers = { world.launchers }, system = status, credential = credential,
            service = FakeServiceSeams(eyes, rec), voice = VoiceSeams(onDevice = speech, tts = speechOut, earcons = earcons),
        )
        container.actions = actions
        // Opening an app on the launcher shows its screen, as the phone would.
        eyes.on({ it is Acted.Launch && it.pkg == "com.example.chat" }, "messenger-chat")
        eyes.on({ it is Acted.Launch && it.pkg == "com.example.mail" }, "mail-inbox")
    }

    init { opened.add(this) }

    init { if (storedSettings != null) File(app.filesDir, "settings.json").writeText(storedSettings) }

    val controller: AppController = AppController(container.env(), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

    private var service: org.robolectric.android.controller.ServiceController<UpdraftAccessibilityService>? = null

    /** The person switches the accessibility service on in the system settings, and the system connects it. */
    fun connectService() {
        status.accessibility = true
        val c = Robolectric.buildService(UpdraftAccessibilityService::class.java).create()
        service = c
        c.get().onServiceConnected()
        controller.onResume()
    }

    /** The person allows the microphone in the system's question. */
    fun grantMicrophone() { shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO); status.mic = true }

    fun disconnectService() { service?.destroy(); service = null; status.accessibility = false; controller.onResume() }

    fun awaitWorld() { await("the service has its world") { container.worldFeed.world != null } }

    fun idle() { shadowOf(Looper.getMainLooper()).idle() }

    /** Lets the main looper and the service's own threads run until [until] holds (and no run is on). */
    fun await(what: String = "the run ends", ms: Long = 20_000, idle: Boolean = true, until: () -> Boolean = { true }) {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            idle()
            if (until() && (!idle || container.host?.running() != true)) { idle(); return }
            Thread.sleep(5)
        }
        throw AssertionError("timed out waiting for: $what (answer=\"${controller.answer}\", blocked=${controller.blocked?.message}, running=${container.host?.running()}, log=${log()}, listening=${container.voice.listening}, said=${speechOut.said})")
    }

    /** The person types into the ask box and taps Send. True when a run started. */
    fun type(text: String): Boolean {
        controller.editAsk(text)
        val started = controller.submitAsk(Utterance.typed(controller.askText.trim()))
        await("typed \"$text\" is handled")
        return started
    }

    /** Types and sends without waiting for the run to end (a confirmation is going to be up). True when a run started. */
    fun typeAndGo(text: String): Boolean {
        controller.editAsk(text)
        return controller.submitAsk(Utterance.typed(controller.askText.trim()))
    }

    /** The confirmation pill that is up, once it is. */
    fun pill(): dev.updraft.core.confirm.ConfirmView {
        await("a confirmation is asked", idle = false) { container.host?.confirmations()?.view != null }
        return container.host!!.confirmations()!!.view!!
    }

    private fun touch(a: dev.updraft.core.confirm.TouchAction, t: Long) = dev.updraft.core.confirm.TouchSample(a, t)

    /** A real finger on Allow, after the arm delay. */
    fun tapAllow(): Boolean {
        Thread.sleep(dev.updraft.core.confirm.ConfirmationController.ARM_DELAY_MS + 150)
        val c = container.host!!.confirmations()!!
        c.allowTouch(touch(dev.updraft.core.confirm.TouchAction.DOWN, 1_000))
        return c.allowTouch(touch(dev.updraft.core.confirm.TouchAction.UP, 1_200))
    }

    /** A real finger on Cancel. */
    fun tapCancel(): Boolean {
        val c = container.host!!.confirmations()!!
        c.cancelTouch(touch(dev.updraft.core.confirm.TouchAction.DOWN, 1_000))
        return c.cancelTouch(touch(dev.updraft.core.confirm.TouchAction.UP, 1_200))
    }

    /** The person taps the microphone and says [text]; the microphone closes after the one utterance. */
    fun say(text: String) {
        // What Updraft said before has been played out, and its tail is over: the recogniser would otherwise take it for its own voice.
        idle()
        if (speechOut.hasPending) { speechOut.finish(); Thread.sleep(400) }
        await("the microphone is closed") { !container.voice.listening }
        controller.toggleMic()
        idle()
        speech.hear(text)
        await("spoken \"$text\" is handled")
    }

    /** What Updraft said aloud so far, after the main looper has run. */
    fun spoken(): String { idle(); return speechOut.heard() }

    /** What reached the OS, in words: "CLICK on Send", "Global(BACK)", "Launch(pkg)". */
    fun log(): List<String> = performed.map {
        if (it is Acted.OnNode) "${it.action} on ${it.node.desc ?: it.node.text ?: it.node.viewId ?: it.node.className}" else it.toString()
    }

    /** The number the person says for the control that is row [rowId] of the table (see the golden tables of android/screens), once the numbers are on. */
    fun badge(rowId: Int): Int =
        checkNotNull((container.host as dev.updraft.android.service.ServiceHost).labels.session) { "the numbers are not on" }.badges.first { it.rowId == rowId }.n

    fun t(key: String, vararg p: Pair<String, Any?>) = controller.t(key, *p)

    /** A model that always answers with [reply], and counts how often it was asked. */
    class CountingModel(private val reply: String) {
        @Volatile var asked = 0
        val stream = dev.updraft.core.provider.ModelStream { _ -> asked++; kotlinx.coroutines.flow.flowOf(reply) }
    }

    /** The person has set up a provider: [model] is what the service gets when it needs one. */
    fun provider(model: CountingModel) { container.modelSource = { model.stream } }

    /** The app is closed and opened again: a new controller over the same files. */
    fun reopen(): AppController = AppController(container.env(), CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))

    /** The test is over: the service goes away as it would, so that nothing of it is left for the next test of the process. */
    fun close() { service?.destroy(); service = null }

    companion object {
        private val opened = java.util.concurrent.CopyOnWriteArrayList<JourneyRig>()

        /** Closes every rig a test opened. */
        fun closeAll() { for (r in opened) try { r.close() } catch (_: RuntimeException) { /* already gone */ }; opened.clear() }
    }

    fun forget() { speechOut.said.clear(); eyes.log.clear() }
}
