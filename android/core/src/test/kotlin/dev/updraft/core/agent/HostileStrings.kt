package dev.updraft.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `tests/fixtures/hostile-strings.mjs` as data (the resource was written from it by
 * `node --input-type=module -e "import {ALL_HOSTILE,HOSTILE} from './tests/fixtures/hostile-strings.mjs'; ..."`).
 */
object HostileStrings {
    private val root: JsonObject = Json.parseToJsonElement(
        HostileStrings::class.java.getResourceAsStream("/hostile-strings.json")!!.readBytes().toString(Charsets.UTF_8),
    ).jsonObject
    val all: List<String> = (root["all"] as JsonArray).map { it.jsonPrimitive.content }
    val groups: Map<String, List<String>> = root["groups"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } }
}
