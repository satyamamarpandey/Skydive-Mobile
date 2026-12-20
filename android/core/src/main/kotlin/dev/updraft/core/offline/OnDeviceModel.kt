package dev.updraft.core.offline

import dev.updraft.core.provider.ModelRequest
import dev.updraft.core.provider.ModelStream
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow

/**
 * A language model that runs on this phone (docs/NATIVE-APPS-SPEC.md 4.15). It is a [ModelStream], so everything that works with a hosted model works
 * with it, and its output is untrusted in exactly the same way: it goes through `LineParser`, the gates and the Actor, or it is not used at all.
 * The one implementation planned is LiteRT-LM over a `.litertlm` file; no runtime is in this build, so only fakes implement it today.
 */
interface OnDeviceModel : ModelStream, AutoCloseable

/** The pack's files, by the names the manifest gave them. Only a pack that has just been verified is ever turned into one. */
class PackFiles(val pack: Pack, private val files: Map<String, File>) {
    fun file(name: String): File = files[name] ?: throw IllegalArgumentException("no such file in the pack")
}

/** The native runtime that can open a pack as a model. [available] is false in a build that has none: then the setting does not exist. */
interface OnDeviceRuntime {
    val available: Boolean

    /** Opens the model of an LLM pack, or null when the runtime cannot (unsupported device, out of memory). Never called with an unverified pack. */
    fun open(files: PackFiles): OnDeviceModel?
}

/** What the on-device model may be used for (spec 4.15). */
enum class OfflineRole {
    /** Nothing: no runtime, no verified pack, or the person did not turn it on. */
    NONE,

    /**
     * Before it has passed the evaluation on this phone, or after it failed: Guide answers, and the intent helper that maps an utterance no instant grammar
     * matched to exactly one command line, which is then parsed and gated like any other. Never a planner.
     */
    HELPER,

    /** It passed the evaluation gate for this exact pack on this phone: it may plan, in the modes the person chose (and never in `play` Drive, 7.7). */
    PLANNER,
}

object OfflineRoles {
    /**
     * The role of the on-device model now. The evaluation record counts only for the exact pack that was evaluated ([EvalRecord.fingerprint]) and the
     * task suite that was run ([EvalRecord.suite]); a different pack or a changed suite is a model that has not been evaluated.
     */
    fun role(runtimeAvailable: Boolean, status: PackStatus, pack: Pack?, record: EvalRecord?, suiteSha256: String): OfflineRole {
        if (!runtimeAvailable || pack == null || status != PackStatus.Verified || pack.kind != PackKind.LLM) return OfflineRole.NONE
        val r = record ?: return OfflineRole.HELPER
        if (r.packId != pack.id || r.fingerprint != pack.fingerprint || r.suite != suiteSha256) return OfflineRole.HELPER
        return if (EvalGate.passes(r.passed, r.total)) OfflineRole.PLANNER else OfflineRole.HELPER
    }

    /** The setting exists only with a runtime and a pinned LLM pack: until both are there it is hidden, not disabled (like the wake word). */
    fun settingVisible(runtimeAvailable: Boolean, manifest: PackManifest): Boolean = runtimeAvailable && manifest.ofKind(PackKind.LLM).isNotEmpty()
}

/**
 * The stream the planner is given for a role. A helper gives **one command line for a task**: its first reply is cut to its first line, and on every
 * later turn of the same task (the request then holds a reply of its own) it is not asked at all and the task ends. Without the second half a model
 * that never passed the evaluation would plan a task one line a turn. None gives nothing.
 */
object OfflineStreams {
    /** What a helper "says" on a later turn: the task is over. Written here, never by the model. */
    const val HELPER_DONE = "done \"That was the one step I can do without a planner.\"\n"

    fun forRole(role: OfflineRole, model: OnDeviceModel): ModelStream = when (role) {
        OfflineRole.NONE -> ModelStream { emptyFlow() }
        OfflineRole.PLANNER -> model
        OfflineRole.HELPER -> ModelStream { req ->
            if (req.messages.any { it.role == "assistant" }) kotlinx.coroutines.flow.flowOf(HELPER_DONE) else firstLine(model.stream(req))
        }
    }

    private fun firstLine(src: Flow<String>): Flow<String> = flow {
        val sb = StringBuilder()
        var done = false
        try {
            src.collect { chunk ->
                if (done) return@collect
                val nl = chunk.indexOf('\n')
                if (nl >= 0) {
                    sb.append(chunk, 0, nl)
                    if (sb.isNotBlank()) { done = true; throw StopCollect() }
                    sb.setLength(0)
                    sb.append(chunk, nl + 1, chunk.length)
                } else {
                    sb.append(chunk)
                }
            }
        } catch (_: StopCollect) {
            // the first line is complete: the rest of the model's output is never read
        }
        if (sb.isNotBlank()) emit(sb.toString().trim() + "\n")
    }

    private class StopCollect : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }
}

/** The request the evaluation sends and the app's planner builds: the same system prompt and turn message as a hosted model gets. */
internal fun evalRequest(system: String, user: String, maxTokens: Int): ModelRequest = ModelRequest(system, listOf(dev.updraft.core.provider.Message("user", user)), maxTokens = maxTokens)
