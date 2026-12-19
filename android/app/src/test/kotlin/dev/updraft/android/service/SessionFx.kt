package dev.updraft.android.service

import dev.updraft.core.act.Acted
import dev.updraft.core.act.DeviceSurface
import dev.updraft.core.act.RecordingActuators
import dev.updraft.core.act.ReplayEyes
import dev.updraft.core.agent.RunConfig
import dev.updraft.core.agent.Settle
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import dev.updraft.core.screen.AppProfiles
import dev.updraft.core.screen.NodeLabeller
import dev.updraft.core.screen.ReaderBudget
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenReader
import dev.updraft.core.settings.AskLevel
import java.io.File
import kotlinx.coroutines.flow.flowOf

/** A phone made of the recorded screens of `android/screens/`, for the session tests of both flavors. */
class SessionRig(start: String = "messenger-chat", modelMayAct: Boolean = false) {
    private val dir = File(System.getProperty("updraft.repoRoot") ?: "..", "android/screens")
    val world: DeviceWorld = RecordedScreens.world(File(dir, "context.json").readText())
    val eyes = ReplayEyes.fromDir(dir).also { it.show(start) }
    val rec = RecordingActuators(eyes.log, editor = { eyes.windows.activeRoot()?.pkg?.let { dev.updraft.core.act.EditorTarget(it, 1) } })
    val reader = ScreenReader(eyes.windows, { world }, eyes.state, NodeLabeller(profiles = AppProfiles.load()), ReaderBudget(cacheMillis = 0))
    val surface = DeviceSurface(reader, eyes.windows, { world }, eyes.state, rec.actuators, { AskLevel.WHEN_IT_MATTERS }, modelMayAct)
    val performed: List<Acted> get() = eyes.log.all

    fun model(reply: String) = ModelStream { _: ModelRequest -> flowOf(reply) }

    fun standard(reply: String) = DeviceSessions.standard(surface, object : dev.updraft.core.agent.AgentUi {}, { RunConfig() }, model(reply), { world.permissions }, null, Settle.none)
}
