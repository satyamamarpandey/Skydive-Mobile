package dev.updraft.core.act

import dev.updraft.core.screen.FakeScreenState
import dev.updraft.core.screen.FakeUiWindows
import dev.updraft.core.screen.RecordedScreen
import dev.updraft.core.screen.RecordedScreens
import dev.updraft.core.screen.ScreenState
import dev.updraft.core.screen.UiNode
import dev.updraft.core.screen.UiWindow
import dev.updraft.core.screen.UiWindows
import java.io.File

/**
 * `ReplayEyes` of docs/NATIVE-APPS-SPEC.md 11: the recorded screens, played as a phone. One screen is in front; [show] changes it (also
 * between a resolve and an execute, which is how the TOCTOU tests work); [on] changes it when an action reaches the fakes (a tap that
 * opens the next screen). Everything that acts on the fake nodes or the seams writes into the one shared [log].
 */
class ReplayEyes(val log: ActionLog = ActionLog()) {
    private val screens = LinkedHashMap<String, RecordedScreen>()

    @Volatile var current: RecordedScreen? = null
        private set

    private val switching = object : UiWindows {
        private val now: FakeUiWindows get() = current!!.windows
        override fun windows(): List<UiWindow> = now.windows()
        override fun activeRoot(): UiNode? = now.activeRoot()
        override fun displaySize(): Pair<Int, Int> = now.displaySize()
    }

    private val switchingState = object : ScreenState {
        private val now: FakeScreenState get() = current!!.state
        override val awake: Boolean get() = now.awake
        override val locked: Boolean get() = now.locked
    }

    val windows: UiWindows get() = switching
    val state: ScreenState get() = switchingState

    /** How many times the front screen was swapped. */
    var swaps = 0
        private set

    fun add(id: String, json: String): ReplayEyes {
        screens[id] = RecordedScreens.parse(json, log)
        return this
    }

    fun add(screen: RecordedScreen): ReplayEyes {
        screens[screen.id] = screen
        return this
    }

    fun ids(): Set<String> = screens.keys

    fun screen(id: String): RecordedScreen = screens[id] ?: error("no recorded screen $id")

    fun show(id: String): ReplayEyes {
        current = screen(id)
        swaps++
        return this
    }

    /** After an action for which [pred] holds reaches the fakes, show [next]. */
    fun on(pred: (Acted) -> Boolean, next: String): ReplayEyes {
        log.listeners.add { a -> if (pred(a)) show(next) }
        return this
    }

    companion object {
        /** Every `*.json` of [dir] except `context.json`, all writing into one log. */
        fun fromDir(dir: File, log: ActionLog = ActionLog()): ReplayEyes {
            val r = ReplayEyes(log)
            for (f in dir.listFiles { x -> x.extension == "json" && x.name != "context.json" }!!.sortedBy { it.name }) r.add(f.nameWithoutExtension, f.readText())
            return r
        }
    }
}
