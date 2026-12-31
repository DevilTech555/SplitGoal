package com.splitgoal.app.features.daily_quests

import androidx.compose.foundation.clickable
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
import com.splitgoal.app.components.CheckMark
import com.splitgoal.app.components.Gap
import com.splitgoal.shared.domain.DailyTask
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.domain.TaskType

/**
 * One daily quest row.
 *
 * For duo tasks in [InstanceStatus.PARTIAL] where the current user has already checked off
 * (`mine == true`), a Nudge action is shown so they can remind their partner.
 */
@Composable
fun QuestCard(
    task: DailyTask,
    meId: String,
    onNudge: (DailyTask) -> Unit,
    onToggle: (DailyTask) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val mine = task.completions.any { it.userId == meId }
    val nudgable = task.taskType == TaskType.DUO && task.status == InstanceStatus.PARTIAL && mine

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clickable(enabled = task.actionableByMe || task.status == InstanceStatus.COMPLETED) {
                onToggle(task)
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                Gap(2.dp)
                Text(
                    text = buildString {
                        append(if (task.taskType == TaskType.DUO) "Duo" else "Solo")
                        append(" · ")
                        append("${task.pointsToAward} pts")
                        if (task.taskType == TaskType.DUO) {
                            append(" · ${task.completedCount}/2")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }

            if (nudgable) {
                TextButton(onClick = { onNudge(task) }) {
                    Text(
                        text = "Nudge",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }

            CheckMark(
                status = task.status,
                mine = mine,
                size = 22.dp,
            )
        }
    }
}
