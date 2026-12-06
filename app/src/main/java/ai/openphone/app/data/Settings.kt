package ai.openphone.app.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Provider settings, stored encrypted on device. Keys are per-provider: "<id>_api_key" etc. */
class Settings(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context.applicationContext,
        "openphone_secure_prefs",
        MasterKey.Builder(context.applicationContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /** Currently selected provider id. */
    var provider: String
        get() = prefs.getString("provider", "anthropic") ?: "anthropic"
        set(v) = prefs.edit().putString("provider", v).apply()

    fun baseUrl(id: String): String {
        val stored = prefs.getString("${id}_base_url", null)
        return if (stored.isNullOrBlank()) Providers.byId(id).defaultBaseUrl else stored
    }

    fun setBaseUrl(id: String, value: String) {
        prefs.edit().apply {
            if (value.isBlank()) remove("${id}_base_url") else putString("${id}_base_url", value.trim())
            apply()
        }
    }

    fun apiKey(id: String): String = prefs.getString("${id}_api_key", "") ?: ""

    fun setApiKey(id: String, value: String) =
        prefs.edit().putString("${id}_api_key", value.trim()).apply()

    fun model(id: String): String {
        val stored = prefs.getString("${id}_model", null)
        return if (stored.isNullOrBlank()) Providers.byId(id).defaultModel else stored
    }

    fun setModel(id: String, value: String) {
        prefs.edit().apply {
            if (value.isBlank()) remove("${id}_model") else putString("${id}_model", value.trim())
            apply()
        }
    }

    var maxTokens: Int
        get() = (prefs.getString("max_tokens", "8192") ?: "8192").toIntOrNull()?.coerceIn(256, 128_000) ?: 8192
        set(v) = prefs.edit().putString("max_tokens", v.toString()).apply()

    /** Convenience accessors for the currently selected provider. */
    val baseUrl: String get() = baseUrl(provider)
    val apiKey: String get() = apiKey(provider)
    val model: String get() = model(provider)

    fun isConfigured(): Boolean {
        val def = Providers.byId(provider)
        return !def.keyRequired || apiKey(provider).isNotBlank()
    }
}
