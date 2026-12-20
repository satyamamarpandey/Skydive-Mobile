package dev.updraft.core.workflow

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** The shared fixtures of `shared/fixtures/workflows/` (the same files the iPhone controller tests against) and a few builders. */
object WorkflowFixtures {
    val dir = File(System.getProperty("updraft.repoRoot") ?: "..", "shared/fixtures/workflows")

    fun cases(file: String): List<JsonObject> = Json.parseToJsonElement(File(dir, file).readText(Charsets.UTF_8)).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }

    fun str(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun workflow(o: JsonObject): Workflow = Workflow(
        id = o["id"]!!.jsonPrimitive.content, name = o["name"]!!.jsonPrimitive.content, createdAt = o["createdAt"]!!.jsonPrimitive.long,
        imported = o["imported"]!!.jsonPrimitive.boolean, platform = WorkflowPlatform.of(o["platform"]!!.jsonPrimitive.content)!!,
        inputs = o["inputs"]!!.jsonArray.map { WorkflowInput(it.jsonObject["key"]!!.jsonPrimitive.content, it.jsonObject["label"]!!.jsonPrimitive.content) },
        steps = o["steps"]!!.jsonArray.map { WorkflowStep(it.jsonObject["app"]!!.jsonPrimitive.content, it.jsonObject["line"]!!.jsonPrimitive.content) },
    )

    /** A workflow with the one input `name`, as the line cases use it. */
    fun withLine(line: String): Workflow = Workflow("wf-1", "Test", 1_700_000_000_000, false, WorkflowPlatform.IOS, listOf(WorkflowInput("name", "Name")), listOf(WorkflowStep("notes", line)))

    fun valuesOf(o: JsonElement): Map<String, String> = (o as JsonObject).mapValues { it.value.jsonPrimitive.content }

    @Suppress("unused") fun count(a: JsonElement): Int = (a as JsonArray).size

    @Suppress("unused") fun intOf(o: JsonObject, k: String): Int = o[k]!!.jsonPrimitive.int
}

/** A tiny workflow of the person's own for the tests that are not about the format. */
fun wf(vararg steps: Pair<String, String>, inputs: List<WorkflowInput> = emptyList(), name: String = "Test", id: String = "wf-1", imported: Boolean = false, platform: WorkflowPlatform = WorkflowPlatform.ANDROID): Workflow =
    Workflow(id, name, 1_700_000_000_000, imported, platform, inputs, steps.map { WorkflowStep(it.first, it.second) })
