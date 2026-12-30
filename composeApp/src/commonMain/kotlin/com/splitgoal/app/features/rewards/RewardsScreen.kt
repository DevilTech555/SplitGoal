
@Composable
private fun Rows(
    redemptions: List<Redemption>,
    meId: String,
    onFulfill: (Redemption) -> Unit,
) {
    // Never empty: [History] returns early on an empty list, and this is the only caller.
    redemptions.forEach { redemption ->
        RedemptionRow(
            redemption = redemption,
            // "Mine" is by the user id the redemptions carry and not by name: two partners
            // can be called the same thing, and `redeemedBy` is a foreign key.
            mine = redemption.redeemedBy == meId,
            onFulfill = onFulfill,
        )
    }
}

/**
 * CON-001, from the other end.
 *
 * The app never *issued* a token, so the only thing it can do about one is stop holding it.
 * [com.splitgoal.shared.auth.SessionManager.signOut] clears the store and the state flow, and
 * the navigation graph's `App` re-runs [com.splitgoal.app.features.auth_gate.AuthGate] on the
 * next composition — no route change, because the signed-out state is not a destination.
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
 * TASK-007's create side, on the rewards half.
 *
 * [BasicAlertDialog] and not the content-only `AlertDialog`, for the reason it is one in
 * [com.splitgoal.app.features.daily_quests.NewQuestDialog]: in 1.13 the `AlertDialog` that
 * takes only an `onDismissRequest` is deprecated in favour of this one, and the
 * non-deprecated `AlertDialog` is the `title`/`text`/`confirmButton` overload.
 */
@Composable