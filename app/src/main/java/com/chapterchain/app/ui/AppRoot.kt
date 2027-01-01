package com.chapterchain.app.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.chapterchain.app.AppContainer
import com.chapterchain.app.ui.account.AccountsScreen
import com.chapterchain.app.ui.dashboard.DashboardScreen
import com.chapterchain.app.ui.logs.ErrorDetailScreen
import com.chapterchain.app.ui.logs.LogsScreen
import com.chapterchain.app.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.MutableStateFlow

private class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("dashboard", "Dashboard", Icons.Filled.Home),
    Tab("accounts", "Accounts", Icons.Filled.Person),
    Tab("logs", "Logs", Icons.AutoMirrored.Filled.List),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

@Composable
fun AppRoot(container: AppContainer, requestedError: MutableStateFlow<Long?>) {
    val navigation = rememberNavController()
    val entry by navigation.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val requested by requestedError.collectAsStateWithLifecycle()

    LaunchedEffect(requested) {
        val logId = requested ?: return@LaunchedEffect
        navigation.navigate("error/$logId")
        requestedError.value = null
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar {
                TABS.forEach { tab ->
                    NavigationBarItem(
                        selected = route == tab.route,
                        onClick = { navigation.openTab(tab.route) },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navigation,
            startDestination = "dashboard",
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
        ) {
            val openError: (Long) -> Unit = { navigation.navigate("error/$it") }
            composable("dashboard") {
                DashboardScreen(container, onOpenError = openError, onOpenAccounts = { navigation.openTab("accounts") })
            }
            composable("accounts") { AccountsScreen(container) }
            composable("logs") { LogsScreen(container, onOpenError = openError) }
            composable("settings") { SettingsScreen(container) }
            composable("error/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                ErrorDetailScreen(
                    container,
                    logId = entry.arguments?.getLong("id") ?: -1L,
                    onBack = { navigation.popBackStack() },
                )
            }
        }
    }
}

private fun NavHostController.openTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
