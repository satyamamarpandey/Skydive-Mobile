package dev.updraft.core.screen

import dev.updraft.core.commands.Element
import dev.updraft.core.driver.Screen
import dev.updraft.core.policy.DeviceWorld
import dev.updraft.core.prompt.formatElements
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Test support: the recorded screens and the phone they are read on (`android/screens/`). */
object ScreenFx {
    val dir: File = File(System.getProperty("updraft.repoRoot") ?: "..", "android/screens").let { if (it.isDirectory) it else File("../screens") }
    val goldenDir: File get() = File(dir, "golden")

    val world: DeviceWorld by lazy { RecordedScreens.world(File(dir, "context.json").readText()) }

    fun ids(): List<String> = dir.listFiles { f -> f.extension == "json" && f.name != "context.json" }!!.map { it.nameWithoutExtension }.sorted()

    fun screen(id: String): RecordedScreen = RecordedScreens.parse(File(dir, "$id.json").readText())

    fun reader(rs: RecordedScreen, w: DeviceWorld? = world, budget: ReaderBudget = ReaderBudget(cacheMillis = 0), labeller: NodeLabeller = NodeLabeller(profiles = AppProfiles.load())) =
        ScreenReader(rs.windows, { w }, rs.state, labeller, budget)

    fun read(id: String, w: DeviceWorld? = world): Screen = reader(screen(id), w).read().screen

    private val SHOWN = setOf("id", "role", "name", "x", "y", "w", "h", "app", "value", "checked", "focused", "disabled", "dialog", "hidden")

    /** The golden text of one table: header, the model-facing lines, and under each line the other fields of the row. */
    fun render(s: Screen): String = buildString {
        append("app: ").append(s.app).append(" (").append(s.appId.ifEmpty { "-" }).append(")\n")
        append("size: ").append(s.width.toInt()).append('x').append(s.height.toInt()).append('\n')
        append("flags:")
        if (s.credential) append(" credential")
        if (s.truncated) append(" truncated")
        if (s.blocked) append(" blocked")
        if (s.redacted) append(" redacted")
        append('\n')
        append("rows: ").append(s.elements.size).append('\n')
        val lines = formatElements(s.elements).lines()
        for ((i, e) in s.elements.withIndex()) {
            append(lines[i]).append('\n')
            val rest = extras(e)
            if (rest.isNotEmpty()) append("    ").append(rest).append('\n')
        }
    }

    private fun extras(e: Element): String {
        val j: JsonObject = e.json
        return j.entries.filter { it.key !in SHOWN }.sortedBy { it.key }.joinToString(" ") { (k, v) ->
            if (v is JsonPrimitive && v.content == "true") k else "$k=${v.toString()}"
        }
    }
}
