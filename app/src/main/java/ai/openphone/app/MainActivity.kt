package ai.openphone.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ai.openphone.app.ui.ProjectScreen
import ai.openphone.app.ui.ProjectsScreen
import ai.openphone.app.ui.SettingsScreen
import ai.openphone.app.ui.theme.OpenPhoneTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OpenPhoneTheme {
                val nav = rememberNavController()
                NavHost(navController = nav, startDestination = "projects") {
                    composable("projects") { ProjectsScreen(nav) }
                    composable(
                        route = "project/{projectId}",
                        arguments = listOf(navArgument("projectId") { type = NavType.LongType }),
                    ) { backStackEntry ->
                        val id = backStackEntry.arguments?.getLong("projectId") ?: 0L
                        ProjectScreen(projectId = id, navController = nav)
                    }
                    composable("settings") { SettingsScreen(nav) }
                }
            }
        }
    }
}
