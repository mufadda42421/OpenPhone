package ai.openphone.app.agent

import android.util.Log
import ai.openphone.app.data.Db
import ai.openphone.app.data.ChatMessage
import ai.openphone.app.data.Role
import ai.openphone.app.data.Settings
import ai.openphone.app.data.ToolCallData
import ai.openphone.app.llm.ApiMessage
import ai.openphone.app.llm.ApiToolCall
import ai.openphone.app.llm.LlmClient
import ai.openphone.app.llm.StreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class TodoItem(val content: String, val status: String)

sealed interface AgentEvent {
    data class TextDelta(val text: String) : AgentEvent
    data class AssistantMessage(val message: ChatMessage) : AgentEvent
    data class ToolStarted(val callId: String, val name: String, val arguments: String) : AgentEvent
    data class ToolFinished(val callId: String, val name: String, val result: String) : AgentEvent
    data class ToolMessage(val message: ChatMessage) : AgentEvent
    data class Todos(val todos: List<TodoItem>) : AgentEvent
    data class PermissionRequested(val requestId: String, val tool: String, val argsSummary: String) : AgentEvent
    data class Failed(val message: String) : AgentEvent
    data object Finished : AgentEvent
}

/**
 * The OpenPhone agent loop. Re-implements the agentic pattern found in the
 * OpenCode desktop app (LLM ↔ tool calls until done), running natively on Android.
 */
class AgentEngine(
    private val db: Db,
    private val settings: Settings,
    private val projectDir: File,
    private val sessionId: Long,
) {
    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events.asSharedFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val toolExecutor = ToolExecutor(projectDir)
    private val alwaysAllowed = mutableSetOf<String>()
    private val pendingPermissions = mutableMapOf<String, CompletableDeferred<Boolean>>()

    private fun client(): LlmClient {
        val p = settings.provider
        return ai.openphone.app.data.Providers.createClient(
            p, settings.baseUrl(p), settings.apiKey(p), settings.model(p)
        )
    }

    fun respondPermission(requestId: String, allow: Boolean, always: Boolean) {
        val deferred = pendingPermissions.remove(requestId) ?: return
        if (allow && always) alwaysAllowed.add(currentPermissionTool)
        deferred.complete(allow)
    }

    @Volatile
    private var currentPermissionTool: String = ""

    suspend fun run(userText: String) {
        if (_busy.value) return
        _busy.value = true
        try {
            db.addMessage(sessionId, Role.USER, userText)
            if (db.listMessages(sessionId).count { it.role == Role.USER } == 1) {
                db.touchSession(sessionId, title = userText.take(48).replace('\n', ' '))
            } else {
                db.touchSession(sessionId)
            }
            val system = SystemPrompt.build(projectDir.absolutePath)
            var iterations = 0
            while (iterations < MAX_ITERATIONS) {
                iterations++
                val apiMessages = buildApiMessages()
                val text = StringBuilder()
                val toolCalls = mutableListOf<ApiToolCall>()
                var failure: String? = null

                client().chatStream(system, apiMessages, ToolExecutor.SPECS, settings.maxTokens)
                    .collect { ev ->
                        when (ev) {
                            is StreamEvent.TextDelta -> {
                                text.append(ev.text)
                                _events.emit(AgentEvent.TextDelta(ev.text))
                            }
                            is StreamEvent.ToolCall -> toolCalls += ApiToolCall(ev.id, ev.name, ev.argumentsJson)
                            is StreamEvent.Done -> Unit
                            is StreamEvent.Failure -> failure = ev.message
                        }
                    }

                if (failure != null) {
                    _events.emit(AgentEvent.Failed(failure!!))
                    return
                }

                val assistantText = text.toString()
                if (toolCalls.isEmpty()) {
                    if (assistantText.isNotBlank()) {
                        val msg = db.addMessage(sessionId, Role.ASSISTANT, assistantText)
                        _events.emit(AgentEvent.AssistantMessage(msg))
                    }
                    return
                }

                val withCalls = db.addMessage(
                    sessionId, Role.ASSISTANT, assistantText,
                    toolCalls.map { ToolCallData(it.id, it.name, it.arguments) }
                )
                _events.emit(AgentEvent.AssistantMessage(withCalls))

                for (call in toolCalls) {
                    _events.emit(AgentEvent.ToolStarted(call.id, call.name, call.arguments))
                    val result = runTool(call)
                    val toolMsg = db.addMessage(
                        sessionId, Role.TOOL, result,
                        toolCallId = call.id, toolName = call.name
                    )
                    _events.emit(AgentEvent.ToolFinished(call.id, call.name, result))
                    _events.emit(AgentEvent.ToolMessage(toolMsg))
                }
            }
            _events.emit(AgentEvent.Failed("Stopped after $MAX_ITERATIONS tool iterations."))
        } catch (e: CancellationException) {
            Log.i("AgentEngine", "cancelled")
            throw e
        } catch (e: Exception) {
            Log.e("AgentEngine", "agent loop failed", e)
            _events.emit(AgentEvent.Failed(e.message ?: e.javaClass.simpleName))
        } finally {
            _busy.value = false
            _events.emit(AgentEvent.Finished)
        }
    }

    private suspend fun runTool(call: ApiToolCall): String {
        // Track todos for the UI
        if (call.name == "todo_write") {
            emitTodos(call.arguments)
        }
        val needsApproval = call.name !in ToolExecutor.SAFE_TOOLS && call.name !in alwaysAllowed
        if (needsApproval) {
            val requestId = UUID.randomUUID().toString()
            currentPermissionTool = call.name
            val deferred = CompletableDeferred<Boolean>()
            pendingPermissions[requestId] = deferred
            _events.emit(
                AgentEvent.PermissionRequested(
                    requestId, call.name,
                    summarizeArgs(call.arguments),
                )
            )
            val granted = try {
                deferred.await()
            } finally {
                pendingPermissions.remove(requestId)
            }
            if (!granted) return "User denied permission to run ${call.name}."
        }
        return try {
            toolExecutor.execute(call.name, call.arguments)
        } catch (e: Exception) {
            "Error executing ${call.name}: ${e.message}"
        }
    }

    private fun emitTodos(argsJson: String) {
        try {
            val arr = JSONObject(argsJson).optJSONArray("todos") ?: return
            val todos = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                TodoItem(o.optString("content"), o.optString("status", "pending"))
            }
            _events.tryEmit(AgentEvent.Todos(todos))
        } catch (_: Exception) {
        }
    }

    private fun buildApiMessages(): List<ApiMessage> {
        val out = mutableListOf<ApiMessage>()
        for (m in db.listMessages(sessionId)) {
            when (m.role) {
                Role.USER -> out += ApiMessage("user", m.content)
                Role.ASSISTANT -> {
                    if (m.content.isBlank() && m.toolCalls.isEmpty()) continue
                    out += ApiMessage(
                        "assistant", m.content,
                        m.toolCalls.map { ApiToolCall(it.id, it.name, it.arguments) }
                    )
                }
                Role.TOOL -> out += ApiMessage("tool", m.content, toolCallId = m.toolCallId, toolName = m.toolName)
                Role.SYSTEM -> Unit
            }
        }
        return out
    }

    private fun summarizeArgs(args: String): String {
        val clean = args.replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 400) clean else clean.take(400) + "…"
    }

    companion object {
        private const val MAX_ITERATIONS = 30
    }
}
