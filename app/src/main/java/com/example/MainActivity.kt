package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import com.example.ui.FlyboxApp
import com.example.ui.theme.FlyboxRouterTheme

class MainActivity : FragmentActivity() {

    private var pendingShortcutAction by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingShortcutAction = intent?.action?.takeIf { it.startsWith("com.example.flybox.SHORTCUT_") }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            FlyboxRouterTheme {
                FlyboxApp(
                    shortcutAction = pendingShortcutAction,
                    onShortcutHandled = { pendingShortcutAction = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingShortcutAction = intent.action?.takeIf { it.startsWith("com.example.flybox.SHORTCUT_") }
    }
}
