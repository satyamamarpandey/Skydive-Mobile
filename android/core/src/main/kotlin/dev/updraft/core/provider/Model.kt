package dev.updraft.core.provider

import dev.updraft.core.driver.Frame
import kotlinx.coroutines.flow.Flow

/** One turn of the conversation sent to a model. Only `user` and `assistant`; the system prompt travels separately. */
data class Message(val role: String, val content: String)

/** What the planner asks a model for. [image] is attached to the last user message. */
class ModelRequest(
    val system: String,
    val messages: List<Message>,
    val image: Frame? = null,
    val maxTokens: Int = 800,
)

/**
 * The planner's only dependency on a model: a stream of text chunks. Providers implement it over HTTP (A5), tests over a
 * script. Output is untrusted whatever produced it.
 */
fun interface ModelStream {
    fun stream(req: ModelRequest): Flow<String>
}
