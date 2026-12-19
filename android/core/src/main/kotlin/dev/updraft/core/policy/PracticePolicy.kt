package dev.updraft.core.policy

import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsString
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The mutators and summaries of js/permissions.js for the practice apps. Every function is pure: it returns a new
 * [Permissions] with `rev + 1`, or the same object when nothing changes. They are called from the settings screens only (D6):
 * no run, intent, share, notification, workflow or model output reaches them. Time is a parameter so a test can pin it.
 */
class PracticePolicy(val registry: PracticeRegistry = PracticeRegistry.default) {
    private val ids: List<String> get() = registry.ids

    fun default(): Permissions = Permissions()

    /** Test helper: everything on. */
    fun allowAll(): Permissions =
        Permissions(apps = ids.associateWith { id -> AppGrant(true, registry.appCaps.getValue(id).associate { it.id to true }) })

    fun normalize(raw: JsonElement?): Permissions = normalizePermissions(raw, registry)

    private fun clone(p: Permissions): Permissions = normalize(p.toJson())

    fun enabledIds(p: Permissions): List<String> = p.enabledIds(ids)

    // ---------- mutators ----------

    /** After a scan of the installed apps: new ones appear off (and marked new after the first scan), vanished ones go. */
    fun reconcile(p: Permissions, scannedIds: Collection<String>, nowMs: Long): Permissions {
        val first = p.scannedAt.isNullOrEmpty()
        val q = clone(p)
        val seen = ids.filter { it in scannedIds }
        val apps = LinkedHashMap(q.apps)
        for (id in seen) {
            if (id !in apps) apps[id] = AppGrant(false, registry.appCaps.getValue(id).associate { it.id to false }, !first)
        }
        for (id in apps.keys.toList()) if (id !in seen) apps.remove(id)
        return q.copy(apps = apps, scannedAt = iso(nowMs), rev = p.rev + 1)
    }

    /** Switching an app on turns on `read` and `act` (and what `DEFAULT_ON` lists); switching it off clears every capability. */
    fun setApp(p: Permissions, id: String, enabled: Boolean): Permissions {
        val offered = registry.appCaps[id] ?: return p
        val q = clone(p)
        val caps = LinkedHashMap<String, Boolean>()
        for (c in offered) caps[c.id] = false
        if (enabled) for (c in registry.defaultOn.getValue(id)) caps[c.id] = true
        return q.copy(apps = q.apps + (id to AppGrant(enabled, caps)), rev = p.rev + 1)
    }

    fun setCap(p: Permissions, id: String, cap: Cap, on: Boolean): Permissions {
        if (!p.appEnabled(id) || !registry.offers(id, cap)) return p
        val q = clone(p)
        val g = q.apps.getValue(id)
        return q.copy(apps = q.apps + (id to g.copy(caps = g.caps + (cap.id to on), isNew = false)), rev = p.rev + 1)
    }

    fun applyRecommended(p: Permissions, nowMs: Long): Permissions {
        var q = p
        if (!ids.all { it in q.apps }) q = reconcile(q, ids, nowMs)
        for (id in ids) q = setApp(q, id, true)
        return q
    }

    fun addRealApp(p: Permissions, name: String?, catalogId: String?, nowMs: Long): Permissions {
        val clean = cleanName(name)
        if (clean.isEmpty()) return p
        if (p.real.size >= MAX_REAL) return p
        val cat = if (catalogId.isNullOrEmpty()) null else registry.realCatalog.firstOrNull { it.id == catalogId }
        if (cat != null && cat.id in p.real) return p
        // The PWA looks the key up on a plain object, where "constructor" always exists.
        fun taken(k: String) = k in p.real || k == "constructor"
        var key = PracticeRegistry.slug(clean)
        if (cat != null) {
            key = cat.id
        } else if (taken(key)) {
            var i = 2
            while (taken("${key.take(36)}-$i")) i++
            key = "${key.take(36)}-$i"
        }
        val q = clone(p)
        return q.copy(real = q.real + (key to RealApp(clean, cat?.id, true, !(cat != null && cat.sensitive), nowMs.toDouble())), rev = p.rev + 1)
    }

    fun removeRealApp(p: Permissions, key: String): Permissions {
        if (key !in p.real) return p
        val q = clone(p)
        return q.copy(real = q.real - key, rev = p.rev + 1)
    }

    fun setRealApp(p: Permissions, key: String, enabled: Boolean): Permissions {
        if (key !in p.real) return p
        val q = clone(p)
        val r = q.real.getValue(key)
        val cat = registry.realCatalog.firstOrNull { it.id == r.catalogId }
        return q.copy(real = q.real + (key to r.copy(enabled = enabled, speak = enabled && !(cat != null && cat.sensitive))), rev = p.rev + 1)
    }

    fun setRealCap(p: Permissions, key: String, cap: String, on: Boolean): Permissions {
        if (key !in p.real || cap != "speak" || !p.real.getValue(key).enabled) return p
        val q = clone(p)
        return q.copy(real = q.real + (key to q.real.getValue(key).copy(speak = on)), rev = p.rev + 1)
    }

    fun setDevice(p: Permissions, which: String, on: Boolean): Permissions {
        val q = clone(p)
        val d = q.device
        val next = when (which) {
            "microphone" -> d.copy(microphone = on)
            "camera" -> d.copy(camera = on)
            "liveCamera" -> d.copy(liveCamera = on)
            "screenCapture" -> d.copy(screenCapture = on)
            else -> return p
        }
        return q.copy(device = next, rev = p.rev + 1)
    }

    fun setAllowUnlisted(p: Permissions, on: Boolean): Permissions = clone(p).copy(allowUnlisted = on, rev = p.rev + 1)

    /** "Revoke all": every app, every capability and every device switch off. Nothing is deleted from the list. */
    fun revokeAll(p: Permissions): Permissions {
        val q = clone(p)
        return q.copy(
            apps = q.apps.mapValues { (_, g) -> AppGrant(false, g.caps.mapValues { false }, false) },
            real = q.real.mapValues { (_, r) -> r.copy(enabled = false, speak = false) },
            device = DeviceSwitches(microphone = false, camera = false, liveCamera = false, screenCapture = false),
            allowUnlisted = false,
            rev = p.rev + 1,
        )
    }

    // ---------- what the model sees ----------

    /** The "access" block of the turn message (advisory; the gate is the control). */
    fun accessSummary(p: Permissions): String {
        val on = ArrayList<String>()
        val off = ArrayList<String>()
        for (id in ids) {
            if (p.appEnabled(id)) {
                val caps = registry.appCaps.getValue(id).filter { p.can(registry, id, it) }.map { Caps.label(it).lowercase(Locale.ROOT) }
                on.add("${registry.appName(id)} (${caps.joinToString(", ").ifEmpty { "no actions" }})")
            } else {
                off.add(registry.appName(id))
            }
        }
        val lines = ArrayList<String>()
        lines.add(if (on.isNotEmpty()) "Apps you may use: ${on.joinToString(", ")}." else "Apps you may use: none.")
        if (off.isNotEmpty()) lines.add("Not permitted, do not open or use: ${off.joinToString(", ")}.")
        lines.add("If the task needs an app or an action that is not permitted, do not look for another way. Write say \"This needs <permission> for <App>.\" and then done \"blocked\".")
        return lines.joinToString("\n")
    }

    /**
     * The model view of a raw screen (`viewScreen`). Pure. Element ids are not renumbered. An app that is off is blocked and
     * shows no element; without `read` every `sens` row loses its name and value; the launcher shows only apps that are on.
     */
    fun viewScreen(raw: JsonElement?, p: Permissions): JsonElement? {
        if (raw !is JsonObject) return raw
        if (raw["kind"].let { it is JsonPrimitive && it.isString && it.content == "photo" }) return raw
        val front = (raw["appId"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content ?: HOME
        val els = (raw["elements"] as? JsonArray) ?: JsonArray(emptyList())
        if (front != HOME && !p.appEnabled(front)) {
            return JsonObject(raw + mapOf("app" to JsonPrimitive(registry.appName(front)), "blocked" to JsonPrimitive(true), "elements" to JsonArray(emptyList())))
        }
        if (front == HOME) {
            val shown = els.filter { e ->
                val opens = (e as? JsonObject)?.get("opens")
                !opens.isTruthy() || p.appEnabled(opens.jsString() ?: "")
            }
            return JsonObject(raw + ("elements" to JsonArray(shown)))
        }
        if (p.can(registry, front, Cap.READ)) return JsonObject(raw + ("elements" to JsonArray(els)))
        val hidden = els.map { e ->
            val o = e as? JsonObject ?: return@map e
            if (!o["sens"].isTruthy()) return@map e
            buildJsonObject {
                for ((k, v) in o) if (k != "value") put(k, v)
                put("name", "[hidden]")
                put("hidden", true)
            }
        }
        return JsonObject(raw + mapOf("app" to JsonPrimitive(registry.appName(front)), "redacted" to JsonPrimitive(true), "elements" to JsonArray(hidden)))
    }

    private companion object {
        const val MAX_REAL = 60

        /** `new Date(ms).toISOString()`: always with milliseconds, always UTC. */
        fun iso(ms: Long): String {
            val t = java.time.Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC)
            fun two(n: Int) = n.toString().padStart(2, '0')
            return "${t.year.toString().padStart(4, '0')}-${two(t.monthValue)}-${two(t.dayOfMonth)}T${two(t.hour)}:${two(t.minute)}:${two(t.second)}." +
                (t.nano / 1_000_000).toString().padStart(3, '0') + "Z"
        }
    }
}
