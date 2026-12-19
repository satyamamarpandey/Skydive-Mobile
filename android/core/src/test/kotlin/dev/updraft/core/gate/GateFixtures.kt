package dev.updraft.core.gate

import dev.updraft.core.commands.Command
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseOptions
import dev.updraft.core.commands.parseLine
import dev.updraft.core.policy.AppGrant
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.PracticePolicy
import dev.updraft.core.policy.PracticeRegistry
import dev.updraft.core.policy.Surface
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** Shared setup of the gate tests: the practice registry, a few policies and one-line builders for elements and commands. */
object GateFixtures {
    val registry: PracticeRegistry = PracticeRegistry.default
    val policy = PracticePolicy(registry)
    val gate = SafetyGate(registry)

    /** Apps switched on with exactly the capabilities listed (every other capability they offer is off). */
    fun allow(vararg grants: Pair<String, List<Cap>>): Permissions =
        Permissions(
            apps = grants.associate { (id, on) ->
                id to AppGrant(true, registry.appCaps.getValue(id).associate { it.id to (it in on) })
            },
        )

    /** The state after "Allow recommended": every practice app on with its default capabilities. */
    fun recommended(): Permissions = policy.applyRecommended(policy.default(), 0L)

    fun el(id: Int, name: String, role: String = "button", risk: String? = null, vararg extra: Pair<String, JsonElement>): Element {
        val map = LinkedHashMap<String, JsonElement>()
        if (risk != null) map["risk"] = JsonPrimitive(risk)
        for ((k, v) in extra) map[k] = v
        return Element.of(id, name, role, 10, 10, 80, 40, map)
    }

    fun flag(key: String, value: Boolean = true): Pair<String, JsonElement> = key to JsonPrimitive(value)

    fun text(key: String, value: String): Pair<String, JsonElement> = key to JsonPrimitive(value)

    fun cmd(line: String, vararg elements: Element): Command =
        parseLine(line, ParseOptions(elements = elements.toList())) as? Command ?: error("not a command: $line")

    fun ctx(
        app: String,
        policy: Permissions?,
        mode: Mode = Mode.DRIVE,
        target: Element? = null,
        focused: Element? = null,
        surface: Surface? = Surface.PHONE,
        given: Boolean = true,
    ): GateContext = GateContext(
        mode = mode,
        policy = policy,
        app = app,
        target = if (given) TargetRef.Given(target) else TargetRef.Derive,
        focused = focused,
        surface = surface,
    )

    fun codes(v: Verdict): List<String> = when (v) {
        is Verdict.Confirm -> v.meta.reasons.map { it.code }
        is Verdict.Simulate -> v.meta.reasons.map { it.code }
        is Verdict.Run -> v.meta?.reasons?.map { it.code } ?: emptyList()
        is Verdict.Refuse -> emptyList()
    }
}
