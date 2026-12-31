package com.splitgoal.app.features.rewards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.PointsPill
import com.splitgoal.shared.domain.Redemption
import com.splitgoal.shared.domain.Reward
import com.splitgoal.shared.domain.RedemptionStatus

/**
 * One thing to spend points on (REQ-007).
 *
 * The whole card is the tap target and not just the button, because the button is the only
 * action on it and a row whose right edge is the only place that works is a row people miss
 * on the first try. [Reward] carries no "can I afford this" flag and none is derived here:
 * the price is shown and the server is the one that knows the balance well enough to refuse.
 * A client-side check would be a second balance, one round trip stale.
 *
 * [RedemptionRow] is a sibling and not a variant. A redemption is not a reward — it is a
 * reward that was already spent — and giving it the same composable would mean a `nullable`
 * price and a `nullable` action, both of which are always one or the other.
 */
@Composable
fun RewardCard(
    reward: Reward,
    onRedeem: (Reward) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reward.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (reward.isActive) "In the store" else "Archived",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (reward.isActive) {
                TextButton(
                    onClick = { onRedeem(reward) },
                    enabled = reward.costPoints > 0,
                ) {
                    Text(
                        text = "Redeem · ${reward.costPoints}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                PointsPill(points = reward.costPoints)
            }
        }
    }
}

/**
 * One entry of the history.
 *
 * `PENDING` is the only status with an action, and the action is *fulfil* and not *cancel*:
 * the points are already gone from the ledger (CON-002's append-only rule means a cancellation
 * would be a second, offsetting row), so what is left to do is hand over the thing.
 *
 * [mine] decides whether the button says "Fulfilled" or nothing at all. The backend enforces
 * `422 SELF_FULFILL`, so only the *other* partner (`!mine`) can mark a pending redemption fulfilled.
 */
@Composable
fun RedemptionRow(
    redemption: Redemption,
    mine: Boolean,
    onFulfill: (Redemption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = redemption.rewardTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (redemption.status == RedemptionStatus.PENDING) {
                        FontWeight.SemiBold
                    } else {
                        FontWeight.Normal
                    },
                )
                Text(
                    text = buildString {
                        append(redemption.rewardCostPoints)
                        append(" pts · ")
                        append(redemption.status.name.lowercase().replaceFirstChar { it.uppercase() })
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }

            if (!mine && redemption.status == RedemptionStatus.PENDING) {
                TextButton(onClick = { onFulfill(redemption) }) {
                    Text(
                        text = "Fulfilled",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }
        }
    }
}

/**
 * The empty state of a store.
 *
 * Kept separate from the quests screen's empty day, which is about a *date* and has nothing
 * to add. This one is about a catalogue and its remedy is a button.
 */
@Composable
fun EmptyStore(onCompose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Gap(12.dp)
        Text(
            text = "Nothing to spend on yet",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Add a reward and both of you can spend points on it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onCompose) {
            Text("Add a reward", color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * REQ-006's freeze, as a row rather than a card.
 *
 * A freeze is the one purchase that is not in the catalogue — it is not a [Reward], it has no
 * row in `rewards`, and its price is only in the response. Hence its own composable instead
 * of a third parameter on [RewardCard].
 */
@Composable
fun FreezeRow(
    held: Int,
    buying: Boolean,
    onBuy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Streak freeze",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "$held in hand — a frozen day does not break the streak",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onBuy, enabled = !buying) {
            Text(
                text = if (buying) "Buying…" else "Buy a freeze",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}