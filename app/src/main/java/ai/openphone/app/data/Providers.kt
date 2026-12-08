package ai.openphone.app.data

import ai.openphone.app.llm.AnthropicClient
import ai.openphone.app.llm.GoogleClient
import ai.openphone.app.llm.LlmClient
import ai.openphone.app.llm.OpenAiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class ProviderKind { ANTHROPIC, GEMINI, OPENAI_COMPAT, OLLAMA }

data class ProviderDef(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val models: List<String> = emptyList(),
    val keyRequired: Boolean = true,
    val extraHeaders: Map<String, String> = emptyMap(),
    val hint: String = "",
)

/**
 * Registry of supported LLM providers, ported from mobile-agent (MIT,
 * github.com/TecnicalBot/mobile-agent, src/modules/providers).
 * OpenCode Desktop delegates to its `opencode` server's provider layer;
 * OpenPhone implements the provider protocols directly.
 */
object Providers {
    val ALL: List<ProviderDef> = listOf(
        ProviderDef(
            id = "anthropic", name = "Anthropic", kind = ProviderKind.ANTHROPIC,
            defaultBaseUrl = "https://api.anthropic.com", defaultModel = "claude-sonnet-4-5",
            models = listOf("claude-sonnet-4-5", "claude-sonnet-4-6", "claude-opus-4-5", "claude-opus-4-1", "claude-haiku-4-5", "claude-3-5-haiku-latest"),
        ),
        ProviderDef(
            id = "openai", name = "OpenAI API", kind = ProviderKind.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.openai.com/v1", defaultModel = "gpt-5.2",
            models = listOf("gpt-5.4", "gpt-5.2", "gpt-5.1", "gpt-5", "gpt-4.1", "gpt-4o", "gpt-4o-mini", "o3-mini"),
        ),
        ProviderDef(
            id = "google", name = "Google Gemini", kind = ProviderKind.GEMINI,
            defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta", defaultModel = "gemini-3-pro-preview",
            models = listOf("gemini-3-pro-preview", "gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash"),
        ),
        ProviderDef(
            id = "openrouter", name = "OpenRouter", kind = ProviderKind.OPENAI_COMPAT,
            defaultBaseUrl = "https://openrouter.ai/api/v1", defaultModel = "anthropic/claude-sonnet-4-5",
            models = listOf(
                "anthropic/claude-sonnet-4-5", "openai/gpt-5.2", "google/gemini-2.5-pro",
                "meta-llama/llama-3.3-70b-instruct:free", "deepseek/deepseek-chat-v3.1", "qwen/qwen3-235b-a22b:free",
            ),
            extraHeaders = mapOf("X-Title" to "OpenPhone", "HTTP-Referer" to "https://github.com/openphone"),
        ),
        ProviderDef(
            id = "xai", name = "xAI (Grok)", kind = ProviderKind.OPENAI_COMPAT,
            defaultBaseUrl = "https://api.x.ai/v1", defaultModel = "grok-4",
            models = listOf("grok-4", "grok-4.20", "grok-3", "grok-3-mini", "grok-2-latest"),
        ),
        ProviderDef(
            id = "ollama", name = "Ollama (local)", kind = ProviderKind.OLLAMA,
            defaultBaseUrl = "http://localhost:11434/v1", defaultModel = "llama3.2",
            keyRequired = false,
            hint = "No API key needed. Chat goes to {base}/chat/completions; models are discovered live from {host}/api/tags. Run Ollama on this device (e.g. Termux) or point the base URL at your server.",
        ),
        // ---- OpenAI-compatible profiles (mobile-agent openai-compatible.ts) ----
        ProviderDef("baseten", "Baseten", ProviderKind.OPENAI_COMPAT, "https://inference.baseten.co/v1", "baseten/…"),
        ProviderDef("cerebras", "Cerebras", ProviderKind.OPENAI_COMPAT, "https://api.cerebras.ai/v1", "llama-3.3-70b", listOf("llama-3.3-70b", "llama3.1-8b", "qwen-3-32b", "gpt-oss-120b")),
        ProviderDef("deepinfra", "DeepInfra", ProviderKind.OPENAI_COMPAT, "https://api.deepinfra.com/v1/openai", "meta-llama/Llama-3.3-70B-Instruct"),
        ProviderDef("deepseek", "DeepSeek", ProviderKind.OPENAI_COMPAT, "https://api.deepseek.com/v1", "deepseek-chat", listOf("deepseek-chat", "deepseek-reasoner")),
        ProviderDef("fireworks", "Fireworks AI", ProviderKind.OPENAI_COMPAT, "https://api.fireworks.ai/inference/v1", "accounts/fireworks/models/…"),
        ProviderDef("groq", "Groq", ProviderKind.OPENAI_COMPAT, "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "openai/gpt-oss-120b", "qwen/qwen3-32b")),
        ProviderDef("opencode", "OpenCode Zen", ProviderKind.OPENAI_COMPAT, "https://opencode.ai/zen/v1", "gpt-5", listOf("gpt-5", "claude-sonnet-4-5", "gemini-3-pro", "grok-4", "qwen3-coder")),
        ProviderDef("togetherai", "Together AI", ProviderKind.OPENAI_COMPAT, "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
        ProviderDef("vercel", "Vercel AI Gateway", ProviderKind.OPENAI_COMPAT, "https://ai-gateway.vercel.sh/v1", "openai/gpt-5.2"),
        ProviderDef("mistral", "Mistral AI", ProviderKind.OPENAI_COMPAT, "https://api.mistral.ai/v1", "mistral-large-latest", listOf("mistral-large-latest", "mistral-small-latest", "codestral-latest", "open-mistral-nemo")),
        ProviderDef("nvidia", "NVIDIA NIM", ProviderKind.OPENAI_COMPAT, "https://integrate.api.nvidia.com/v1", "meta/llama-3.3-70b-instruct", listOf("meta/llama-3.3-70b-instruct", "deepseek-ai/deepseek-v3", "qwen/qwen2.5-coder-32b-instruct", "mistralai/mistral-small-3.1-24b-instruct-2503")),
        ProviderDef("zai", "Z.AI", ProviderKind.OPENAI_COMPAT, "https://api.z.ai/api/paas/v4", "glm-4.6"),
        ProviderDef("zhipuai", "Zhipu AI", ProviderKind.OPENAI_COMPAT, "https://open.bigmodel.cn/api/paas/v4", "glm-4-plus"),
        ProviderDef("moonshotai", "Moonshot AI", ProviderKind.OPENAI_COMPAT, "https://api.moonshot.ai/v1", "kimi-k2-thinking"),
        ProviderDef("minimax", "MiniMax", ProviderKind.OPENAI_COMPAT, "https://api.minimax.io/v1", "MiniMax-M2"),
        ProviderDef("ollama-cloud", "Ollama Cloud", ProviderKind.OPENAI_COMPAT, "https://ollama.com/v1", "llama3.2"),
        ProviderDef("lmstudio", "LM Studio (local)", ProviderKind.OPENAI_COMPAT, "http://127.0.0.1:1234/v1", "local-model", keyRequired = false, hint = "No API key. Start LM Studio's local server (default http://127.0.0.1:1234/v1)."),
        ProviderDef("huggingface", "Hugging Face", ProviderKind.OPENAI_COMPAT, "https://router.huggingface.co/v1", "meta-llama/Llama-3.3-70B-Instruct"),
        ProviderDef("nebius", "Nebius Token Factory", ProviderKind.OPENAI_COMPAT, "https://api.tokenfactory.nebius.com/v1", "meta-llama/Llama-3.3-70B-Instruct"),
        ProviderDef("siliconflow", "SiliconFlow", ProviderKind.OPENAI_COMPAT, "https://api.siliconflow.com/v1", "Qwen/Qwen3-32B"),
        ProviderDef("requesty", "Requesty", ProviderKind.OPENAI_COMPAT, "https://router.requesty.ai/v1", "openai/gpt-4o"),
        ProviderDef("kilo", "Kilo Gateway", ProviderKind.OPENAI_COMPAT, "https://api.kilo.ai/api/gateway", "anthropic/claude-sonnet-4-5"),
        ProviderDef("poe", "Poe", ProviderKind.OPENAI_COMPAT, "https://api.poe.com/v1", "Claude-Sonnet-4.5"),
        ProviderDef("venice", "Venice AI", ProviderKind.OPENAI_COMPAT, "https://api.venice.ai/api/v1", "llama-3.3-70b"),
        ProviderDef("302ai", "302.AI", ProviderKind.OPENAI_COMPAT, "https://api.302.ai/v1", "gpt-5"),
        ProviderDef("novita-ai", "Novita AI", ProviderKind.OPENAI_COMPAT, "https://api.novita.ai/openai", "deepseek/deepseek-v3"),
    )

    fun byId(id: String): ProviderDef = ALL.firstOrNull { it.id == id } ?: ALL.first()

    /** Short label for chips, e.g. "anthropic/claude-sonnet-4-5" -> "claude-sonnet-4-5". */
    fun shortModel(model: String, max: Int = 18): String {
        val tail = model.substringAfterLast('/')
        return if (tail.length > max) tail.take(max - 1) + "…" else tail
    }

    fun createClient(id: String, baseUrl: String, apiKey: String, model: String): LlmClient {
        val def = byId(id)
        val requestModel = canonicalModel(id, model)
        return when (def.kind) {
            ProviderKind.ANTHROPIC -> AnthropicClient(baseUrl, apiKey, model)
            ProviderKind.GEMINI -> GoogleClient(baseUrl, apiKey, model)
            ProviderKind.OPENAI_COMPAT -> OpenAiClient(
                baseUrl, apiKey, requestModel,
                extraHeaders = def.extraHeaders,
                // NVIDIA exposes the base StarCoder2 models through legacy /completions.
                useCompletionsEndpoint = id == "nvidia" && requestModel.startsWith("bigcode/starcoder2-"),
            )
            ProviderKind.OLLAMA -> OpenAiClient(ollamaChatBase(baseUrl), apiKey, model)
        }
    }

    /** NVIDIA's catalog can return bare StarCoder ids, but inference requires the publisher prefix. */
    fun canonicalModel(providerId: String, model: String): String {
        if (providerId != "nvidia") return model
        return when (model.trim()) {
            "starcoder2-15b" -> "bigcode/starcoder2-15b"
            "starcoder2-7b" -> "bigcode/starcoder2-7b"
            "starcoder2-3b" -> "bigcode/starcoder2-3b"
            else -> model.trim()
        }
    }

    /** Ollama: chat uses {host}/v1, discovery uses {host}/api/tags (mobile-agent ollama-models.ts). */
    private fun ollamaChatBase(baseUrl: String): String {
        val b = baseUrl.trim().trimEnd('/')
        return if (b.endsWith("/v1") || b.endsWith("/api")) b else "$b/v1"
    }

    private fun ollamaHostBase(baseUrl: String): String =
        baseUrl.trim().trimEnd('/').removeSuffix("/v1").removeSuffix("/api")

    /**
     * Live model list. For Ollama this is GET {host}/api/tags (ported from mobile-agent);
     * otherwise the client's own /models endpoint.
     */
    suspend fun listModels(id: String, baseUrl: String, apiKey: String): List<String> = withContext(Dispatchers.IO) {
        val def = byId(id)
        if (def.kind == ProviderKind.OLLAMA) {
            val req = Request.Builder()
                .url(ollamaHostBase(baseUrl) + "/api/tags")
                .get()
                .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                .build()
            http.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw Exception("HTTP ${r.code}: ${body.take(300)}")
                val arr = JSONObject(body).optJSONArray("models") ?: throw Exception("unexpected /api/tags response")
                return@withContext (0 until arr.length())
                    .mapNotNull { i ->
                        val m = arr.optJSONObject(i) ?: return@mapNotNull null
                        (m.optString("model").ifBlank { m.optString("name") }).ifBlank { null }
                    }
                    .sorted()
            }
        }
        createClient(id, baseUrl, apiKey, "").listModels()
            .map { canonicalModel(id, it) }
            .distinct()
            .sorted()
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
}
