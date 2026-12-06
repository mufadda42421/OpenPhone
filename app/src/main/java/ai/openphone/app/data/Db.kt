package ai.openphone.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

private const val DB_NAME = "openphone.db"
private const val DB_VERSION = 1

class Db(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE projects(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                path TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE sessions(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                project_id INTEGER NOT NULL,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                FOREIGN KEY(project_id) REFERENCES projects(id) ON DELETE CASCADE
            )"""
        )
        db.execSQL(
            """CREATE TABLE messages(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id INTEGER NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                tool_calls TEXT,
                tool_call_id TEXT,
                tool_name TEXT,
                created_at INTEGER NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )"""
        )
        db.execSQL("CREATE INDEX idx_sessions_project ON sessions(project_id)")
        db.execSQL("CREATE INDEX idx_messages_session ON messages(session_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS messages")
        db.execSQL("DROP TABLE IF EXISTS sessions")
        db.execSQL("DROP TABLE IF EXISTS projects")
        onCreate(db)
    }

    // ---------- projects ----------

    fun createProject(name: String, path: String): Project {
        val now = System.currentTimeMillis()
        val id = writableDatabase.insertOrThrow(
            "projects", null,
            ContentValues().apply {
                put("name", name); put("path", path); put("created_at", now)
            }
        )
        return Project(id, name, path, now)
    }

    fun listProjects(): List<Project> {
        val out = mutableListOf<Project>()
        readableDatabase.query("projects", null, null, null, null, null, "created_at ASC").use { c ->
            while (c.moveToNext()) {
                out += Project(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))
            }
        }
        return out
    }

    fun getProject(id: Long): Project? =
        readableDatabase.query("projects", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            if (c.moveToFirst()) Project(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3)) else null
        }

    fun deleteProject(id: Long) {
        val sessions = listSessions(id).map { it.id }
        writableDatabase.apply {
            for (sid in sessions) delete("messages", "session_id=?", arrayOf(sid.toString()))
            delete("sessions", "project_id=?", arrayOf(id.toString()))
            delete("projects", "id=?", arrayOf(id.toString()))
        }
    }

    // ---------- sessions ----------

    fun createSession(projectId: Long, title: String = "New session"): Session {
        val now = System.currentTimeMillis()
        val id = writableDatabase.insertOrThrow(
            "sessions", null,
            ContentValues().apply {
                put("project_id", projectId); put("title", title); put("created_at", now); put("updated_at", now)
            }
        )
        return Session(id, projectId, title, now, now)
    }

    fun listSessions(projectId: Long): List<Session> {
        val out = mutableListOf<Session>()
        readableDatabase.query(
            "sessions", null, "project_id=?", arrayOf(projectId.toString()), null, null, "updated_at DESC"
        ).use { c ->
            while (c.moveToNext()) {
                out += Session(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getLong(4))
            }
        }
        return out
    }

    fun touchSession(id: Long, title: String? = null) {
        writableDatabase.update(
            "sessions",
            ContentValues().apply {
                put("updated_at", System.currentTimeMillis())
                if (title != null) put("title", title)
            },
            "id=?", arrayOf(id.toString())
        )
    }

    fun deleteSession(id: Long) {
        writableDatabase.apply {
            delete("messages", "session_id=?", arrayOf(id.toString()))
            delete("sessions", "id=?", arrayOf(id.toString()))
        }
    }

    // ---------- messages ----------

    fun addMessage(sessionId: Long, role: Role, content: String,
                   toolCalls: List<ToolCallData> = emptyList(),
                   toolCallId: String? = null, toolName: String? = null): ChatMessage {
        val now = System.currentTimeMillis()
        val callsJson = if (toolCalls.isEmpty()) null else JSONArray().apply {
            toolCalls.forEach { tc ->
                put(JSONObject().put("id", tc.id).put("name", tc.name).put("arguments", tc.arguments))
            }
        }?.toString()
        val id = writableDatabase.insertOrThrow(
            "messages", null,
            ContentValues().apply {
                put("session_id", sessionId)
                put("role", role.name)
                put("content", content)
                put("tool_calls", callsJson)
                put("tool_call_id", toolCallId)
                put("tool_name", toolName)
                put("created_at", now)
            }
        )
        return ChatMessage(id, sessionId, role, content, toolCalls, toolCallId, toolName, now)
    }

    fun listMessages(sessionId: Long): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        readableDatabase.query(
            "messages", null, "session_id=?", arrayOf(sessionId.toString()), null, null, "id ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val callsJson = c.getString(4)
                val calls = mutableListOf<ToolCallData>()
                if (!callsJson.isNullOrBlank()) {
                    val arr = JSONArray(callsJson)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        calls += ToolCallData(o.getString("id"), o.getString("name"), o.optString("arguments", "{}"))
                    }
                }
                out += ChatMessage(
                    id = c.getLong(0),
                    sessionId = c.getLong(1),
                    role = Role.valueOf(c.getString(2)),
                    content = c.getString(3),
                    toolCalls = calls,
                    toolCallId = c.getString(5),
                    toolName = c.getString(6),
                    createdAt = c.getLong(7),
                )
            }
        }
        return out
    }
}
