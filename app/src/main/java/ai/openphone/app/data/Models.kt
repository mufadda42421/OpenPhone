package ai.openphone.app.data

enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

data class Project(
    val id: Long,
    val name: String,
    val path: String,
    val createdAt: Long,
)

data class Session(
    val id: Long,
    val projectId: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

data class ToolCallData(
    val id: String,
    val name: String,
    val arguments: String, // raw JSON string
)

data class ChatMessage(
    val id: Long,
    val sessionId: Long,
    val role: Role,
    val content: String,
    val toolCalls: List<ToolCallData> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val createdAt: Long,
)
