package com.splitgoal.shared.network

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * TASK-017. The four things the backend will tell a client, and the one that means
 * "something this client has never heard of".
 *
 * **Two shapes and the reason for both.** The wire is a JSON *tagged union* —
 * `#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]` on the Rust side — and
 * the natural Kotlin counterpart is a `@Serializable sealed class` with the same
 * discriminator. That is not what this is, and the detour is worth spelling out:
 *
 *  - **A backend that grows a fifth event must not take the stream down.** A sealed
 *    hierarchy's generated decoder throws on an unregistered discriminator, so one new
 *    variant on the server would make *every* frame fail to parse and the client would
 *    quietly stop learning anything. Dispatching on the SSE `event:` field first and
 *    decoding only the four known names means a fifth arrives as [ServerEvent.Unknown]
 *    and the other three keep working. It is the same argument as `ignoreUnknownKeys` on
 *    the DTOs, one level up, and it is the difference between a client that degrades and
 *    one that goes quiet.
 *  - **The name has to be readable without a payload.** `event:` is on the frame whether
 *    or not `data:` parses, so it is the discriminator *and* the fallback.
 *
 * So the four payloads are plain `@Serializable` data classes with no discriminator at
 * all — they are decoded by name, at the one call site in [parseServerEvent] — and the
 * sealed [ServerEvent] is what a subscriber branches on.
 *
 * **Field names are `snake_case`, matching [com.splitgoal.shared.data.Dtos]' convention**,
 * and not a `@SerialName` per field: kotlinx.serialization has no global naming strategy,
 * so the choice is between sixty annotations and a spelling. The events live here and not
 * in `data/Dtos.kt` because they never make the DTO → domain crossing that file exists
 * for — nothing maps an event to anything, a subscriber just branches on it.
 *
 * **`me_id` is not on any of them.** The server filters by *couple*, not by user, so a
 * device hears its own check-off come back over the stream as readily as its partner's.
 * Every payload therefore carries the actor explicitly — `user_id`, `nudged_by`,
 * `redeemed_by` — and it is the subscriber that decides whether the event is about *them*.
 * [ServerEvent.TaskChecked] is the one place that question has an answer today, and it is
 * answered where the subscriber lives, because "mine" is a fact the screen knows and this
 * file does not.
 */
sealed interface ServerEvent {

    /**
     * Which couple the server scoped it to.
     *
     * Always the caller's, by construction — the route filters with
     * `event.couple_id() == couple_id` before the frame ever leaves. It is here because
     * it is on the wire and because a two-couple test needs to read it back, not because
     * any subscriber filters on it.
     */
    val coupleId: String

    /**
     * A task moved.
     *
     * [status] is the instance's new `InstanceStatus`, as the backend's `String`. `"PENDING"`
     * is an uncheck and the two others are a check. It is nullable because the Rust field
     * is an `Option<String>` — no publish site sends `None` today, and a null is read as
     * "moved, direction unstated" rather than as a fourth status.
     */
    data class TaskChecked(
        override val coupleId: String,
        val instanceId: String,
        val userId: String,
        val status: String?,
    ) : ServerEvent {
        val isUncheck: Boolean get() = status == STATUS_PENDING
        val isCheck: Boolean get() = !isUncheck
    }

    /** REQ-003's 1.5× payout landing. Fires once per duo, not once per partner. */
    data class DuoCompleted(
        override val coupleId: String,
        val instanceId: String,
        val pointsAwardedEach: Int,
    ) : ServerEvent

    /**
     * REQ-008's nudge.
     *
     * [message] is the sender's own note, and it is the only event of the four that
     * carries prose — the other three are state changes a screen can draw from.
     */
    data class PartnerNudge(
        override val coupleId: String,
        val instanceId: String,
        val nudgedBy: String,
        val message: String?,
    ) : ServerEvent

    /** REQ-007. [costPoints] is what left the couple's balance, not what is left. */
    data class RewardRedeemed(
        override val coupleId: String,
        val redemptionId: String,
        val rewardId: String,
        val redeemedBy: String,
        val costPoints: Int,
    ) : ServerEvent

    /**
     * Emitted when a slow SSE consumer fell behind the broadcast buffer and missed
     * [skipped] events; subscribers should re-fetch current state.
     */
    data class Resync(
        override val coupleId: String,
        val skipped: Long,
    ) : ServerEvent

    /**
     * A frame this build has no case for — a type it has never seen, or one it has and
     * whose payload no longer decodes.
     *
     * [name] is the SSE `event:` value and [payload] is the raw frame, kept rather than
     * dropped so that a new event shows up as *something* in a log instead of as the
     * absence of one.
     *
     * [coupleId] is scraped out of the payload by hand and is best-effort: a missing
     * `couple_id` yields `""` rather than null, because the interface declares a `String`
     * and a `String?` override is not a covariant one. It never has to be right — the
     * route has already filtered by couple, so any frame that arrived is the caller's.
     */
    data class Unknown(
        val name: String,
        val payload: String,
    ) : ServerEvent {
        override val coupleId: String
            get() = payload.substringAfter("\"couple_id\":\"", "")
                .substringBefore('"')
    }
}

private const val STATUS_PENDING = "PENDING"

/**
 * A frame's name and payload into a [ServerEvent], or null when the frame named nothing.
 *
 * A function and not a companion method on [ServerEvent] because it is the only thing in
 * this file that knows about the DTOs, and because it is what a test calls — the parser is
 * the whole of the wire contract on the client side, and it should be reachable without a
 * client, a socket or a stream.
 *
 * The *name* is the discriminator and the payload's own `type` is not read. The server
 * writes the same value to both — `Event::default().event(event.name())` over a payload
 * serde tagged with that same string — so reading the frame's is enough and reading the
 * body's would be a second source of one fact. A frame with no `event:` line at all is the
 * only null: SSE allows a bare `data:`-only frame, and this backend never emits one.
 *
 * A payload that fails to decode becomes [ServerEvent.Unknown] and not a throw, for the
 * reason [ServerEvent.Unknown] exists: a field renamed on the server is a degraded event,
 * not a dead stream.
 */
internal fun parseServerEvent(name: String?, payload: String, json: Json): ServerEvent? {
    val typeName = name?.takeIf { it.isNotEmpty() } ?: return null
    return when (typeName) {
        "TASK_CHECKED" -> decoded<ServerEventDto.TaskChecked>(json, payload)?.let {
            ServerEvent.TaskChecked(it.couple_id, it.instance_id, it.user_id, it.status)
        }

        "DUO_COMPLETED" -> decoded<ServerEventDto.DuoCompleted>(json, payload)?.let {
            ServerEvent.DuoCompleted(it.couple_id, it.instance_id, it.points_awarded_each)
        }

        "PARTNER_NUDGE" -> decoded<ServerEventDto.PartnerNudge>(json, payload)?.let {
            ServerEvent.PartnerNudge(it.couple_id, it.instance_id, it.nudged_by, it.message)
        }

        "REWARD_REDEEMED" -> decoded<ServerEventDto.RewardRedeemed>(json, payload)?.let {
            ServerEvent.RewardRedeemed(
                it.couple_id,
                it.redemption_id,
                it.reward_id,
                it.redeemed_by,
                it.cost_points,
            )
        }

        "RESYNC" -> decoded<ServerEventDto.Resync>(json, payload)?.let {
            ServerEvent.Resync(it.couple_id, it.skipped)
        }

        else -> null
    } ?: ServerEvent.Unknown(name = typeName, payload = payload)
}

/**
 * Decode one payload, or null.
 *
 * The `runCatching` is the point of the shape: a payload that fails to decode falls through
 * to [ServerEvent.Unknown] at the caller rather than unwinding a
 * [SplitGoalEventStream] that has been holding a connection open since launch.
 *
 * Reified and internal rather than taking a `KSerializer`, matching
 * [SplitGoalApi.jsonBody] — the four types are concrete and named at every call.
 */
internal inline fun <reified T> decoded(json: Json, payload: String): T? =
    try {
        json.decodeFromString<T>(payload)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Throwable) {
        null
    }

/**
 * One frame's payload, per type.
 *
 * No discriminator on any of them: the name is already on the frame, and a second copy in
 * the decoder would be a second thing to keep in step with the Rust `rename_all`.
 */
internal object ServerEventDto {

    @Serializable
    data class TaskChecked(
        val couple_id: String,
        val instance_id: String,
        val user_id: String,
        val status: String? = null,
    )

    @Serializable
    data class DuoCompleted(
        val couple_id: String,
        val instance_id: String,
        val points_awarded_each: Int,
    )

    @Serializable
    data class PartnerNudge(
        val couple_id: String,
        val instance_id: String,
        val nudged_by: String,
        val message: String? = null,
    )

    @Serializable
    data class RewardRedeemed(
        val couple_id: String,
        val redemption_id: String,
        val reward_id: String,
        val redeemed_by: String,
        val cost_points: Int,
    )

    @Serializable
    data class Resync(
        val couple_id: String,
        val skipped: Long = 0L,
    )
}