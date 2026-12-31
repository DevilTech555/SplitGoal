package com.splitgoal.app.features.auth_gate

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.PrimaryButton
import com.splitgoal.shared.auth.SessionManager
import kotlinx.coroutines.launch

/**
 * CON-001's entry gate.
 *
 * SplitGoal issues no credentials of its own; this screen asks the platform
 * [AuthTokenSource] first and falls back to pasting a JWT issued by the auth service.
 */
@Composable
fun AuthGate(
    session: SessionManager,
    tokenSource: AuthTokenSource = remember { platformAuthTokenSource() },
) {
    var tokenInput by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun submit(raw: String) {
        val token = raw.trim()
        if (token.isEmpty() || busy) return
        busy = true
        failure = null
        scope.launch {
            val result = session.signIn(token)
            if (result.isFailure) {
                failure = result.exceptionOrNull()?.message ?: "Invalid access token"
            }
            busy = false
        }
    }

    LaunchedEffect(tokenSource) {
        val supplied = tokenSource.acquire()?.trim().orEmpty()
        if (supplied.isNotEmpty()) {
            busy = true
            val result = session.signIn(supplied)
            if (result.isFailure) {
                failure = result.exceptionOrNull()?.message ?: "Supplied token was rejected"
            }
            busy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "SplitGoal",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = "Sign in with an access token",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 32.dp),
        )

        OutlinedTextField(
            value = tokenInput,
            onValueChange = { tokenInput = it },
            label = { Text("Access token") },
            supportingText = {
                val problem = failure
                Text(
                    text = problem ?: "Issued by the auth service — SplitGoal never signs one in.",
                    color = if (problem != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { submit(tokenInput) }),
            isError = failure != null,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )

        Gap(20.dp)

        PrimaryButton(
            label = if (busy) "Signing in…" else "Sign in",
            onClick = { submit(tokenInput) },
            enabled = tokenInput.isNotBlank(),
            busy = busy,
        )
    }
}
