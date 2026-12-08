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
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** OpenAI-compatible /chat/completions client with SSE streaming. Works with OpenAI, OpenRouter, vLLM, Ollama (/v1), etc. */
class OpenAiClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val useCompletionsEndpoint: Boolean = false,
    private val http: OkHttpClient = sharedHttp,
) : LlmClient {

    override fun chatStream(
        systemPrompt: String,
        messages: List<ApiMessage>,
        tools: List<ToolSpec>,
        maxTokens: Int,
    ): Flow<StreamEvent> = flow {
        if (useCompletionsEndpoint) {
            streamLegacyCompletion(systemPrompt, messages, maxTokens).collect { emit(it) }
            return@flow
        }
        val body = JSONObject()
        body.put("model", model)
        body.put("stream", true)
        body.put("max_tokens", maxTokens)
        val msgs = JSONArray()
        if (systemPrompt.isNotBlank()) {
            msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        for (m in messages) {
            when (m.role) {
                "tool" -> msgs.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", m.toolCallId ?: "")
                        .put("content", m.content)
                )
                "assistant" -> {
                    val o = JSONObject().put("role", "assistant")
                    if (m.content.isNotEmpty()) o.put("content", m.content) else o.put("content", JSONObject.NULL)
                    if (m.toolCalls.isNotEmpty()) {
                        o.put("tool_calls", JSONArray().apply {
                            m.toolCalls.forEach { tc ->
                                put(
                                    JSONObject()
                                        .put("id", tc.id)
                                        .put("type", "function")
                                        .put(
                                            "function",
                                            JSONObject().put("name", tc.name).put("arguments", tc.arguments)
                                        )
                                )
                            }
                        })
                    }
                    msgs.put(o)
                }
                else -> msgs.put(JSONObject().put("role", "user").put("content", m.content))
            }
        }
        body.put("messages", msgs)
        if (tools.isNotEmpty()) {
            body.put("tools", JSONArray().apply {
                tools.forEach { t ->
                    put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", t.name)
                                    .put("description", t.description)
                                    .put("parameters", JSONObject(t.parametersJson))
                            )
                    )
                }
            })
        }

        val url = baseUrl.trimEnd('/') + "/chat/completions"
        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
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
                emit(StreamEvent.Failure("HTTP ${resp.code} for model '$model': ${errText.take(500)}"))
                return@use
            }
            val toolAcc = sortedMapOf<Int, ToolCallAcc>()
            var finishReason: String? = null
            try {
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty()) continue
                    if (data == "[DONE]") break
                    val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    val choices = chunk.optJSONArray("choices") ?: continue
                    for (i in 0 until choices.length()) {
                        val choice = choices.optJSONObject(i) ?: continue
                        val delta = choice.optJSONObject("delta")
                        if (delta != null) {
                            val text = delta.optString("content", "")
                            if (text.isNotEmpty()) emit(StreamEvent.TextDelta(text))
                            val tcArr = delta.optJSONArray("tool_calls")
                            if (tcArr != null) {
                                for (j in 0 until tcArr.length()) {
                                    val tc = tcArr.getJSONObject(j)
                                    val idx = tc.optInt("index", 0)
                                    val acc = toolAcc.getOrPut(idx) { ToolCallAcc() }
                                    tc.optString("id").takeIf { it.isNotEmpty() }?.let { acc.id = it }
                                    val fn = tc.optJSONObject("function")
                                    if (fn != null) {
                                        val n = fn.optString("name")
                                        if (n.isNotEmpty()) acc.name = n
                                        acc.arguments.append(fn.optString("arguments"))
                                    }
                                }
                            }
                        }
                        choice.optString("finish_reason").takeIf { it.isNotEmpty() && it != "null" }?.let {
                            finishReason = it
                        }
                    }
                }
            } catch (e: Exception) {
                emit(StreamEvent.Failure("Stream read failed: ${e.message}"))
                return@use
            }
            // Emit tool calls after the stream completes
            for ((_, acc) in toolAcc) {
                if (acc.name.isNotEmpty()) {
                    emit(StreamEvent.ToolCall(acc.id.ifEmpty { "call_${System.nanoTime()}" }, acc.name, acc.arguments.toString().ifEmpty { "{}" }))
                }
            }
            emit(StreamEvent.Done(finishReason))
        }
    }.flowOn(Dispatchers.IO)

    /** Legacy OpenAI /completions streaming for base models such as NVIDIA bigcode/starcoder2-*. */
    private fun streamLegacyCompletion(
        systemPrompt: String,
        messages: List<ApiMessage>,
        maxTokens: Int,
    ): Flow<StreamEvent> = flow {
        val prompt = buildString {
            if (systemPrompt.isNotBlank()) append(systemPrompt).append("\n\n")
            for (m in messages) {
                when (m.role) {
                    "user" -> append("User: ").append(m.content).append("\n\n")
                    "assistant" -> append("Assistant: ").append(m.content).append("\n\n")
                    "tool" -> append("Tool ${m.toolName ?: "result"}: ").append(m.content).append("\n\n")
                }
            }
            append("Assistant:")
        }
        val body = JSONObject()
            .put("model", model)
            .put("prompt", prompt)
            .put("stream", true)
            .put("max_tokens", maxTokens)
        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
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
                emit(StreamEvent.Failure("HTTP ${resp.code} for model '$model': ${errText.take(500)}"))
                return@use
            }
            var finishReason: String? = null
            try {
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty()) continue
                    if (data == "[DONE]") break
                    val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    val choices = chunk.optJSONArray("choices") ?: continue
                    for (i in 0 until choices.length()) {
                        val choice = choices.optJSONObject(i) ?: continue
                        val text = choice.optString("text")
                        if (text.isNotEmpty()) emit(StreamEvent.TextDelta(text))
                        choice.optString("finish_reason").takeIf { it.isNotEmpty() && it != "null" }?.let {
                            finishReason = it
                        }
                    }
                }
            } catch (e: Exception) {
                emit(StreamEvent.Failure("Stream read failed: ${e.message}"))
                return@use
            }
            emit(StreamEvent.Done(finishReason))
        }
    }.flowOn(Dispatchers.IO)

    /** GET {base}/models — works for OpenAI, OpenRouter, NVIDIA, Cerebras, Groq, Mistral, xAI, DeepSeek, Ollama (/v1/models)… */
    override suspend fun listModels(): List<String> {
        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/models")
            .get()
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(req).execute().use { r ->
            val bodyText = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw Exception("HTTP ${r.code}: ${bodyText.take(300)}")
            val data = JSONObject(bodyText).optJSONArray("data")
                ?: throw Exception("unexpected /models response")
            return (0 until data.length())
                .map { data.getJSONObject(it).optString("id") }
                .filter { it.isNotBlank() }
                .sorted()
        }
    }

    private class ToolCallAcc {
        var id: String = ""
        var name: String = ""
        val arguments = StringBuilder()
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
