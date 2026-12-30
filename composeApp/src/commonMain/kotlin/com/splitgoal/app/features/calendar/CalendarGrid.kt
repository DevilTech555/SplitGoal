package com.splitgoal.app.features.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.splitgoal.app.components.Gap
import com.splitgoal.app.theme.dayColor
import com.splitgoal.shared.domain.CalendarDay
import com.splitgoal.shared.domain.CalendarSummary
import com.splitgoal.shared.domain.DayStatus
import kotlinx.datetime.LocalDate

/**
 * The month, as seven columns of tinted days.
 *
 * A `Column` of `Row`s and not a [androidx.compose.foundation.lazy.LazyVerticalGrid]. A month
 * is at most forty-two cells, which is one screen and one page of a list — a grid that is
 * already entirely resident would be measured and composed whether it was lazy or not, and the
 * laziness would only add a `LazyGridState` and a set of item keys to maintain.
 *
 * The leading blanks are drawn and not skipped. A month that started on a Wednesday and was
 * drawn flush left would put its 1st under "W" and every other day under the wrong heading,
 * and the blanks are what keep the columns honest.
 */
@Composable
fun CalendarGrid(
    summary: CalendarSummary,
    today: LocalDate,
    selected: LocalDate?,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val first = parseFirstOfMonth(summary.month) ?: return
    val byDate = summary.days.associateBy { it.date }
    val cells: List<LocalDate?> = List(leadingBlanks(first)) { null } + daysOfMonth(first)
    // Padded to a whole number of weeks so that every row is the same height. Without this the
    // last row is short and the grid's bottom edge moves by a seventh of a cell a month.
    val weeks = (cells + List((7 - cells.size % 7) % 7) { null }).chunked(7)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            WEEKDAY_HEADINGS.forEach { heading ->
                Text(
                    text = heading,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Gap(4.dp)

        weeks.forEach { week ->
            Row(modifier = Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    Box(
                        modifier = Modifier.weight(1f).aspectRatio(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (date != null) {
                            DayCell(
                                date = date,
                                day = byDate[date],
                                isToday = date == today,
                                isSelected = date == selected,
                                onClick = { onSelect(date) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * One day: a number on a tinted circle.
 *
 * The tint is the day's status at a fifth of its opacity and the number stays [onSurface].
 * A filled circle would have needed a foreground colour that reads on all four statuses at
 * once — white on the green of `PERFECT`, near-black on the amber of `PARTIAL` — and there is
 * no one colour that does both. At this alpha the number is always on the surface and the
 * status is always the only thing the tint says.
 *
 * [DayStatus.NONE] and a day with no tasks are the same tint, because the server sends the
 * same `NONE` for both and a distinction the response does not carry cannot be drawn.
 */
@Composable
private fun DayCell(
    date: LocalDate,
    day: CalendarDay?,
    isToday: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val status = day?.status ?: DayStatus.NONE
    val tint = if (isSelected) scheme.primary else dayColor(status).copy(alpha = 0.2f)
    val content = if (isSelected) scheme.onPrimary else scheme.onSurface

    Box(
        modifier = Modifier
            .size(34.dp)
            .background(color = tint, shape = CircleShape)
            // The ring is today and the fill is the selection, so the two never compete. Today
            // is a fact about the clock and a day in the past can be today's ring only while
            // it is in fact today.
            .then(
                if (isToday && !isSelected) {
                    Modifier.border(width = 1.5.dp, color = scheme.primary, shape = CircleShape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = date.day.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = content,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The detail strip under the grid.
 *
 * A `Surface` and not a `Card`, because it is not an item the user can act on — it is a
 * reading of the cell above it, and a card's elevation would say otherwise.
 */
@Composable
fun DayDetail(date: LocalDate, day: CalendarDay?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = date.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
            )

            Gap(4.dp)

            if (day == null || day.totalTasks == 0) {
                Text(
                    text = "Nothing scheduled.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "${day.completedTasks} of ${day.totalTasks} done · ${day.pointsEarned} pts",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
                // REQ-003. The duo count is called out separately because a day that is 2/2 on
                // two solo tasks is a different day from one that is 1/1 on a duo task, and
                // the ratio alone cannot tell them apart.
                if (day.duoCompleted > 0) {
                    Text(
                        text = "${day.duoCompleted} duo completed",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (day.status != DayStatus.PERFECT) {
                    Gap(4.dp)
                    Text(
                        text = day.status.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = dayColor(day.status),
                    )
                }
            }
        }
    }
}

/**
 * A legend, so the four tints mean something without a tooltip.
 *
 * Drawn from the same [dayColor] the cells use and not from a second table, because a legend
 * that can disagree with the grid is worse than no legend.
 */
@Composable
fun DayLegend(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DayStatus.entries.forEach { status ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(color = dayColor(status).copy(alpha = 0.45f), shape = CircleShape),
                )
                Text(
                    text = status.name.lowercase().replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val WEEKDAY_HEADINGS: List<String> = listOf("S", "M", "T", "W", "T", "F", "S")

/**
 * `2026-03` back into the first of that month.
 *
 * Null on a malformed key rather than an exception, because the key came from a `StateFlow`
 * that was written by [shift] and read back here — and a draw that cannot interpret its own
 * key has nothing sensible to draw, but no reason to take the app down with it.
 */
private fun parseFirstOfMonth(key: String): LocalDate? {
    val parts = key.split('-')
    if (parts.size != 2) return null
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull() ?: return null
    if (month !in 1..12) return null
    return LocalDate(year, month, 1)
}