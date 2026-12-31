package com.splitgoal.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.navbyte.authservice.sdk.AuthSdk
import com.navbyte.authservice.sdk.models.AuthState
import com.navbyte.authservice.sdk.ui.AuthLoginScreen
import com.splitgoal.app.theme.SplitGoalTheme
import com.splitgoal.shared.auth.Session
import com.splitgoal.shared.auth.SessionManager
import org.koin.compose.koinInject

/**
 * The Android root: the AuthService SDK's login screen, bridged to SplitGoal's
 * [SessionManager] in both directions.
 *
 * The bridge is [AuthSdk.authState] and nothing else. Every transition to
 * `Authenticated` — password login, session restore on cold start, and background
 * refresh alike — lands in the same StateFlow value, so one collector refreshes the
 * Bearer token [com.splitgoal.shared.network.SplitGoalApi] sends without listening to
 * the token-event stream (whose payloads are log snippets, not tokens).
 *
 * The reverse direction is not optional: a sign-out from the app that only cleared
 * the SplitGoal session would leave the SDK session on disk, and the next launch
 * would restore it and sign the user back in without ever showing this screen.
 *
 * iOS keeps the paste-a-JWT `AuthGate` — the AAR is an Android artifact.
 */
@Composable
fun SplitGoalRoot() {
    val session: SessionManager = koinInject()
    val authState by AuthSdk.authState.collectAsState()
    val splitState by session.state.collectAsState()

    LaunchedEffect(authState) {
        (authState as? AuthState.Authenticated)?.let { signedIn ->
            session.signIn(signedIn.session.accessToken)
        }
    }

    LaunchedEffect(splitState) {
        if (splitState is Session.State.SignedOut && AuthSdk.isLoggedIn()) {
            AuthSdk.logout()
        }
    }

    SplitGoalTheme {
        if (authState is AuthState.Authenticated) {
            App(session = session)
        } else {
            // The SDK screen drives its own login and flips authState itself; the
            // callback is for apps that need the session object, which the collector
            // above already has.
            AuthLoginScreen(onAuthSuccess = {})
        }
    }
}