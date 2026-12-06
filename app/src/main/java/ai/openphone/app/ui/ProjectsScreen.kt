package ai.openphone.app.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import ai.openphone.app.data.Db
import ai.openphone.app.data.Project
import ai.openphone.app.ui.theme.Accent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProjectsViewModel(app: Application) : AndroidViewModel(app) {
    private val db = Db(app)
    val projects: SnapshotStateList<Project> = androidx.compose.runtime.mutableStateListOf()

    init { refresh() }

    fun refresh() {
        projects.clear()
        projects.addAll(db.listProjects())
    }

    fun createProject(name: String): Project {
        val base = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        val dirName = sanitize(name).ifEmpty { "project-${System.currentTimeMillis()}" }
        var dir = File(File(base, "projects"), dirName)
        var n = 2
        while (dir.exists()) { dir = File(File(base, "projects"), "$dirName-$n"); n++ }
        dir.mkdirs()
        File(dir, "README.md").writeText("# $name\n\nCreated with OpenPhone.\n")
        val p = db.createProject(name.trim(), dir.absolutePath)
        refresh()
        return p
    }

    fun deleteProject(project: Project) {
        runCatching { File(project.path).deleteRecursively() }
        db.deleteProject(project.id)
        refresh()
    }

    private fun sanitize(s: String) =
        s.trim().lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-')
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(navController: NavController) {
    val vm: ProjectsViewModel = viewModel()
    var showCreate by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = { Text("OpenPhone", style = MaterialTheme.typography.titleLarge) },
                    actions = {
                        IconButton(onClick = { navController.navigate("settings") }) {
                            Text("⚙", style = MaterialTheme.typography.titleLarge)
                        }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreate = true }, containerColor = Accent) {
                Text("＋", style = MaterialTheme.typography.headlineSmall)
            }
        },
    ) { padding ->
        if (vm.projects.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(">_", style = MaterialTheme.typography.displayLarge, color = Accent)
                    Spacer(Modifier.height(12.dp))
                    Text("No projects yet", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Create a project — OpenPhone will work on the code inside it, right on your phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(vm.projects, key = { it.id }) { project ->
                    ProjectCard(
                        project = project,
                        onOpen = { navController.navigate("project/${project.id}") },
                        onDelete = { vm.deleteProject(project) },
                    )
                }
            }
        }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("New project") },
            text = {
                Column {
                    Text("The project gets its own private folder inside OpenPhone's storage.")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Project name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newName.isNotBlank()) {
                        val p = vm.createProject(newName)
                        newName = ""
                        showCreate = false
                        navController.navigate("project/${p.id}")
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ProjectCard(project: Project, onOpen: () -> Unit, onDelete: () -> Unit) {
    var confirmDelete by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            modifier = Modifier.padding(16.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("</>", style = MaterialTheme.typography.titleLarge, color = Accent)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(project.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    File(project.path).name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    "Created ${SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(project.createdAt))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { confirmDelete = true }) { Text("🗑", fontSize = androidx.compose.ui.unit.TextUnit(16f, androidx.compose.ui.unit.TextUnitType.Sp)) }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${project.name}?") },
            text = { Text("This deletes the project directory and all sessions. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { onDelete(); confirmDelete = false }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}
