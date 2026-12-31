package com.splitgoal.app.features.calendar

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.AppTab
import com.splitgoal.app.components.ErrorState
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.LoadingState
import com.splitgoal.app.components.SplitGoalTabBar
import com.splitgoal.app.components.StreakHeader
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.ui.UiState
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.shared.domain.CalendarSummary
import com.splitgoal.shared.domain.Couple

/**
 * TASK-015 — a month of the couple's days, coloured by how much of it was done.
 *
 * The header is outside the scroll and the grid is inside it. Six weeks at 34.dp a cell is
 * already close to a phone's height once the legend and the detail strip are added, so the
 * arrows and the streak have to stay put — a screen whose only navigation is at the bottom of
 * its own scroll is a screen the user has to scroll back up to use.
 *
 * A failed month keeps the month that was drawn. [UiState.Failed] carries a restore, and the
 * `when` below reads it through [payloadOr] rather than branching on the failure: the grid is
 * the same grid either way, and only a strip above it says the numbers are older than the
 * arrows.
 */
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel,
    couple: UiState<Couple>,
    onOpen: (AppTab) -> Unit,
) {
    val month by viewModel.month.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val today = CalendarViewModel.today()

    Scaffold(
        bottomBar = { SplitGoalTabBar(selected = AppTab.Calendar, onSelect = onOpen) },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Gap(12.dp)
            MonthHeader(
                label = monthLabel(month),
                canGoBack = true,
                canGoForward = !viewModel.isCurrentMonth(),
                onBack = viewModel::back,
                onNext = viewModel::forward,
            )

            Gap(12.dp)

            // `payloadOr` and not a `when`: the summary is drawn whenever there is one, and
            // the three states that are not a fresh load differ only in the strip above the
            // grid.
            val drawn = summary.payloadOr(EMPTY_MONTH)
            // Bound, and not matched on `summary` directly. `summary` is a delegated property,
            // and a smart cast does not carry into a branch off one, so `is UiState.Loaded`
            // would have to be spelled `UiState.Loaded<*>` and `found.error` would have no
            // receiver.
            when (val found = summary) {
                is UiState.Loaded -> Unit

                UiState.Loading,
                is UiState.Restore,
                -> LoadingState()

                is UiState.Failed -> ErrorState(error = found.error, onRetry = viewModel::load)
            }

            CalendarGrid(
                summary = drawn,
                today = today,
                selected = selected,
                onSelect = viewModel::select,
            )

            Gap(12.dp)
            DayLegend()

            Gap(12.dp)

            // Bound again for the same reason as the `when` above: a delegated property does
            // not smart-cast, so `selected != null` proves nothing to the compiler about the
            // two reads that follow it.
            val picked = selected
            if (picked != null) {
                DayDetail(date = picked, day = drawn.dayFor(picked))
                Gap(12.dp)
            }

            val head = couple.dataOrNull
            if (head != null && head.isPaired()) {
                StreakHeader(
                    currentStreak = head.currentStreak,
                    longestStreak = head.longestStreak,
                    freezes = head.streakFreezesAvailable,
                    coupleXp = head.coupleXp,
                )
                Gap(24.dp)
            }
        }
    }
}

@Composable
private fun MonthHeader(
    label: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Two `TextButton`s and not a `SegmentedButton` or a pair of `IconButton`s. The plan's
        // "month swipe" is here as arrows: a drag over a grid that is itself the content of a
        // scrolling screen is the one place a gesture is guaranteed to be ambiguous, and
        // `IconButton` would need a glyph CMP 1.13.0 does not publish.
        TextButton(onClick = onBack, enabled = canGoBack) {
            Text(
                text = "‹",
                style = MaterialTheme.typography.titleLarge,
                color = if (canGoBack) scheme.primary else scheme.onSurfaceVariant,
            )
        }

        Text(
            text = label,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onSurface,
        )

        TextButton(onClick = onNext, enabled = canGoForward) {
            Text(
                text = "›",
                style = MaterialTheme.typography.titleLarge,
                color = if (canGoForward) scheme.primary else scheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * What the grid draws before the first month arrives.
 *
 * A month with no days is what a blank grid is, and every cell of it renders as `NONE` — which
 * is the honest reading of a month nobody has fetched yet. Building it once here and not
 * threading a nullable through [CalendarGrid] keeps the grid's contract to "a summary in, a
 * grid out".
 */
private val EMPTY_MONTH: CalendarSummary = CalendarSummary(month = "1970-01", days = emptyList())