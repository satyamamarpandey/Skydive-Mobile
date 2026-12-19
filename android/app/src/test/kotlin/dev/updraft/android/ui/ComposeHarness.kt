package dev.updraft.android.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.ComposeView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * Compose under Robolectric without a Compose test library (androidx.compose.ui:ui-test is not on the dependency list of spec 1.3).
 *
 * The composition gets a [Recomposer] of its own and a frame clock that this class ticks by hand, so that nothing depends on the
 * choreographer of the sandbox (a shared, process-wide object that earlier tests can leave unusable). State written by a test is
 * applied, the recomposer is given its frame, layout is run, and the semantic tree is read from the root view: the same tree
 * TalkBack reads.
 */
@OptIn(InternalComposeUiApi::class)
class ComposeHarness(content: @Composable () -> Unit) {
    private class ManualClock : MonotonicFrameClock {
        private var pending = ArrayList<(Long) -> Unit>()
        var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = suspendCancellableCoroutine { cont ->
            pending.add { t -> cont.resumeWith(runCatching { onFrame(t) }) }
        }
        fun tick(): Boolean {
            val run = pending
            if (run.isEmpty()) return false
            pending = ArrayList()
            now += 16_000_000L
            for (r in run) r(now)
            return true
        }
    }

    private val clock = ManualClock()
    private val scope = CoroutineScope(Dispatchers.Unconfined + clock)
    private val recomposer = Recomposer(scope.coroutineContext)
    val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
    val activity: ComponentActivity = controller.get()
    private val view = ComposeView(activity)

    init {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view.setParentCompositionContext(recomposer)
        view.setContent(content)
        activity.setContentView(view)
        controller.start().postCreate(null).resume().visible()
        idle()
    }

    fun idle() {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(IDLE_ROUNDS) {
            looper.idle()
            Snapshot.sendApplyNotifications()
            var frames = 0
            while (clock.tick() && frames++ < 20) Snapshot.sendApplyNotifications()
            find(activity.window.decorView)?.measureAndLayoutForTest()
        }
    }

    private fun find(v: View): RootForTest? {
        if (v is RootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Every node of the merged tree, as TalkBack sees it. */
    fun nodes(): List<SemanticsNode> {
        val root = find(activity.window.decorView) ?: error("no compose root")
        val out = ArrayList<SemanticsNode>()
        fun walk(n: SemanticsNode) { out.add(n); n.children.forEach { walk(it) } }
        walk(root.semanticsOwner.rootSemanticsNode)
        return out
    }

    fun find(label: String, interactive: Boolean = true): SemanticsNode? =
        nodes().firstOrNull { it.label() == label && (!interactive || it.isInteractive) }

    fun click(label: String) {
        val n = find(label) ?: error("no control labelled \"$label\" in ${nodes().mapNotNull { it.label() }}")
        val action = n.config[SemanticsActions.OnClick].action ?: error("no click action on $label")
        check(action.invoke()) { "the click on $label was not handled" }
        idle()
    }

    fun texts(): List<String> = nodes().map { it.text() }.filter { it.isNotEmpty() }

    companion object {
        /** A phone-sized screen, so that layout is realistic. */
        const val PHONE = "w360dp-h640dp"

        const val IDLE_ROUNDS = 4

        fun SemanticsNode.label(): String? =
            config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.takeIf { it.isNotBlank() }
                ?: config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.takeIf { it.isNotBlank() }

        val SemanticsNode.isInteractive: Boolean
            get() = config.contains(SemanticsActions.OnClick) || config.contains(SemanticsActions.SetText) || config.contains(SemanticsProperties.ToggleableState) ||
                config.contains(SemanticsProperties.Selected) && config.contains(SemanticsProperties.Role)

        fun SemanticsNode.text(): String = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: ""
    }
}
