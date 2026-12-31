package com.splitgoal.app.features.rewards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.AppTab
import com.splitgoal.app.components.ErrorState
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.LoadingState
import com.splitgoal.app.components.SectionHeader
import com.splitgoal.app.components.SplitGoalTabBar
import com.splitgoal.app.features.pairing.PairedHeader
import com.splitgoal.app.ui.UiState
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.shared.domain.Redemption
import com.splitgoal.shared.domain.Reward

/**
 * TASK-016 — Rewards catalogue, streak freeze purchase, redemption history, and sign-out.
 *
 * Redemption fulfillment enforces the backend's `422 SELF_FULFILL` rule: only the *partner*
 * (`!mine`) sees the fulfill button on a pending redemption.
 */
@Composable
fun RewardsScreen(
    viewModel: RewardsViewModel,
    onOpen: (AppTab) -> Unit,
) {
    val couple by viewModel.couple.collectAsStateWithLifecycle()
    val rewards by viewModel.rewards.collectAsStateWithLifecycle()
    val redemptions by viewModel.redemptions.collectAsStateWithLifecycle()
    val buyingFreeze by viewModel.buyingFreeze.collectAsStateWithLifecycle()
    val composerOpen by viewModel.composerOpen.collectAsStateWithLifecycle()

    val host = remember { SnackbarHostState() }
    LaunchedEffect(viewModel.notices) {
        viewModel.notices.collect { notice -> host.showSnackbar(notice) }
    }

    Scaffold(
        bottomBar = { SplitGoalTabBar(selected = AppTab.Rewards, onSelect = onOpen) },
        snackbarHost = { SnackbarHost(hostState = host) },
        floatingActionButton = {
            if (couple.dataOrNull?.isPaired() == true) {
                FloatingActionButton(onClick = viewModel::openComposer) {
                    Text("+")
                }
            }
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Gap(12.dp)

            val activeCouple = couple.dataOrNull
            if (activeCouple != null && activeCouple.isPaired()) {
                PairedHeader(couple = activeCouple, meId = viewModel.meId())
                Gap(16.dp)
                FreezeRow(
                    held = activeCouple.streakFreezesAvailable,
                    buying = buyingFreeze,
                    onBuy = viewModel::buyFreeze,
                )
                Gap(16.dp)
            }

            SectionHeader("Rewards")
            Store(
                state = rewards,
                onRedeem = viewModel::redeem,
                onCompose = viewModel::openComposer,
                onRetry = viewModel::loadRewards,
            )

            Gap(16.dp)

            SectionHeader("History")
            History(
                state = redemptions,
                meId = viewModel.meId(),
                onFulfill = viewModel::fulfill,
                onRetry = viewModel::loadRedemptions,
            )

            Gap(24.dp)

            SignOut(onSignOut = viewModel::signOut)

            Gap(96.dp)
        }
    }

    if (composerOpen) {
        NewRewardDialog(viewModel = viewModel)
    }
}

@Composable
private fun Store(
    state: UiState<List<Reward>>,
    onRedeem: (Reward) -> Unit,
    onCompose: () -> Unit,
    onRetry: () -> Unit,
) {
    when (state) {
        UiState.Loading, is UiState.Restore -> LoadingState()
        is UiState.Failed -> ErrorState(error = state.error, onRetry = onRetry)
        is UiState.Loaded -> {
            if (state.data.isEmpty()) {
                EmptyStore(onCompose = onCompose)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.data.forEach { reward ->
                        RewardCard(reward = reward, onRedeem = onRedeem)
                    }
                }
            }
        }
    }
}

@Composable
private fun History(
    state: UiState<List<Redemption>>,
    meId: String,
    onFulfill: (Redemption) -> Unit,
    onRetry: () -> Unit,
) {
    when (state) {
        UiState.Loading, is UiState.Restore -> LoadingState()
        is UiState.Failed -> ErrorState(error = state.error, onRetry = onRetry)
        is UiState.Loaded -> {
            if (state.data.isEmpty()) {
                Text(
                    text = "No redemptions yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Rows(
                    redemptions = state.data,
                    meId = meId,
                    onFulfill = onFulfill,
                )
            }
        }
    }
}

@Composable
private fun Rows(
    redemptions: List<Redemption>,
    meId: String,
    onFulfill: (Redemption) -> Unit,
) {
    redemptions.forEach { redemption ->
        RedemptionRow(
            redemption = redemption,
            // "Mine" is by user id, not display name; RewardCard shows Fulfill only when !mine.
            mine = redemption.redeemedBy == meId,
            onFulfill = onFulfill,
        )
    }
}

/**
 * CON-001, from the other end: stop holding the token and return to [com.splitgoal.app.features.auth_gate.AuthGate].
 */
@Composable
private fun SignOut(onSignOut: () -> Unit) {
    Column(horizontalAlignment = Alignment.Start) {
        SectionHeader("Account")
        TextButton(onClick = onSignOut) {
            Text(
                text = "Sign out",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/**
 * Dialog for creating a new reward in the couple's store.
 */
@Composable
private fun NewRewardDialog(viewModel: RewardsViewModel) {
    val draft by viewModel.composer.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = { if (!draft.busy) viewModel.closeComposer() },
        title = {
            Text(
                text = "New reward",
                style = MaterialTheme.typography.headlineSmall,
                color = scheme.onSurface,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = draft.title,
                    onValueChange = viewModel::onTitleChange,
                    label = { Text("Title") },
                    enabled = !draft.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Gap(12.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Cost (pts)",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { viewModel.onCostChange(draft.costPoints - 10) },
                            enabled = !draft.busy && draft.costPoints > 1,
                        ) {
                            Text("−")
                        }
                        Text(
                            text = "${draft.costPoints}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(
                            onClick = { viewModel.onCostChange(draft.costPoints + 10) },
                            enabled = !draft.busy && draft.costPoints < 10_000,
                        ) {
                            Text("+")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = viewModel::submitReward,
                enabled = draft.title.isNotBlank() && !draft.busy,
            ) {
                Text(if (draft.busy) "Adding…" else "Add")
            }
        },
        dismissButton = {
            TextButton(
                onClick = viewModel::closeComposer,
                enabled = !draft.busy,
            ) {
                Text("Cancel")
            }
        },
    )
}
