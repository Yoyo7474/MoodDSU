package com.mooddsu.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.mooddsu.app.core.PrivilegeManager
import com.mooddsu.app.ui.settings.SettingsScreen
import com.mooddsu.app.ui.settings.SettingsViewModel
import com.mooddsu.app.ui.store.StoreScreen
import com.mooddsu.app.ui.store.StoreViewModel
import com.mooddsu.app.ui.theme.MoodDsuTheme
import com.mooddsu.app.ui.vault.VaultScreen
import com.mooddsu.app.ui.vault.VaultViewModel
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

private enum class MoodDsuRoute(val route: String, val label: String) {
    VAULT("vault", "My OSes"),
    STORE("store", "GSI Store"),
    SETTINGS("settings", "Settings"),
}

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* Optional */ }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        val container = (application as MoodDsuApplication).container
        lifecycleScope.launch {
            container.privilegeManager.refreshPrivilegeState()
        }
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == PrivilegeManager.SHIZUKU_REQUEST_CODE && grantResult == PackageManager.PERMISSION_GRANTED) {
            val container = (application as MoodDsuApplication).container
            container.privilegeManager.bindShizukuService()
            lifecycleScope.launch {
                container.privilegeManager.refreshPrivilegeState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        }

        setContent {
            MoodDsuTheme {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = backStackEntry?.destination?.route ?: MoodDsuRoute.VAULT.route

                val vaultViewModel: VaultViewModel = viewModel()
                val storeViewModel: StoreViewModel = viewModel()
                val settingsViewModel: SettingsViewModel = viewModel()

                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentRoute == MoodDsuRoute.VAULT.route,
                                onClick = {
                                    navController.navigate(MoodDsuRoute.VAULT.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Outlined.Layers, contentDescription = null) },
                                label = { Text(MoodDsuRoute.VAULT.label) },
                            )
                            NavigationBarItem(
                                selected = currentRoute == MoodDsuRoute.STORE.route,
                                onClick = {
                                    navController.navigate(MoodDsuRoute.STORE.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Outlined.Explore, contentDescription = null) },
                                label = { Text(MoodDsuRoute.STORE.label) },
                            )
                            NavigationBarItem(
                                selected = currentRoute == MoodDsuRoute.SETTINGS.route,
                                onClick = {
                                    navController.navigate(MoodDsuRoute.SETTINGS.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                                label = { Text(MoodDsuRoute.SETTINGS.label) },
                            )
                        }
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = innerPadding.calculateBottomPadding()),
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = MoodDsuRoute.VAULT.route,
                        ) {
                            composable(MoodDsuRoute.VAULT.route) {
                                VaultScreen(
                                    viewModel = vaultViewModel,
                                    onOpenStore = {
                                        navController.navigate(MoodDsuRoute.STORE.route) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                )
                            }
                            composable(MoodDsuRoute.STORE.route) {
                                StoreScreen(
                                    viewModel = storeViewModel,
                                    onNavigateToVault = {
                                        navController.navigate(MoodDsuRoute.VAULT.route) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    onOpenSettings = {
                                        navController.navigate(MoodDsuRoute.SETTINGS.route) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                )
                            }
                            composable(MoodDsuRoute.SETTINGS.route) {
                                SettingsScreen(viewModel = settingsViewModel)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
        super.onDestroy()
    }
}
