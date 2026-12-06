package ai.openphone.app.llm

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Anthropic Messages API client with SSE streaming. */
class AnthropicClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val http: OkHttpClient = sharedHttp,
) : LlmClient {

    override fun chatStream(
        systemPrompt: String,
        messages: List<ApiMessage>,
        tools: List<ToolSpec>,
        maxTokens: Int,
    ): Flow<StreamEvent> = flow {
        val body = JSONObject()
        body.put("model", model)
        body.put("max_tokens", maxTokens)
        body.put("stream", true)
        if (systemPrompt.isNotBlank()) body.put("system", systemPrompt)

        val msgs = JSONArray()
        val pendingToolResults = JSONArray()
        fun flushToolResults() {
            // Anthropic expects consecutive tool results in ONE user message
            if (pendingToolResults.length() > 0) {
                msgs.put(JSONObject().put("role", "user").put("content", pendingToolResults))
                while (pendingToolResults.length() > 0) pendingToolResults.remove(0)
            }
        }
        for (m in messages) {
            when (m.role) {
                "tool" -> {
                    pendingToolResults.put(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", m.toolCallId ?: "")
                            .put("content", m.content)
                    )
                }
                "assistant" -> {
                    flushToolResults()
                    if (m.toolCalls.isEmpty()) {
                        msgs.put(JSONObject().put("role", "assistant").put("content", m.content))
                    } else {
                        val content = JSONArray()
                        if (m.content.isNotEmpty()) {
                            content.put(JSONObject().put("type", "text").put("text", m.content))
                        }
                        for (tc in m.toolCalls) {
                            val input = runCatching { JSONObject(tc.arguments) }.getOrElse { JSONObject() }
                            content.put(
                                JSONObject()
                                    .put("type", "tool_use")
                                    .put("id", tc.id)
                                    .put("name", tc.name)
                                    .put("input", input)
                            )
                        }
                        msgs.put(JSONObject().put("role", "assistant").put("content", content))
                    }
                }
                else -> {
                    flushToolResults()
                    msgs.put(JSONObject().put("role", "user").put("content", m.content))
                }
            }
        }
        flushToolResults()
        body.put("messages", msgs)
        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray().apply {
                tools.forEach { t ->
                    put(
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("input_schema", JSONObject(t.parametersJson))
                    )
                }
            })
        }

        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/messages")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()

        val response = try {
            http.newCall(req).execute()
        } catch (e: Exception) {
            emit(StreamEvent.Failure("Network error: ${e.message}"))
            return@flow
        }

        response.use { resp ->
            val source = resp.body?.source()
            if (!resp.isSuccessful || source == null) {
                val errText = runCatching { resp.body?.string() }.getOrNull().orEmpty()
                emit(StreamEvent.Failure("HTTP ${resp.code}: ${errText.take(500)}"))
                return@use
            }
            // index -> accumulator for tool_use blocks
            val toolAcc = sortedMapOf<Int, ToolCallAcc>()
            var stopReason: String? = null
            try {
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty()) continue
                    val evt = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    when (evt.optString("type")) {
                        "content_block_start" -> {
                            val block = evt.optJSONObject("content_block") ?: continue
                            if (block.optString("type") == "tool_use") {
                                val idx = evt.optInt("index", 0)
                                toolAcc[idx] = ToolCallAcc(
                                    id = block.optString("id"),
                                    name = block.optString("name"),
                                )
                            }
                        }
                        "content_block_delta" -> {
                            val idx = evt.optInt("index", 0)
                            val delta = evt.optJSONObject("delta") ?: continue
                            when (delta.optString("type")) {
                                "text_delta" -> emit(StreamEvent.TextDelta(delta.optString("text")))
                                "input_json_delta" -> toolAcc[idx]?.args?.append(delta.optString("partial_json"))
                            }
                        }
                        "message_delta" -> {
                            val delta = evt.optJSONObject("delta")
                            if (delta != null) {
                                val sr = delta.optString("stop_reason")
                                if (sr.isNotEmpty() && sr != "null") stopReason = sr
                            }
                        }
                        "message_stop" -> break
                        "error" -> {
                            val err = evt.optJSONObject("error")
                            emit(StreamEvent.Failure("API error: ${err?.optString("message") ?: data.take(300)}"))
                            return@use
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("AnthropicClient", "stream read failed", e)
                emit(StreamEvent.Failure("Stream read failed: ${e.message}"))
                return@use
            }
            for ((_, acc) in toolAcc) {
                if (acc.name.isNotEmpty()) {
                    emit(StreamEvent.ToolCall(acc.id, acc.name, acc.args.toString().ifEmpty { "{}" }))
                }
            }
            emit(StreamEvent.Done(stopReason))
        }
    }.flowOn(Dispatchers.IO)

    /** GET {base}/v1/models (paginated) */
    override suspend fun listModels(): List<String> {
        val out = mutableListOf<String>()
        var next: String? = "/v1/models?limit=1000"
        var pages = 0
        while (next != null && pages++ < 5) {
            val req = Request.Builder()
                .url(baseUrl.trimEnd('/') + next)
                .get()
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .build()
            http.newCall(req).execute().use { r ->
                val bodyText = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw Exception("HTTP ${r.code}: ${bodyText.take(300)}")
                val o = JSONObject(bodyText)
                val data = o.optJSONArray("data") ?: JSONArray()
                for (i in 0 until data.length()) {
                    out += data.getJSONObject(i).optString("id")
                }
                next = if (o.optBoolean("has_more", false)) {
                    o.optString("next_page").takeIf { it.isNotEmpty() && it != "null" }
                } else null
            }
        }
        return out.filter { it.isNotBlank() }.sorted()
    }

    private class ToolCallAcc(var id: String, var name: String) {
        val args = StringBuilder()
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val sharedHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
