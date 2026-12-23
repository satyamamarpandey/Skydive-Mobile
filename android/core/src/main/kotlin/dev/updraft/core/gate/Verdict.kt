package dev.updraft.core.gate

import dev.updraft.core.commands.Element
import dev.updraft.core.policy.AppId
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.Surface
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How a command is carried out (`mode` in the PWA, spec 4.14). A mode never grants anything; it can only narrow. */
enum class Mode(val id: String) {
    /** Plan every action and run none of them. The default of the `full` flavor (an unset mode is a dry run there); a rehearsal, and the app says so in words. */
    DRY_RUN("dry-run"),
    /** Carry actions out through the gates. In the `play` flavor this is "Do what I say": the person's own commands act and a model's never do (7.7). */
    DRIVE("drive"),

    /** Shows and never acts: every acting verb is refused in code. */
    GUIDE("guide"),
    ;

    companion object {
        fun of(id: String?): Mode? = entries.firstOrNull { it.id == id }
    }
}

/** What the command lands on, when the caller already knows it. [Derive]: take it from `args.element` or the point. */
sealed interface TargetRef {
    data object Derive : TargetRef

    /** The live target the Actor resolved (null: the command lands on nothing). */
    data class Given(val element: Element?) : TargetRef
}

/**
 * What the gate needs to know about the moment (`ctx` of js/safety.js). [app] is the id of the front app, `home` for the
 * launcher, empty when unknown (which fails closed). [surface] [Surface.PHONE] adds the "no safety label" ask of E22; a
 * device driver passes null and re-adds the nameless-control rule of spec 6.3 in `deviceGate`.
 */
class GateContext(
    val mode: Mode = Mode.DRY_RUN,
    val policy: Permissions? = null,
    val app: AppId = "",
    val target: TargetRef = TargetRef.Derive,
    val focused: Element? = null,
    val surface: Surface? = null,
    val elementAt: ((Double, Double) -> Element?)? = null,
)

/** One reason a command needs a confirmation: a stable [code] for the interface, English [text] for the model and the log. */
data class Reason(val code: String, val text: String, val params: Map<String, String> = emptyMap()) {
    fun toJson(): JsonObject = buildJsonObject {
        put("code", code)
        put("params", buildJsonObject { for ((k, v) in params) put(k, v) })
    }
}

/** What the permission and risk stages found: the front app, the capability the target needs (null: none) and why it asks. */
data class GateMeta(val app: AppId, val cap: String?, val reasons: List<Reason>) {
    /** The capability as the PWA's `risk` field: empty when none. */
    val risk: String get() = cap ?: ""
}

/**
 * The decision for one command. Exhaustive: [Run], [Simulate] (dry run), [Confirm] (ask first, every time) and [Refuse].
 * A refusal whose [Refuse.code] starts with `perm:` is terminal for the run.
 */
sealed interface Verdict {
    val action: String
    val reason: String
    val code: String

    fun toJson(): JsonObject

    data class Run(val meta: GateMeta? = null) : Verdict {
        override val action get() = "run"
        override val reason get() = ""
        override val code get() = ""
        override fun toJson(): JsonObject = jsonOf(action, reason, code, meta)
    }

    data class Simulate(override val reason: String, val meta: GateMeta) : Verdict {
        override val action get() = "simulate"
        override val code get() = ""
        override fun toJson(): JsonObject = jsonOf(action, reason, code, meta)
    }

    data class Confirm(override val reason: String, val meta: GateMeta) : Verdict {
        override val action get() = "confirm"
        override val code get() = ""
        override fun toJson(): JsonObject = jsonOf(action, reason, code, meta)
    }

    data class Refuse(override val reason: String, override val code: String, val app: AppId? = null, val cap: String? = null) : Verdict {
        override val action get() = "refuse"
        override fun toJson(): JsonObject = buildJsonObject {
            put("action", action)
            put("reason", reason)
            put("code", code)
            if (app != null) put("app", app)
            if (cap != null) put("cap", cap)
        }

        /** A permission refusal ends the whole run, not just the step (ARCHITECTURE.md D5). */
        val terminal: Boolean get() = code.startsWith("perm:")
    }

    companion object {
        private fun jsonOf(action: String, reason: String, code: String, meta: GateMeta?): JsonObject = buildJsonObject {
            put("action", action)
            put("reason", reason)
            put("code", code)
            if (meta != null) {
                put("app", meta.app)
                put("cap", meta.cap?.let { JsonPrimitive(it) } ?: JsonNull)
                put("risk", meta.risk)
                put("reasons", JsonArray(meta.reasons.map<Reason, JsonElement> { it.toJson() }))
            }
        }
    }
}
