package ai.openphone.app.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import ai.openphone.app.data.ChatMessage
import ai.openphone.app.data.Role
import ai.openphone.app.data.Session
import ai.openphone.app.ui.theme.Accent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectScreen(projectId: Long, navController: NavController, sessionId: Long = -1L) {
    val app = LocalContext.current.applicationContext as Application
    val vm = viewModel<ChatViewModel>(factory = ChatViewModelFactory(app, projectId, sessionId))
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val settings = remember { ai.openphone.app.data.Settings(app) }
    var showPicker by remember { mutableStateOf(false) }
    var pickerProvider by remember { mutableStateOf(settings.provider) }
    // derived so the composer chip always reflects what's saved (incl. auto-picked live models)
    val pickerModel by remember { derivedStateOf { settings.model(pickerProvider) } }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = { SessionsDrawer(vm, onClose = { scope.launch { drawerState.close() } }) },
    ) {
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                        title = {
                            Text(
                                vm.project?.name ?: "OpenPhone",
                                maxLines = 1,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Text("☰", fontSize = 20.sp)
                            }
                        },
                        actions = {
                            TextButton(onClick = { vm.toggleFiles() }) {
                                Text(if (vm.showFiles) "Chat" else "Files", color = Accent, fontWeight = FontWeight.Bold)
                            }
                            IconButton(onClick = { navController.navigate("settings") }) {
                                Text("⚙", fontSize = 20.sp)
                            }
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                }
            },
        ) { padding ->
            if (vm.showFiles) {
                FileBrowser(vm, Modifier.fillMaxSize().padding(padding))
            } else {
                ChatPane(vm, Modifier.fillMaxSize().padding(padding), onShowPicker = { showPicker = true }, pickerProvider = pickerProvider, pickerModel = pickerModel)
            }
        }
    }

    // model picker bottom sheet
    if (showPicker) {
        ModalBottomSheet(onDismissRequest = { showPicker = false }) {
            ProviderModelPicker(
                settings = settings,
                onSaved = { p, _ ->
                    pickerProvider = p
                    showPicker = false
                },
            )
        }
    }

    // permission dialog
    vm.permission?.let { p ->
        AlertDialog(
            onDismissRequest = { /* must choose */ },
            title = { Text("Allow ${p.tool}?") },
            text = {
                Column {
                    Text("OpenPhone wants to run this tool:", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                    ) {
                        Text(
                            p.argsSummary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = Color(0xFFD6DEEB),
                            modifier = Modifier.padding(12.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { vm.respondPermission(allow = true, always = true) }) { Text("Always") }
                    TextButton(onClick = { vm.respondPermission(allow = true, always = false) }) { Text("Allow") }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.respondPermission(allow = false, always = false) }) {
                    Text("Deny", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    // file viewer dialog
    vm.viewedFile?.let { (name, content) ->
        AlertDialog(
            onDismissRequest = { vm.viewedFile = null },
            title = { Text(name, maxLines = 2, fontSize = 15.sp, fontFamily = FontFamily.Monospace) },
            text = {
                Box(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(content, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = { vm.viewedFile = null }) { Text("Close") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionsDrawer(vm: ChatViewModel, onClose: () -> Unit) {
    ModalDrawerSheet {
        Column(Modifier.fillMaxHeight().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sessions", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Button(onClick = { vm.createSession(); onClose() }) { Text("+ New") }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(vm.sessions, key = { it.id }) { s ->
                    val active = s.id == vm.currentSessionId
                    Surface(
                        color = if (active) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().clickable { vm.switchSession(s.id); onClose() },
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.title, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(s.updatedAt)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { vm.deleteSession(s) }) { Text("✕", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatPane(
    vm: ChatViewModel,
    modifier: Modifier = Modifier,
    onShowPicker: () -> Unit = {},
    pickerProvider: String = "",
    pickerModel: String = "",
) {
    // centered max-width column (mobile-agent Container: max-w 800)
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
    Column(Modifier.widthIn(max = ai.openphone.app.ui.theme.MaxContentWidthDp.dp).fillMaxWidth().fillMaxHeight()) {
        vm.error?.let { err ->
            Surface(color = MaterialTheme.colorScheme.errorContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(err, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.error = null }) { Text("Dismiss") }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            reverseLayout = false,
        ) {
            if (vm.messages.isEmpty() && vm.streamingText.isEmpty()) {
                item { EmptyState(onPick = { vm.send(it) }) }
            }
            items(vm.messages, key = { it.id }) { msg ->
                MessageRow(msg)
            }
            if (vm.streamingText.isNotEmpty()) {
                item {
                    AssistantBubble { MarkdownText(vm.streamingText + " ▌") }
                }
            } else if (vm.busy) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Thinking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (vm.todos.isNotEmpty()) {
            TodoBar(vm.todos)
        }

        InputBar(vm, onShowPicker, pickerProvider, pickerModel)
    }
    }
}

// Ported from mobile-agent src/components/chat/empty-state.tsx (STARTER_PROMPTS + greeting)
private data class Starter(val icon: String, val title: String, val prompt: String)

private val STARTERS = listOf(
    Starter("🎨", "Design a page", "Design a landing page"),
    Starter("✉️", "Draft an email", "Draft a professional email"),
    Starter("💡", "Brainstorm ideas", "Brainstorm ideas for a side project"),
    Starter("🧠", "Remember a preference", "Remember that I prefer concise answers"),
)

private fun greeting(): String = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
    in 0..4 -> "Working late"
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

@Composable
private fun EmptyState(onPick: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(greeting(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text("What can I help you with?", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            STARTERS.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { s ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.weight(1f).clickable { onPick(s.prompt) },
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = MaterialTheme.shapes.extraLarge,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) { Text(s.icon, fontSize = 15.sp) }
                                }
                                Text(s.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2)
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MessageRow(msg: ChatMessage) {
    when (msg.role) {
        Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // mobile-agent Bubble default: bg-foreground (white in dark), text-background
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Text(msg.content, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onPrimary)
            }
        }
        Role.ASSISTANT -> Column {
            if (msg.toolCalls.isNotEmpty()) {
                msg.toolCalls.forEach { tc -> ToolCallChip(tc.name) }
            }
            if (msg.content.isNotBlank()) {
                AssistantBubble { MarkdownText(msg.content) }
            }
        }
        Role.TOOL -> ToolResultCard(msg.toolName ?: "tool", msg.content)
        Role.SYSTEM -> Unit
    }
}

@Composable
private fun AssistantBubble(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth()) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.widthIn(max = 560.dp),
        ) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
        }
    }
}

@Composable
private fun ToolCallChip(name: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                "⚙ $name",
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ToolResultCard(name: String, content: String) {
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp).clickable { expanded = !expanded },
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                "▸ $name",
                fontSize = 11.sp,
                color = ai.openphone.app.ui.theme.SyntaxFunction,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            )
            val preview = content.take(if (expanded) content.length else 240)
            Text(
                preview + if (!expanded && content.length > 240) "…" else "",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun TodoBar(todos: List<ai.openphone.app.agent.TodoItem>) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        androidx.compose.foundation.lazy.LazyRow(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(todos) { t ->
                val mark = when (t.status) { "completed" -> "✓"; "in_progress" -> "▸"; else -> "○" }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        "$mark ${t.content}",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        fontSize = 11.sp,
                        color = if (t.status == "completed") ai.openphone.app.ui.theme.SyntaxString else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun InputBar(
    vm: ChatViewModel,
    onShowPicker: () -> Unit = {},
    pickerProvider: String = "",
    pickerModel: String = "",
) {
    var text by remember { mutableStateOf("") }
    // mobile-agent composer: rounded-card container, transparent input, circular send button.
    // Model picker lives IN the prompt box (chip above the text field).
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            // model chip inside the composer
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .clickable(onClick = onShowPicker),
            ) {
                Text(
                    "🤖 ${ai.openphone.app.data.Providers.byId(pickerProvider.ifBlank { "anthropic" }).name} ▸ " +
                        ai.openphone.app.data.Providers.shortModel(pickerModel.ifBlank { "…" }, 22) + " ▾",
                    color = Accent,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message OpenPhone…") },
                maxLines = 6,
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
            )
            Spacer(Modifier.width(6.dp))
            FilledIconButton(
                onClick = {
                    if (vm.busy) {
                        vm.stop()
                    } else if (text.isNotBlank()) {
                        val t = text; text = ""
                        vm.send(t)
                    }
                },
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (vm.busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    contentColor = if (vm.busy) Color.White else MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(if (vm.busy) "■" else "➤", fontSize = 16.sp)
            }
            }
        }
    }
}

@Composable
private fun FileBrowser(vm: ChatViewModel, modifier: Modifier = Modifier) {
    Column(modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Files", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.refreshFiles() }) { Text("Refresh") }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(vm.fileTree, key = { it.relativePath }) { node ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !node.isDirectory) { vm.openFile(node.relativePath) }
                        .padding(start = (node.depth * 16).dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Text(
                        if (node.isDirectory) "▸ ${node.relativePath.substringAfterLast('/')}/" else node.relativePath.substringAfterLast('/'),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = if (node.isDirectory) Accent else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
