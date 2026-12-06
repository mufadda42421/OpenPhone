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

/**
 * Google Generative Language (Gemini) API client.
 * POST {base}/models/{model}:streamGenerateContent?alt=sse  (SSE stream).
 */
class GoogleClient(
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
        if (systemPrompt.isNotBlank()) {
            body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
        }

        // Gemini roles: "user" and "model". Consecutive tool results merge into one user turn.
        val contents = JSONArray()
        val pendingToolResponses = JSONArray()
        fun flushToolResponses() {
            if (pendingToolResponses.length() > 0) {
                contents.put(JSONObject().put("role", "user").put("parts", pendingToolResponses))
                while (pendingToolResponses.length() > 0) pendingToolResponses.remove(0)
            }
        }
        for (m in messages) {
            when (m.role) {
                "tool" -> {
                    pendingToolResponses.put(
                        JSONObject().put(
                            "functionResponse",
                            JSONObject()
                                .put("name", m.toolName ?: "")
                                .put("response", JSONObject().put("result", m.content))
                        )
                    )
                }
                "assistant" -> {
                    flushToolResponses()
                    val parts = JSONArray()
                    if (m.content.isNotEmpty()) parts.put(JSONObject().put("text", m.content))
                    for (tc in m.toolCalls) {
                        val args = runCatching { JSONObject(tc.arguments) }.getOrElse { JSONObject() }
                        parts.put(JSONObject().put("functionCall", JSONObject().put("name", tc.name).put("args", args)))
                    }
                    if (parts.length() > 0) {
                        contents.put(JSONObject().put("role", "model").put("parts", parts))
                    }
                }
                else -> {
                    flushToolResponses()
                    contents.put(
                        JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", m.content)))
                    )
                }
            }
        }
        flushToolResponses()
        body.put("contents", contents)

        if (tools.isNotEmpty()) {
            val decls = JSONArray()
            tools.forEach { t ->
                decls.put(
                    JSONObject()
                        .put("name", t.name)
                        .put("description", t.description)
                        .put("parameters", JSONObject(t.parametersJson))
                )
            }
            body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
        }
        body.put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))

        val url = baseUrl.trimEnd('/') +
            "/models/" + model.trim().removePrefix("models/") + ":streamGenerateContent?alt=sse"
        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("x-goog-api-key", apiKey)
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
            val toolCalls = mutableListOf<ApiToolCallAcc>()
            try {
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isEmpty()) continue
                    val evt = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    val err = evt.optJSONObject("error")
                    if (err != null) {
                        emit(StreamEvent.Failure("API error: ${err.optString("message")}"))
                        return@use
                    }
                    val candidates = evt.optJSONArray("candidates") ?: continue
                    for (i in 0 until candidates.length()) {
                        val cand = candidates.optJSONObject(i) ?: continue
                        val content = cand.optJSONObject("content") ?: continue
                        val parts = content.optJSONArray("parts") ?: continue
                        for (j in 0 until parts.length()) {
                            val part = parts.optJSONObject(j) ?: continue
                            val text = part.optString("text")
                            if (text.isNotEmpty()) emit(StreamEvent.TextDelta(text))
                            val fc = part.optJSONObject("functionCall")
                            if (fc != null) {
                                val name = fc.optString("name")
                                val args = fc.optJSONObject("args") ?: JSONObject()
                                toolCalls += ApiToolCallAcc(
                                    id = "call_${System.nanoTime()}_${toolCalls.size}",
                                    name = name,
                                    args = args.toString(),
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("GoogleClient", "stream read failed", e)
                emit(StreamEvent.Failure("Stream read failed: ${e.message}"))
                return@use
            }
            for (tc in toolCalls) {
                emit(StreamEvent.ToolCall(tc.id, tc.name, tc.args.ifEmpty { "{}" }))
            }
            emit(StreamEvent.Done(null))
        }
    }.flowOn(Dispatchers.IO)

    /** GET {base}/models (paginated) — returns model ids with the "models/" prefix stripped. */
    override suspend fun listModels(): List<String> {
        val out = mutableListOf<String>()
        var pageToken: String? = null
        var pages = 0
        do {
            var url = baseUrl.trimEnd('/') + "/models"
            if (!pageToken.isNullOrEmpty()) url += "?pageToken=" + android.net.Uri.encode(pageToken)
            val req = Request.Builder()
                .url(url)
                .get()
                .header("x-goog-api-key", apiKey)
                .build()
            http.newCall(req).execute().use { r ->
                val bodyText = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw Exception("HTTP ${r.code}: ${bodyText.take(300)}")
                val o = JSONObject(bodyText)
                val models = o.optJSONArray("models") ?: JSONArray()
                for (i in 0 until models.length()) {
                    out += models.getJSONObject(i).optString("name").removePrefix("models/")
                }
                pageToken = o.optString("nextPageToken").takeIf { it.isNotEmpty() && it != "null" }
            }
        } while (!pageToken.isNullOrEmpty() && ++pages < 10)
        return out.filter { it.isNotBlank() }.sorted()
    }

    private data class ApiToolCallAcc(val id: String, val name: String, val args: String)

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val sharedHttp: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
