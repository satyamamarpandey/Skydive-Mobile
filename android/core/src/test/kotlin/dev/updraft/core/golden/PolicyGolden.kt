package dev.updraft.core.golden

import dev.updraft.core.audit.auditDescribe
import dev.updraft.core.commands.Command
import dev.updraft.core.commands.CommandArgs
import dev.updraft.core.commands.Element
import dev.updraft.core.commands.ParseError
import dev.updraft.core.commands.ParsedLine
import dev.updraft.core.commands.Verb
import dev.updraft.core.gate.GateContext
import dev.updraft.core.gate.Mode
import dev.updraft.core.gate.Part
import dev.updraft.core.gate.SafetyGate
import dev.updraft.core.gate.TargetRef
import dev.updraft.core.gate.classify
import dev.updraft.core.gate.describe
import dev.updraft.core.gate.describeParts
import dev.updraft.core.gate.isRisky
import dev.updraft.core.i18n.Catalogs
import dev.updraft.core.i18n.I18n
import dev.updraft.core.policy.Cap
import dev.updraft.core.policy.Permissions
import dev.updraft.core.policy.PracticePolicy
import dev.updraft.core.policy.PracticeRegistry
import dev.updraft.core.policy.Surface
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** The replay handlers of phase A3: `safety`, `permissions`, `apps`, `audit` and `i18n`, all on the [PracticeRegistry]. */
object PolicyGolden {
    val modules: Set<String> = setOf("safety", "permissions", "apps", "audit", "i18n")

    private val registry = PracticeRegistry.default
    private val policy = PracticePolicy(registry)
    private val gate = SafetyGate(registry)

    // ---------- decoding what the PWA passed ----------

    private fun JsonElement?.isUndefined(): Boolean = this == null || (this is JsonObject && size == 1 && containsKey("\$u"))

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.truthy(): Boolean = when {
        isUndefined() || this == null || this is JsonNull -> false
        this is JsonPrimitive -> if (isString) content.isNotEmpty() else booleanOrNull ?: (doubleOrNull?.let { it != 0.0 } ?: true)
        else -> true
    }

    private fun JsonElement?.isTrueValue(): Boolean = this is JsonPrimitive && !isString && booleanOrNull == true

    private fun d(o: JsonObject, k: String): Double? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    fun decodeArgs(a: JsonObject): CommandArgs = CommandArgs(
        element = (a["element"] as? JsonObject)?.let { Element(it) },
        x = d(a, "x"), y = d(a, "y"), x2 = d(a, "x2"), y2 = d(a, "y2"), dx = d(a, "dx"), dy = d(a, "dy"),
        w = d(a, "w"), h = d(a, "h"), r = d(a, "r"), k = d(a, "k"), ms = d(a, "ms"),
        text = a["text"].str(), name = a["name"].str(), key = a["key"].str(), label = a["label"].str(),
        keep = (a["keep"] as? JsonPrimitive)?.booleanOrNull, target = a["target"].str(),
    )

    /** A command as the PWA made it: `raw` may be missing, an `error` makes it a parse error, null and undefined are no command. */
    fun decodeCommand(e: JsonElement?): ParsedLine? {
        val o = e as? JsonObject ?: return null
        if (o.isUndefined()) return null
        val raw = o["raw"].str() ?: ""
        if (o["error"].truthy()) return ParseError(o["error"].str() ?: "", raw)
        val verb = Verb.of(o["verb"].str() ?: "") ?: error("golden case has a verb the core does not know: ${o["verb"]}")
        return Command(verb, decodeArgs(o["args"] as? JsonObject ?: JsonObject(emptyMap())), raw)
    }

    private fun element(e: JsonElement?): Element? = (e as? JsonObject)?.takeIf { !it.isUndefined() }?.let { Element(it) }

    private fun decodeCtx(e: JsonElement?): GateContext {
        val c = e as? JsonObject ?: JsonObject(emptyMap())
        val mode = when (val m = c["mode"].str()) {
            null, "" -> Mode.DRY_RUN
            else -> Mode.of(m) ?: Mode.DRIVE // an unknown word is neither dry-run nor guide in js/safety.js
        }
        val t = c["target"]
        val target = when {
            t.isUndefined() -> TargetRef.Derive
            t is JsonNull -> TargetRef.Given(null)
            else -> TargetRef.Given(element(t))
        }
        return GateContext(
            mode = mode,
            policy = c["policy"]?.takeIf { !it.isUndefined() }?.let { Permissions.fromJson(it) },
            app = c["app"].str() ?: "",
            target = target,
            focused = element(c["focused"]),
            surface = Surface.of(c["surface"].str()),
        )
    }

    private fun perms(a: JsonArray, i: Int = 0): Permissions = Permissions.fromJson(a[i]) ?: error("golden case passes a policy that is not an object")

    private fun partsJson(parts: List<Part>): JsonElement = JsonArray(
        parts.map { p -> buildJsonObject { put(if (p is Part.Name) "name" else "text", p.value) } },
    )

    private fun s(a: JsonArray, i: Int): String? = a.getOrNull(i).str()

    private fun bool(b: Boolean) = JsonPrimitive(b)

    private fun orNull(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)

    private fun stringList(e: JsonElement?): List<String> = (e as? JsonArray)?.mapNotNull { it.str() } ?: emptyList()

    val handlers: Map<String, (JsonArray, Long?) -> JsonElement> = mapOf(
        // ---- safety ----
        "safety.classify" to { a, _ -> orNull(classify(s(a, 0))) },
        "safety.isRisky" to { a, _ -> bool(isRisky(s(a, 0))) },
        "safety.gate" to { a, _ -> gate.gate(decodeCommand(a[0]), decodeCtx(a.getOrNull(1))).toJson() },
        "safety.describe" to { a, _ -> JsonPrimitive(describe(decodeCommand(a[0]) as Command, element(a.getOrNull(1)))) },
        "safety.describeParts" to { a, _ -> partsJson(describeParts(decodeCommand(a[0]) as Command, element(a.getOrNull(1)))) },
        // ---- permissions ----
        "permissions.defaultPermissions" to { _, _ -> policy.default().toJson() },
        "permissions.allowAll" to { _, _ -> policy.allowAll().toJson() },
        "permissions.normalizePermissions" to { a, _ -> policy.normalize(a.getOrNull(0)).toJson() },
        "permissions.appEnabled" to { a, _ -> bool(perms(a).appEnabled(s(a, 1) ?: "")) },
        "permissions.can" to { a, _ -> bool(Cap.of(s(a, 2))?.let { perms(a).can(registry, s(a, 1) ?: "", it) } ?: false) },
        "permissions.canGuide" to { a, _ -> bool(perms(a).canGuide(s(a, 1))) },
        "permissions.canSpeak" to { a, _ -> bool(perms(a).canSpeak(s(a, 1))) },
        "permissions.maySpeak" to { a, _ -> bool(perms(a).maySpeak(Surface.of(s(a, 1)), s(a, 2) ?: "")) },
        "permissions.enabledPracticeIds" to { a, _ -> JsonArray(policy.enabledIds(perms(a)).map { JsonPrimitive(it) }) },
        "permissions.accessSummary" to { a, _ -> JsonPrimitive(policy.accessSummary(perms(a))) },
        "permissions.reconcile" to { a, now -> policy.reconcile(perms(a), stringList(a.getOrNull(1)), now!!).toJson() },
        "permissions.setApp" to { a, _ -> policy.setApp(perms(a), s(a, 1) ?: "", a.getOrNull(2).truthy()).toJson() },
        "permissions.setCap" to { a, _ ->
            val cap = Cap.of(s(a, 2))
            (if (cap == null) perms(a) else policy.setCap(perms(a), s(a, 1) ?: "", cap, a.getOrNull(3).isTrueValue())).toJson()
        },
        // The clock is read only when a scan is needed, so a case without a recorded `now` never reads it.
        "permissions.applyRecommended" to { a, now -> policy.applyRecommended(perms(a), now ?: 0L).toJson() },
        "permissions.addRealApp" to { a, now -> policy.addRealApp(perms(a), a.getOrNull(1)?.let { if (it is JsonPrimitive) it.content else null }, s(a, 2), now!!).toJson() },
        "permissions.removeRealApp" to { a, _ -> policy.removeRealApp(perms(a), s(a, 1) ?: "").toJson() },
        "permissions.setRealApp" to { a, _ -> policy.setRealApp(perms(a), s(a, 1) ?: "", a.getOrNull(2).truthy()).toJson() },
        "permissions.setRealCap" to { a, _ -> policy.setRealCap(perms(a), s(a, 1) ?: "", s(a, 2) ?: "", a.getOrNull(3).isTrueValue()).toJson() },
        "permissions.setDevice" to { a, _ -> policy.setDevice(perms(a), s(a, 1) ?: "", a.getOrNull(2).isTrueValue()).toJson() },
        "permissions.setAllowUnlisted" to { a, _ -> policy.setAllowUnlisted(perms(a), a.getOrNull(1).isTrueValue()).toJson() },
        "permissions.revokeAll" to { a, _ -> policy.revokeAll(perms(a)).toJson() },
        "permissions.viewScreen" to { a, _ -> policy.viewScreen(a[0], perms(a, 1)) ?: JsonNull },
        // ---- apps ----
        "apps.appName" to { a, _ -> JsonPrimitive(registry.appName(s(a, 0))) },
        "apps.appOffers" to { a, _ -> bool(Cap.of(s(a, 1))?.let { registry.offers(s(a, 0) ?: "", it) } ?: false) },
        "apps.resolveApp" to { a, _ -> orNull(registry.resolveId(a.getOrNull(0)?.let { if (it is JsonPrimitive) it.content else null })) },
        "apps.slug" to { a, _ -> JsonPrimitive(PracticeRegistry.slug(a.getOrNull(0)?.let { if (it is JsonPrimitive) it.content else null })) },
        // ---- audit ----
        "audit.auditDescribe" to { a, _ ->
            val c = a.getOrNull(0) as? JsonObject
            val real = c?.takeIf { !it.isUndefined() }
            val verb = real?.get("verb").str()
            val args = real?.let { decodeArgs(it["args"] as? JsonObject ?: JsonObject(emptyMap())) }
            JsonPrimitive(auditDescribe(verb, args, element(a.getOrNull(1))))
        },
        // ---- i18n ----
        "i18n.isRtl" to { a, _ -> bool(Catalogs.isRtl(s(a, 0) ?: "")) },
        "i18n.pickLocale" to { a, _ ->
            val nav = (a.getOrNull(1) as? JsonArray)?.mapNotNull { it.str() } ?: emptyList()
            JsonPrimitive(Catalogs.pickLocale(s(a, 0), nav))
        },
        "i18n.validateCatalog" to { a, _ ->
            val en = (a.getOrNull(1) as? JsonObject)?.takeIf { !it.isUndefined() }?.let { Catalogs.parse(it) } ?: I18n.englishCatalog
            Catalogs.validate(a.getOrNull(0), en).toJson()
        },
    )
}
