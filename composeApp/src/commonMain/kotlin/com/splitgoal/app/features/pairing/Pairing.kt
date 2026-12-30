package com.splitgoal.app.features.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.Dot
import com.splitgoal.app.components.ErrorState
import com.splitgoal.app.components.Gap
import com.splitgoal.app.components.InviteCode
import com.splitgoal.app.components.PointsPill
import com.splitgoal.app.components.PrimaryButton
import com.splitgoal.app.components.SectionHeader
import com.splitgoal.app.components.StreakHeader
import com.splitgoal.app.ui.UiState
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.CoupleStatus

/**
 * TASK-013. Three shapes on one screen, decided by what `myCouple()` returns.
 *
 * The three shapes are not three screens, and the reason is that the user only ever sees
 * one of them at a time and the transition between them is not a navigation — it is a
 * 201 or a 200 from a button they just pressed. A `NavHost` destination per shape would
 * mean a back stack in which "no couple" is a place you can return *to*.
 *
 * - [UnpairedCard] — nothing to show but the two ways to get some.
 * - [PendingCard] — a code, read out over a text message, with the clock on it.
 * - [PairedHeader] — the couple's name and the partner's, which is all the other screens
 *   need at the top.
 *
 * [PairingScreen] is the whole thing; [PairingContent] and [PairedHeader] are also used by
 * the quests screen, which shows the header once a couple exists and the pairing card
 * inside its own scroll when it does not.
 */
@Composable
fun PairingScreen(
    viewModel: PairingViewModel,
    onRetry: () -> Unit = viewModel::load,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PairingContent(
        state = state,
        viewModel = viewModel,
        onRetry = onRetry,
    )
}

/**
 * The same screen, drawn inside another one.
 *
 * [state] is a parameter and not read off the ViewModel, because the quests screen owns its
 * own [PairingViewModel] and passes the flow's value down rather than re-collecting it.
 * The drafts are read off the ViewModel and not hoisted to [PairingScreen] so that a
 * rotation of the quests list does not lose a half-typed code.
 */
@Composable
fun PairingContent(
    state: UiState<PairingState>,
    viewModel: PairingViewModel,
    onRetry: () -> Unit,
) {
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val nameDraft by viewModel.nameDraft.collectAsStateWithLifecycle()

    when (state) {
        is UiState.Loading -> Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        is UiState.Loaded -> when (val found = state.data) {
            // `None` is a case of `PairingState`, and the two busy flags are not on it —
            // they are on `Findings`, where they belong, and `setBusy` reads them through
            // `dataOrNull`. So the flags come from the state and not from the payload.
            PairingState.None -> UnpairedCard(
                name = nameDraft,
                draft = draft,
                createEnabled = nameDraft.isNotBlank(),
                joinEnabled = draft.length >= 6,
                onNameChange = viewModel::onNameChange,
                onDraftChange = viewModel::onDraftChange,
                onCreate = viewModel::create,
                onJoin = viewModel::join,
            )

            is PairingState.Findings -> if (found.couple.isPaired()) {
                PairedHeader(found.couple, meId = viewModel.meId())
            } else {
                PendingCard(found.couple)
            }
        }

        // A refresh that failed keeps whatever was on screen, which for this screen is a
        // `PairingState` and not a `Couple` — the payload is one level further in. A
        // restore of `None` or of a still-`PENDING` couple has nothing worth drawing as a
        // header, so both fall through to the pairing card.
        is UiState.Restore -> when (val restored = state.restore) {
            is PairingState.Findings -> if (restored.couple.isPaired()) {
                PairedHeader(restored.couple, viewModel.meId())
            } else {
                PendingCard(restored.couple)
            }

            else -> PairingContent(state = UiState.Loaded(restored), viewModel, onRetry)
        }

        is UiState.Failed -> ErrorState(
            error = state.error,
            onRetry = onRetry,
        )
    }
}

/**
 * No couple. Two ways in, one field each.
 *
 * The join field is six characters and uppercased as it is typed, because REQ-001's code is
 * six uppercase alphanumerics and anything else is a mistake the field can fix — the
 * [com.splitgoal.app.features.pairing.PairingViewModel] uppercases it on the way in, which
 * is why the field shows lowercase and the button still enables at six.
 */
@Composable
private fun UnpairedCard(
    name: String,
    draft: String,
    onNameChange: (String) -> Unit,
    onDraftChange: (String) -> Unit,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    createEnabled: Boolean,
    joinEnabled: Boolean,
) {
    val nameState = rememberTextFieldState("")
    val codeState = rememberTextFieldState("")

    // The ViewModel's two draft flows, mirrored into `remember`ed values so that the two
    // `LaunchedEffect`s below are keyed on a *value* and not on the flow object. Keying on
    // the flow would restart both effects once per composition; keying on the mirror is
    // what makes "the flow moved" a thing that can be observed at all.
    //
    // The mirror is written from the field and from the flow, and the reason that does not
    // loop is the `!=` in both. A field emission sets the mirror, which re-runs the flow→
    // field effect, which sees that the field already agrees and stops. A flow emission
    // (a successful join clearing the code) sets the mirror, which re-runs the field→flow
    // effect, which sees that the flow already holds it and stops. Either direction is a
    // one-hop, not a cycle, and `drop(1)` is not needed to break it because the observation
    // is a snapshot read and not a flow at all.
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }

    LaunchedEffect(nameState) {
        snapshotFlow { nameState.text.toString() }.collect { name = it }
    }
    LaunchedEffect(codeState) {
        snapshotFlow { codeState.text.toString() }.collect { code = it }
    }
    LaunchedEffect(name) {
        if (name != nameState.text.toString()) {
            onNameChange(name)
            nameState.setTextAndPlaceCursorAtEnd(name)
        }
    }
    LaunchedEffect(code) {
        if (code != codeState.text.toString()) {
            onDraftChange(code)
            codeState.setTextAndPlaceCursorAtEnd(code)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SectionHeader("Start a couple")
        Text(
            text = "SplitGoal is two people or it is nothing. Name yours and share the code.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            state = nameState,
            label = { Text("Couple name") },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )

        PrimaryButton(
            label = "Create couple",
            onClick = onCreate,
            enabled = createEnabled,
            modifier = Modifier.padding(top = 12.dp),
        )

        SectionHeader("…or join one", modifier = Modifier.padding(top = 24.dp))
        Text(
            text = "Ask your partner for their six-character code.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            state = codeState,
            label = { Text("Invite code") },
            supportingText = { Text("Six characters, valid for 48 hours.") },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Go,
            ),
            // `keyboardActions` belongs to the two legacy overloads — the one taking a
            // `TextFieldState` takes `onKeyboardAction` instead, a fun interface over a
            // single "the IME said go" callback. Which is the whole of what Enter does here.
            onKeyboardAction = KeyboardActionHandler { if (joinEnabled) onJoin() },
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )

        PrimaryButton(
            label = "Join couple",
            onClick = onJoin,
            enabled = joinEnabled,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/**
 * A couple with one member. The code, and the clock on it.
 *
 * The expiry is shown because it is the difference between "share this" and "share this
 * today" — REQ-001 gives it 48 hours and a code that has quietly expired is otherwise
 * indistinguishable from one that was mistyped.
 */
@Composable
internal fun PendingCard(couple: Couple) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SectionHeader("Invite your partner")
        Text(
            text = couple.name,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Gap(12.dp)
        val code = couple.inviteCode
        if (code != null) {
            InviteCode(code)
            Gap(8.dp)
            Text(
                text = couple.inviteExpiresAt?.let { "Expires $it" } ?: "Expires in 48 hours",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        } else {
            // PENDING with no code means it expired. The only remedy is a new one, which
            // the backend mints on the next create-or-join, so say so rather than show
            // an empty box.
            Text(
                text = "The invite expired. Ask your partner for a fresh code, or join theirs.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The header the other two screens sit under.
 *
 * The couple's name, the partner's name, the points and the streak — REQ-006's four numbers
 * in one row, because a streak is only legible next to the person keeping it.
 */
@Composable
internal fun PairedHeader(couple: Couple, meId: String) {
    val partner = couple.partner(meId)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = couple.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = partner?.displayName ?: "Nobody yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Dot()
                    Text(
                        text = if (couple.status == CoupleStatus.ACTIVE) "paired" else "pending",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val mine = couple.members.firstOrNull { it.userId == meId }
            PointsPill(points = mine?.pointsBalance ?: 0)
        }
        Gap(12.dp)
        StreakHeader(
            currentStreak = couple.currentStreak,
            longestStreak = couple.longestStreak,
            freezes = couple.streakFreezesAvailable,
            coupleXp = couple.coupleXp,
        )
    }
}
