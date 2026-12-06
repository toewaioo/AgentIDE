package com.agentide

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.agentide.feature.editor.EditorScreen
import com.agentide.feature.editor.EditorViewModel
import com.agentide.feature.git.GitScreen
import com.agentide.feature.terminal.TerminalScreen
import com.agentide.feature.workspace.WorkspaceScreen
import com.agentide.feature.workspace.WorkspaceViewModel
import com.agentide.ui.theme.AgentIDETheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * App shell (Phases 1–3): real Compose navigation across the
 * top-level destinations. Route names are frozen. The Workspace
 * is the start destination (v0.10.0: the Phase 1 Welcome screen
 * is deleted — it showed frozen "NOT INSTALLED" text even after
 * the runtime was installed, and every launch landed on it).
 *
 * Layout adapts to width: at >= 840dp a [NavigationRail] replaces
 * the bottom bar (tablets / landscape / Chromebooks); narrower
 * screens keep the bottom [NavigationBar].
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val mainViewModel: MainViewModel = hiltViewModel()
            val setupViewModel: SetupViewModel = hiltViewModel()
            val settings by mainViewModel.settings.collectAsStateWithLifecycle()
            val needsSetup by setupViewModel.needsSetup.collectAsStateWithLifecycle()
            AgentIDETheme(theme = settings.theme) {
                // Splash (v0.11.0): once per process — a config
                // change must not replay it, so the flag lives in
                // the companion object, not in composition.
                var showSplash by remember { mutableStateOf(!splashAlreadyShown) }
                Box(modifier = Modifier.fillMaxSize()) {
                    when (needsSetup) {
                        // First-run check still running: a plain
                        // background under the splash, so there is
                        // no flash of the Workspace.
                        null -> Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                        )
                        // First launch with downloads missing:
                        // the step-by-step setup wizard (v0.12.0).
                        true -> SetupScreen(viewModel = setupViewModel)
                        false -> AgentIDEShell()
                    }
                    if (showSplash) {
                        SplashScreen(onDone = {
                            splashAlreadyShown = true
                            showSplash = false
                        })
                    }
                }
            }
        }
    }

    companion object {
        private var splashAlreadyShown = false
    }
}

/** Frozen top-level routes. Do not rename without a migration note. */
sealed class Destination(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    data object Workspace : Destination("workspace", "Workspace", Icons.Filled.Folder)
    data object Editor : Destination("editor", "Editor", Icons.Filled.Code)
    data object Terminal : Destination("terminal", "Terminal", Icons.Filled.Terminal)
    data object Git : Destination("git", "Git", Icons.Filled.Source)
    data object Settings : Destination("settings", "Settings", Icons.Filled.Settings)

    companion object {
        /** Bottom-nav destinations. */
        val bottomNav: List<Destination> =
            listOf(Workspace, Editor, Terminal, Git, Settings)
        val all: List<Destination> =
            listOf(Workspace, Editor, Terminal, Git, Settings)
    }
}

private fun NavController.navigateTo(destination: Destination) {
    navigate(destination.route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
fun AgentIDEShell() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isSelected: (Destination) -> Boolean = { destination ->
        currentDestination?.hierarchy?.any { it.route == destination.route } == true
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        if (wide) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail {
                    Destination.bottomNav.forEach { destination ->
                        NavigationRailItem(
                            selected = isSelected(destination),
                            onClick = { navController.navigateTo(destination) },
                            icon = {
                                Icon(destination.icon, contentDescription = destination.label)
                            },
                            label = { Text(destination.label) },
                        )
                    }
                }
                NavHost(
                    navController = navController,
                    startDestination = Destination.Workspace.route,
                    modifier = Modifier.weight(1f),
                ) {
                    agentIDENavGraph(navController)
                }
            }
        } else {
            // Gap fix (v0.8.5): when the soft keyboard is open,
            // the bottom NavigationBar is hidden AND the Scaffold
            // stops reserving its bottom system inset — otherwise
            // the NavHost ends ~80dp above the window bottom and
            // the terminal's key bar floats that far above the
            // keyboard, with dead space between them (Ko's 19:34
            // screenshot). With the bar hidden and the bottom
            // inset dropped, the terminal screens extend to the
            // window bottom and their own imePadding puts the key
            // bar exactly on top of the keyboard.
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                contentWindowInsets = if (imeVisible) {
                    WindowInsets.systemBars.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                    )
                } else {
                    ScaffoldDefaults.contentWindowInsets
                },
                bottomBar = {
                    if (!imeVisible) {
                        NavigationBar {
                            Destination.bottomNav.forEach { destination ->
                                NavigationBarItem(
                                    selected = isSelected(destination),
                                    onClick = { navController.navigateTo(destination) },
                                    icon = {
                                        Icon(destination.icon, contentDescription = destination.label)
                                    },
                                    label = { Text(destination.label) },
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = Destination.Workspace.route,
                    modifier = Modifier.padding(innerPadding),
                ) {
                    agentIDENavGraph(navController)
                }
            }
        }
    }
}

private fun NavGraphBuilder.agentIDENavGraph(navController: NavController) {
    composable(Destination.Workspace.route) {
        val viewModel: WorkspaceViewModel = hiltViewModel()
        WorkspaceScreen(
            viewModel = viewModel,
            onOpenProject = { navController.navigateTo(Destination.Editor) },
        )
    }
    composable(Destination.Editor.route) {
        val viewModel: EditorViewModel = hiltViewModel()
        EditorScreen(
            viewModel = viewModel,
            onNavigateToWorkspace = { navController.navigateTo(Destination.Workspace) },
        )
    }
    composable(Destination.Terminal.route) { TerminalScreen() }
    composable(Destination.Git.route) { GitScreen() }
    composable(Destination.Settings.route) { SettingsScreen() }
}
