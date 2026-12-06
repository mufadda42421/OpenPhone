package ai.openphone.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Ported from mobile-agent (MIT) src/modules/config/models-dev-catalog.ts:
 * fetches https://models.dev/api.json (5-minute cache) and turns it into
 * curated model definitions (label, context window, capabilities, pricing)
 * for a provider — matched by provider id (with aliases) or by base-URL
 * host/path matching for custom OpenAI-compatible providers.
 */
data class ModelInfo(
    val id: String,
    val label: String,
    val contextWindow: Long?,
    val tools: Boolean,
    val reasoning: Boolean,
    val imageInput: Boolean,
    val imageGeneration: Boolean,
    val free: Boolean,
    val small: Boolean,
    val inputPerMToken: Double?,
    val outputPerMToken: Double?,
)

object ModelsDev {
    private const val URL = "https://models.dev/api.json"
    private const val TTL_MS = 5 * 60 * 1000L

    // PROVIDER_ID_ALIASES from mobile-agent
    private val ALIASES = mapOf(
        "fireworks" to "fireworks-ai",
        "openai-api" to "openai",
        "openai-chatgpt" to "openai",
    )

    // OpenCode Zen serves some families over non-chat protocols; skip those ids.
    private val OPENCODE_CHAT_ONLY = Regex("^(?:claude|gemini|gpt-5|grok|qwen3)", RegexOption.IGNORE_CASE)
    private val NON_CHAT_MODEL_ID = Regex("embedding|moderation", RegexOption.IGNORE_CASE)
    private val SMALL_MODEL = Regex("(?:mini|nano|small|flash-lite)", RegexOption.IGNORE_CASE)

    private var cache: Pair<Long, JSONObject>? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Raw catalog: { providerKey: { api, models: {...} } }. Throws on failure. */
    suspend fun catalog(): JSONObject = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        cache?.let { (t, c) -> if (now - t < TTL_MS) return@withContext c }
        val req = Request.Builder().url(URL).header("Accept", "application/json").get().build()
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw Exception("models.dev HTTP ${r.code}")
            val c = JSONObject(body)
            cache = now to c
            c
        }
    }

    private fun normalize(url: String): String =
        url.trim().lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/')

    /** baseUrlsMatch() from mobile-agent. */
    private fun baseUrlsMatch(a0: String, b0: String): Boolean {
        val a = normalize(a0); val b = normalize(b0)
        if (a == b) return true
        val ai = a.indexOf('/'); val bi = b.indexOf('/')
        val aHost = if (ai == -1) a else a.substring(0, ai)
        val bHost = if (bi == -1) b else b.substring(0, bi)
        if (aHost != bHost) return false
        val aRest = if (ai == -1) "" else a.substring(ai)
        val bRest = if (bi == -1) "" else b.substring(bi)
        return aRest.startsWith(bRest) || bRest.startsWith(aRest)
    }

    private fun pathSegments(url: String) = normalize(url).split('/').filter { it.isNotEmpty() }.size

    /** resolveModelsDevProviderKey() from mobile-agent. */
    fun resolveKey(catalog: JSONObject, providerId: String, baseUrl: String): String? {
        val known = Providers.ALL.any { it.id == providerId }
        if (known) return ALIASES[providerId] ?: providerId
        // custom openai-compatible provider: match by base URL
        val candidates = mutableListOf<Pair<String, String>>()
        val keys = catalog.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val api = catalog.optJSONObject(k)?.optString("api") ?: continue
            if (baseUrlsMatch(api, baseUrl)) candidates += k to api
        }
        if (candidates.isEmpty()) return null
        val exact = candidates.firstOrNull { normalize(it.second) == normalize(baseUrl) }
        if (exact != null) return exact.first
        return candidates.minByOrNull { pathSegments(it.second) }?.first
    }

    private fun perToken(v: Double?) = if (v != null && v.isFinite()) v / 1_000_000.0 else null

    /** getModelsDevDefinitionsForProvider() from mobile-agent. */
    fun definitionsFor(catalog: JSONObject, providerId: String, baseUrl: String): List<ModelInfo> {
        val def = Providers.byId(providerId)
        if (def.kind == ProviderKind.OLLAMA) return emptyList()
        val key = resolveKey(catalog, providerId, baseUrl) ?: return emptyList()
        val models = catalog.optJSONObject(key)?.optJSONObject("models") ?: return emptyList()
        val out = mutableListOf<ModelInfo>()
        val keys = models.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val m = models.optJSONObject(k) ?: continue
            if (m.optString("status") == "deprecated") continue
            val id = m.optString("id").ifBlank { k }.trim()
            if (id.isEmpty()) continue
            if (key == "opencode" && OPENCODE_CHAT_ONLY.containsMatchIn(id)) continue
            if (NON_CHAT_MODEL_ID.containsMatchIn(id)) continue
            val inputMods = m.optJSONObject("modalities")?.optJSONArray("input")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
            val outputMods = m.optJSONObject("modalities")?.optJSONArray("output")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
            val imageGen = outputMods.contains("image")
            if (outputMods.isNotEmpty() && !imageGen && !outputMods.contains("text")) continue
            val cost = m.optJSONObject("cost")
            out += ModelInfo(
                id = id,
                label = m.optString("name").ifBlank { id }.trim(),
                contextWindow = m.optJSONObject("limit")?.optLong("context")?.takeIf { it > 0 },
                tools = m.optBoolean("tool_call", false),
                reasoning = m.optBoolean("reasoning", false),
                imageInput = inputMods.contains("image") || m.optBoolean("attachment", false),
                imageGeneration = imageGen,
                free = cost?.optDouble("input") == 0.0 && cost?.optDouble("output") == 0.0,
                small = SMALL_MODEL.containsMatchIn(id),
                inputPerMToken = perToken(cost?.optDouble("input")?.takeIf { !it.isNaN() }),
                outputPerMToken = perToken(cost?.optDouble("output")?.takeIf { !it.isNaN() }),
            )
        }
        return out.sortedBy { it.id }
    }

    /** Look up metadata for one model id (exact, then "provider/id" suffix, then global). */
    fun findModel(catalog: JSONObject, providerId: String, modelId: String): ModelInfo? {
        val key = ALIASES[providerId] ?: providerId
        fun scan(provider: JSONObject?): ModelInfo? {
            if (provider == null) return null
            val models = provider.optJSONObject("models") ?: return null
            val direct = models.optJSONObject(modelId) ?: models.keys().asSequence().firstOrNull { models.optJSONObject(it)?.optString("id") == modelId }?.let { models.optJSONObject(it) }
            val m = direct ?: models.keys().asSequence().firstOrNull { (models.optJSONObject(it)?.optString("id") ?: it).endsWith("/$modelId") }?.let { models.optJSONObject(it) }
            return m?.let { toInfo(it, modelId) }
        }
        return scan(catalog.optJSONObject(key))
            ?: catalog.keys().asSequence().mapNotNull { scan(catalog.optJSONObject(it)) }.firstOrNull()
    }

    private fun toInfo(m: JSONObject, fallbackId: String): ModelInfo {
        val id = m.optString("id").ifBlank { fallbackId }.trim()
        val inputMods = m.optJSONObject("modalities")?.optJSONArray("input")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
        val outputMods = m.optJSONObject("modalities")?.optJSONArray("output")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
        val cost = m.optJSONObject("cost")
        return ModelInfo(
            id = id,
            label = m.optString("name").ifBlank { id }.trim(),
            contextWindow = m.optJSONObject("limit")?.optLong("context")?.takeIf { it > 0 },
            tools = m.optBoolean("tool_call", false),
            reasoning = m.optBoolean("reasoning", false),
            imageInput = inputMods.contains("image") || m.optBoolean("attachment", false),
            imageGeneration = outputMods.contains("image"),
            free = cost?.optDouble("input") == 0.0 && cost?.optDouble("output") == 0.0,
            small = SMALL_MODEL.containsMatchIn(id),
            inputPerMToken = perToken(cost?.optDouble("input")?.takeIf { !it.isNaN() }),
            outputPerMToken = perToken(cost?.optDouble("output")?.takeIf { !it.isNaN() }),
        )
    }
}
