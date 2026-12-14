package com.ayuware.filemanager

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.ayuware.filemanager.ui.MainViewModel
import com.ayuware.filemanager.ui.ScreenRoute
import com.ayuware.filemanager.ui.screens.BrowserScreen
import com.ayuware.filemanager.ui.screens.FtpServerScreen
import com.ayuware.filemanager.ui.screens.ImageViewerScreen
import com.ayuware.filemanager.ui.screens.NetworkScreen
import com.ayuware.filemanager.ui.screens.SettingsScreen
import com.ayuware.filemanager.ui.screens.SshTerminalScreen
import com.ayuware.filemanager.ui.screens.TextEditorScreen
import com.ayuware.filemanager.ui.theme.AyuFilesTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by vm.settings.collectAsState()
            val screen by vm.currentScreen.collectAsState()

            val notifLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            BackHandler(enabled = true) {
                when (screen) {
                    is ScreenRoute.Browser -> {
                        if (!vm.navigateUpOrBack()) {
                            finish()
                        }
                    }
                    else -> {
                        vm.navigateBackScreen()
                    }
                }
            }

            AyuFilesTheme(
                themeMode = settings.themeMode,
                useDynamicColor = settings.useDynamicColor
            ) {
                when (val route = screen) {
                    is ScreenRoute.Browser -> BrowserScreen(vm)
                    is ScreenRoute.Network -> NetworkScreen(vm)
                    is ScreenRoute.SshTerminal -> SshTerminalScreen(vm, route.profileId)
                    is ScreenRoute.FtpServer -> FtpServerScreen(vm)
                    is ScreenRoute.TextEditor -> TextEditorScreen(vm, route.item, route.location)
                    is ScreenRoute.ImageViewer -> ImageViewerScreen(vm, route.item, route.location, route.siblings)
                    is ScreenRoute.Settings -> SettingsScreen(vm)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshPermissionsAndRoot()
    }
}
