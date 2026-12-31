package com.splitgoal.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.splitgoal.app.components.AppTab
import com.splitgoal.app.features.calendar.CalendarScreen
import com.splitgoal.app.features.calendar.CalendarViewModel
import com.splitgoal.app.features.daily_quests.DailyQuestsScreen
import com.splitgoal.app.features.daily_quests.DailyQuestsViewModel
import com.splitgoal.app.features.pairing.PairingViewModel
import com.splitgoal.app.features.rewards.RewardsScreen
import com.splitgoal.app.features.rewards.RewardsViewModel
import com.splitgoal.app.network.EventHandlers
import com.splitgoal.app.network.EventSubscriptions
import com.splitgoal.app.network.NO_COUPLE
import com.splitgoal.app.network.collectEvents
import com.splitgoal.app.network.isNoCouple
import com.splitgoal.app.network.payloadOr
import com.splitgoal.app.network.tryApi
import com.splitgoal.app.ui.UiState
import com.splitgoal.app.ui.dataOrNull
import com.splitgoal.shared.auth.SessionManager
import com.splitgoal.shared.data.map
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.network.ServerEvent
import com.splitgoal.shared.network.SplitGoalApi
import com.splitgoal.shared.network.SplitGoalEventStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Signed-in navigation host owning the single [SplitGoalEventStream] connection and the
 * shared [CoupleHolder] state across the three tabs.
 */
@Composable
fun SplitGoalNav(
    api: SplitGoalApi,
    session: SessionManager,
) {
    val meId = remember(session) { session.userId().orEmpty() }
    var tab by rememberSaveable { mutableStateOf(AppTab.Quests) }

    val coupleHolder = remember(api) { CoupleHolder(api) }
    val stream = remember(api) { SplitGoalEventStream(api) }
    val subscriptions = remember(meId) { EventSubscriptions(meId).forMe() }

    val pairingVm = remember(api, meId) { PairingViewModel(api, meId) }
    val questsVm = remember(api, meId) { DailyQuestsViewModel(api, meId) }
    val calendarVm = remember(api, meId) { CalendarViewModel(api, meId) }
    val rewardsVm = remember(api, session, meId) { RewardsViewModel(api, session, meId) }

    val couple by coupleHolder.state.collectAsStateWithLifecycle()

    LaunchedEffect(stream, subscriptions, coupleHolder, questsVm, calendarVm, rewardsVm) {
        coupleHolder.load(this)
        stream.start(this)
        questsVm.subscribe(stream.events, subscriptions)
        calendarVm.subscribe(stream.events, subscriptions)
        rewardsVm.subscribe(stream.events, subscriptions)
        collectEvents(
            scope = this,
            events = stream.events,
            subscriptions = subscriptions,
            handlers = object : EventHandlers {
                override fun onDuoCompleted(event: ServerEvent.DuoCompleted) {
                    coupleHolder.load(this@LaunchedEffect)
                }

                override fun onRewardRedeemed(event: ServerEvent.RewardRedeemed) {
                    coupleHolder.load(this@LaunchedEffect)
                }

                override fun onResync(event: ServerEvent.Resync) {
                    coupleHolder.load(this@LaunchedEffect)
                }
            },
        )
    }

    // Keep the shared couple header synced when the quests screen completes pairing.
    val questsCouple by questsVm.couple.collectAsStateWithLifecycle()
    LaunchedEffect(questsCouple) {
        if (questsCouple.dataOrNull?.isPaired() == true) {
            coupleHolder.update(questsCouple)
        }
    }

    when (tab) {
        AppTab.Quests -> DailyQuestsScreen(
            viewModel = questsVm,
            pairing = pairingVm,
            onOpen = { tab = it },
        )

        AppTab.Calendar -> CalendarScreen(
            viewModel = calendarVm,
            couple = couple,
            onOpen = { tab = it },
        )

        AppTab.Rewards -> RewardsScreen(
            viewModel = rewardsVm,
            onOpen = { tab = it },
        )
    }
}

private class CoupleHolder(private val api: SplitGoalApi) {

    private val _state = MutableStateFlow<UiState<Couple>>(UiState.Loading)
    val state: StateFlow<UiState<Couple>> = _state.asStateFlow()

    private val _events = MutableSharedFlow<Unit>(replay = 1)
    val events: SharedFlow<Unit> = _events.asSharedFlow()

    fun update(next: UiState<Couple>) {
        _state.value = next
        _events.tryEmit(Unit)
    }

    fun load(scope: CoroutineScope) {
        scope.launch {
            val result = tryApi { api.myCouple() }
            val before = _state.value.payloadOr(NO_COUPLE)
            _state.value = when {
                result.value != null -> UiState.Loaded(result.value.map())
                result.error?.isNoCouple == true -> UiState.Loaded(NO_COUPLE)
                else -> UiState.Failed(result.error!!, restore = before)
            }
            _events.tryEmit(Unit)
        }
    }
}
