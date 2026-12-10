package com.usemagpie.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.usemagpie.app.ui.home.HomeScreen
import com.usemagpie.app.ui.log.LogScreen
import com.usemagpie.app.ui.panel.PanelScreen
import com.usemagpie.app.ui.providers.ProvidersScreen
import com.usemagpie.app.ui.settings.SettingsScreen
import com.usemagpie.app.ui.theme.MagpieTheme
import com.usemagpie.app.ui.usage.UsageScreen

class MainActivity : ComponentActivity() {

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        maybeAskNotif()
        setContent { AppRoot() }
    }

    private fun maybeAskNotif() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun AppRoot() {
    MagpieTheme {
        val nav = rememberNavController()
        NavHost(navController = nav, startDestination = "home") {
            composable("home") { HomeScreen(nav) }
            composable("panel") { PanelScreen(nav) }
            composable("providers") { ProvidersScreen(nav) }
            composable("usage") { UsageScreen(nav) }
            composable("log") { LogScreen(nav) }
            composable("settings") { SettingsScreen(nav) }
        }
    }
}
