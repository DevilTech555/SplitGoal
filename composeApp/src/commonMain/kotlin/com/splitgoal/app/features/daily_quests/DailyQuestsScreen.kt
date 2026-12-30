package com.splitgoal.app.features.daily_quests

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.AppTab
import com.splitgoal.app.components.ErrorState
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.LoadingState
import com.splitgoal.app.components.SplitGoalTabBar
import com.splitgoal.app.features.pairing.PairingContent
import com.splitgoal.app.features.pairing.PairingViewModel
import com.splitgoal.app.features.pairing.PairedHeader
import com.splitgoal.app.ui.UiState
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.DailyView
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.network.ApiException

/**
 * TASK-014 — the day's quests, and the pairing card when there is no couple yet.
 *
 * Two flows are collected and not one. A couple can exist while the day is empty and the day
 * can be populated while the couple is still `PENDING`, so neither is a precondition of the
 * other. The screen branches on the *couple* anyway, because that is the one that decides
 * whether there is anything to draw at all — an unpaired couple has no daily view to draw.
 *
 * Check-off is optimistic. The ViewModel writes the new row before the request and holds the
 * old list in a [com.splitgoal.app.ui.Snapshot], so a tap is answered in the same frame as
 * the touch and a failure puts the row back rather than re-fetching. Re-fetching is the
 * lazier fix and the wrong one: it would throw away the writes still in flight.
 *
 * The composer is the only reason this screen has a `floatingActionButton`. material3's
 * `Scaffold` in 1.13.0 has no state object — no `ScaffoldState`, and no `rememberScaffoldState`
 * anywhere in the jar — so the FAB, the Snackbar host and the content insets are all placed by
 * the one call and there is nothing to hold a reference to.
 */
@Composable
fun DailyQuestsScreen(
    viewModel: DailyQuestsViewModel,
    pairing: PairingViewModel,
    onOpen: (AppTab) -> Unit,
) {
    val today by viewModel.today.collectAsStateWithLifecycle()
    val couple by viewModel.couple.collectAsStateWithLifecycle()
    val composing by viewModel.composerOpen.collectAsStateWithLifecycle()

    val host = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current

    // A `SharedFlow` and not a `StateFlow`, because a notice is not a state: two identical
    // failures in a row are two notices, and a re-subscribing collector must not be handed
    // the last one again. `collect` is the whole wiring — no channel and no buffer here.
    LaunchedEffect(viewModel.notices) {
        viewModel.notices.collect { notice -> host.showSnackbar(notice) }
    }

    Scaffold(
        bottomBar = { SplitGoalTabBar(selected = AppTab.Quests, onSelect = onOpen) },
        snackbarHost = { SnackbarHost(hostState = host) },
        // The FAB is for the couple's quests. Before a couple exists the list is not drawn,
        // and a button that opens a dialog over the pairing card would create a template
        // belonging to nobody.
        floatingActionButton = {
            if (couple.dataOrNull?.isPaired() == true) {
                FloatingActionButton(onClick = viewModel::openComposer) {
                    Text("+")
                }
            }
        },
    ) { insets ->
        Column(modifier = Modifier.fillMaxSize().padding(insets)) {
            when (val found = couple) {
                is UiState.Loaded ->
                    if (found.data.isPaired()) {
                        Quests(couple = found.data, today = today, viewModel = viewModel, haptics = haptics)
                    } else {
                        // REQ-001. Not a fourth tab and not a route: the same
                        // `PairingContent` the pairing screen draws, handed the *pairing*
                        // ViewModel's state so that the invite code and the couple name are
                        // the same drafts they would be on their own screen.
                        PairingContent(
                            state = pairing.state.collectAsStateWithLifecycle().value,
                            viewModel = pairing,
                            onRetry = pairing::load,
                        )
                    }

                // Nothing has been restored to draw yet. A refresh that failed keeps the
                // header; the first load has nothing to keep.
                UiState.Loading,
                is UiState.Restore,
                -> LoadingState()

                // The only failure that stops the whole screen, because there is no list to
                // fall back to drawing behind it.
                is UiState.Failed -> UnpairedFailure(error = found.error, onRetry = viewModel::refresh)
            }
        }
    }

    // Outside the `Scaffold` and not inside its content. A dialog is its own window: placing
    // it in the content lambda would nest it under the insets and the tab bar's own scope, and
    // the one thing it must not do is dismiss when the list beneath it is tapped through.
    if (composing) {
        NewQuestDialog(viewModel = viewModel)
    }
}

/**
 * A day with nothing on it — or, more precisely, a list the server sent that is empty.
 *
 * Drawn inside the `LazyColumn` and not instead of it, so the header and the FAB stay put and
 * only the rows are missing.
 */
@Composable
private fun EmptyDay(onCompose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Nothing today",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Gap()
        Text(
            text = "Add a quest and it will appear here every day.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Gap(12.dp)
        TextButton(onClick = onCompose) {
            Text("Add a quest")
        }
    }
}

/** The couple could not be read, which is the one failure that stops the whole screen. */
@Composable
private fun UnpairedFailure(error: ApiException, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Gap(48.dp)
        Text(
            text = "Could not read your couple.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Gap()
        ErrorState(error = error, onRetry = onRetry)
    }
}

/**
 * The paired branch: the couple's header, then today's rows.
 *
 * The rows are a [LazyColumn] and not a scrollable `Column`. A day's quests are one to a
 * handful, so the laziness buys nothing today — it is here because the same list is what a
 * week of `WEEKLY` templates materialises into on a Monday, and because the header is outside
 * it and must not scroll away with the rows.
 */
@Composable
private fun Quests(
    couple: Couple,
    today: UiState<DailyView>,
    viewModel: DailyQuestsViewModel,
    haptics: HapticFeedback,
) {
    PairedHeader(couple = couple, meId = viewModel.meId())

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        when (val view = today) {
            is UiState.Loaded ->
                if (view.data.tasks.isEmpty()) {
                    item { EmptyDay(onCompose = viewModel::openComposer) }
                } else {
                    items(view.data.tasks, key = { it.instanceId }) { task ->
                        QuestCard(
                            task = task,
                            meId = viewModel.meId(),
                            onNudge = viewModel::nudge,
                            onToggle = { row ->
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (row.status == InstanceStatus.COMPLETED) {
                                    viewModel.uncheck(row)
                                } else {
                                    viewModel.check(row)
                                }
                            },
                        )
                    }
                }

            // Every branch is an `item` or an `items`, and not a bare composable call. The
            // content lambda of a `LazyColumn` is a `LazyListScope.() -> Unit`: its *body* is
            // a scope, not a composition, so a `LoadingState()` written directly here is a
            // composable invocation with no composable receiver to invoke it from. The two
            // lambdas inside `item`/`items` are composables, and those are the only places
            // the plugin will lift.
            UiState.Loading,
            is UiState.Restore,
            -> item { LoadingState() }

            is UiState.Failed -> item { ErrorState(error = view.error, onRetry = viewModel::loadToday) }
        }
    }
}