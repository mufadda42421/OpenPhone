package ai.openphone.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.openphone.app.data.ModelInfo
import ai.openphone.app.data.ModelsDev
import ai.openphone.app.data.Providers
import ai.openphone.app.data.Settings
import ai.openphone.app.ui.theme.Accent
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Provider + model picker (opened from the chip inside the chat prompt box).
 *
 * - Only CONFIGURED providers are offered (API key saved, or keyless like Ollama/LM Studio).
 * - Model list = LIVE discovery from the provider's own API (GET /models, Anthropic
 *   /v1/models, Gemini /models, Ollama /api/tags) fetched in parallel with the models.dev
 *   catalog, both capped at 20s so the sheet never hangs. Whichever source succeeds is
 *   authoritative: a real model is auto-selected and saved if the current one is a
 *   placeholder. Curated ids appear only as a labeled offline fallback.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ProviderModelPicker(
    settings: Settings,
    onSaved: (provider: String, model: String) -> Unit = { _, _ -> },
) {
    val configured = Providers.ALL.filter { !it.keyRequired || settings.apiKey(it.id).isNotBlank() }

    var provider by remember { mutableStateOf(settings.provider) }
    var model by remember { mutableStateOf(settings.model(provider)) }
    var customModel by remember { mutableStateOf(false) } // user typed a model id by hand
    var query by remember { mutableStateOf("") }
    val def = Providers.byId(provider)

    // live ids from the provider API; metadata from models.dev
    var liveIds by remember { mutableStateOf<List<String>?>(null) }
    var meta by remember { mutableStateOf<Map<String, ModelInfo>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun fetchModels() {
        loading = true
        fetchError = null
        val errors = mutableListOf<String>()
        coroutineScope {
            val liveJob = async {
                try {
                    withTimeout(20_000) {
                        Providers.listModels(provider, settings.baseUrl(provider), settings.apiKey(provider))
                    }
                } catch (e: Exception) {
                    errors += "API: ${e.message ?: e.javaClass.simpleName}"
                    null
                }
            }
            val metaJob = async {
                try {
                    withTimeout(20_000) {
                        val catalog = ModelsDev.catalog()
                        ModelsDev.definitionsFor(catalog, provider, settings.baseUrl(provider)).associateBy { it.id }
                    }
                } catch (e: Exception) {
                    errors += "models.dev: ${e.message ?: e.javaClass.simpleName}"
                    null
                }
            }
            liveIds = liveJob.await()
            val m = metaJob.await()
            if (m != null) meta = m
        }
        fetchError = errors.takeIf { it.isNotEmpty() }?.joinToString("; ")
        // Live list is authoritative: if the current model is blank/placeholder/not offered and
        // we got real models from either source, auto-select the first one and persist it.
        val source = liveIds ?: meta.keys.sorted()
        if (source.isNotEmpty() && !customModel) {
            if (model.isBlank() || model == def.defaultModel || model !in source) {
                model = source.first()
                settings.provider = provider
                settings.setModel(provider, model)
            }
        }
        loading = false
    }

    // If the current provider isn't configured, switch to the first configured one; fetch on open/change.
    LaunchedEffect(provider, configured.size) {
        if (configured.isNotEmpty() && configured.none { it.id == provider }) {
            provider = configured.first().id
            model = settings.model(provider)
            customModel = false
            return@LaunchedEffect
        }
        liveIds = null
        meta = emptyMap()
        fetchError = null
        query = ""
        if (!def.keyRequired || settings.apiKey(provider).isNotBlank()) fetchModels()
    }

    // merged rows: live ids first (API order), enriched with metadata; then models.dev-only ids
    val rows: List<Pair<String, ModelInfo?>> = run {
        val live = liveIds
        val base: List<Pair<String, ModelInfo?>> = when {
            live != null -> {
                val liveSet = live.toSet()
                live.map { id -> id to meta[id] } +
                    meta.entries.filter { it.key !in liveSet }.sortedBy { it.key }.map { e -> e.key to e.value }
            }
            meta.isNotEmpty() -> meta.entries.sortedBy { it.key }.map { e -> e.key to e.value }
            else -> def.models.map { m -> m to null }
        }
        if (query.isBlank()) base else base.filter { (id, info) ->
            id.contains(query, true) || (info?.label?.contains(query, true) == true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Provider (configured only)", style = MaterialTheme.typography.titleMedium)
        if (configured.isEmpty()) {
            Text(
                "No providers configured yet. Open ⚙ Settings in the top bar, pick a provider and paste its API key (Ollama/LM Studio need no key).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                configured.forEach { p ->
                    FilterChip(
                        selected = p.id == provider,
                        onClick = {
                            provider = p.id
                            model = settings.model(p.id)
                            customModel = false
                        },
                        label = { Text(p.name, fontSize = 12.sp) },
                    )
                }
            }
        }

        if (def.keyRequired && settings.apiKey(provider).isBlank()) {
            Text("⚠ No API key saved for ${def.name}. Open Settings (⚙) to add one.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else if (!def.keyRequired) {
            Text(def.hint.ifBlank { "No API key required for this provider." },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Model", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (loading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("loading from API…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { scope.launch { fetchModels() } }, enabled = !loading) {
                Text(if (liveIds == null && meta.isEmpty()) "⟳ Load models" else "⟳ Refresh")
            }
        }

        OutlinedTextField(
            value = model,
            onValueChange = { model = it; customModel = true },
            label = { Text("Model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        fetchError?.let {
            Text("Discovery issue: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        when {
            liveIds != null -> Text("Live from ${def.name}'s API + models.dev (${rows.size})",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            meta.isNotEmpty() -> Text("models.dev catalog for ${def.name} (${rows.size}) — provider API unreachable",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (rows.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search models") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(rows, key = { it.first }) { (id, info) ->
                    ModelRow(
                        id = id,
                        info = info,
                        selected = id == model,
                        onClick = { model = id; customModel = false },
                    )
                }
            }
        } else if (def.models.isNotEmpty()) {
            Text("Offline — showing built-in suggestions (may not match your API key):",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                def.models.filter { query.isBlank() || it.contains(query, true) }.forEach { m ->
                    AssistChip(onClick = { model = m; customModel = false }, label = { Text(Providers.shortModel(m, 24), style = MaterialTheme.typography.labelMedium) })
                }
            }
        } else {
            Text("Enter any model name above (e.g. your local Ollama model), or press ⟳ to load the server's list.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Button(
            onClick = {
                settings.provider = provider
                settings.setModel(provider, model.ifBlank { def.defaultModel })
                onSaved(provider, settings.model(provider))
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = androidx.compose.ui.graphics.Color.Black),
            enabled = configured.isNotEmpty(),
        ) { Text("Use ${def.name} / ${Providers.shortModel(model.ifBlank { def.defaultModel })}") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(id: String, info: ModelInfo?, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (selected) BorderStroke(1.dp, Accent) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    id,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                if (selected) Text("✓", color = Accent, fontSize = 12.sp)
            }
            val badges = buildList {
                info?.let {
                    if (it.tools) add("🛠 tools")
                    if (it.reasoning) add("🧠 reasoning")
                    if (it.imageInput) add("🖼 vision")
                    if (it.imageGeneration) add("🎨 image-gen")
                    if (it.free) add("free")
                    it.contextWindow?.let { c -> add("${c / 1000}k ctx") }
                    if (it.inputPerMToken != null) add("$${String.format("%.2f", it.inputPerMToken)}/M in")
                }
            }
            if (badges.isNotEmpty() || (info?.label != null && info.label != id)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 3.dp)) {
                    info?.label?.let { if (it != id) Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    badges.forEach { b ->
                        Text(b, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
