package dev.updraft.core.policy

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.driver.ScreenKind
import dev.updraft.core.text.isTruthy
import dev.updraft.core.text.jsString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The model view of a raw screen (`viewScreen` of js/permissions.js, over a typed [Screen] and any [AppRegistry]). Pure. The
 * model only ever gets this, never the raw screen. Element ids are not renumbered. An app that is off is blocked and shows no
 * element; without `read` every `sens` row loses its name and value; the launcher shows only apps that are on. A null policy
 * (it could not be read) fails closed: nothing is enabled.
 *
 * The observe verbs `waitfor`, `expect` and `look` compare against this view only (A3 carry-over), never the raw tree: use
 * [namesOnScreen] for that.
 */
object ModelView {
    fun of(raw: Screen, p: Permissions?, registry: AppRegistry): Screen {
        if (raw.kind == ScreenKind.PHOTO) return raw
        val front = raw.appId.ifEmpty { HOME }
        fun on(id: String) = p?.appEnabled(id) == true
        if (front != HOME && !on(front)) return raw.copy(app = registry.label(front), blocked = true, elements = emptyList())
        if (front == HOME) {
            return raw.copy(elements = raw.elements.filter { e -> !e.json["opens"].isTruthy() || on(e.json["opens"].jsString() ?: "") })
        }
        if (p != null && p.can(registry, front, Cap.READ)) return raw
        return raw.copy(
            app = registry.label(front),
            redacted = true,
            elements = raw.elements.map { e ->
                if (!e.json["sens"].isTruthy()) {
                    e
                } else {
                    Element(
                        buildJsonObject {
                            for ((k, v) in e.json) if (k != "value" && k != "name") put(k, v)
                            put("name", JsonPrimitive("[hidden]"))
                            put("hidden", JsonPrimitive(true))
                        },
                    )
                }
            },
        )
    }

    /** The visible names of a model view: what `waitfor` and `expect` may compare with. Hidden rows have no name to match. */
    fun namesOnScreen(view: Screen): List<String> =
        if (view.blocked || view.kind == ScreenKind.PHOTO) emptyList()
        else view.elements.filter { !it.json["hidden"].isTruthy() }.map { it.name }.filter { it.isNotEmpty() }
}
