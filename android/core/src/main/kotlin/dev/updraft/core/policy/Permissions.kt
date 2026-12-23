package dev.updraft.core.policy

import dev.updraft.core.text.finiteNumber
import dev.updraft.core.text.isFalse
import dev.updraft.core.text.isJsSpaceInternal
import dev.updraft.core.text.isTrue
import dev.updraft.core.text.jsString
import dev.updraft.core.text.stringOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/*
 * The permission model of js/permissions.js: plain data, no storage, deny by default. A permission never replaces a
 * confirmation (D4) and nothing here is changed from inside a run (D6): the mutators live in PracticePolicy and are
 * called by the settings screens only.
 */

/** What the user switched on for one app. [caps] holds only the capabilities the app offers; a missing one is off. */
data class AppGrant(val enabled: Boolean, val caps: Map<String, Boolean>, val isNew: Boolean = false)

/** An app the user told Guide about (a screenshot source), with the one capability it has: speaking replies aloud. */
data class RealApp(val name: String, val catalogId: String?, val enabled: Boolean, val speak: Boolean, val addedAt: Double)

/** The device switches. The microphone and the camera start on; the live camera and screen capture start off (I16). */
data class DeviceSwitches(
    val microphone: Boolean = true,
    val camera: Boolean = true,
    val liveCamera: Boolean = false,
    val screenCapture: Boolean = false,
)

/**
 * The whole permission state. [apps] is `practice` in the JSON of the PWA and of the golden files: a practice-app id there,
 * a package name or a declared app key on a phone. Anything not listed is off.
 */
data class Permissions(
    val rev: Long = 0,
    val scannedAt: String? = null,
    val apps: Map<String, AppGrant> = emptyMap(),
    val real: Map<String, RealApp> = emptyMap(),
    val device: DeviceSwitches = DeviceSwitches(),
    val allowUnlisted: Boolean = false,
    /** The device-action groups (docs/PHONE-COVERAGE-SPEC.md 5.2). Native only: the JSON has a `controls` key only while one is on. */
    val controls: DeviceControls = DeviceControls(),
) {
    /** `appEnabled`. */
    fun appEnabled(id: String): Boolean = apps[id]?.enabled == true

    /** `can`: the app is on, offers [cap] (per [registry]) and the user switched [cap] on. */
    fun can(registry: AppRegistry, id: String, cap: Cap): Boolean =
        appEnabled(id) && registry.offers(id, cap) && apps[id]?.caps?.get(cap.id) == true

    /** May Guide explain a screenshot the user says is from [key] (`other` = not in the list; `@camera` = the live camera)? */
    fun canGuide(key: String?): Boolean = when {
        key == "@camera" -> device.liveCamera
        key == "other" -> allowUnlisted
        key.isNullOrEmpty() -> false
        else -> real[key]?.enabled == true
    }

    fun canSpeak(key: String?): Boolean = canGuide(key) && key != "other" && key != null && real[key]?.speak == true

    /**
     * E21: may a reply be spoken aloud on this surface? The practice phone and the camera: yes. A screenshot: only if that app's
     * "speak" permission is on. (A captured window is a screenshot.)
     */
    fun maySpeak(surface: Surface?, appKey: String = ""): Boolean =
        surface == Surface.PHONE || surface == Surface.CAMERA || (surface == Surface.PHOTO && canSpeak(appKey))

    fun enabledIds(registryIds: List<String>): List<String> = registryIds.filter { appEnabled(it) }

    /** The JSON the PWA stores: the same keys, so the golden files compare. */
    fun toJson(): JsonObject = buildJsonObject {
        put("rev", rev)
        put("scannedAt", scannedAt)
        put(
            "practice",
            buildJsonObject {
                for ((id, g) in apps) {
                    put(
                        id,
                        buildJsonObject {
                            put("enabled", g.enabled)
                            put("caps", buildJsonObject { for ((c, v) in g.caps) put(c, v) })
                            put("isNew", g.isNew)
                        },
                    )
                }
            },
        )
        put(
            "real",
            buildJsonObject {
                for ((k, r) in real) {
                    put(
                        k,
                        buildJsonObject {
                            put("name", r.name)
                            put("catalogId", r.catalogId)
                            put("enabled", r.enabled)
                            put("caps", buildJsonObject { put("speak", r.speak) })
                            put("addedAt", numberJson(r.addedAt))
                        },
                    )
                }
            },
        )
        put(
            "device",
            buildJsonObject {
                put("microphone", device.microphone)
                put("camera", device.camera)
                put("liveCamera", device.liveCamera)
                put("screenCapture", device.screenCapture)
            },
        )
        put("allowUnlisted", allowUnlisted)
        if (controls.any) put("controls", controls.toJson())
    }

    companion object {
        /**
         * A permission state read as it is, without cleaning: the gate asks what the stored object says (`appEnabled` of the PWA
         * reads the object it is given). Not an object: null, and the gate then refuses with `perm:policy`. An array is an
         * object with nothing in it.
         */
        fun fromJson(raw: JsonElement?): Permissions? {
            if (raw is JsonArray) return Permissions()
            if (raw !is JsonObject) return null
            val apps = LinkedHashMap<String, AppGrant>()
            (raw["practice"] as? JsonObject)?.forEach { (id, v) ->
                val o = v as? JsonObject ?: return@forEach
                val caps = LinkedHashMap<String, Boolean>()
                (o["caps"] as? JsonObject)?.forEach { (c, cv) -> if (cv.isTrue()) caps[c] = true else if (cv.isFalse()) caps[c] = false }
                apps[id] = AppGrant(o["enabled"].isTrue(), caps, o["isNew"].isTrue())
            }
            val real = LinkedHashMap<String, RealApp>()
            (raw["real"] as? JsonObject)?.forEach { (k, v) ->
                val o = v as? JsonObject ?: return@forEach
                real[k] = RealApp(
                    o["name"].stringOrNull() ?: "",
                    o["catalogId"].stringOrNull(),
                    o["enabled"].isTrue(),
                    (o["caps"] as? JsonObject)?.get("speak").isTrue(),
                    o["addedAt"].finiteNumber() ?: 0.0,
                )
            }
            val d = raw["device"] as? JsonObject
            return Permissions(
                rev = raw["rev"].wholeNumber()?.takeIf { it >= 0 } ?: 0,
                scannedAt = raw["scannedAt"].stringOrNull(),
                apps = apps,
                real = real,
                device = DeviceSwitches(
                    microphone = !d?.get("microphone").isFalse(),
                    camera = !d?.get("camera").isFalse(),
                    liveCamera = d?.get("liveCamera").isTrue(),
                    screenCapture = d?.get("screenCapture").isTrue(),
                ),
                allowUnlisted = raw["allowUnlisted"].isTrue(),
                controls = DeviceControls.fromJson(raw["controls"]),
            )
        }
    }
}

/** `Number.isInteger(v)` for a JSON number, as a Long. */
internal fun JsonElement?.wholeNumber(): Long? {
    val d = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
    return if (d == Math.rint(d) && Math.abs(d) < 9.0e15) d.toLong() else null
}

/** The surfaces of the PWA that the gate and the speak rule tell apart. A device driver passes [PHONE] or none. */
enum class Surface(val id: String) {
    PHONE("phone"), PHOTO("photo"), CAMERA("camera"),
    ;

    companion object {
        fun of(id: String?): Surface? = entries.firstOrNull { it.id == id }
    }
}

/** A JSON number as the golden files write it: an integer when it is one. */
internal fun numberJson(d: Double): JsonElement = when {
    d == 0.0 && 1.0 / d < 0 -> JsonPrimitive(0)
    d == Math.rint(d) && Math.abs(d) < 1e15 -> JsonPrimitive(d.toLong())
    else -> JsonPrimitive(d)
}

private const val MAX_REAL = 60
private val FORBIDDEN_KEYS = setOf("__proto__", "constructor", "prototype")

private fun isSlugKey(k: String): Boolean {
    if (k.isEmpty() || k.length > 40) return false
    fun ok(c: Char) = c in 'a'..'z' || c in '0'..'9'
    if (!ok(k[0])) return false
    return k.all { ok(it) || it == '-' }
}

/** `cleanName`: no control, zero-width or direction characters, single spaces, at most 40 characters. */
internal fun cleanName(s: String?): String {
    val sb = StringBuilder()
    for (ch in s ?: "") {
        val c = ch.code
        val drop = c <= 0x1f || c in 0x7f..0x9f || c in 0x200b..0x200f || c in 0x2028..0x202e || c in 0x2060..0x206f || c == 0xfeff
        if (!drop) sb.append(ch)
    }
    val collapsed = StringBuilder()
    var inSpace = false
    for (ch in sb) {
        if (isJsSpaceInternal(ch.code)) {
            if (!inSpace) collapsed.append(' ')
            inSpace = true
        } else {
            collapsed.append(ch)
            inSpace = false
        }
    }
    return collapsed.toString().trim(' ').take(40)
}

/**
 * The order in which JavaScript lists the keys of an object: integer-like keys first, ascending, then the others as they were
 * added. The 60-app limit of `normalizePermissions` depends on it.
 */
internal fun <V> Map<String, V>.inJsKeyOrder(): List<String> {
    fun index(k: String): Long? = if (k.isNotEmpty() && k.length <= 10 && k.all { it in '0'..'9' } && (k == "0" || k[0] != '0')) k.toLongOrNull()?.takeIf { it < 4294967295L } else null
    val (ints, others) = keys.partition { index(it) != null }
    return ints.sortedBy { index(it) } + others
}

/**
 * Builds a clean permission state from anything. Total: never throws. [registry] says which apps and capabilities exist;
 * everything else is dropped (js/permissions.js `normalizePermissions`).
 */
fun normalizePermissions(raw: JsonElement?, registry: PracticeRegistry): Permissions {
    if (raw !is JsonObject) return Permissions()
    val rev = raw["rev"].wholeNumber()?.takeIf { it >= 0 } ?: 0
    val scannedAt = raw["scannedAt"].stringOrNull()?.take(40)
    val prac = raw["practice"] as? JsonObject ?: JsonObject(emptyMap())
    val apps = LinkedHashMap<String, AppGrant>()
    for (id in registry.ids) {
        val r = prac[id] as? JsonObject ?: continue
        val enabled = r["enabled"].isTrue()
        val rc = r["caps"] as? JsonObject ?: JsonObject(emptyMap())
        val caps = LinkedHashMap<String, Boolean>()
        for (c in registry.appCaps.getValue(id)) caps[c.id] = enabled && rc[c.id].isTrue()
        apps[id] = AppGrant(enabled, caps, r["isNew"].isTrue())
    }
    val realIn = raw["real"] as? JsonObject ?: JsonObject(emptyMap())
    val real = LinkedHashMap<String, RealApp>()
    var n = 0
    for (key in realIn.inJsKeyOrder()) {
        if (n >= MAX_REAL) break
        if (key in FORBIDDEN_KEYS || !isSlugKey(key)) continue
        val r = realIn[key] as? JsonObject ?: continue
        val name = cleanName(r["name"].jsString())
        if (name.isEmpty()) continue
        val cat = r["catalogId"].stringOrNull()?.takeIf { id -> registry.realCatalog.any { it.id == id } }
        val enabled = r["enabled"].isTrue()
        real[key] = RealApp(name, cat, enabled, enabled && (r["caps"] as? JsonObject)?.get("speak").isTrue(), r["addedAt"].finiteNumber() ?: 0.0)
        n++
    }
    val dev = raw["device"] as? JsonObject
    return Permissions(
        rev = rev,
        scannedAt = scannedAt,
        apps = apps,
        real = real,
        device = DeviceSwitches(
            microphone = !dev?.get("microphone").isFalse(),
            camera = !dev?.get("camera").isFalse(),
            liveCamera = dev?.get("liveCamera").isTrue(),
            screenCapture = dev?.get("screenCapture").isTrue(),
        ),
        allowUnlisted = raw["allowUnlisted"].isTrue(),
    )
}
