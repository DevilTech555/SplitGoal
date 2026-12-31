package com.splitgoal.shared.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * TASK-017's client half: **one connection per app, and a fan-out over it.**
 *
 * **One, not one per screen.** Three ViewModels want events and there are three tabs, but a
 * connection per ViewModel would be three `text/event-stream` responses for one user, three
 * subscriptions on the backend's `EventBus`, and three chances to be the one that dropped.
 * A [MutableSharedFlow] is the fan-out, and each ViewModel collects it in its own
 * `viewModelScope`.
 *
 * **The replay is zero, and a late collector is not missing anything.** It is about to make
 * its own request and will get the current state from that, so a replay would hand it events
 * that one re-fetch already answers. The same argument is why [BUFFER] is small and the
 * overflow is *dropped*: a queue of events is not a better answer than one request.
 *
 * **Reconnect is a loop here and not Ktor's `reconnect` parameter.** Ktor's own reconnection
 * resumes with a `Last-Event-ID` header, and the backend emits no `id:` line at all —
 * `Event::default().event(name).data(payload)` — so there is nothing to resume *from* and
 * Ktor's retry would re-`GET` the same stream and pick up wherever the socket did. This loop
 * re-opens from scratch, which is the same thing the backend can actually offer, and it owns
 * the backoff so that a server that is down is one request every [MAX_BACKOFF] per device
 * rather than one every second.
 *
 * **The backoff counts frameless attempts, and a frame is the only proof that counts.** A
 * connection that opens and immediately drops — a proxy that kills it at the first byte, a
 * server that answers 200 and closes — is a failing server, and a counter that only ever
 * went up on a *throw* would sit at zero and hammer it at [MIN_BACKOFF] forever. Only a
 * real event shows the stream is alive, so only a frameless attempt is one worth counting.
 *
 * **Cancellation is the only way out.** [start] returns a [Job] and the caller — a
 * `LaunchedEffect` in the navigation graph — cancels it, which cancels the loop, which
 * cancels the `sse { }` inside and closes the socket. There is no `stop()` and no state to
 * read, because a stream that can be started and stopped has a state, and the only state
 * worth having here is whether a collector is attached.
 */
class SplitGoalEventStream(private val api: SplitGoalApi) {

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = BUFFER)

    /** Every event the caller's couple produced, since this process connected. */
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    /**
     * Connect, and keep connected.
     *
     * Returns the [Job] and starts it in the caller's scope, so a `LaunchedEffect` cancels
     * it by leaving composition and a sign-out cancels it by leaving composition. It does
     * not suspend, because the caller is not a collector — it is a screen.
     *
     * A frame is emitted with [MutableSharedFlow.tryEmit] and not `emit`. The lambda handed
     * to [SplitGoalApi.events] is not a suspend one, so `emit` would not compile here — but
     * that is the accident that found the right answer. A suspending emit would let one slow
     * subscriber stall the connection's own reader and turn one busy ViewModel into a
     * dropped frame for all three; [tryEmit] cannot, and the events it drops are events the
     * next re-fetch supersedes.
     */
    fun start(scope: CoroutineScope): Job = scope.launch {
        var attempt = 0
        while (true) {
            var frames = 0
            val outcome = runCatching {
                api.events { event ->
                    frames += 1
                    _events.tryEmit(event)
                }
            }
            val failure = outcome.exceptionOrNull()
            // A cancelled scope is the app going away. A loop that swallowed it would keep
            // re-opening a socket from a job that had already been cancelled — the retry
            // loop is the one place in this file where eating a CancellationException is
            // a real bug and not a style one.
            if (failure is CancellationException) throw failure

            // Stop retrying on terminal auth/couple HTTP responses rather than looping forever.
            if (failure is ApiException.Http && failure.statusCode in TERMINAL_STATUS_CODES) {
                return@launch
            }

            if (frames > 0) {
                attempt = 0
            } else {
                attempt += 1
            }

            delay(backoffFor(if (frames > 0) 0 else attempt - 1))
        }
    }

    companion object {
        /**
         * Frames a subscriber may hold before one is dropped.
         *
         * Sixteen, which is four event types across two partners with room for a burst.
         * The number is not load-bearing: the overflow is dropped either way, and what a
         * dropped frame costs is one re-fetch the subscriber would have done anyway.
         */
        private const val BUFFER = 16

        private val TERMINAL_STATUS_CODES = setOf(401, 403, 404)
    }
}

/** The first pause after a drop. Short, because the common drop is a radio handover. */
internal const val MIN_BACKOFF = 1_000L

/**
 * The ceiling. A server that is down is retried once a minute per device, which is one
 * request a minute and not one a second from every phone at once.
 *
 * A top-level constant and not on the companion, because [backoffFor] is top-level too and
 * a top-level function does not see a companion's members without naming the class.
 */
internal const val MAX_BACKOFF = 60_000L

/**
 * Exponential, doubling, and capped. [attempt] is the count of *consecutive frameless*
 * attempts, so it starts at zero and [MIN_BACKOFF] is the first pause.
 *
 * The shift is clamped at 10 because `1_000L shl 10` is already past [MAX_BACKOFF] — the
 * clamp is not arithmetic, it is the thing that keeps `shl` from ever being asked for a
 * shift large enough to matter.
 *
 * **No jitter.** Jitter is what stops N devices that dropped at the same instant from
 * reconnecting at the same instant, and it earns its keep the moment this is more than one
 * device. It is left out because it would make this function non-deterministic and
 * therefore untestable without an injected clock, and the alternative to a deterministic
 * test is no test. The cap already bounds the damage: worst case is every device retrying
 * once a minute in step, which is the load of one device.
 */
internal fun backoffFor(attempt: Int): Long {
    if (attempt <= 0) return MIN_BACKOFF
    return (MIN_BACKOFF shl attempt.coerceAtMost(10)).coerceAtMost(MAX_BACKOFF)
}