package com.splitgoal.app.features.rewards

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.splitgoal.app.components.newIdempotencyKey
import com.splitgoal.app.network.EventHandlers
import com.splitgoal.app.network.EventSubscriptions
import com.splitgoal.app.network.collectEvents
import com.splitgoal.app.network.isNoCouple
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.network.tryApi
import com.splitgoal.app.network.why
import com.splitgoal.app.ui.Snapshot
import com.splitgoal.app.ui.UiState
import com.splitgoal.shared.auth.SessionManager
import com.splitgoal.shared.data.CreateRewardRequest
import com.splitgoal.shared.data.RedeemRewardRequest
import com.splitgoal.shared.data.map
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.Redemption
import com.splitgoal.shared.domain.Reward
import com.splitgoal.shared.network.ServerEvent
import com.splitgoal.shared.network.SplitGoalApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * TASK-016. Four reads, three writes and a sign-out — the only screen that has all of them.
 *
 * The reads are the couple (for the balance and the streak), the catalogue, and the history.
 * Three flows and not one payload, because the three answer at different times and only one
 * of them can be *empty* as a success: a couple with no rewards and no redemptions is two
 * empty lists, and a couple that could not be read is a failure the whole screen has to
 * branch around.
 *
 * [redeem] is CON-004's other half. The check-off is the write the plan names, but a
 * redemption is the one that spends points, and a double tap that sends two redemptions is
 * two redemptions — the server's `SELECT ... FOR UPDATE` on the balance would let both
 * through if the user had the points for them. The idempotency key is minted **per call**,
 * for the same reason it is per call in [com.splitgoal.app.features.daily_quests.DailyQuestsViewModel]:
 * the intent is "redeem this once", not "redeem this reward, ever".
 *
 * The balance is *not* deducted optimistically. REQ-007's redemption can lose the race with
 * the partner's own redemption for the same points, and a 402/409 that arrives after a
 * balance has already been decremented in the UI would have to be un-decremented — one write
 * to undo rather than one row to re-render. The round trip is the price and it is the right
 * one here, because a redemption is a deliberate act and not the frequent one.
 */
class RewardsViewModel(
    private val api: SplitGoalApi,
    private val session: SessionManager,
    private val meId: String,
) : ViewModel() {

    private val _couple = MutableStateFlow<UiState<Couple>>(UiState.Loading)
    val couple: StateFlow<UiState<Couple>> = _couple.asStateFlow()

    private val _rewards = MutableStateFlow<UiState<List<Reward>>>(UiState.Loading)
    val rewards: StateFlow<UiState<List<Reward>>> = _rewards.asStateFlow()

    private val _redemptions = MutableStateFlow<UiState<List<Redemption>>>(UiState.Loading)
    val redemptions: StateFlow<UiState<List<Redemption>>> = _redemptions.asStateFlow()

    /** The last catalogue the server sent. What a failed load is rolled back to. */
    private val baseline = Snapshot<List<Reward>>(emptyList())

    /** The rewards a redemption is in flight on. A double tap is a no-op, not a race. */
    private val inFlight = mutableSetOf<String>()

    /** The freeze purchase, which is one write and not a row, so one flag and not a set. */
    private val _buyingFreeze = MutableStateFlow(false)
    val buyingFreeze: StateFlow<Boolean> = _buyingFreeze.asStateFlow()

    private val _composer = MutableStateFlow(RewardDraft())
    val composer: StateFlow<RewardDraft> = _composer.asStateFlow()

    private val _composerOpen = MutableStateFlow(false)
    val composerOpen: StateFlow<Boolean> = _composerOpen.asStateFlow()

    /**
     * The Snackbar's worth of "the last write went wrong".
     *
     * A [SharedFlow] and not a `StateFlow`, for the reason it is one in
     * [com.splitgoal.app.features.daily_quests.DailyQuestsViewModel]: two identical
     * "not enough points" failures in a row are two notices.
     */
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    init {
        loadCouple()
        loadRewards()
        loadRedemptions()
    }

    fun meId(): String = meId

    /**
     * What the caller holds, or null before the couple has been read.
     *
     * Derived here and not in the composable, because "my balance" is `members.firstOrNull`
     * over a list that the pairing screen also maps, and the two would otherwise agree only
     * by looking at the same code twice.
     */
    fun balance(): Int? = _couple.value.payloadOr(NO_COUPLE).members
        .firstOrNull { it.userId == meId }
        ?.pointsBalance

    fun loadCouple() {
        viewModelScope.launch {
            val current = _couple.value
            val result = tryApi { api.myCouple().map() }
            _couple.value = when {
                result.value != null -> UiState.Loaded(result.value)
                // Unpaired, and not a failure. The rewards screen with no couple is a
                // balance of nothing to spend, which is what the unpaired header says.
                result.error?.isNoCouple == true -> UiState.Loaded(NO_COUPLE)
                else -> UiState.Failed(result.error!!, restore = current.payloadOr(NO_COUPLE))
            }
        }
    }

    fun loadRewards() {
        viewModelScope.launch {
            val result = tryApi { api.listRewards().map { it.map() } }
            val found = result.value
            if (found != null) {
                baseline.set(found)
                _rewards.value = UiState.Loaded(found)
            } else {
                _rewards.value = UiState.Failed(result.error!!, restore = baseline.get())
            }
        }
    }

    fun loadRedemptions() {
        viewModelScope.launch {
            val current = _redemptions.value
            val result = tryApi { api.listRedemptions().map { it.map() } }
            val found = result.value
            if (found != null) {
                _redemptions.value = UiState.Loaded(found)
            } else {
                _redemptions.value = UiState.Failed(result.error!!, restore = current.payloadOr(emptyList()))
            }
        }
    }

    fun refresh() {
        loadCouple()
        loadRewards()
        loadRedemptions()
    }

    /**
     * TASK-017 subscription: refresh balance, catalogue, and redemption history when the
     * partner redeems a reward or when the SSE stream reports missed events via [ServerEvent.Resync].
     */
    fun subscribe(events: SharedFlow<ServerEvent>, subscriptions: EventSubscriptions): Job =
        collectEvents(
            scope = viewModelScope,
            events = events,
            subscriptions = subscriptions,
            handlers = object : EventHandlers {
                override fun onRewardRedeemed(event: ServerEvent.RewardRedeemed) {
                    refresh()
                }

                override fun onResync(event: ServerEvent.Resync) {
                    refresh()
                }
            },
        )

    /**
     * REQ-007. The points are spent server-side and the balance is re-read.
     *
     * Both lists are reloaded and not patched. The redemption response does not carry the
     * new balance, and the balance does not travel with the catalogue, so a patched row would
     * leave the header showing what was spent before it was spent — and the only way to get
     * the two into agreement is the two reads.
     */
    fun redeem(reward: Reward) {
        if (reward.id in inFlight) return
        inFlight += reward.id

        viewModelScope.launch {
            val result = tryApi {
                api.redeemReward(
                    rewardId = reward.id,
                    request = RedeemRewardRequest(idempotency_key = newIdempotencyKey("redeem")),
                )
            }
            inFlight -= reward.id
            if (result.value != null) {
                refresh()
            } else {
                // Keep the loaded rewards list intact; surface the error through the notice Snackbar.
                _notices.emit(result.error!!.why())
            }
        }
    }

    /**
     * The fulfilment side. A redemption is `PENDING` until the *other* partner marks it
     * done, which is why this is a button on the history and not an automatic transition.
     */
    fun fulfill(redemption: Redemption) {
        if (redemption.id in inFlight) return
        inFlight += redemption.id
        viewModelScope.launch {
            val result = tryApi { api.fulfillRedemption(redemption.id).map() }
            inFlight -= redemption.id
            if (result.value != null) loadRedemptions() else _notices.emit(result.error!!.why())
        }
    }

    /**
     * REQ-006's freeze. The only write whose cost the client does not know beforehand — the
     * price is in the response, not in a config the app carries — which is the same reason
     * the button says "Buy a freeze" and not "Buy a freeze for N points".
     */
    fun buyFreeze() {
        if (_buyingFreeze.value) return
        _buyingFreeze.value = true
        viewModelScope.launch {
            val result = tryApi { api.buyStreakFreeze().map() }
            _buyingFreeze.value = false
            if (result.value != null) loadCouple() else _notices.emit(result.error!!.why())
        }
    }

    fun openComposer() {
        _composer.value = RewardDraft()
        _composerOpen.value = true
    }

    fun closeComposer() {
        _composer.value = RewardDraft()
        _composerOpen.value = false
    }

    fun onTitleChange(value: String) { _composer.value = _composer.value.copy(title = value) }

    /**
     * The cost, clamped like the points stepper on the quests screen.
     *
     * A one-point reward is a reward that redeems itself; a thousand is the ceiling the
     * stepper is bounded by, not a domain rule, but a number field with no bound on a screen
     * that spends points is a number field that spends them.
     */
    fun onCostChange(value: Int) { _composer.value = _composer.value.copy(costPoints = value.coerceIn(1, 10_000)) }

    fun submitReward() {
        val draft = _composer.value
        val title = draft.title.trim()
        if (title.isEmpty() || draft.busy) return
        _composer.value = draft.copy(busy = true)
        viewModelScope.launch {
            val result = tryApi {
                api.createReward(CreateRewardRequest(title = title, cost_points = draft.costPoints))
            }
            if (result.value != null) {
                closeComposer()
                loadRewards()
            } else {
                _composer.value = draft.copy(busy = false)
                _notices.emit(result.error!!.why())
            }
        }
    }

    /**
     * CON-001, on the client side: the app never *issues* a token, it only stops holding one.
     *
     * A coroutine and not a plain call, because [SessionManager.signOut] is suspend — it
     * writes the store — and the navigation graph's `onSignedOut` is not.
     */
    fun signOut() {
        viewModelScope.launch { session.signOut() }
    }
}

/**
 * What the "new reward" dialog is holding.
 *
 * [open] is deliberately not here: it is the same argument as it is on
 * [com.splitgoal.app.features.daily_quests.NewQuestDraft], for the same reason.
 */
data class RewardDraft(
    val title: String = "",
    val costPoints: Int = 50,
    val busy: Boolean = false,
)

/**
 * The unpaired couple, as a value.
 *
 * The same value as
 * [com.splitgoal.app.features.daily_quests.NO_COUPLE] and a second declaration rather than a
 * shared one, because the two screens are the only readers and neither is a dependency of
 * the other: a rewards screen that reached into the quests feature for a constant would be
 * the first import between two features.
 */
private val NO_COUPLE: Couple = Couple(
    id = "",
    name = "",
    timezone = "UTC",
    coupleXp = 0,
    currentStreak = 0,
    longestStreak = 0,
    streakFreezesAvailable = 0,
    status = com.splitgoal.shared.domain.CoupleStatus.PENDING,
    members = emptyList(),
    createdAt = kotlin.time.Instant.fromEpochSeconds(0),
)