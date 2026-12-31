package com.splitgoal.app.network

import com.splitgoal.app.COUPLE_ID
import com.splitgoal.app.ME_ID
import com.splitgoal.app.PARTNER_ID
import com.splitgoal.shared.network.ServerEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class EventSubscriptionsTest {

    private val byPartner = ServerEvent.TaskChecked(
        coupleId = COUPLE_ID,
        instanceId = "i1",
        userId = PARTNER_ID,
        status = "COMPLETED",
    )

    private val byMe = ServerEvent.TaskChecked(
        coupleId = COUPLE_ID,
        instanceId = "i1",
        userId = ME_ID,
        status = "COMPLETED",
    )

    private fun duo() = ServerEvent.DuoCompleted(
        coupleId = COUPLE_ID,
        instanceId = "i2",
        pointsAwardedEach = 30,
    )

    private fun nudge(by: String = PARTNER_ID) = ServerEvent.PartnerNudge(
        coupleId = COUPLE_ID,
        instanceId = "i2",
        nudgedBy = by,
        message = "Your turn!",
    )

    private fun redeemed(by: String = PARTNER_ID) = ServerEvent.RewardRedeemed(
        coupleId = COUPLE_ID,
        redemptionId = "r1",
        rewardId = "rw1",
        redeemedBy = by,
        costPoints = 50,
    )

    private fun resync(skipped: Long = 3L) = ServerEvent.Resync(
        coupleId = COUPLE_ID,
        skipped = skipped,
    )

    private class Recorder : EventHandlers {
        val tasks = mutableListOf<ServerEvent.TaskChecked>()
        val duos = mutableListOf<ServerEvent.DuoCompleted>()
        val nudges = mutableListOf<ServerEvent.PartnerNudge>()
        val redemptions = mutableListOf<ServerEvent.RewardRedeemed>()
        val resyncs = mutableListOf<ServerEvent.Resync>()

        val calls: Int
            get() = tasks.size + duos.size + nudges.size + redemptions.size + resyncs.size

        override fun onPartnerTask(event: ServerEvent.TaskChecked) {
            tasks += event
        }

        override fun onDuoCompleted(event: ServerEvent.DuoCompleted) {
            duos += event
        }

        override fun onNudge(event: ServerEvent.PartnerNudge) {
            nudges += event
        }

        override fun onRewardRedeemed(event: ServerEvent.RewardRedeemed) {
            redemptions += event
        }

        override fun onResync(event: ServerEvent.Resync) {
            resyncs += event
        }
    }

    @Test
    fun filtersOwnEventsWhenForMeIsUsed() {
        val subscriptions = EventSubscriptions(ME_ID).forMe()
        val recorder = Recorder()

        subscriptions.dispatch(byPartner, recorder)
        subscriptions.dispatch(byMe, recorder)
        subscriptions.dispatch(duo(), recorder)
        subscriptions.dispatch(nudge(PARTNER_ID), recorder)
        subscriptions.dispatch(nudge(ME_ID), recorder)
        subscriptions.dispatch(redeemed(PARTNER_ID), recorder)
        subscriptions.dispatch(redeemed(ME_ID), recorder)
        subscriptions.dispatch(resync(4L), recorder)

        assertEquals(1, recorder.tasks.size)
        assertEquals(1, recorder.duos.size)
        assertEquals(1, recorder.nudges.size)
        assertEquals(1, recorder.redemptions.size)
        assertEquals(1, recorder.resyncs.size)
        assertEquals(4L, recorder.resyncs.single().skipped)
    }

    /** A no-op means no crash: an empty handler set must be enough to dispatch through. */
    @Test
    fun theDefaultHandlersAreEnough() {
        val subscriptions = EventSubscriptions(ME_ID)
        subscriptions.dispatch(byPartner, object : EventHandlers {})
        subscriptions.dispatch(duo(), object : EventHandlers {})
        subscriptions.dispatch(nudge(), object : EventHandlers {})
        subscriptions.dispatch(redeemed(), object : EventHandlers {})
        subscriptions.dispatch(resync(), object : EventHandlers {})
    }

    // ------------------------------------------------------------------ collectEvents --

    @Test
    fun collectEventsBridgesTheFlowToTheHandlers() = runTest {
        val events = MutableSharedFlow<ServerEvent>()
        val recorder = Recorder()
        val job = collectEvents(this, events, EventSubscriptions(ME_ID).forMe(), recorder)
        runCurrent()

        events.emit(byPartner)
        events.emit(byMe)
        events.emit(resync(2L))
        advanceUntilIdle()

        assertEquals(1, recorder.tasks.size)
        assertEquals(1, recorder.resyncs.size)
        job.cancel()
    }

    /**
     * An event sent before the collector starts is dropped, not queued.
     *
     * Zero replay is `SplitGoalEventStream`'s contract and this is where it becomes visible: a
     * subscription that attaches late does not get a burst of everything it missed, which is
     * why every `subscribe` is paired with a `load()` rather than relying on a replay.
     */
    @Test
    fun anEventSentBeforeTheCollectorStartsIsDropped() = runTest {
        val events = MutableSharedFlow<ServerEvent>()
        val recorder = Recorder()

        events.emit(byPartner)
        advanceUntilIdle()

        val job = collectEvents(this, events, EventSubscriptions(ME_ID).forMe(), recorder)
        advanceUntilIdle()

        assertEquals(0, recorder.calls)
        job.cancel()
    }

    @Test
    fun cancellingTheCollectorStopsTheDispatch() = runTest {
        val events = MutableSharedFlow<ServerEvent>()
        val recorder = Recorder()
        val job = collectEvents(this, events, EventSubscriptions(ME_ID).forMe(), recorder)
        runCurrent()

        events.emit(byPartner)
        advanceUntilIdle()
        assertEquals(1, recorder.calls)

        job.cancel()
        events.emit(byPartner)
        events.emit(resync(5L))
        advanceUntilIdle()

        assertEquals(1, recorder.calls)
    }
}
