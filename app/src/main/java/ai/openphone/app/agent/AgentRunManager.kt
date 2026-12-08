package ai.openphone.app.agent

import android.content.Context
import android.content.Intent
import android.util.Log
import ai.openphone.app.data.ChatMessage
import ai.openphone.app.data.Db
import ai.openphone.app.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Restorable state for a session whose UI was destroyed/recreated. */
data class AgentRunSnapshot(
    val busy: Boolean = false,
    val streamingText: String = "",
    val todos: List<TodoItem> = emptyList(),
    val error: String? = null,
    val permission: AgentEvent.PermissionRequested? = null,
    val notificationStatus: String = "Working in the background…",
)

private data class EngineHolder(
    val projectId: Long,
    val engine: AgentEngine,
)

private data class ActiveRun(
    val holder: EngineHolder,
    val sessionId: Long,
    val job: Job,
)

/**
 * Application-process owner of agent engines and jobs. Unlike viewModelScope, this scope
 * survives activity recreation, home-button, screen-off and task-list dismissal.
 * AgentForegroundService keeps the process eligible to run while [active] is non-empty.
 */
object AgentRunManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engines = mutableMapOf<Long, EngineHolder>()
    private val active = mutableMapOf<Long, ActiveRun>()
    private val snapshots = mutableMapOf<Long, MutableStateFlow<AgentRunSnapshot>>()
    @Volatile private var appContext: Context? = null

    @Synchronized
    fun engineFor(
        context: Context,
        db: Db,
        projectId: Long,
        projectDir: File,
        sessionId: Long,
    ): AgentEngine {
        appContext = context.applicationContext
        val holder = engines.getOrPut(sessionId) {
            EngineHolder(projectId, AgentEngine(db, Settings(context), projectDir, sessionId))
        }
        return holder.engine
    }

    @Synchronized
    fun snapshotFlow(sessionId: Long): StateFlow<AgentRunSnapshot> =
        snapshots.getOrPut(sessionId) { MutableStateFlow(AgentRunSnapshot()) }.asStateFlow()

    fun snapshot(sessionId: Long): AgentRunSnapshot = snapshotFlow(sessionId).value

    @Synchronized
    fun isBusy(sessionId: Long): Boolean = active.containsKey(sessionId)

    @Synchronized
    fun activeCount(): Int = active.size

    @Synchronized
    fun notificationTarget(): Pair<Long, Long>? = active.values.lastOrNull()?.let {
        it.holder.projectId to it.sessionId
    }

    @Synchronized
    fun notificationText(): String {
        val run = active.values.lastOrNull() ?: return "OpenPhone agent"
        val count = active.size
        val base = snapshot(run.sessionId).notificationStatus
        return if (count > 1) "$base • ${count - 1} other run(s)" else base
    }

    /** Starts the job in the application scope; returns false if already running. */
    @Synchronized
    fun start(context: Context, projectId: Long, sessionId: Long, engine: AgentEngine, text: String): Boolean {
        if (active.containsKey(sessionId)) return false
        appContext = context.applicationContext
        val state = snapshots.getOrPut(sessionId) { MutableStateFlow(AgentRunSnapshot()) }
        state.value = state.value.copy(
            busy = true,
            streamingText = "",
            error = null,
            permission = null,
            notificationStatus = "Agent is working…",
        )
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                engine.run(text)
            } catch (e: CancellationException) {
                Log.i("AgentRunManager", "run cancelled for session $sessionId")
            } catch (e: Exception) {
                Log.e("AgentRunManager", "run failed for session $sessionId", e)
                state.value = state.value.copy(error = e.message ?: e.javaClass.simpleName)
            } finally {
                synchronized(this@AgentRunManager) {
                    active.remove(sessionId)
                    state.value = state.value.copy(
                        busy = false,
                        streamingText = "",
                        permission = null,
                    )
                }
                refreshService()
            }
        }
        // Register before starting the service so onStartCommand never sees a false zero count.
        active[sessionId] = ActiveRun(EngineHolder(projectId, engine), sessionId, job)
        refreshService(projectId, sessionId)

        // A single collector owns restorable UI state. ViewModels separately collect engine.events.
        // Subscribe before starting the job so no early text/tool event is lost.
        scope.launch {
            engine.events.collect { event ->
                when (event) {
                    is AgentEvent.TextDelta -> state.value = state.value.copy(
                        streamingText = state.value.streamingText + event.text,
                    )
                    is AgentEvent.AssistantMessage, is AgentEvent.ToolMessage -> {
                        state.value = state.value.copy(streamingText = "")
                    }
                    is AgentEvent.Todos -> state.value = state.value.copy(todos = event.todos)
                    is AgentEvent.ToolStarted -> {
                        state.value = state.value.copy(notificationStatus = "Running ${event.name}…")
                        refreshService(projectId, sessionId)
                    }
                    is AgentEvent.PermissionRequested -> {
                        state.value = state.value.copy(
                            permission = event,
                            notificationStatus = "Approval needed: ${event.tool}",
                        )
                        refreshService(projectId, sessionId)
                    }
                    is AgentEvent.Failed -> {
                        state.value = state.value.copy(
                            error = event.message,
                            notificationStatus = "Run failed: ${event.message.take(80)}",
                        )
                        refreshService(projectId, sessionId)
                    }
                    AgentEvent.Finished -> {
                        state.value = state.value.copy(
                            busy = false,
                            streamingText = "",
                            permission = null,
                        )
                    }
                    is AgentEvent.ToolFinished -> Unit
                }
            }
        }
        job.start()
        return true
    }

    fun respondPermission(sessionId: Long, requestId: String, allow: Boolean, always: Boolean) {
        snapshots[sessionId]?.value = snapshots[sessionId]?.value?.copy(permission = null)
            ?: AgentRunSnapshot()
        engines[sessionId]?.engine?.respondPermission(requestId, allow, always)
        refreshService()
    }

    /** Explicit user stop only. UI destruction never calls this. */
    @Synchronized
    fun stop(sessionId: Long) {
        active.remove(sessionId)?.job?.cancel()
        snapshots[sessionId]?.value = snapshots[sessionId]?.value?.copy(
            busy = false,
            streamingText = "",
            permission = null,
        ) ?: AgentRunSnapshot()
        refreshService()
    }

    @Synchronized
    fun discard(sessionId: Long) {
        active.remove(sessionId)?.job?.cancel()
        engines.remove(sessionId)
        snapshots.remove(sessionId)
        refreshService()
    }

    private fun refreshService(projectId: Long? = null, sessionId: Long? = null) {
        val ctx = appContext ?: return
        try {
            val intent = Intent(ctx, AgentForegroundService::class.java).apply {
                action = AgentForegroundService.ACTION_REFRESH
                if (projectId != null) putExtra(AgentForegroundService.EXTRA_PROJECT_ID, projectId)
                if (sessionId != null) putExtra(AgentForegroundService.EXTRA_SESSION_ID, sessionId)
            }
            // startService works on Android 8-16 here: the first call happens while the user is
            // in the chat (foreground), later calls happen while this FGS is already running.
            // This avoids Android 12's background startForegroundService restriction on refreshes.
            ctx.startService(intent)
        } catch (e: Exception) {
            // The job still runs while the process is alive; log rather than crashing the agent.
            Log.e("AgentRunManager", "could not refresh foreground service", e)
        }
    }
}
