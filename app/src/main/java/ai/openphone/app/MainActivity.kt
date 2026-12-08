package ai.openphone.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ai.openphone.app.agent.AgentForegroundService
import ai.openphone.app.ui.ProjectScreen
import ai.openphone.app.ui.ProjectsScreen
import ai.openphone.app.ui.SettingsScreen
import ai.openphone.app.ui.theme.OpenPhoneTheme

class MainActivity : ComponentActivity() {
    private val openSession = mutableStateOf<Pair<Long, Long>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        requestNotificationPermission()
        setContent {
            OpenPhoneTheme {
                val nav = rememberNavController()
                LaunchedEffect(openSession.value) {
                    openSession.value?.let { (projectId, sessionId) ->
                        nav.navigate("project/$projectId?sessionId=$sessionId")
                        openSession.value = null
                    }
                }
                NavHost(navController = nav, startDestination = "projects") {
                    composable("projects") { ProjectsScreen(nav) }
                    composable(
                        route = "project/{projectId}?sessionId={sessionId}",
                        arguments = listOf(
                            navArgument("projectId") { type = NavType.LongType },
                            navArgument("sessionId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            },
                        ),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getLong("projectId") ?: 0L
                        val sessionId = backStackEntry.arguments?.getLong("sessionId") ?: -1L
                        ProjectScreen(projectId = id, navController = nav, sessionId = sessionId)
                    }
                    composable("settings") { SettingsScreen(nav) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val projectId = intent.getLongExtra(AgentForegroundService.EXTRA_PROJECT_ID, -1L)
        val sessionId = intent.getLongExtra(AgentForegroundService.EXTRA_SESSION_ID, -1L)
        if (projectId > 0 && sessionId > 0) openSession.value = projectId to sessionId
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7001)
        }
    }
}
