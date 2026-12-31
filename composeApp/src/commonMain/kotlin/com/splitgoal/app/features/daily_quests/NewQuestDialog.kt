package com.splitgoal.app.features.daily_quests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.Gap
import com.splitgoal.shared.domain.RecurrenceType
import com.splitgoal.shared.domain.TaskType

/**
 * Dialog for creating a new task template.
 *
 * The draft lives in [DailyQuestsViewModel.composer] so configuration changes do not lose
 * partially typed input. Weekday chips follow the backend's ISO indexing: `0 = Monday .. 6 = Sunday`.
 */
@Composable
fun NewQuestDialog(viewModel: DailyQuestsViewModel) {
    val draft by viewModel.composer.collectAsStateWithLifecycle()
    val scheme = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = { if (!draft.busy) viewModel.closeComposer() },
        title = {
            Text(
                text = "New quest",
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

                Text(
                    text = "Type",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TaskType.entries.forEach { type ->
                        FilterChip(
                            selected = draft.taskType == type,
                            onClick = { viewModel.onTaskTypeChange(type) },
                            label = { Text(if (type == TaskType.DUO) "Duo" else "Solo") },
                            enabled = !draft.busy,
                        )
                    }
                }

                Gap(8.dp)

                Text(
                    text = "Recurrence",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RecurrenceType.entries.forEach { rec ->
                        FilterChip(
                            selected = draft.recurrenceType == rec,
                            onClick = { viewModel.onRecurrenceChange(rec) },
                            label = {
                                Text(
                                    when (rec) {
                                        RecurrenceType.DAILY -> "Daily"
                                        RecurrenceType.WEEKLY -> "Weekly"
                                        RecurrenceType.ONE_OFF -> "Once"
                                    },
                                )
                            },
                            enabled = !draft.busy,
                        )
                    }
                }

                if (draft.recurrenceType == RecurrenceType.WEEKLY) {
                    Gap(8.dp)
                    Text(
                        text = "Days (Mon–Sun)",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        ISO_WEEKDAY_LABELS.forEachIndexed { dayIndex, label ->
                            FilterChip(
                                selected = dayIndex in draft.recurrenceDays,
                                onClick = { viewModel.onRecurrenceDayToggle(dayIndex) },
                                label = { Text(label) },
                                enabled = !draft.busy,
                            )
                        }
                    }
                }

                Gap(12.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Points",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { viewModel.onBasePointsChange(draft.basePoints - 5) },
                            enabled = !draft.busy && draft.basePoints > 1,
                        ) {
                            Text("−")
                        }
                        Text(
                            text = "${draft.basePoints}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(
                            onClick = { viewModel.onBasePointsChange(draft.basePoints + 5) },
                            enabled = !draft.busy && draft.basePoints < 1000,
                        ) {
                            Text("+")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = viewModel::submitTemplate,
                enabled = draft.title.isNotBlank() && !draft.busy,
            ) {
                Text(if (draft.busy) "Creating…" else "Create")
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

/** ISO weekday order matching backend `services/tasks.rs:iso_weekday` (`0 = Mon .. 6 = Sun`). */
private val ISO_WEEKDAY_LABELS: List<String> = listOf("M", "T", "W", "T", "F", "S", "S")
