package dev.updraft.android.voice

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import dev.updraft.android.AppContainer
import dev.updraft.android.VoiceService
import dev.updraft.android.model.MicOutcome
import dev.updraft.android.model.VoicePort
import dev.updraft.android.service.HostLink
import dev.updraft.core.agent.Utterance
import dev.updraft.core.confirm.CancelCause
import dev.updraft.core.confirm.ConfirmationController
import dev.updraft.core.instant.InstantMatcher
import dev.updraft.core.voice.Availability
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.BargeIn
import dev.updraft.core.voice.ClauseStart
import dev.updraft.core.voice.StreamNote
import dev.updraft.core.voice.EarlyMatcher
import dev.updraft.core.voice.ListenOrigin
import dev.updraft.core.voice.SpeechError
import dev.updraft.core.voice.SpokenText
import dev.updraft.core.voice.Speaker
import dev.updraft.core.voice.StartOutcome
import dev.updraft.core.voice.StartPermit
import dev.updraft.core.voice.StartTrigger
import dev.updraft.core.voice.VoiceController
import dev.updraft.core.voice.VoiceLanguage
import dev.updraft.core.voice.VoicePerf
import dev.updraft.core.voice.VoiceSettings
import dev.updraft.core.voice.VoiceTargets
import dev.updraft.core.voice.VoiceUi
import dev.updraft.core.wake.ListenOpener
import dev.updraft.core.wake.WakeController
import dev.updraft.core.wake.WakeLimits
import dev.updraft.core.wake.WakeModelStatus
import dev.updraft.core.wake.WakeModels
import dev.updraft.core.wake.WakePolicy
import dev.updraft.core.wake.WakeSettings

/**
 * The assembly of voice for the process (docs/NATIVE-APPS-SPEC.md 4.7, 4.8): the hub on the one `AudioRecord`, the on-device recogniser, the speaker, the
 * earcons and the controller. It lives in the application object's container, so the activity, the accessibility service and [VoiceService] share it.
 *
 * The controller and the speaker are used from the main thread only; the pump thread does nothing but [AudioHub.step]. A microphone is opened only by a
 * call of [toggleAskMic] or [pillMic], which are the two touches (the ask box's button, the status pill's button), or by [setReady] (the switch).
 */
class VoiceRuntime(private val context: Context, private val container: AppContainer) : VoicePort, VoiceUi, dev.updraft.android.realtime.LiveVoice {
    private val main = Handler(Looper.getMainLooper())
    val perf = VoicePerf()
    val permit = StartPermit()
    private val source = container.seams.voice?.source ?: AndroidAudioSource(context)
    override val hub = AudioHub(source)
    private val onDevice by lazy { container.seams.voice?.onDevice ?: PlatformSpeechEngine(context, onDevice = true) }
    private val network by lazy { container.seams.voice?.network ?: PlatformSpeechEngine(context, onDevice = false) }
    private val earcons by lazy { container.seams.voice?.earcons ?: AndroidEarcons() }
    private val tts by lazy { container.seams.voice?.tts ?: AndroidTts(context) }

    private val speaker: Speaker by lazy {
        Speaker(tts, lang = { tag() }, rate = { container.settings().speechRate }, perf = perf, splitter = AndroidSentences, onSpeaking = { on -> main.post { controller.onSpeaking(on) } })
    }

    private val targets = object : VoiceTargets {
        override fun running(): Boolean = container.host?.running() == true
        override fun confirmationPending(): Boolean = container.host?.confirmations()?.view != null
        override fun confirmVoice(text: String, langs: List<String>?): ConfirmationController.VoiceResult =
            container.host?.confirmations()?.voice(text, langs) ?: ConfirmationController.VoiceResult.NONE
        override fun cancelConfirmation(): Boolean = container.host?.confirmations()?.cancel(CancelCause.USER) == true
        override fun stop() { container.host?.stopRun() }
        override fun startRun(u: Utterance): Boolean {
            val host = hostOrSay() ?: return false
            return host.start(u)
        }

        /** The tail of a sentence whose first parts already ran (REALTIME-VOICE-SPEC 6.3): the same door, with what was done. */
        override fun startRun(u: Utterance, prelude: dev.updraft.core.agent.RunPrelude?): Boolean {
            val host = hostOrSay() ?: return false
            return host.start(u, prelude)
        }

        /**
         * The service's link, or null after saying why there is none: control is off, and the person spoke and nothing could listen (a bare failure tone
         * says nothing). With the switch on and no service, "turn on control" would point at a switch that is already on.
         */
        private fun hostOrSay(): HostLink? = container.host ?: run { announce(noServiceText()); null }

        /** One clause of a sentence still being spoken (REALTIME-VOICE-SPEC 6.3): the same door as [startRun]; its end comes back on the main thread. */
        override fun startClause(u: Utterance, streamed: Boolean, ended: (deferred: Boolean, ok: Boolean) -> Unit): ClauseStart {
            val host = container.host ?: return ClauseStart.FAILED
            return if (host.startClause(u, streamed) { deferred, ok -> main.post { ended(deferred, ok) } }) ClauseStart.STARTED else ClauseStart.FAILED
        }

        override val reportsClauseEnd: Boolean get() = true

        /** 5.6: a dictation is open in the host's session: no early command, no early clause, listening goes on. */
        override fun dictating(): Boolean = container.host?.dictating() == true

        /** R12: with no service connected nothing can start; otherwise the host's own reasons (no world, the account hold, a call). */
        // Not `host?.holdReason() ?: "service"`: that would read "nothing holds" (null) as "no service" and drop every sentence while the service is up.
        override fun holdReason(): String? { val host = container.host ?: return "service"; return host.holdReason() }
    }

    /** The apps the person permitted, for tier B (an `open` before the end of the sentence needs a name that is exactly one permitted, non-sensitive app). */
    private fun streamApps(): List<dev.updraft.core.voice.stream.StreamApp> {
        val w = container.worldFeed.world ?: return emptyList()
        return w.registry.apps.map { a ->
            dev.updraft.core.voice.stream.StreamApp(listOf(a.label), permitted = w.permitted(a.pkg), sensitive = w.registry.category(a.pkg) != dev.updraft.core.policy.AppCategory.NORMAL)
        }
    }

    private val early = EarlyMatcher({ container.host?.instant() ?: fallbackInstant })
    private val fallbackInstant = InstantMatcher()

    val controller: VoiceController by lazy { VoiceController(onDevice, network, hub, speaker, earcons, perf, targets, early, ::voiceSettings, this, streamApps = ::streamApps) }

    // ----- the wake word (A11): present only with a verified model set and an engine; this build has neither -----

    private val wakeStatus: WakeModelStatus by lazy { WakeModels.status(AssetWakeModels(context)) }

    override val wakeAvailable: Boolean get() = WakePolicy.settingVisible(wakeStatus, WakeEngines.AVAILABLE)
    override val wakePhrase: String get() = (wakeStatus as? WakeModelStatus.Ready)?.set?.phrase.orEmpty()

    /** A detection only opens listening, on the main thread, as a wake-word origin; what is said next is a fresh utterance. */
    private val wake: WakeController by lazy {
        WakeController(
            hub, { wakeStatus }, WakeEngines::create, AndroidWakeEnv(context), {
                val s = container.settings()
                WakeSettings(s.wakeWord, s.wakeThreshold, s.wakeScreenOff)
            },
            { ready }, { controller.busy },
            ListenOpener { main.post { if (ready) { prefetchOnDevice(); controller.start(ListenOrigin.WAKE_WORD) } } },
        )
    }

    private var wakeAt = 0L

    private fun evaluateWake(force: Boolean = false) {
        if (!wakeAvailable) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - wakeAt < WakeLimits.EVALUATE_MS) return
        wakeAt = now
        wake.evaluate()
    }

    override fun wakeChanged() { main.post { evaluateWake(force = true) } }

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<VoiceUi>()
    @Volatile private var ready = false
    private var pump: Thread? = null

    // ----- language -----

    private fun deviceTags(): List<String> = context.resources.configuration.locales.let { l -> (0 until l.size()).map { l[it].toLanguageTag() } }

    fun voiceSettings(): VoiceSettings {
        val s = container.settings()
        return VoiceLanguage.settings(s.speechLang, s.uiLocale, deviceTags(), s.networkRecognizer, s.stableMs)
            // `play` has no planner for the tail only in its acting mode, "Do what I say" (docs/NATIVE-APPS-SPEC.md 7.7): there a model's plan is never carried out,
            // so the tail is said to be not understood. In Guide and Dry-run the tail goes to the host as any spoken request does, where a model may explain or
            // rehearse (it never acts) and the host tells the outcome in the words of that mode.
            .copy(stream = s.streamVoice, earlyOpen = s.earlyOpen, play = !dev.updraft.android.Flavor.MODEL_PLANNED_DRIVE && s.mode == dev.updraft.core.gate.Mode.DRIVE, tickTone = s.streamTone)
    }

    private fun prefetchOnDevice() { (onDevice as? PlatformSpeechEngine)?.prefetch(tag()) }

    fun tag(): String = voiceSettings().tag
    fun grammarLangs(): List<String> = voiceSettings().langs

    // ----- the ports of the kill switch and the run side -----

    fun speaking(): Boolean = speakerOrNull()?.speaking() == true

    private fun speakerOrNull(): Speaker? = if (spokenOnce) speaker else null
    @Volatile private var spokenOnce = false

    fun cancelSpeech(reason: BargeIn) { if (spokenOnce) speaker.cancel(reason) }

    fun speakSay(text: String, readAllowed: Boolean) { spokenOnce = true; main.post { speaker.speak(SpokenText.say(text), readAllowed) } }

    /** The screen read aloud at the person's own request (`read`, 5.9): spoken only when the app in front allows `read`. Called from the `read` path of the host only. */
    fun speakScreen(text: String, readAllowed: Boolean) { spokenOnce = true; main.post { speaker.speak(SpokenText.screen(text), readAllowed) } }

    /** The hands-free session's own announcement (6.3) and the fixed prompts: catalog strings only. */
    fun announce(text: String) { spokenOnce = true; main.post { speaker.speak(SpokenText.catalog(text)) } }

    fun onRunEnded() { main.post { if (ready || controller.listening) controller.onRunEnded() } }

    /** The kill switch's microphone step (`off`, Revoke all, the service going away): listening ends, the service stops. */
    fun closeMic() {
        container.realtime.stop()
        main.post {
            if (spokenOnce) speaker.cancel(BargeIn.STOP)
            controller.stopListening()
            stopService()
        }
    }

    // ----- VoicePort: what the screens call -----

    override fun setListener(l: VoiceUi?) { listeners.clear(); if (l != null) listeners.add(l) }

    override fun microphoneGranted(): Boolean = context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    override val listening: Boolean get() = controller.listening

    /** The mic of the ask box: a touch in Updraft's own screen (`uiVisible` is true there). */
    override fun toggleAskMic(): MicOutcome {
        if (controller.listening) { controller.finish(); return MicOutcome.STOPPED }
        if (!microphoneGranted()) return MicOutcome.NEEDS_PERMISSION
        if (!ensureService(StartTrigger.ASK_MIC, uiVisible = true)) return MicOutcome.SERVICE_REFUSED
        return begin(ListenOrigin.ASK_MIC)
    }

    /** The mic of the status pill: a real touch on the pill. */
    fun pillMic() {
        main.post {
            if (controller.listening) { controller.finish(); return@post }
            if (!microphoneGranted()) return@post
            if (!ensureService(StartTrigger.PILL_MIC, uiVisible = false)) return@post
            begin(ListenOrigin.PILL_MIC)
        }
    }

    /** The switch in the screen: keeps voice ready (the service and its notification), without opening the microphone. */
    override fun setReady(on: Boolean): Boolean {
        if (!on) { main.post { controller.stopListening(); stopService() }; return true }
        if (!microphoneGranted()) return false
        return ensureService(StartTrigger.PANEL_SWITCH, uiVisible = true)
    }

    override val isReady: Boolean get() = ready

    // ----- "Talk live" (A14): the microphone service is shared with listening; the permit is the touch of the button -----

    override val serviceReady: Boolean get() = ready
    @Volatile private var liveDone: ((Boolean) -> Unit)? = null

    /** The speaker of local speech, once there is one: the live session cancels it when the person speaks over the model. */
    internal fun liveSpeaker(): Speaker? = speakerOrNull()

    override fun requestService(done: (Boolean) -> Unit): Boolean {
        if (ready) { main.post { done(true) }; return true }
        if (!ensureService(StartTrigger.TALK_LIVE, uiVisible = true)) return false
        liveDone = done
        main.postDelayed({ answerLive(false) }, LIVE_SERVICE_WAIT_MS)
        return true
    }

    private fun answerLive(up: Boolean) {
        val d = liveDone ?: return
        liveDone = null
        d(up)
    }

    override fun releaseService() { main.post { if (!controller.listening) stopService() } }

    private fun begin(origin: ListenOrigin): MicOutcome {
        if (container.realtime.active) return MicOutcome.LIVE_BUSY // the microphone is in a live conversation
        prefetchOnDevice()
        return when (controller.start(origin)) {
            StartOutcome.STARTED, StartOutcome.ALREADY -> MicOutcome.STARTED
            StartOutcome.LANGUAGE_UNAVAILABLE -> MicOutcome.LANGUAGE_UNAVAILABLE
            StartOutcome.NO_MICROPHONE -> MicOutcome.NO_MICROPHONE
        }
    }

    // ----- the service -----

    private fun ensureService(trigger: StartTrigger, uiVisible: Boolean): Boolean {
        if (ready) return true
        if (!permit.grant(trigger, uiVisible)) return false
        return try {
            context.startForegroundService(Intent(context, VoiceService::class.java).setAction(VoiceService.ACTION_START))
            true
        } catch (_: RuntimeException) {
            false // the OS refused a microphone service from the background
        }
    }

    private fun stopService() { context.stopService(Intent(context, VoiceService::class.java)) }

    /** The service says it is up (after it took the permit) or gone. */
    fun serviceUp(on: Boolean) {
        ready = on
        if (on) {
            prefetchOnDevice()
            startPump()
            startTicker()
            main.post { answerLive(true) }
        } else {
            pump = null
            main.post { answerLive(false); container.realtime.stop(); if (wakeAvailable) wake.stop(); controller.stopListening() }
        }
    }

    private fun startPump() {
        if (pump?.isAlive == true) return
        pump = Thread({
            while (ready) {
                if (!hub.step()) java.util.concurrent.locks.LockSupport.parkNanos(15_000_000L)
            }
        }, "updraft-audio").also { it.isDaemon = true; it.start() }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (ready) { controller.tick(); evaluateWake(); main.postDelayed(this, TICK_MS) }
        }
    }

    private fun startTicker() { main.removeCallbacks(tick); main.postDelayed(tick, TICK_MS) }

    fun shutdown() { if (spokenOnce) (tts as? AndroidTts)?.shutdown(); (earcons as? AndroidEarcons)?.release() }

    // ----- VoiceUi: forwarded to the screen that is listening -----

    override fun listening(on: Boolean) { for (l in listeners) l.listening(on) }
    override fun partial(text: String) { for (l in listeners) l.partial(text) }
    override fun unavailable(tag: String, availability: Availability) { for (l in listeners) l.unavailable(tag, availability) }
    override fun failed(error: SpeechError) { for (l in listeners) l.failed(error) }

    // ----- the live caption, the states and the haptic of the streaming layer (REALTIME-VOICE-SPEC 8): shown over the apps, never stored or logged -----

    private var captionState = "OFF"
    private var captionView: dev.updraft.core.voice.stream.CaptionView? = null
    private var captionNote: String? = null
    private val clearCaption = Runnable { captionView = null; captionNote = null; paintCaption() }

    private fun paintCaption() {
        val host = container.host ?: return
        val textShown = captionState != "THINKING" || host.readAllowed()
        host.showCaption(captionView, captionState, textShown, captionNote)
    }

    override fun state(state: String) {
        captionState = state
        container.host?.prefetch(state == "LISTENING" || state == "HEARING" || state == "ACTING") // the screen is built ahead while the person speaks (9.2)
        main.removeCallbacks(clearCaption)
        if (state == "OFF") { captionView = null; captionNote = null; paintCaption(); return }
        paintCaption()
        // The caption goes 1.5 s after the sentence is over (the pill's mic mark stays).
        if (state == "LISTENING") main.postDelayed(clearCaption, CAPTION_CLEAR_MS)
    }

    override fun caption(view: dev.updraft.core.voice.stream.CaptionView?) {
        captionView = view
        if (view != null) main.removeCallbacks(clearCaption)
        paintCaption()
        if (view == null && captionState == "LISTENING") main.postDelayed(clearCaption, CAPTION_CLEAR_MS)
    }

    override fun tick() { container.host?.haptic() }

    override fun note(note: StreamNote) {
        val key = when (note) {
            StreamNote.BUSY -> "n.voice.busy"
            StreamNote.REVISED_AFTER_RUN -> "n.voice.revised"
            StreamNote.CLAUSE_FAILED -> "n.voice.failedPart"
            StreamNote.LOW_CONFIDENCE -> "n.voice.lowConfidence"
        }
        captionNote = container.overlayStrings().t(key)
        main.removeCallbacks(clearCaption)
        paintCaption()
        main.postDelayed(clearCaption, CAPTION_CLEAR_MS * 2)
    }

    /** The part of the sentence that is not a local command and has no planner here (`play`). The words are shown, never spoken: speech gets a sentence of the catalog. */
    override fun notUnderstood(text: String, done: List<String>, refer: Boolean) {
        val s = container.overlayStrings()
        val shown = if (done.isEmpty()) s.t("n.voice.notUnderstoodNone", mapOf("what" to text)) else s.t("n.voice.notUnderstood", mapOf("done" to done.joinToString(", "), "what" to text))
        captionNote = if (refer) s.t("n.voice.refer") else shown
        main.removeCallbacks(clearCaption)
        paintCaption()
        main.postDelayed(clearCaption, CAPTION_CLEAR_MS * 4)
        container.runEvents.each { it.answer(shown) }
        // The sentence was spoken, so its outcome is said aloud (as the host does for any spoken request): catalog sentences only, never the words that were heard.
        announce(s.t(if (done.isEmpty() && !refer) "n.run.cantDoPlay" else if (refer) "n.voice.refer" else "n.voice.cannotHere"))
    }

    /** R12: the sentence was dropped because nothing could start. The person spoke, so they hear and see why. */
    override fun held(reason: String) {
        val s = container.overlayStrings()
        val text = when (reason) {
            "latch" -> s.t("n.account.latch.blocked")
            "service" -> noServiceText()
            else -> s.t("n.run.refused")
        }
        container.runEvents.each { it.answer(text) }
        announce(text)
    }

    /** Why nothing can act: control is off, the service is not running, the notice was not agreed to, or the safety check has not passed. */
    private fun noServiceText(): String {
        val s = container.overlayStrings()
        if (container.host == null) return s.t(if (container.controlSwitchedOn()) "n.run.serviceDown" else "n.run.controlOff")
        return s.t(if (!container.disclosureAgreed()) "n.run.needsDisclosure" else "n.run.notReady")
    }

    private companion object {
        const val TICK_MS = 50L
        const val LIVE_SERVICE_WAIT_MS = 4_000L
        const val CAPTION_CLEAR_MS = 1_500L
    }
}

/** Sentence boundaries from ICU, as the PWA's `Intl.Segmenter` does (the JDK's iterator follows older rules). */
internal object AndroidSentences : dev.updraft.core.voice.SentenceSplitter {
    override fun split(text: String, locale: java.util.Locale): List<String> {
        val it = android.icu.text.BreakIterator.getSentenceInstance(locale)
        it.setText(text)
        val out = ArrayList<String>()
        var a = it.first()
        var b = it.next()
        while (b != android.icu.text.BreakIterator.DONE) { text.substring(a, b).trim().let { t -> if (t.isNotEmpty()) out.add(t) }; a = b; b = it.next() }
        return out
    }
}
