package ai.openphone.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.openphone.app.agent.AgentEngine
import ai.openphone.app.agent.AgentEvent
import ai.openphone.app.agent.TodoItem
import ai.openphone.app.data.Db
import ai.openphone.app.data.Settings
import ai.openphone.app.data.Project
import ai.openphone.app.data.Role
import ai.openphone.app.data.Session
import ai.openphone.app.data.ChatMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.File

data class PendingPermission(
    val requestId: String,
    val tool: String,
    val argsSummary: String,
)

data class FileNode(val relativePath: String, val isDirectory: Boolean, val depth: Int)

class ChatViewModel(app: Application, private val projectId: Long) : AndroidViewModel(app) {
    private val db = Db(app)

    var project: Project? = null
        private set
    var projectRoot: File = File(".")
        private set

    val sessions = mutableStateListOf<Session>()
    var currentSessionId by mutableStateOf<Long?>(null)
        private set

    val messages = mutableStateListOf<ChatMessage>()
    var streamingText by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    val todos = mutableStateListOf<TodoItem>()
    var permission by mutableStateOf<PendingPermission?>(null)
        private set

    var showFiles by mutableStateOf(false)
    val fileTree = mutableStateListOf<FileNode>()
    var viewedFile by mutableStateOf<Pair<String, String>?>(null) // name to content

    private var engine: AgentEngine? = null
    private var engineJob: Job? = null
    private var runJob: Job? = null

    init {
        project = db.getProject(projectId)
        project?.let { p ->
            projectRoot = File(p.path)
            refreshSessions()
            sessions.firstOrNull()?.let { switchSession(it.id) }
                ?: createSession()
        }
    }

    fun refreshSessions() {
        sessions.clear()
        project?.let { sessions.addAll(db.listSessions(it.id)) }
    }

    fun createSession() {
        val sid = db.createSession(projectId).id
        refreshSessions()
        switchSession(sid)
    }

    fun switchSession(sessionId: Long) {
        currentSessionId = sessionId
        messages.clear()
        messages.addAll(db.listMessages(sessionId))
        todos.clear()
        streamingText = ""
        error = null
        permission = null
        runJob?.cancel()
        engineJob?.cancel()
        engine = AgentEngine(db, Settings(getApplication()), projectRoot, sessionId)
        engineJob = engine!!.events.onEach { handleEvent(it) }.launchIn(viewModelScope)
        busy = false
    }

    fun deleteSession(session: Session) {
        db.deleteSession(session.id)
        refreshSessions()
        if (currentSessionId == session.id) {
            sessions.firstOrNull()?.let { switchSession(it.id) } ?: createSession()
        }
    }

    fun send(text: String) {
        val sid = currentSessionId ?: return
        val eng = engine ?: return
        if (busy || text.isBlank()) return
        // optimistic echo
        messages.add(
            ChatMessage(
                id = -System.nanoTime(), sessionId = sid, role = Role.USER, content = text,
                toolCalls = emptyList(), toolCallId = null, toolName = null,
                createdAt = System.currentTimeMillis(),
            )
        )
        busy = true
        error = null
        runJob = viewModelScope.launch {
            try {
                eng.run(text)
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

    fun stop() {
        runJob?.cancel()
        runJob = null
        engineJob?.cancel()
        engineJob = null
        busy = false
        streamingText = ""
        currentSessionId?.let { sid ->
            val eng = AgentEngine(db, Settings(getApplication()), projectRoot, sid)
            engine = eng
            engineJob = eng.events.onEach { handleEvent(it) }.launchIn(viewModelScope)
        }
    }

    fun respondPermission(allow: Boolean, always: Boolean) {
        val p = permission ?: return
        permission = null
        engine?.respondPermission(p.requestId, allow, always)
    }

    private fun handleEvent(e: AgentEvent) {
        when (e) {
            is AgentEvent.TextDelta -> streamingText += e.text
            is AgentEvent.AssistantMessage -> {
                streamingText = ""
                messages.add(e.message)
            }
            is AgentEvent.ToolStarted -> {
                // surfaced via assistant tool_calls; nothing extra to draw yet
            }
            is AgentEvent.ToolFinished -> Unit
            is AgentEvent.ToolMessage -> messages.add(e.message)
            is AgentEvent.Todos -> {
                todos.clear()
                todos.addAll(e.todos)
            }
            is AgentEvent.PermissionRequested -> {
                permission = PendingPermission(e.requestId, e.tool, e.argsSummary)
            }
            is AgentEvent.Failed -> {
                error = e.message
            }
            AgentEvent.Finished -> {
                busy = false
                streamingText = ""
                refreshSessions()
            }
        }
    }

    // ---------- file browser ----------

    fun toggleFiles() {
        showFiles = !showFiles
        if (showFiles) refreshFiles()
    }

    fun refreshFiles() {
        fileTree.clear()
        val root = projectRoot
        if (!root.exists()) return
        val base = root.canonicalFile
        root.walkTopDown()
            .onEnter { dir -> dir.name != ".git" && dir.name != "node_modules" && dir.name != "build" }
            .forEach { f ->
                val rel = f.relativeTo(base).invariantSeparatorsPath
                if (rel.isNotEmpty()) {
                    fileTree.add(
                        FileNode(
                            relativePath = rel,
                            isDirectory = f.isDirectory,
                            depth = rel.count { it == '/' },
                        )
                    )
                }
                if (fileTree.size >= 2000) return
            }
    }

    fun openFile(rel: String) {
        runCatching {
            val f = File(projectRoot, rel)
            val text = if (f.length() > 512 * 1024) f.readText().take(200_000) + "\n… (truncated)" else f.readText()
            viewedFile = rel to text
        }.onFailure { viewedFile = rel to "Error reading file: ${it.message}" }
    }
}

class ChatViewModelFactory(private val app: Application, private val projectId: Long) : androidx.lifecycle.ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
        ChatViewModel(app, projectId) as T
}