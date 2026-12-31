package com.splitgoal.app.network

import com.splitgoal.shared.network.ServerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Callback surface for realtime [ServerEvent]s.
 *
 * Every method has a no-op default so implementations only need to override
 * the events they actually care about.
 */
interface EventHandlers {
    fun onPartnerTask(event: ServerEvent.TaskChecked) {}
    fun onDuoCompleted(event: ServerEvent.DuoCompleted) {}
    fun onNudge(event: ServerEvent.PartnerNudge) {}
    fun onRewardRedeemed(event: ServerEvent.RewardRedeemed) {}
    fun onResync(event: ServerEvent.Resync) {}
}

/**
 * Routes a [ServerEvent] to the matching [EventHandlers] callback.
 *
 * When [filterOwn] is enabled, events that were originated by [meId] are
 * dropped — the local client already knows about its own actions, so they are
 * only interesting when they came from the partner.
 */
class EventSubscriptions(
    private val meId: String,
    private val filterOwn: Boolean = true,
) {

    /** A copy of this subscription that only delivers events originating from the partner. */
    fun forMe(): EventSubscriptions = EventSubscriptions(meId, filterOwn = true)

    /** A copy of this subscription that delivers every event, including the user's own. */
    fun forEveryone(): EventSubscriptions = EventSubscriptions(meId, filterOwn = false)

    fun dispatch(event: ServerEvent, handlers: EventHandlers) {
        when (event) {
            is ServerEvent.TaskChecked ->
                if (!filterOwn || event.userId != meId) handlers.onPartnerTask(event)

            is ServerEvent.DuoCompleted ->
                handlers.onDuoCompleted(event)

            is ServerEvent.PartnerNudge ->
                if (!filterOwn || event.nudgedBy != meId) handlers.onNudge(event)

            is ServerEvent.RewardRedeemed ->
                if (!filterOwn || event.redeemedBy != meId) handlers.onRewardRedeemed(event)

            is ServerEvent.Resync ->
                handlers.onResync(event)

            is ServerEvent.Unknown -> Unit
        }
    }
}

/**
 * Collects [events] in [scope] and dispatches each one through [subscriptions].
 *
 * @return the [Job] backing the collection, so callers can cancel it.
 */
fun collectEvents(
    scope: CoroutineScope,
    events: SharedFlow<ServerEvent>,
    subscriptions: EventSubscriptions,
    handlers: EventHandlers,
): Job = scope.launch {
    events.collect { event -> subscriptions.dispatch(event, handlers) }
}
