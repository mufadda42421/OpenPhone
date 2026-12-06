package ai.openphone.app.agent

import android.util.Log
import ai.openphone.app.llm.ToolSpec
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.regex.PatternSyntaxException
import kotlin.math.min

/** Raised when the user denies a permission request. */
class PermissionDenied(message: String) : Exception(message)

/** All tools manipulate files relative to this project root. Paths may not escape it. */
class ToolExecutor(private val projectDir: File) {

    companion object {
        private const val MAX_READ_CHARS = 120_000
        private const val MAX_BASH_OUTPUT = 30_000
        private const val MAX_GLOB_RESULTS = 500
        private const val MAX_GREP_RESULTS = 100
        private const val DEFAULT_BASH_TIMEOUT_MS = 60_000L
        private const val MAX_BASH_TIMEOUT_MS = 600_000L

        val SPECS: List<ToolSpec> = listOf(
            ToolSpec(
                "read_file",
                "Read a file from the project. Returns the file content with line numbers prefixed. Paths are relative to the project root.",
                """{"type":"object","properties":{"path":{"type":"string"},"offset":{"type":"integer","description":"0-based line offset"},"limit":{"type":"integer","description":"max lines to return"}},"required":["path"]}"""
            ),
            ToolSpec(
                "write_file",
                "Write content to a file, creating it (and parent directories) if needed. Overwrites existing content.",
                """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
            ),
            ToolSpec(
                "edit_file",
                "Replace an exact string in a file. old_string must match exactly once unless replace_all is true.",
                """{"type":"object","properties":{"path":{"type":"string"},"old_string":{"type":"string"},"new_string":{"type":"string"},"replace_all":{"type":"boolean"}},"required":["path","old_string","new_string"]}"""
            ),
            ToolSpec(
                "list_dir",
                "List directory entries. Directories end with '/'. Path is relative to project root; defaults to '.'.",
                """{"type":"object","properties":{"path":{"type":"string"}},"required":[]}"""
            ),
            ToolSpec(
                "glob",
                "Find files by glob pattern relative to the project root, e.g. 'src/**/*.kt' or '*.md'.",
                """{"type":"object","properties":{"pattern":{"type":"string"}},"required":["pattern"]}"""
            ),
            ToolSpec(
                "grep",
                "Search file contents with a regular expression. Returns file:line:text matches, capped at 100.",
                """{"type":"object","properties":{"pattern":{"type":"string"},"path":{"type":"string","description":"subdirectory or file to search, defaults to project root"},"include":{"type":"string","description":"glob filter for file names, e.g. '*.kt'"}},"required":["pattern"]}"""
            ),
            ToolSpec(
                "bash",
                "Run a shell command with /system/bin/sh in the project root. Use for builds, git, tests, etc.",
                """{"type":"object","properties":{"command":{"type":"string"},"timeout_ms":{"type":"integer"}},"required":["command"]}"""
            ),
            ToolSpec(
                "todo_write",
                "Replace the session todo list. Each item: {content: string, status: 'pending'|'in_progress'|'completed'}.",
                """{"type":"object","properties":{"todos":{"type":"array","items":{"type":"object","properties":{"content":{"type":"string"},"status":{"type":"string","enum":["pending","in_progress","completed"]}},"required":["content","status"]}}},"required":["todos"]}"""
            ),
        )

        /** Tools that never need user approval. */
        val SAFE_TOOLS = setOf("read_file", "list_dir", "glob", "grep", "todo_write")
    }

    private fun resolve(path: String): File {
        val root = projectDir.canonicalFile
        val candidate = File(path).let { if (it.isAbsolute) it else File(root, path) }.canonicalFile
        require(candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)) {
            "Path escapes project directory: $path"
        }
        return candidate
    }

    fun execute(name: String, argsJson: String): String {
        val args = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        return when (name) {
            "read_file" -> readFile(args)
            "write_file" -> writeFile(args)
            "edit_file" -> editFile(args)
            "list_dir" -> listDir(args)
            "glob" -> glob(args)
            "grep" -> grep(args)
            "bash" -> bash(args)
            "todo_write" -> todoWrite(args)
            else -> "Error: unknown tool '$name'"
        }
    }

    private fun readFile(a: JSONObject): String {
        val f = resolve(a.getString("path"))
        if (!f.exists()) return "Error: file not found: ${a.getString("path")}"
        if (f.isDirectory) return "Error: path is a directory: ${a.getString("path")}"
        val text = f.readText()
        val offset = a.optInt("offset", 0).coerceAtLeast(0)
        val limit = a.optInt("limit", 2000).coerceIn(1, 10000)
        val lines = text.lines()
        val slice = lines.drop(offset).take(limit)
        val body = slice.mapIndexed { i, l -> "${offset + i + 1}\t$l" }.joinToString("\n")
        val clipped = if (body.length > MAX_READ_CHARS) body.take(MAX_READ_CHARS) + "\n… (truncated)" else body
        return clipped
    }

    private fun writeFile(a: JSONObject): String {
        val f = resolve(a.getString("path"))
        f.parentFile?.mkdirs()
        f.writeText(a.getString("content"))
        return "Wrote ${f.length()} bytes to ${rel(f)}"
    }

    private fun editFile(a: JSONObject): String {
        val f = resolve(a.getString("path"))
        if (!f.exists()) return "Error: file not found: ${a.getString("path")}"
        val old = a.getString("old_string")
        val new = a.getString("new_string")
        val replaceAll = a.optBoolean("replace_all", false)
        val text = f.readText()
        val count = countOccurrences(text, old)
        when {
            count == 0 -> return "Error: old_string not found in ${a.getString("path")}"
            count > 1 && !replaceAll -> return "Error: old_string occurs $count times; pass replace_all=true or provide more context"
        }
        val updated = if (replaceAll) text.replace(old, new) else text.replaceFirst(old, new)
        f.writeText(updated)
        return "Edited ${rel(f)} ($count occurrence(s) replaced)"
    }

    private fun listDir(a: JSONObject): String {
        val dir = resolve(a.optString("path", ".").ifBlank { "." })
        if (!dir.exists()) return "Error: not found: ${a.optString("path")}"
        if (!dir.isDirectory) return "Error: not a directory"
        val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
        if (children.isEmpty()) return "(empty)"
        return children.joinToString("\n") { f ->
            if (f.isDirectory) "${f.name}/" else "${f.name}  (${f.length()} bytes)"
        }
    }

    private fun glob(a: JSONObject): String {
        val pattern = a.getString("pattern")
        val regex = globToRegex(pattern)
        val root = projectDir.canonicalFile
        val matches = mutableListOf<String>()
        root.walkTopDown()
            .onEnter { dir -> dir.name != ".git" && dir.name != "node_modules" && dir.name != "build" }
            .filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { regex.matches(it) || regex.matches(it.substringAfterLast('/')) }
            .take(MAX_GLOB_RESULTS + 1)
            .forEach { matches.add(it) }
        val shown = matches.take(MAX_GLOB_RESULTS)
        return if (shown.isEmpty()) "(no matches)" else shown.joinToString("\n") +
            if (matches.size > MAX_GLOB_RESULTS) "\n… (truncated at $MAX_GLOB_RESULTS)" else ""
    }

    private fun grep(a: JSONObject): String {
        val pattern = a.getString("pattern")
        val regex = try { Regex(pattern) } catch (e: PatternSyntaxException) {
            return "Error: invalid regex: ${e.message}"
        }
        val base = resolve(a.optString("path", ".").ifBlank { "." })
        val include = a.optString("include", "").takeIf { it.isNotBlank() }?.let { globToRegex(it) }
        val root = projectDir.canonicalFile
        val results = StringBuilder()
        var count = 0
        val files = if (base.isFile) sequenceOf(base) else base.walkTopDown()
            .onEnter { d -> d.name != ".git" && d.name != "node_modules" && d.name != "build" }
            .filter { it.isFile }
        for (f in files) {
            if (count >= MAX_GREP_RESULTS) break
            if (include != null && !include.matches(f.name)) continue
            if (f.length() > 2_000_000) continue
            val rel = f.relativeTo(root).invariantSeparatorsPath
            f.bufferedReader().useLines { lines ->
                lines.forEachIndexed { i, line ->
                    if (count < MAX_GREP_RESULTS && regex.containsMatchIn(line)) {
                        results.append(rel).append(':').append(i + 1).append(": ").append(line.take(500)).append('\n')
                        count++
                    }
                }
            }
        }
        return if (count == 0) "(no matches)" else results.toString().trimEnd()
    }

    private fun bash(a: JSONObject): String {
        val command = a.getString("command")
        val timeoutMs = min((a.optLong("timeout_ms", DEFAULT_BASH_TIMEOUT_MS)), MAX_BASH_TIMEOUT_MS)
        return try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", command)
                .directory(projectDir.canonicalFile)
                .redirectErrorStream(true)
            val env = pb.environment()
            env["TERM"] = "dumb"
            val proc = pb.start()
            val out = StringBuilder()
            val t = Thread {
                proc.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(8192)
                    var n: Int
                    while (r.read(buf).also { n = it } != -1) {
                        if (out.length < MAX_BASH_OUTPUT) out.append(buf, 0, n)
                    }
                }
            }
            t.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                t.join(1000)
                return out.toString() + "\n[command timed out after ${timeoutMs}ms and was killed]"
            }
            t.join(2000)
            val exit = proc.exitValue()
            val body = out.toString()
            val clipped = if (body.length > MAX_BASH_OUTPUT) body.take(MAX_BASH_OUTPUT) + "\n… (truncated)" else body
            "$clipped\n[exit code: $exit]"
        } catch (e: Exception) {
            "Error running command: ${e.message}"
        }
    }

    private fun todoWrite(a: JSONObject): String {
        val arr = a.optJSONArray("todos") ?: return "Error: 'todos' array required"
        val sb = StringBuilder("Todo list updated:\n")
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            val status = t.optString("status", "pending")
            val mark = when (status) {
                "completed" -> "[x]"
                "in_progress" -> "[>]"
                else -> "[ ]"
            }
            sb.append("  $mark ${t.optString("content")}\n")
        }
        return sb.toString().trimEnd()
    }

    // ---------- helpers ----------

    private fun rel(f: File): String =
        runCatching { f.canonicalFile.relativeTo(projectDir.canonicalFile).invariantSeparatorsPath }
            .getOrDefault(f.name)

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            idx = haystack.indexOf(needle, idx)
            if (idx == -1) break
            count++
            idx += needle.length
        }
        return count
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < glob.length) {
            when (val c = glob[i]) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        sb.append(".*"); i += 2
                        if (i < glob.length && glob[i] == '/') i++
                    } else {
                        sb.append("[^/]*"); i++
                    }
                }
                '?' -> { sb.append("[^/]"); i++ }
                '.' -> { sb.append("\\."); i++ }
                '{' -> { sb.append("("); i++ }
                '}' -> { sb.append(")"); i++ }
                ',' -> { sb.append("|"); i++ }
                else -> {
                    if (c in "\\.[]{}()+-^$|") sb.append('\\')
                    sb.append(c); i++
                }
            }
        }
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}
