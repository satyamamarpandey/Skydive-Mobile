package dev.updraft.core.device

import dev.updraft.core.commands.quote
import dev.updraft.core.policy.DeviceCap

/**
 * A device action that is built into an `Intent`: a hand-off (another app's screen, filled in) or a clock action. Both are one fixed template per
 * member, chosen by the person's own words, filled only with typed fields that [Slots] validated. The one class that turns an [LaunchCall] into an
 * `Intent` is `AndroidDeviceControls` in the app (invariant C-1, I10a).
 */
sealed interface LaunchCall : DeviceCall

/** Which page of Android's settings a `device settings` line shows. The list is the whole list (spec 5.3): the home page and the app list are not on it. */
enum class SettingsPage(val word: String, val label: String) {
    WIFI("wifi", "Wi-Fi"), BLUETOOTH("bluetooth", "Bluetooth"), DISPLAY("display", "display"), SOUND("sound", "sound"), AIRPLANE("airplane", "airplane mode"),
    BATTERY("battery", "battery saver"), LOCATION("location", "location"), NETWORK("network", "mobile network"), DATA("data", "data usage"), NFC("nfc", "NFC"),
    DATE("date", "date and time"), LANGUAGE("language", "language"), STORAGE("storage", "storage"), NIGHTLIGHT("nightlight", "night light"), CAST("cast", "cast"),
    DND("dnd", "Do Not Disturb"),
    ;

    companion object {
        fun of(word: String): SettingsPage? = entries.firstOrNull { it.word == word }
    }
}

/** Which system panel a `device panel` line shows (`Settings.Panel`, API 29). */
enum class PanelKind(val word: String, val label: String) {
    INTERNET("internet", "internet"), WIFI("wifi", "Wi-Fi"), VOLUME("volume", "volume"), NFC("nfc", "NFC"),
    ;

    companion object {
        fun of(word: String): PanelKind? = entries.firstOrNull { it.word == word }
    }
}

/**
 * The hand-offs of docs/PHONE-COVERAGE-SPEC.md 5.3: open another app's own screen with the person's words filled in, and end the run. Nothing here
 * commits: nothing is called, sent, saved or bought. A member has typed fields and no `Intent`, no `Uri`, no action string and no package.
 */
sealed interface HandOff : LaunchCall {
    override val cap: DeviceCap get() = DeviceCap.HANDOFF

    /** The id of the catalogue row, as the coverage fixture and the audit log write it. */
    val id: String

    /** The typed fields, in order, as strings (the coverage fixture compares them). Never put in the audit log. */
    val slots: Map<String, String>

    /** `device web`, and a `device search` for words that read as a web address: when the utterance was spoken, it asks first (rule 8 of 5.3). */
    val spokenConfirms: Boolean get() = false

    override val announce: String? get() = plain
    override val audit: String get() = "Hand-off: $id"

    data class Dial(val digits: String) : HandOff {
        override val id get() = "dial"
        override val slots get() = mapOf("digits" to digits)
        override val line get() = "device dial ${quote(digits)}"
        override val plain get() = "Opening the dialer with $digits"
    }

    data class MapPlace(val query: String) : HandOff {
        override val id get() = "map"
        override val slots get() = mapOf("query" to query)
        override val line get() = "device map ${quote(query)}"
        override val plain get() = "Showing $query on the map"
    }

    data class Navigate(val query: String) : HandOff {
        override val id get() = "navigate"
        override val slots get() = mapOf("query" to query)
        override val line get() = "device navigate ${quote(query)}"
        override val plain get() = "Getting directions to $query"
    }

    data class Search(val query: String) : HandOff {
        override val id get() = "search"
        override val slots get() = mapOf("query" to query)

        /** Words that read as a web address may be opened, not searched, by the browser that takes them: spoken, they ask first like `device web` (rule 8). */
        override val spokenConfirms get() = Slots.readsAsAddress(query)
        override val line get() = "device search ${quote(query)}"
        override val plain get() = "Searching the web for $query"
    }

    data class Web(val host: String) : HandOff {
        override val id get() = "web"
        override val slots get() = mapOf("host" to host)
        override val spokenConfirms get() = true
        override val line get() = "device web ${quote(host)}"
        override val plain get() = "Opening $host"
    }

    data class Play(val query: String) : HandOff {
        override val id get() = "play"
        override val slots get() = mapOf("query" to query)
        override val line get() = "device play ${quote(query)}"
        override val plain get() = "Playing $query"
    }

    data class Camera(val video: Boolean) : HandOff {
        override val id get() = "camera"
        override val slots get() = mapOf("mode" to if (video) "video" else "photo")
        override val line get() = "device camera ${if (video) "video" else "photo"}"
        override val plain get() = if (video) "Opening the camera in video mode" else "Opening the camera"
    }

    data object Alarms : HandOff {
        override val id get() = "alarms"
        override val slots get() = emptyMap<String, String>()
        override val line get() = "device alarms"
        override val plain get() = "Showing your alarms"
    }

    data object Timers : HandOff {
        override val id get() = "timers"
        override val slots get() = emptyMap<String, String>()
        override val line get() = "device timers"
        override val plain get() = "Showing your timers"
    }

    data class Settings(val page: SettingsPage) : HandOff {
        override val id get() = "settings"
        override val slots get() = mapOf("page" to page.word)
        override val line get() = "device settings ${page.word}"
        override val plain get() = "Opening the ${page.label} settings page"
    }

    data class Panel(val which: PanelKind) : HandOff {
        override val id get() = "panel"
        override val slots get() = mapOf("which" to which.word)
        override val line get() = "device panel ${which.word}"
        override val plain get() = "Opening the ${which.label} panel"
    }

    data class Sms(val digits: String, val text: String) : HandOff {
        override val id get() = "sms"
        override val slots get() = mapOf("digits" to digits, "text" to text)
        override val line get() = "device sms ${quote(digits)} ${quote(text)}"
        override val plain get() = "Starting a message to $digits"
    }

    data class Email(val address: String, val subject: String?) : HandOff {
        override val id get() = "email"
        override val slots get() = buildMap { put("address", address); subject?.let { put("subject", it) } }
        override val line get() = "device email ${quote(address)}" + (subject?.let { " ${quote(it)}" } ?: "")
        override val plain get() = "Starting an email to $address"
    }

    data class Event(val title: String, val at: EventWhen?) : HandOff {
        override val id get() = "event"
        override val slots get() = buildMap { put("title", title); at?.let { put("time", it.text) } }
        override val line get() = "device event ${quote(title)}" + (at?.let { " ${quote(it.text)}" } ?: "")
        override val plain get() = "Starting a new event: $title"
    }

    data class Contact(val name: String, val digits: String?) : HandOff {
        override val id get() = "contact"
        override val slots get() = buildMap { put("name", name); digits?.let { put("digits", it) } }
        override val line get() = "device contact ${quote(name)}" + (digits?.let { " ${quote(it)}" } ?: "")
        override val plain get() = "Starting a new contact: $name"
    }

    companion object {
        /** Reads a hand-off line: [action] is the word after `device`, [rest] the unquoted words after it, [quoted] the quoted strings in order. Null when [action] is not a hand-off. */
        fun parse(action: String, rest: List<String>, quoted: List<String>): DeviceCall.Companion.Parsed? {
            fun bad(why: String) = DeviceCall.Companion.Parsed.Bad(why)
            fun ok(h: HandOff) = DeviceCall.Companion.Parsed.Ok(h)
            fun one(): String? = if (rest.isEmpty() && quoted.size == 1) quoted[0] else null
            return when (action) {
                "dial" -> ok(Dial(Slots.digits(one()) ?: return bad("device dial needs one number")))
                "map" -> ok(MapPlace(Slots.text(one()) ?: return bad("device map needs one place")))
                "navigate" -> ok(Navigate(Slots.text(one()) ?: return bad("device navigate needs one place")))
                "search" -> ok(Search(Slots.query(one()) ?: return bad("device search needs one query that is not a web address")))
                "play" -> ok(Play(Slots.text(one()) ?: return bad("device play needs one query")))
                "web" -> ok(Web(Slots.host(one()) ?: return bad("device web needs one host name")))
                "camera" -> if (quoted.isEmpty() && rest.size == 1 && (rest[0] == "photo" || rest[0] == "video")) ok(Camera(rest[0] == "video")) else bad("device camera needs photo or video")
                "alarms" -> if (rest.isEmpty() && quoted.isEmpty()) ok(Alarms) else bad("device alarms takes nothing")
                "timers" -> if (rest.isEmpty() && quoted.isEmpty()) ok(Timers) else bad("device timers takes nothing")
                "settings" -> if (quoted.isEmpty() && rest.size == 1) SettingsPage.of(rest[0])?.let { ok(Settings(it)) } ?: bad("device settings: no such page") else bad("device settings needs one page")
                "panel" -> if (quoted.isEmpty() && rest.size == 1) PanelKind.of(rest[0])?.let { ok(Panel(it)) } ?: bad("device panel: no such panel") else bad("device panel needs one panel")
                "sms" -> {
                    if (rest.isNotEmpty() || quoted.size != 2) return bad("device sms needs a number and a text")
                    ok(Sms(Slots.digits(quoted[0]) ?: return bad("device sms: not a number"), Slots.text(quoted[1]) ?: return bad("device sms: the text is empty or too long")))
                }
                "email" -> {
                    if (rest.isNotEmpty() || quoted.size !in 1..2) return bad("device email needs an address and maybe a subject")
                    val a = Slots.address(quoted[0]) ?: return bad("device email: not an address")
                    val s = quoted.getOrNull(1)?.let { Slots.text(it) ?: return bad("device email: the subject is empty or too long") }
                    ok(Email(a, s))
                }
                "event" -> {
                    if (rest.isNotEmpty() || quoted.size !in 1..2) return bad("device event needs a title and maybe a time")
                    val title = Slots.text(quoted[0]) ?: return bad("device event: the title is empty or too long")
                    val at = quoted.getOrNull(1)?.let { EventWhen.parse(it) ?: return bad("device event: not a time") }
                    ok(Event(title, at))
                }
                "contact" -> {
                    if (rest.isNotEmpty() || quoted.size !in 1..2) return bad("device contact needs a name and maybe a number")
                    val n = Slots.name(quoted[0]) ?: return bad("device contact: not a name")
                    val d = quoted.getOrNull(1)?.let { Slots.digits(it) ?: return bad("device contact: not a number") }
                    ok(Contact(n, d))
                }
                else -> null
            }
        }
    }
}
