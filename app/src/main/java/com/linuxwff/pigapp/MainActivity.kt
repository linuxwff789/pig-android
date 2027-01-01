package com.linuxwff.pigapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.linuxwff.pigapp.ui.PigApp
import com.linuxwff.pigapp.ui.PigTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    private val requestRunCommand =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // onForeground reports the missing permission when it is still denied.
            vm.onForeground()
        }

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // The service runs either way; the notification is only hidden when denied.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The Activity is recreated when the system locale changes; re-resolve
        // "follow the system" before the first frame is composed.
        vm.syncSystemLocale()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val immersive = vm.ui.immersive
            val isLightTheme = vm.ui.uiPack.theme.background.luminance() > 0.5f
            LaunchedEffect(immersive) { applyImmersive(immersive) }
            LaunchedEffect(isLightTheme) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = isLightTheme
                controller.isAppearanceLightNavigationBars = isLightTheme
            }
            // Markdown links go to the browser / the app registered for the
            // scheme. Unhandled links must not crash the transcript, and the
            // local file/content/intent schemes are never handed to the system.
            val uriHandler = remember {
                object : UriHandler {
                    override fun openUri(uri: String) {
                        val scheme = uri.substringBefore(':', "").lowercase()
                        val blocked = scheme.isEmpty() || scheme in setOf(
                            "file", "content", "intent", "javascript", "data",
                        )
                        val opened = !blocked && runCatching {
                            startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }.isSuccess
                        if (!opened) {
                            val message = if (I18n.current == I18n.EN) {
                                "No app can open this link"
                            } else {
                                "没有可打开此链接的应用"
                            }
                            android.widget.Toast.makeText(
                                applicationContext,
                                message,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                PigTheme(vm.ui.uiPack, I18n.resolve(vm.ui.lang)) {
                    PigApp(vm)
                }
            }
        }
        if (!RelayLauncher.hasPermission(this)) {
            requestRunCommand.launch("com.termux.permission.RUN_COMMAND")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // The keep-alive service is started from onResume() based on the setting.
        // The actual connection is started from onResume() (also covers locks,
        // process freezes and returning from the background).
    }

    override fun onResume() {
        super.onResume()
        applyImmersive(vm.ui.immersive)
        vm.onForeground()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Some ROMs restore the bars after a dialog, the recents screen or an
        // orientation change; re-hide them whenever we come back to the front.
        if (hasFocus) applyImmersive(vm.ui.immersive)
    }

    private fun applyImmersive(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onPause() {
        vm.onBackground()
        super.onPause()
    }
}
