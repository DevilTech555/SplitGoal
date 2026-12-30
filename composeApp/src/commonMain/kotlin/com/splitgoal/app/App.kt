package com.splitgoal.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.splitgoal.shared.auth.Session
import com.splitgoal.shared.auth.SessionManager
import com.splitgoal.shared.network.SplitGoalApi
import org.koin.compose.koinInject

/**
 * The root composable.
 *
 * Arguments with defaults, which is what lets the same root be mounted from an Android
 * `setContent` and from `iosApp` without either of them knowing about the other.
 * [api] is injected rather than constructed so a preview or a test can hand it a
 * client over a `MockEngine` — the API client is the seam that makes the app
 * testable from `commonTest`, and a root that built its own would close it.
 *
 * [collectAsState] and not the lifecycle-aware variant: the lifecycle artifact is not
 * a dependency yet, and a session state that is a `StateFlow` is already correct
 * across a configuration change — it re-reads nothing. The lifecycle-aware collector
 * arrives with TASK-014, when there are requests that a backgrounded screen should not
 * fire.
 *
 * TASK-001's gate only asks that this assembles, so what it renders is a placeholder
 * over the session state. TASK-013 replaces the two branches with the nav graph; the
 * [Session] collection stays, because the auth gate is not scaffolding.
 */
@Composable
fun App(api: SplitGoalApi = koinInject(), session: SessionManager = koinInject()) {
    val state by session.state.collectAsState()

    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (val current = state) {
                is Session.State.SignedIn -> SignedInPlaceholder(api)
                Session.State.SignedOut -> AuthGatePlaceholder()
            }
        }
    }
}

@Composable
private fun SignedInPlaceholder(api: SplitGoalApi) {
    val userId = remember { mutableStateOf<String?>(null) }

    // Keyed on `api`, which is a `single` in the graph, so this is one round trip per
    // signed-in session and not one per recomposition.
    LaunchedEffect(api) {
        userId.value = api.healthAuth().getOrNull()?.user_id
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val id = userId.value
        Text(if (id != null) "Signed in — $id" else "Signed in…")
    }
}

@Composable
private fun AuthGatePlaceholder() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("SplitGoal")
    }
}