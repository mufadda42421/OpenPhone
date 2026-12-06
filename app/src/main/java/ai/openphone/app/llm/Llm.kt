package ai.openphone.app.llm

/** Neutral message model exchanged with the model provider. */
data class ApiMessage(
    val role: String, // "user" | "assistant" | "tool"
    val content: String,
    val toolCalls: List<ApiToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
)

data class ApiToolCall(
    val id: String,
    val name: String,
    val arguments: String, // raw JSON string
)

data class ToolSpec(
    val name: String,
    val description: String,
    val parametersJson: String, // JSON Schema object as a string
)

sealed interface StreamEvent {
    data class TextDelta(val text: String) : StreamEvent
    data class ToolCall(val id: String, val name: String, val argumentsJson: String) : StreamEvent
    data class Done(val stopReason: String?) : StreamEvent
    data class Failure(val message: String) : StreamEvent
}

interface LlmClient {
    /** Streams a completion. Implementations must emit exactly one Done or Failure at the end. */
    fun chatStream(
        systemPrompt: String,
        messages: List<ApiMessage>,
        tools: List<ToolSpec>,
        maxTokens: Int,
    ): kotlinx.coroutines.flow.Flow<StreamEvent>

    /** Fetches the models currently available on the provider's API. Throws on failure. */
    suspend fun listModels(): List<String>
}
