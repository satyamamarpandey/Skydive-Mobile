package dev.updraft.core.policy

import dev.updraft.core.data.SharedData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.boolean

/** The capabilities of an app (ARCHITECTURE.md 5.2, spec 6.1). On a real phone every app "offers" every one of them. */
enum class Cap(val id: String) {
    READ("read"), ACT("act"), SETTINGS("settings"), SEND("send"), CALL("call"), DELETE("delete"), PAY("pay"), CAMERA("camera"),
    MICROPHONE("microphone"),
    ;

    companion object {
        private val byId: Map<String, Cap> = entries.associateBy { it.id }

        /** The capability with this wire id, or null (a risk label the gate does not know is not a capability). */
        fun of(id: String?): Cap? = if (id == null) null else byId[id]
    }
}

/** What the permission panel shows for one capability (`CAPS` in js/apps.js). */
data class CapInfo(val label: String, val desc: String, val confirms: Boolean, val tier: String) {
    val highRisk: Boolean get() = tier == "high"
}

/** The text of the capabilities, read from `shared/data/practice-apps.json` (N3: data is exported, not copied). */
object Caps {
    val info: Map<Cap, CapInfo> by lazy {
        val caps = Json.parseToJsonElement(SharedData.text("practice-apps.json")).jsonObject["caps"]!!.jsonObject
        val out = LinkedHashMap<Cap, CapInfo>()
        for (c in Cap.entries) {
            val o = caps.getValue(c.id).jsonObject
            out[c] = CapInfo(
                o["label"]!!.jsonPrimitive.content,
                o["desc"]!!.jsonPrimitive.content,
                o["confirms"]!!.jsonPrimitive.boolean,
                o["tier"]!!.jsonPrimitive.content,
            )
        }
        check(caps.keys == Cap.entries.map { it.id }.toSet()) { "practice-apps.json lists capabilities the core does not know" }
        out
    }

    fun label(cap: Cap): String = info.getValue(cap).label

    /** `HIGH_RISK`: the capabilities that need a confirmation every time. */
    val highRisk: Set<Cap> by lazy { info.filterValues { it.highRisk }.keys }
}

/** How much the user's app list trusts an app (spec 6.2). The practice apps are all [NORMAL]. */
enum class AppCategory { NORMAL, SENSITIVE, PROTECTED }
