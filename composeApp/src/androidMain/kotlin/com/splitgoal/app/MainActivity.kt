package com.splitgoal.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.splitgoal.app.features.auth_gate.setAuthTokenOverride

/**
 * The one Activity.
 *
 * `enableEdgeToEdge()` before `setContent` and not after: the window insets are read
 * once when the window is first drawn, and a composable that asks for
 * `WindowInsets.safeDrawing` afterwards is reading a value the platform has already
 * committed. `App` handles the insets itself once TASK-013 lands a scaffold with a top
 * bar; calling it here means the first frame is already correct.
 *
 * No `enableEdgeToEdge` on iOS — UIKit's safe areas do the same job and the framework
 * has no equivalent call.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        applyDebugAuthToken(intent)
        setContent { SplitGoalRoot() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyDebugAuthToken(intent)
    }

    private fun applyDebugAuthToken(intent: Intent?) {
        if (BuildConfig.DEBUG) {
            intent?.getStringExtra("auth_token")?.takeIf { it.isNotBlank() }?.let {
                setAuthTokenOverride(it)
            }
        }
    }
}