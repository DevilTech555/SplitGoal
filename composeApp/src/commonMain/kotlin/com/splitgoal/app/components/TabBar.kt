package com.splitgoal.app.components

import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * The three tabs, in the order they are drawn.
 *
 * Pairing is a case of the quests tab and not a fourth one. Before a couple exists there is
 * nothing on the calendar and nothing to redeem, so a tab bar that named them would be three
 * dead ends and one live screen — and REQ-001's pairing flow is the thing the quests screen
 * shows *instead of* its list, not somewhere else.
 */
enum class AppTab {
    Quests,
    Calendar,
    Rewards,
}

/** The one-character stand-in for an icon that does not exist. See [SplitGoalTabBar]. */
private fun AppTab.glyph(): String = when (this) {
    AppTab.Quests -> "✓"
    AppTab.Calendar -> "▦"
    AppTab.Rewards -> "★"
}

/**
 * The bottom bar, drawn by whichever screen is selected.
 *
 * Each tab owns its own [Scaffold] and passes this as its `bottomBar`, which means the bar is
 * recomposed on every navigation rather than hoisted into the navigation host. That is the
 * trade: one extra bar per screen instead of a shared bar that every screen has to be told
 * how to sit above. It costs a frame of recomposition and buys each screen its own
 * `floatingActionButton`, its own `snackbarHost` and its own content insets.
 *
 * [onSelect] takes a tab and not a route, because the mapping from tab to destination belongs
 * to the navigation graph and not to the bar.
 */
@Composable
fun SplitGoalTabBar(
    selected: AppTab,
    onSelect: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(modifier = modifier) {
        AppTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                // CMP 1.13.0 publishes no icons: `material-icons-core` last shipped at 1.7.3
                // and the 1.13.0 artifact of `org.jetbrains.compose.material` is an empty
                // shell over the androidx one. Glyphs are not a fallback here, they are the
                // only thing available — so the whole bar is typed characters.
                icon = { Text(tab.glyph()) },
                label = { Text(tab.label()) },
            )
        }
    }
}

private fun AppTab.label(): String = when (this) {
    AppTab.Quests -> "Quests"
    AppTab.Calendar -> "Calendar"
    AppTab.Rewards -> "Rewards"
}