package dev.updraft.android.realtime

import dev.updraft.android.model.LiveUi
import dev.updraft.android.model.RealtimePort
import dev.updraft.android.model.TalkOutcome
import dev.updraft.core.driver.Frame
import dev.updraft.core.realtime.ActOutcome
import dev.updraft.core.realtime.ActRunner
import dev.updraft.core.realtime.EndReason
import dev.updraft.core.realtime.RealtimeConfig
import dev.updraft.core.realtime.RealtimeConsent
import dev.updraft.core.realtime.RealtimeEvent
import dev.updraft.core.realtime.RealtimePlayer
import dev.updraft.core.realtime.RealtimeProviderId
import dev.updraft.core.realtime.RealtimeSession
import dev.updraft.core.settings.Settings
import dev.updraft.core.voice.AudioHub
import dev.updraft.core.voice.AudioSource
import dev.updraft.core.voice.FRAME_SAMPLES
import dev.updraft.core.voice.MicSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

class FakeMic(var canOpen: Boolean = true) : AudioSource {
    private val q = ArrayDeque<Short>()
    var closes = 0
    fun feed(frames: Int) { repeat(frames * FRAME_SAMPLES) { q.addLast(1) } }
    override fun open(source: MicSource): Boolean = canOpen
    override fun read(buf: ShortArray): Int {
        if (q.isEmpty()) return -1
        val n = minOf(buf.size, q.size)
        for (i in 0 until n) buf[i] = q.removeFirst()
        return n
    }
    override fun close() { closes++ }
}

class FakeLiveVoice(var granted: Boolean = true, var ready: Boolean = true, var accept: Boolean = true) : LiveVoice {
    val mic = FakeMic()
    override val hub = AudioHub(mic)
    override fun microphoneGranted() = granted
    override val serviceReady: Boolean get() = ready
    var requests = 0
    var releases = 0
    var answer: ((Boolean) -> Unit)? = null
    override fun requestService(done: (Boolean) -> Unit): Boolean { requests++; if (!accept) return false; answer = done; return true }
    override fun releaseService() { releases++ }
    fun serviceUp(up: Boolean) { ready = up; answer?.invoke(up); answer = null }
}

class FakeLiveSession : RealtimeSession {
    private val ch = Channel<RealtimeEvent>(Channel.UNLIMITED)
    override val events: Flow<RealtimeEvent> = ch.receiveAsFlow()
    var connects = 0
    var closes = 0
    val audio = ArrayList<Int>()
    val contexts = ArrayList<String>()
    val results = ArrayList<Triple<String, String, String>>()
    var cancels = 0
    override fun connect() { connects++ }
    override fun sendAudio(frame: ShortArray) { audio.add(frame.size) }
    override fun sendContext(text: String) { contexts.add(text) }
    override fun sendFrame(frame: Frame): Boolean = true
    override fun sendToolResult(callId: String, name: String, output: String) { results.add(Triple(callId, name, output)) }
    override fun cancelResponse() { cancels++ }
    override fun close() { closes++ }
    fun emit(e: RealtimeEvent) { ch.trySend(e) }
}

class FakeLivePlayer : RealtimePlayer {
    val played = ArrayList<ByteArray>()
    var flushes = 0
    var isPlaying = false
    var closed = 0
    private var cb: (() -> Unit)? = null
    override fun play(pcm: ByteArray) { played.add(pcm); isPlaying = true }
    override fun flush() { flushes++; isPlaying = false }
    override fun playing() = isPlaying
    override fun onDrained(cb: (() -> Unit)?) { this.cb = cb }
}

class FakeActRunner : ActRunner {
    val lines = ArrayList<String>()
    val said = ArrayList<String>()
    override suspend fun run(said: String, lines: String, confirmsBefore: Int): ActOutcome { this.said.add(said); this.lines.add(lines); return ActOutcome("done", confirmsBefore, false) }
}

class FakeLiveUi : LiveUi {
    val states = ArrayList<Boolean>()
    val ends = ArrayList<Pair<EndReason, String>>()
    val failures = ArrayList<TalkOutcome>()
    override fun live(on: Boolean) { states.add(on) }
    override fun ended(reason: EndReason, message: String) { ends.add(reason to message) }
    override fun failed(outcome: TalkOutcome) { failures.add(outcome) }
}

/** The settings of a person who chose [provider] and agreed to its realtime consent. */
fun liveSettings(provider: RealtimeProviderId? = RealtimeProviderId.OPENAI, consent: Boolean = true, screenToModel: Boolean = true): Settings =
    Settings(
        realtimeProvider = provider?.id ?: "",
        consented = if (provider != null && consent) mapOf(RealtimeConsent.key(provider) to RealtimeConsent.hostOf(provider)) else emptyMap(),
        screenToModel = screenToModel,
    )

/** A [RealtimePort] for the controller tests: records what the screens asked. */
class FakeRealtimePort(var outcome: TalkOutcome = TalkOutcome.STARTED, override val canAct: Boolean = true) : RealtimePort {
    var ui: LiveUi? = null
    var talks = 0
    var ends = 0
    val changes = ArrayList<Settings>()
    var keys: ((RealtimeProviderId) -> String)? = null
    override var active = false
    override fun setListener(l: LiveUi?) { ui = l }
    override fun talk(): TalkOutcome { talks++; return outcome }
    override fun end() { ends++ }
    override fun settingsChanged(s: Settings) { changes.add(s) }
    override fun setKeySource(source: ((RealtimeProviderId) -> String)?) { keys = source }
}
