package ai.openphone.app.ui

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import ai.openphone.app.data.Providers
import ai.openphone.app.data.Settings
import ai.openphone.app.ui.theme.Accent
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(navController: NavController) {
    val app = LocalContext.current.applicationContext as Application
    val settings = remember { Settings(app) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(settings.provider) }
    val def = Providers.byId(provider)
    var baseUrl by remember { mutableStateOf(settings.baseUrl(provider)) }
    var apiKey by remember { mutableStateOf(settings.apiKey(provider)) }
    var model by remember { mutableStateOf(settings.model(provider)) }
    var maxTokens by remember { mutableStateOf(settings.maxTokens.toString()) }
    var urlError by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }

    fun reloadFor(p: String) {
        provider = p
        baseUrl = settings.baseUrl(p)
        apiKey = settings.apiKey(p)
        model = settings.model(p)
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = { Text("Settings") },
                    navigationIcon = { TextButton(onClick = { navController.popBackStack() }) { Text("← Back", color = Accent) } },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Provider", style = MaterialTheme.typography.titleMedium)

            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(
                    value = def.name,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Provider") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier.menuAnchor().fillMaxWidth(),
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    Providers.ALL.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name + if (p.keyRequired) "" else " (no key)") },
                            onClick = { reloadFor(p.id); expanded = false },
                        )
                    }
                }
            }

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it; urlError = null },
                label = { Text("Base URL (default: ${def.defaultBaseUrl})") },
                singleLine = true,
                isError = urlError != null,
                supportingText = urlError?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )

            if (def.keyRequired) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (apiKey.isNotBlank()) "✓ key saved (encrypted)" else "No key saved yet",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (apiKey.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(def.hint.ifBlank { "No API key required for this provider." },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Model (default: ${def.defaultModel})") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (def.models.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    def.models.forEach { m ->
                        AssistChip(onClick = { model = m }, label = { Text(Providers.shortModel(m, 24), style = MaterialTheme.typography.labelMedium) })
                    }
                }
            }

            OutlinedTextField(
                value = maxTokens,
                onValueChange = { maxTokens = it.filter(Char::isDigit).take(6) },
                label = { Text("Max output tokens") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    val url = baseUrl.trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        urlError = "URL must start with http:// or https://"
                        return@Button
                    }
                    settings.provider = provider
                    settings.setBaseUrl(provider, if (url == def.defaultBaseUrl) "" else url)
                    if (def.keyRequired) settings.setApiKey(provider, apiKey)
                    settings.setModel(provider, model)
                    settings.maxTokens = maxTokens.toIntOrNull()?.coerceIn(256, 128_000) ?: 8192
                    scope.launch { snackbarHostState.showSnackbar("Saved ${def.name} settings") }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Accent),
            ) { Text("Save") }

            HorizontalDivider()
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text(
                "OpenPhone — a native Android port of OpenCode (MIT).\n" +
                    "The agent loop runs fully on-device. API keys are stored in the app's encrypted " +
                    "preferences and are only sent to the endpoint configured for the selected provider.\n\n" +
                    "Providers: ${Providers.ALL.joinToString { it.name }}. Most use the OpenAI-compatible " +
                    "/chat/completions protocol; Anthropic uses the Messages API; Google uses the " +
                    "Generative Language API. You can also point any OpenAI-compatible provider at a local " +
                    "server (Ollama etc.) via its base URL — http:// is allowed.\n\n" +
                    "Android shell note: /system/bin/sh is a toybox shell; common tools (cat, ls, grep, sed) work, " +
                    "but desktop GNU tooling, git, node, etc. must be installed separately to be usable by the agent.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
