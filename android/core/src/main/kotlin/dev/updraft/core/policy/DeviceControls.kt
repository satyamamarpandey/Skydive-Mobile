package dev.updraft.core.policy

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The groups of device actions the person can switch on (docs/PHONE-COVERAGE-SPEC.md 5.2). They belong to no app, so they do not extend [Cap]
 * (which is ported from the PWA with golden parity). Every group is off until the person turns it on, by touch, in Updraft's own screen. Only
 * the groups whose actions are built are here (`modes`, phase C9, is not): an unknown name in a stored file is dropped, never switched on.
 */
enum class DeviceCap(val id: String) {
    /** Media, ring and alarm volume; mute; media keys. */
    SOUND("sound"),

    /** The torch. */
    LIGHT("light"),

    /** Opening another app's screen filled in with the person's words: dialer, maps, web search, a site, camera, a settings page, message and email drafts, calendar and contact drafts. Commits nothing. */
    HANDOFF("handoff"),

    /** Creating an alarm or a timer without showing the clock app; dismissing and snoozing the one that rings. */
    CLOCK("clock"),

    /** The shade, quick settings, recents, all apps, the previous app, split screen and lock. */
    SYSTEM("system"),

    /** Answering and ending a call. The one high-tier group: answering always confirms. */
    CALLS("calls"),
    ;

    companion object {
        fun of(id: String?): DeviceCap? = entries.firstOrNull { it.id == id }
    }
}

/** Which [DeviceCap] groups are on. Immutable: a change is a new [Permissions] with a new `rev`, so a token issued before it is dead (spec 5.2 rule 2). */
data class DeviceControls(val on: Set<DeviceCap> = emptySet()) {
    fun has(cap: DeviceCap): Boolean = cap in on

    val any: Boolean get() = on.isNotEmpty()

    fun with(cap: DeviceCap, enabled: Boolean): DeviceControls = DeviceControls(if (enabled) on + cap else on - cap)

    /**
     * `{"sound": true}`: only the groups that are on, so a state with nothing on writes exactly what it wrote before this existed (the golden files
     * of the permission model compare the whole object).
     */
    fun toJson(): JsonObject = JsonObject(DeviceCap.entries.filter { it in on }.associate { it.id to JsonPrimitive(true) })

    companion object {
        /** Read as it is: only a boolean `true` for a known group switches it on; anything else is off. */
        fun fromJson(raw: JsonElement?): DeviceControls {
            val o = raw as? JsonObject ?: return DeviceControls()
            return DeviceControls(DeviceCap.entries.filter { cap -> (o[cap.id] as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } == true }.toSet())
        }
    }
}
