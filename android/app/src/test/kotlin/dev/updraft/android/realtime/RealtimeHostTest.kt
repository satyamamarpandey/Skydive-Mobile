package dev.updraft.android.realtime

import dev.updraft.android.model.TalkOutcome
import dev.updraft.core.provider.ProviderException
import dev.updraft.core.realtime.EndReason
import dev.updraft.core.realtime.RealtimeConsent
import dev.updraft.core.realtime.RealtimeEvent
import dev.updraft.core.realtime.RealtimeLimits
import dev.updraft.core.realtime.RealtimeProviderId
import dev.updraft.core.settings.Settings
import dev.updraft.core.voice.SinkKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A14 app wiring: the host that owns the controller, the session, the settings, the key and the consent. Every test is over fakes of the microphone service,
 * the socket, the speaker and the screen state; nothing here needs a phone.
 */
class RealtimeHostTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After fun stop() = scope.cancel()

    private inner class H(
        var settings: Settings = liveSettings(),
        flavorAct: Boolean = true,
        var key: String = "sk-test-0123456789",
        act: LiveAct? = LiveAct(FakeActRunner(), { "Screen: app\n#1 button \"A\"" }, { null }),
        limits: RealtimeLimits = RealtimeLimits(),
        ready: Boolean = true,
    ) {
        val voice = FakeLiveVoice(ready = ready)
        val session = FakeLiveSession()
        val player = FakeLivePlayer()
        val ui = FakeLiveUi()
        val runner = act?.runner as? FakeActRunner
        var now = 1_000L
        var probe = true to false
        var stops = 0
        val made = ArrayList<Triple<String, Boolean, String>>() // key, withAct, instructions
        var refuse: ProviderException? = null
        val actives = ArrayList<Boolean>()
        val host = RealtimeHost(
            voice = voice, settings = { settings }, actAllowedByFlavor = flavorAct, act = { act }, scope = scope,
            openPlayer = { player }, closePlayer = { player.closed++ },
            newSession = { cfg, _, instructions, withAct ->
                refuse?.let { throw it }
                made.add(Triple(cfg.key, withAct, instructions))
                session
            },
            screenProbe = { probe }, stopRun = { stops++ }, clock = { now }, limits = limits, controllerTickMs = 0, hostTickMs = 0,
            onActive = { actives.add(it) },
        ).also { it.setKeySource { key }; it.setListener(ui) }
    }

    private fun started(h: H = H()): H {
        assertEquals(TalkOutcome.STARTED, h.host.talk())
        return h
    }

    private fun endedWith(h: H, reason: EndReason) {
        assertEquals(listOf(reason), h.ui.ends.map { it.first })
        assertFalse(h.host.active)
        assertEquals("the socket closed", 1, h.session.closes)
        assertTrue("the microphone was let go", h.voice.mic.closes >= 1)
        assertEquals("the speaker's player was closed", 1, h.player.closed)
        assertEquals(false, h.ui.states.last())
    }

    // ---------- no start without a touch and everything it needs ----------

    @Test fun nothingStartsWithoutAChosenProvider() {
        val h = H(settings = liveSettings(provider = null))
        assertEquals(TalkOutcome.NO_PROVIDER, h.host.talk())
        assertTrue(h.made.isEmpty())
        assertEquals(0, h.voice.requests)
    }

    @Test fun nothingStartsWithoutTheRealtimeConsentForThatHost() {
        val h = H(settings = liveSettings(consent = false))
        assertEquals(TalkOutcome.NEEDS_CONSENT, h.host.talk())
        assertTrue("no socket was made", h.made.isEmpty())
        assertEquals(0, h.voice.mic.closes)
    }

    @Test fun theTextProvidersConsentIsNotConsentToStreamTheMicrophone() {
        val text = Settings(realtimeProvider = "openai", consented = mapOf("openai" to "api.openai.com"))
        assertEquals(TalkOutcome.NEEDS_CONSENT, H(settings = text).host.talk())
        val wrongHost = Settings(realtimeProvider = "openai", consented = mapOf("realtime:openai" to "example.com"))
        assertEquals(TalkOutcome.NEEDS_CONSENT, H(settings = wrongHost).host.talk())
    }

    @Test fun nothingStartsWithoutAKeyOrTheMicrophonePermission() {
        assertEquals(TalkOutcome.NEEDS_KEY, H(key = "").host.talk())
        val h = H().also { it.voice.granted = false }
        assertEquals(TalkOutcome.NEEDS_PERMISSION, h.host.talk())
        assertTrue(h.made.isEmpty())
    }

    @Test fun aTouchWithEverythingInPlaceStartsOneConversationWithTheKeyOnlyInTheSession() {
        val h = started()
        assertEquals(1, h.made.size)
        assertEquals("sk-test-0123456789", h.made[0].first)
        assertEquals(1, h.session.connects)
        assertEquals(listOf(SinkKind.REALTIME), h.voice.hub.sinkKinds)
        assertEquals(TalkOutcome.ALREADY_RUNNING, h.host.talk())
        assertEquals(1, h.session.connects)
    }

    @Test fun theServiceIsAskedForAndTheSessionWaitsForItsAnswer() {
        val h = H(ready = false)
        assertEquals(TalkOutcome.STARTING, h.host.talk())
        assertEquals(1, h.voice.requests)
        assertTrue("nothing connects before the service is up", h.made.isEmpty())
        assertTrue(h.host.active)
        h.voice.serviceUp(true)
        assertEquals(1, h.session.connects)
        h.host.end()
        assertEquals("a service that this conversation started is turned off again", 1, h.voice.releases)
    }

    @Test fun aServiceThatIsRefusedStartsNothing() {
        val a = H(ready = false).also { it.voice.accept = false }
        assertEquals(TalkOutcome.SERVICE_REFUSED, a.host.talk())
        assertFalse(a.host.active)
        val b = H(ready = false)
        b.host.talk()
        b.voice.serviceUp(false)
        assertTrue(b.made.isEmpty())
        assertEquals(listOf(TalkOutcome.SERVICE_REFUSED), b.ui.failures)
        assertFalse(b.host.active)
    }

    @Test fun consentWithdrawnWhileTheServiceStartsIsCheckedAgain() {
        val h = H(ready = false)
        h.host.talk()
        h.settings = liveSettings(consent = false)
        h.voice.serviceUp(true)
        assertTrue(h.made.isEmpty())
        assertEquals(listOf(TalkOutcome.NEEDS_CONSENT), h.ui.failures)
    }

    @Test fun anotherListenerOnTheMicrophoneMeansBusy() {
        val h = H()
        h.voice.hub.attach(object : dev.updraft.core.voice.FrameSink { override val kind = SinkKind.RECOGNISER; override fun onFrame(frame: ShortArray, atMs: Long) = Unit })
        assertEquals(TalkOutcome.VOICE_BUSY, h.host.talk())
        assertEquals(0, h.session.connects)
    }

    @Test fun aSessionTheProviderRulesRefuseNeverLeaksTheKey() {
        val h = H(key = "sk-secret-abcdef123456")
        h.refuse = ProviderException("bad key sk-secret-abcdef123456")
        assertEquals(TalkOutcome.FAILED, h.host.talk())
        assertTrue(h.ui.ends.all { !it.second.contains("sk-secret-abcdef123456") })
    }

    // ---------- every end condition is wired ----------

    /** Security review A9 to A15: the service is told for how long a conversation lasts, so it is Running (volume keys, Stop notification) all that time. */
    @Test fun theServiceIsToldWhenAConversationIsOnAndWhenItIsOver() {
        val h = H()
        assertTrue(h.actives.isEmpty())
        started(h)
        assertEquals(listOf(true), h.actives)
        h.host.stop()
        assertEquals(listOf(true, false), h.actives)
        val refused = H(ready = false)
        refused.host.talk(); refused.voice.serviceUp(false)
        assertTrue("a conversation that never began is never on", refused.actives.none { it })
    }

    @Test fun stopFromTheKillSwitchEndsIt() {
        val h = started(); h.host.stop(); endedWith(h, EndReason.KILL_SWITCH)
        assertTrue("the kill switch's own stop ran too", h.stops >= 1)
    }

    @Test fun pauseEndsIt() { val h = started(); h.host.pause(); endedWith(h, EndReason.PAUSE) }

    @Test fun theDisplayTurningOffOrLockingEndsIt() {
        val off = started(); off.host.screenState(awake = false, locked = false); endedWith(off, EndReason.SCREEN_OFF)
        val locked = started(); locked.host.screenState(awake = true, locked = true); endedWith(locked, EndReason.SCREEN_OFF)
    }

    @Test fun theHostsOwnTickWatchesTheDisplayEvenWithNoService() {
        val h = started()
        h.host.tick()
        assertTrue(h.host.active)
        h.probe = true to true
        h.host.tick()
        endedWith(h, EndReason.SCREEN_OFF)
    }

    @Test fun aLostNetworkEndsIt() { val h = started(); h.host.networkChanged(false); endedWith(h, EndReason.NETWORK_LOST) }

    @Test fun aNetworkThatIsStillThereDoesNotEndIt() { val h = started(); h.host.networkChanged(true); assertTrue(h.host.active) }

    @Test fun aConnectionThatCouldNotBeMadeIsHowAPhoneWithNoNetworkStatePermissionSeesTheNetworkGo() {
        val h = started()
        h.session.emit(RealtimeEvent.Closed("Could not reach api.openai.com.", failed = true, unreachable = true))
        endedWith(h, EndReason.NETWORK_LOST)
    }

    @Test fun aProviderErrorEndsItAsAProviderError() {
        val h = started()
        h.session.emit(RealtimeEvent.Closed("api.openai.com refused the connection (429).", failed = true))
        endedWith(h, EndReason.PROVIDER_ERROR)
    }

    @Test fun changingTheProviderEndsIt() {
        val h = started()
        h.settings = liveSettings(provider = RealtimeProviderId.GEMINI)
        h.host.settingsChanged(h.settings)
        endedWith(h, EndReason.PROVIDER_CHANGED)
    }

    @Test fun clearingTheProviderEndsIt() {
        val h = started()
        h.settings = liveSettings(provider = null)
        h.host.settingsChanged(h.settings)
        endedWith(h, EndReason.PROVIDER_CHANGED)
    }

    @Test fun withdrawingConsentEndsIt() {
        val h = started()
        h.settings = liveSettings(consent = false)
        h.host.settingsChanged(h.settings)
        endedWith(h, EndReason.CONSENT_REVOKED)
    }

    @Test fun aSettingsChangeThatDoesNotTouchTheProviderOrConsentLeavesItOn() {
        val h = started()
        h.settings = h.settings.copy(speakReplies = true)
        h.host.settingsChanged(h.settings)
        assertTrue(h.host.active)
    }

    @Test fun thePersonsOwnEndEndsIt() { val h = started(); h.host.end(); endedWith(h, EndReason.USER_ENDED) }

    @Test fun theThirtyMinuteLimitEndsIt() {
        val h = started(H(limits = RealtimeLimits(maxSessionMs = 5_000, idleMs = 600_000)))
        h.now += 4_000; h.host.tick(); assertTrue(h.host.active)
        h.now += 1_000; h.host.tick()
        endedWith(h, EndReason.MAX_LENGTH)
    }

    @Test fun tenMinutesWithoutSpeechEndsItAndSpeechKeepsItAlive() {
        val h = started(H(limits = RealtimeLimits(maxSessionMs = 3_600_000, idleMs = 10_000)))
        h.now += 9_000; h.session.emit(RealtimeEvent.UserSaid("hello")); h.now += 9_000; h.host.tick()
        assertTrue(h.host.active)
        h.now += 2_000; h.host.tick()
        endedWith(h, EndReason.IDLE)
    }

    @Test fun sayingStopEndsIt() {
        val h = started()
        h.session.emit(RealtimeEvent.UserSaid("stop"))
        endedWith(h, EndReason.STOP_WORD)
    }

    @Test fun endingTwiceIsOneEnd() {
        val h = started()
        h.host.stop(); h.host.stop(); h.host.end(); h.host.pause()
        assertEquals(1, h.ui.ends.size)
        assertEquals(1, h.session.closes)
    }

    @Test fun aTouchSilencesTheModelButKeepsTheConversation() {
        val h = started()
        h.session.emit(RealtimeEvent.AudioOut(ByteArray(48)))
        h.host.touch()
        assertTrue(h.player.flushes >= 1)
        assertTrue(h.host.active)
    }

    // ---------- flavors ----------

    @Test fun theFullFlavorDeclaresActAndRunsItsLinesThroughTheRunner() {
        val h = started()
        assertEquals(true, h.made[0].second)
        h.session.emit(RealtimeEvent.UserSaid("open settings"))
        h.session.emit(RealtimeEvent.ToolCall("c1", "act", "open \"Settings\""))
        assertEquals(listOf("open \"Settings\""), h.runner!!.lines)
        assertEquals(1, h.session.results.size)
    }

    @Test fun thePlayFlavorDeclaresNoActAndARefusedCallNeverReachesTheRunner() {
        val h = started(H(flavorAct = false))
        assertEquals(false, h.made[0].second)
        assertTrue(h.made[0].third.contains("cannot operate the phone"))
        h.session.emit(RealtimeEvent.ToolCall("c1", "act", "tap #1"))
        assertTrue(h.runner!!.lines.isEmpty())
        assertTrue(h.session.results.single().third.startsWith("refused"))
    }

    @Test fun thePlayFlavorStillShowsTheScreenSoItCanExplain() {
        val h = started(H(flavorAct = false))
        h.session.emit(RealtimeEvent.Ready)
        assertEquals(1, h.session.contexts.size)
    }

    @Test fun withNoConnectedServiceTheFullFlavorConversesOnly() {
        val h = started(H(act = null))
        assertEquals(false, h.made[0].second)
        assertTrue(h.session.contexts.isEmpty())
    }

    @Test fun theScreenGoesToTheModelOnlyWhenThePersonAllowsIt() {
        val h = started(H(settings = liveSettings(screenToModel = false)))
        h.session.emit(RealtimeEvent.Ready)
        assertTrue(h.session.contexts.isEmpty())
    }

    @Test fun theConversationEndsWithNothingKept() {
        val h = started()
        h.session.emit(RealtimeEvent.UserSaid("hello"))
        h.host.end()
        assertNotNull(h.host.lastEnd)
        assertNull(h.voice.hub.sinkKinds.firstOrNull())
    }
}

