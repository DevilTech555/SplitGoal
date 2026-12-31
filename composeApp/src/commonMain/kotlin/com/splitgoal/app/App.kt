package com.splitgoal.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.splitgoal.app.features.auth_gate.AuthGate
import com.splitgoal.app.navigation.SplitGoalNav
import com.splitgoal.app.theme.SplitGoalTheme
import com.splitgoal.shared.auth.Session
import com.splitgoal.shared.auth.SessionManager
import com.splitgoal.shared.network.SplitGoalApi
import org.koin.compose.koinInject

/**
 * The root composable.
 *
 * Arguments with defaults allow the same root to be mounted from Android `setContent`
 * and iOS without either knowing about the other. [api] and [session] are injected so
 * previews and tests can supply fakes over a `MockEngine`.
 */
@Composable
fun App(
    api: SplitGoalApi = koinInject(),
    session: SessionManager = koinInject(),
) {
    val state by session.state.collectAsState()

    SplitGoalTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            when (state) {
                is Session.State.SignedIn -> SplitGoalNav(
                    api = api,
                    session = session,
                )

                Session.State.SignedOut -> AuthGate(
                    session = session,
                )
            }
        }
    }
}