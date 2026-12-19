package dev.updraft.core.provider

import dev.updraft.core.driver.Frame
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A request field to add; a null value means "omit this field" (JavaScript's `undefined`). */
typealias Hints = Map<String, Hint>

class Hint(val value: JsonElement?, val nested: Map<String, Hint>? = null)

private fun obj(vararg p: Pair<String, JsonElement>) = JsonObject(p.toMap())
private fun s(v: String) = JsonPrimitive(v)

/**
 * Extra request-body fields that make a model answer sooner, decided by model id (js/providers.js `speedHints`, same table).
 * A null value means "omit this field". One level of nesting is merged into what the body already has.
 */
fun speedHints(provider: String, model: String?): Map<String, JsonElement?> {
    val m = model ?: ""
    return when (provider) {
        "anthropic" ->
            if (Regex("haiku").containsMatchIn(m)) mapOf("thinking" to obj("type" to s("disabled"))) else mapOf("output_config" to obj("effort" to s("low")))
        "gemini" ->
            if (Regex("^gemini-2\\.5-flash").containsMatchIn(m)) mapOf("generationConfig" to obj("thinkingConfig" to obj("thinkingBudget" to JsonPrimitive(0)))) else emptyMap()
        "openai" -> when {
            Regex("^gpt-5").containsMatchIn(m) -> mapOf("reasoning_effort" to s("minimal"), "temperature" to null)
            Regex("^o[0-9]").containsMatchIn(m) -> mapOf("reasoning_effort" to s("low"), "temperature" to null)
            else -> emptyMap()
        }
        else -> emptyMap()
    }
}

/** A body with the hints merged in; `null` hints remove the field, an object merges one level into an existing object. */
fun withHints(body: JsonObject, hints: Map<String, JsonElement?>?): JsonObject {
    if (hints.isNullOrEmpty()) return body
    val out = LinkedHashMap<String, JsonElement>(body)
    for ((k, v) in hints) {
        when {
            v == null -> out.remove(k)
            v is JsonObject && out[k] is JsonObject -> out[k] = JsonObject((out[k] as JsonObject) + v)
            else -> out[k] = v
        }
    }
    return JsonObject(out)
}

/** The wire request: where to POST, with which headers, and the body before speed hints. */
class WireRequest(val url: String, val headers: Map<String, String>, val body: JsonObject, val hintKey: String, val hints: Map<String, JsonElement?>)

private val DATA_URL = Regex("^data:([^;]+);base64,(.*)$", RegexOption.DOT_MATCHES_ALL)

private fun splitDataUrl(f: Frame): Pair<String, String>? = DATA_URL.matchEntire(f.dataUrl)?.let { it.groupValues[1] to it.groupValues[2] }

/** Builds the request for a provider (js/providers.js `streamInner`, for the native catalog). Pure: no key leaves this function except in a header. */
object Requests {
    fun build(cfg: ProviderConfig, endpoint: Endpoint, req: ModelRequest): WireRequest {
        val spec = Catalog.spec(cfg.provider)
        val model = cfg.model.ifEmpty { spec.defaultModel }
        if (model.isEmpty()) throw ProviderException(if (cfg.provider == ProviderId.AZURE) "Enter the deployment name first." else "Choose a model first.")
        if (!HostRules.validModel(cfg.provider, model)) throw ProviderException("That model name is not valid.")
        if (spec.needsKey && cfg.key.isEmpty()) throw ProviderException("${spec.label} needs an API key. Add it in Settings.")
        val maxTokens = if (req.maxTokens > 0) req.maxTokens else 800
        return when (spec.family) {
            Family.ANTHROPIC -> anthropic(cfg, endpoint, req, model, maxTokens)
            Family.GEMINI -> gemini(cfg, endpoint, req, model, maxTokens)
            Family.OPENAI_COMPAT -> openAi(cfg, spec, endpoint, req, model, maxTokens)
        }
    }

    private fun anthropic(cfg: ProviderConfig, e: Endpoint, req: ModelRequest, model: String, maxTokens: Int): WireRequest {
        val last = req.messages.lastIndex
        val messages = buildJsonArray {
            req.messages.forEachIndexed { i, m ->
                val img = if (i == last && req.image != null && m.role == "user") splitDataUrl(req.image) else null
                add(
                    buildJsonObject {
                        put("role", m.role)
                        if (img != null) {
                            put(
                                "content",
                                buildJsonArray {
                                    add(buildJsonObject { put("type", "image"); put("source", buildJsonObject { put("type", "base64"); put("media_type", img.first); put("data", img.second) }) })
                                    add(buildJsonObject { put("type", "text"); put("text", m.content) })
                                },
                            )
                        } else {
                            put("content", m.content)
                        }
                    },
                )
            }
        }
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            // The static system prompt is first and never changes within a session, so the provider can cache it (spec 4.10).
            put("system", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", req.system); put("cache_control", buildJsonObject { put("type", "ephemeral") }) }) })
            put("messages", messages)
            put("stream", true)
        }
        return WireRequest(
            "${e.base}/messages",
            mapOf("content-type" to "application/json", "x-api-key" to cfg.key, "anthropic-version" to Catalog.ANTHROPIC_VERSION),
            body, "anthropic:$model", speedHints("anthropic", model),
        )
    }

    private fun gemini(cfg: ProviderConfig, e: Endpoint, req: ModelRequest, model: String, maxTokens: Int): WireRequest {
        val last = req.messages.lastIndex
        val contents = buildJsonArray {
            req.messages.forEachIndexed { i, m ->
                add(
                    buildJsonObject {
                        put("role", if (m.role == "assistant") "model" else "user")
                        put(
                            "parts",
                            buildJsonArray {
                                val img = if (i == last && req.image != null && m.role == "user") splitDataUrl(req.image) else null
                                if (img != null) add(buildJsonObject { put("inline_data", buildJsonObject { put("mime_type", img.first); put("data", img.second) }) })
                                add(buildJsonObject { put("text", m.content) })
                            },
                        )
                    },
                )
            }
        }
        val base = e.base.trimEnd('/')
        val encodedModel = java.net.URLEncoder.encode(model, Charsets.UTF_8).replace("+", "%20")
        val full = "$base/models/$encodedModel:streamGenerateContent?alt=sse"
        val body = buildJsonObject {
            put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", req.system) }) }) })
            put("contents", contents)
            put("generationConfig", buildJsonObject { put("maxOutputTokens", maxTokens); put("temperature", 0.2) })
        }
        return WireRequest(full, mapOf("content-type" to "application/json", "x-goog-api-key" to cfg.key), body, "gemini:$model", speedHints("gemini", model))
    }

    private fun openAi(cfg: ProviderConfig, spec: ProviderSpec, e: Endpoint, req: ModelRequest, model: String, maxTokens: Int): WireRequest {
        val last = req.messages.lastIndex
        val messages = buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", req.system) })
            req.messages.forEachIndexed { i, m ->
                add(
                    buildJsonObject {
                        put("role", m.role)
                        if (i == last && req.image != null && m.role == "user") {
                            put(
                                "content",
                                buildJsonArray {
                                    add(buildJsonObject { put("type", "text"); put("text", m.content) })
                                    add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", req.image.dataUrl) }) })
                                },
                            )
                        } else {
                            put("content", m.content)
                        }
                    },
                )
            }
        }
        val headers = LinkedHashMap<String, String>()
        headers["content-type"] = "application/json"
        val sendKey = cfg.key.isNotEmpty() && (cfg.provider != ProviderId.LAN || cfg.lanSendKey)
        if (sendKey) {
            if (cfg.provider == ProviderId.AZURE) headers["api-key"] = cfg.key else headers["authorization"] = "Bearer ${cfg.key}"
        }
        if (cfg.provider == ProviderId.OPENROUTER) headers["x-title"] = "Updraft"
        val body = buildJsonObject {
            put("model", model)
            put("messages", messages)
            put("stream", true)
            put("temperature", 0.2)
            put(spec.completionTokensField, maxTokens)
        }
        val hintProvider = if (cfg.provider == ProviderId.OPENAI) "openai" else cfg.provider.id
        return WireRequest("${e.base}/chat/completions", headers, body, "${cfg.provider.id}:$model", speedHints(hintProvider, model))
    }
}

/** What one parsed stream event holds. */
sealed interface StreamEvent {
    data class Text(val text: String) : StreamEvent
    data class Failure(val message: String) : StreamEvent
    data object Done : StreamEvent
    data object Ignore : StreamEvent
}

/** Reads one `data:` payload of a provider's stream. A payload that is not JSON is ignored, as in the PWA. */
object StreamParser {
    private val json = kotlinx.serialization.json.Json

    private fun parse(data: String): JsonObject? = try { json.parseToJsonElement(data) as? JsonObject } catch (_: Exception) { null }

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun parse(family: Family, data: String): StreamEvent {
        if (family == Family.OPENAI_COMPAT && data == "[DONE]") return StreamEvent.Done
        val j = parse(data) ?: return StreamEvent.Ignore
        return when (family) {
            Family.ANTHROPIC -> when (str(j["type"])) {
                "content_block_delta" -> str((j["delta"] as? JsonObject)?.get("text"))?.takeIf { it.isNotEmpty() }?.let { StreamEvent.Text(it) } ?: StreamEvent.Ignore
                "error" -> StreamEvent.Failure(str((j["error"] as? JsonObject)?.get("message")) ?: "Anthropic stream error")
                else -> StreamEvent.Ignore
            }
            Family.GEMINI -> {
                val parts = ((((j["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray) ?: JsonArray(emptyList())
                val text = parts.joinToString("") { str((it as? JsonObject)?.get("text")) ?: "" }
                if (text.isNotEmpty()) StreamEvent.Text(text) else StreamEvent.Ignore
            }
            Family.OPENAI_COMPAT -> {
                val err = j["error"]
                if (err != null && err != JsonNull) return StreamEvent.Failure(str((err as? JsonObject)?.get("message")) ?: "stream error")
                val delta = (((j["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("delta") as? JsonObject)
                str(delta?.get("content"))?.takeIf { it.isNotEmpty() }?.let { StreamEvent.Text(it) } ?: StreamEvent.Ignore
            }
        }
    }
}

/** `{"error": {"message": ...}}`, `{"message": ...}` or the first 200 characters of the body: what a failed response says. */
fun errorDetail(body: String): String {
    val j = try { kotlinx.serialization.json.Json.parseToJsonElement(body) } catch (_: Exception) { null }
    if (j is JsonObject) {
        val m = ((j["error"] as? JsonObject)?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: (j["message"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return m ?: j.toString().take(200)
    }
    return body.take(200)
}

fun failureMessage(host: String, status: Int, body: String, key: String?): String {
    val detail = errorDetail(body)
    val hint = when (status) {
        401, 403 -> " Check the key in Settings."
        429 -> " Rate limited; try again shortly."
        else -> ""
    }
    return redact("$host answered $status${if (detail.isNotEmpty()) ": $detail" else ""}.$hint", key)
}
