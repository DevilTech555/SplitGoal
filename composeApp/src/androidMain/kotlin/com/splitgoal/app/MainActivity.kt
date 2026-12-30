package com.splitgoal.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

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
        setContent { App() }
    }
}