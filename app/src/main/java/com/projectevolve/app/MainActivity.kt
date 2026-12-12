package com.projectevolve.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.*
import androidx.navigation.NavGraph.Companion.findStartDestination
import com.projectevolve.app.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { EvolveTheme { EvolveApp() } }
    }
}

private data class Dest(val route: String, val label: String, val icon: ImageVector)

private val dests = listOf(
    Dest("home", "Home", Icons.Default.Home),
    Dest("chat", "Chat", Icons.AutoMirrored.Filled.Send),
    Dest("memory", "Memory", Icons.Default.Edit),
    Dest("workspace", "Workspace", Icons.AutoMirrored.Filled.List),
    Dest("evolution", "Evolution", Icons.Default.Refresh)
)

@Composable
fun EvolveApp(vm: EvolveViewModel = viewModel()) {
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val go: (String) -> Unit = { r ->
        nav.navigate(r) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                dests.forEach { d ->
                    NavigationBarItem(
                        selected = route == d.route,
                        onClick = { go(d.route) },
                        icon = { Icon(d.icon, contentDescription = d.label) },
                        label = { Text(d.label) }
                    )
                }
            }
        }
    ) { pad ->
        NavHost(nav, startDestination = "home", modifier = Modifier.padding(pad).consumeWindowInsets(pad)) {
            composable("home") { HomeScreen(vm, go) }
            composable("chat") { ChatScreen(vm) }
            composable("memory") { MemoryScreen(vm) }
            composable("workspace") { WorkspaceScreen(vm) }
            composable("evolution") { EvolutionScreen(vm) }
            composable("model") { ModelScreen(vm) }
        }
    }
}
