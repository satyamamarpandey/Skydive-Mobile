package dev.updraft.core.policy

import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The mutators of the Apps and permissions panel on a real phone (docs/ARCHITECTURE.md 5.2 D1 to D7, spec 6.1 and 6.2), the
 * counterpart of [PracticePolicy] for installed apps. Pure: each function returns a new [Permissions] with `rev + 1`, or the same
 * object when nothing changes. They are called by the settings screens only (D6, D7): no run, intent, share, notification,
 * workflow or model output reaches them.
 *
 * Whether the person proved themselves with the device credential is a parameter ([credentialOk]); asking for it is the UI's job,
 * but the policy refuses without it, so a screen that forgot to ask cannot enable a sensitive app.
 */
class DevicePolicy(val registry: DeviceRegistry) {
    /** The capabilities that an app switched on gets (D2, spec 6.1): `read` and `act`. A sensitive app starts without `read` (6.2). */
    fun defaultCaps(pkg: String): Set<Cap> =
        if (registry.category(pkg) == AppCategory.SENSITIVE) setOf(Cap.ACT) else setOf(Cap.READ, Cap.ACT)

    private fun allCaps(on: Set<Cap>): Map<String, Boolean> = Cap.entries.associate { it.id to (it in on) }

    fun enabledIds(p: Permissions): List<String> = p.enabledIds(registry.ids)

    /** Does this change need the device credential? Enabling a sensitive app, and turning `read` on in one (6.2). */
    fun needsCredential(pkg: String, enabling: Boolean = true, cap: Cap? = null): Boolean =
        registry.category(pkg) == AppCategory.SENSITIVE && enabling && (cap == null || cap == Cap.READ)

    // ---------- normalising (the file is untrusted data: D7) ----------

    /**
     * A clean state from anything. Total. Only listed, installed, non-protected packages keep a grant; only known capabilities are
     * kept; a capability is on only if the app is on (D3); a sensitive app never carries `isNew`. Unknown keys are dropped.
     */
    fun normalize(raw: JsonElement?): Permissions {
        val read = Permissions.fromJson(raw) ?: return Permissions()
        val apps = LinkedHashMap<String, AppGrant>()
        for ((pkg, g) in read.apps) {
            if (!validPackage(pkg) || registry.app(pkg) == null || registry.isProtectedPackage(pkg)) continue
            val caps = Cap.entries.associate { it.id to (g.enabled && g.caps[it.id] == true) }
            apps[pkg] = AppGrant(g.enabled, caps, g.isNew && !g.enabled)
        }
        return Permissions(read.rev, read.scannedAt?.take(40), apps, emptyMap(), read.device, false, read.controls)
    }

    // ---------- mutators ----------

    /**
     * After a scan: new apps appear off (and marked new after the first scan), vanished ones go, protected ones never appear.
     * The first scan marks nothing new.
     */
    fun reconcile(p: Permissions, nowMs: Long): Permissions {
        val first = p.scannedAt.isNullOrEmpty()
        val apps = LinkedHashMap<String, AppGrant>()
        for (id in registry.ids) {
            apps[id] = p.apps[id]?.let { if (registry.isProtectedPackage(id)) null else it } ?: AppGrant(false, allCaps(emptySet()), !first)
        }
        return p.copy(apps = apps, scannedAt = iso(nowMs), rev = p.rev + 1)
    }

    /** The packages in [after] that were not in [before]: what "Found 1 new app" names. */
    fun newlyFound(before: Permissions, after: Permissions): List<String> = after.apps.keys.filter { it !in before.apps }

    /**
     * D2 and D3: switching on grants only [defaultCaps]; switching off clears every capability. A protected or unknown package
     * is never enabled. A sensitive app needs [credentialOk].
     */
    fun setApp(p: Permissions, pkg: String, enabled: Boolean, credentialOk: Boolean = false): Permissions {
        if (registry.app(pkg) == null || registry.isProtectedPackage(pkg)) return p
        if (enabled && needsCredential(pkg) && !credentialOk) return p
        val caps = allCaps(if (enabled) defaultCaps(pkg) else emptySet())
        return p.copy(apps = p.apps + (pkg to AppGrant(enabled, caps, false)), rev = p.rev + 1)
    }

    /** A capability switch. Off while the app is off. `read` in a sensitive app needs [credentialOk]. */
    fun setCap(p: Permissions, pkg: String, cap: Cap, on: Boolean, credentialOk: Boolean = false): Permissions {
        if (!p.appEnabled(pkg) || registry.isProtectedPackage(pkg) || registry.app(pkg) == null) return p
        if (on && needsCredential(pkg, true, cap) && !credentialOk) return p
        val g = p.apps.getValue(pkg)
        if ((g.caps[cap.id] == true) == on) return p
        return p.copy(apps = p.apps + (pkg to g.copy(caps = g.caps + (cap.id to on), isNew = false)), rev = p.rev + 1)
    }

    /** "Allow recommended" (spec 6.1): `read` and `act` for [DeviceRegistry.isRecommended] apps; nothing sensitive or protected. */
    fun applyRecommended(p: Permissions, nowMs: Long): Permissions {
        var q = if (registry.ids.all { it in p.apps }) p else reconcile(p, nowMs)
        for (app in registry.apps) if (registry.isRecommended(app)) q = setApp(q, app.pkg, true)
        return q
    }

    fun setDevice(p: Permissions, which: String, on: Boolean): Permissions {
        val d = p.device
        val next = when (which) {
            "microphone" -> d.copy(microphone = on)
            "screenCapture" -> d.copy(screenCapture = on)
            else -> return p
        }
        return p.copy(device = next, rev = p.rev + 1)
    }

    /**
     * A device-action group on or off (spec 5.2). Changes `rev`, so every token issued before it is dead at the hands (NATIVE 6.6 rule 3). Touch
     * only, like every switch here (D6, D7): nothing a run, a model or a file says reaches it.
     */
    fun setControl(p: Permissions, cap: DeviceCap, on: Boolean): Permissions {
        if (p.controls.has(cap) == on) return p
        return p.copy(controls = p.controls.with(cap, on), rev = p.rev + 1)
    }

    /** "Revoke all": every app, every capability and every device switch off. Nothing is deleted from the list. */
    fun revokeAll(p: Permissions): Permissions = p.copy(
        apps = p.apps.mapValues { (_, g) -> AppGrant(false, g.caps.mapValues { false }, false) },
        real = emptyMap(),
        device = DeviceSwitches(microphone = false, camera = false, liveCamera = false, screenCapture = false),
        allowUnlisted = false,
        controls = DeviceControls(),
        rev = p.rev + 1,
    )

    // ---------- summaries ----------

    /** The one-line summary of a row: `Off`, or the labels of the capabilities that are on, joined by commas (6.2). */
    fun summary(p: Permissions, pkg: String, off: String, none: String, label: (Cap) -> String): String {
        if (!p.appEnabled(pkg)) return off
        val on = Cap.entries.filter { p.can(registry, pkg, it) }
        return if (on.isEmpty()) none else on.joinToString(", ") { label(it) }
    }

    /** The "access" block of the turn message for the model, for the enabled installed apps (advisory; the gate is the control). */
    fun accessSummary(p: Permissions): String {
        val on = ArrayList<String>()
        for (id in registry.ids) {
            if (!p.appEnabled(id)) continue
            val caps = Cap.entries.filter { p.can(registry, id, it) }.joinToString(", ") { Caps.label(it).lowercase(Locale.ROOT) }
            on.add("${registry.label(id)} (${caps.ifEmpty { "no actions" }})")
        }
        return if (on.isNotEmpty()) "Apps you may use: ${on.joinToString(", ")}." else "Apps you may use: none."
    }

    companion object {
        /** An Android package name: segments of letters, digits and underscores, at least two, 255 characters at most. */
        fun validPackage(pkg: String): Boolean {
            if (pkg.length > 255 || pkg.isEmpty()) return false
            val parts = pkg.split('.')
            if (parts.size < 2) return false
            return parts.all { s -> s.isNotEmpty() && (s[0] in 'a'..'z' || s[0] in 'A'..'Z') && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' } }
        }

        fun iso(ms: Long): String {
            val t = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC)
            fun two(n: Int) = n.toString().padStart(2, '0')
            return "${t.year.toString().padStart(4, '0')}-${two(t.monthValue)}-${two(t.dayOfMonth)}T${two(t.hour)}:${two(t.minute)}:${two(t.second)}." +
                (t.nano / 1_000_000).toString().padStart(3, '0') + "Z"
        }
    }
}

/** The file the panel keeps: the permission state and the packages the person marked sensitive. Anything unreadable is the defaults. */
object DeviceStateCodec {
    const val SCHEMA = 1

    class Decoded(val permissions: JsonElement?, val userSensitive: Set<String>)

    fun encode(p: Permissions, userSensitive: Set<String>): String = JsonObject(
        mapOf(
            "schema" to JsonPrimitive(SCHEMA),
            "permissions" to p.toJson(),
            "userSensitive" to JsonArray(userSensitive.filter { DevicePolicy.validPackage(it) }.sorted().map { JsonPrimitive(it) }),
        ),
    ).toString()

    fun decode(text: String?): Decoded {
        if (text.isNullOrBlank()) return Decoded(null, emptySet())
        val root = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null } ?: return Decoded(null, emptySet())
        val marked = (root["userSensitive"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content }
            ?.filter { DevicePolicy.validPackage(it) }?.toSet() ?: emptySet()
        return Decoded(root["permissions"], marked)
    }
}
