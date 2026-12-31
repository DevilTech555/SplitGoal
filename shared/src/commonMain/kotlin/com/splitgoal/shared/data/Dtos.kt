@file:UseSerializers(InstantIsoSerializer::class)

package com.splitgoal.shared.data

import com.splitgoal.shared.domain.AssigneeMode
import com.splitgoal.shared.domain.CheckResult
import com.splitgoal.shared.domain.CoupleStatus
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.domain.MemberRole
import com.splitgoal.shared.domain.PointReason
import com.splitgoal.shared.domain.RecurrenceType
import com.splitgoal.shared.domain.RedemptionStatus
import com.splitgoal.shared.domain.TaskType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Instant

internal object InstantIsoSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("kotlin.time.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

/**
 * Wire DTOs matching `backend/crates/server/src/models.rs` 1:1 using `snake_case`
 * property names so no per-field `@SerialName` annotations are required.
 */

@Serializable
data class HealthDto(
    val status: String,
)

/**
 * `GET /v1/health/auth` — TASK-002's gate: 401 without a token, 200 with one.
 *
 * `user_id` is the token's `sub`, so the client can confirm the two agree rather
 * than only that *a* token was accepted. [enforcing] and [anonymous_allowed] say how
 * the guard behaved rather than whether the process is up, which is the whole point
 * of an auth health check: `enforcing: false` with a 200 means the token was never
 * verified at all.
 */
@Serializable
data class HealthAuthDto(
    val status: String? = null,
    val user_id: String,
    val username: String? = null,
    val roles: List<String> = emptyList(),
    val enforcing: Boolean = false,
    val anonymous_allowed: Boolean = false,
)

// ------------------------------------------------------------------- users ---

@Serializable
data class SyncUserRequest(
    val display_name: String,
    val avatar_url: String? = null,
    val push_token: String? = null,
    val timezone: String? = null,
)

@Serializable
data class UserDto(
    val id: String,
    val display_name: String,
    val avatar_url: String? = null,
    val push_token: String? = null,
    val created_at: Instant,
    val updated_at: Instant,
)

// ----------------------------------------------------------------- couples ---

@Serializable
data class CreateCoupleRequest(
    val name: String,
    val timezone: String? = null,
)

@Serializable
data class JoinCoupleRequest(
    val invite_code: String,
)

@Serializable
data class UpdateCoupleRequest(
    val name: String? = null,
    val timezone: String? = null,
)

@Serializable
data class MemberDto(
    val user_id: String,
    val role: MemberRole,
    val display_name: String,
    val avatar_url: String? = null,
    val points_balance: Int,
    val joined_at: Instant,
)

@Serializable
data class CoupleDto(
    val id: String,
    val name: String,
    val timezone: String,
    val couple_xp: Int,
    val current_streak: Int,
    val longest_streak: Int,
    val streak_freezes_available: Int,
    val status: CoupleStatus,
    val members: List<MemberDto> = emptyList(),
    val invite_code: String? = null,
    val invite_expires_at: Instant? = null,
    val created_at: Instant,
)

@Serializable
data class StreakFreezeDto(
    val points_balance: Int,
    val freeze_cost: Int,
    val streak_freezes_available: Int,
    val current_streak: Int,
    val longest_streak: Int,
)

// ------------------------------------------------------------------- tasks ---

@Serializable
data class CreateTemplateRequest(
    val title: String,
    val description: String? = null,
    val task_type: TaskType = TaskType.SOLO,
    val assignee_mode: AssigneeMode? = null,
    val assigned_user_id: String? = null,
    val recurrence_type: RecurrenceType = RecurrenceType.DAILY,
    val recurrence_days: List<Int>? = null,
    val base_points: Int = 10,
)

@Serializable
data class UpdateTemplateRequest(
    val title: String? = null,
    val description: String? = null,
    val task_type: TaskType? = null,
    val assignee_mode: AssigneeMode? = null,
    val assigned_user_id: String? = null,
    val recurrence_type: RecurrenceType? = null,
    val recurrence_days: List<Int>? = null,
    val base_points: Int? = null,
    val is_active: Boolean? = null,
)

@Serializable
data class TemplateDto(
    val id: String,
    val couple_id: String,
    val created_by: String,
    val title: String,
    val description: String? = null,
    val task_type: TaskType,
    val assignee_mode: AssigneeMode,
    val assigned_user_id: String? = null,
    val recurrence_type: RecurrenceType,
    val recurrence_days: List<Int>? = null,
    val base_points: Int,
    val is_active: Boolean,
    val created_at: Instant,
)

@Serializable
data class CheckInstanceRequest(
    val proof_note: String? = null,
    val proof_image_url: String? = null,
    val idempotency_key: String? = null,
)

@Serializable
data class NudgeRequest(
    val message: String? = null,
)

@Serializable
data class CompletionDto(
    val user_id: String,
    val proof_note: String? = null,
    val proof_image_url: String? = null,
    val completed_at: Instant,
)

@Serializable
data class DailyTaskDto(
    val instance_id: String,
    val template_id: String,
    val title: String,
    val description: String? = null,
    val task_type: TaskType,
    val assignee_mode: AssigneeMode,
    val assigned_user_id: String? = null,
    val recurrence_type: RecurrenceType,
    val base_points: Int,
    val status: InstanceStatus,
    val points_awarded: Int,
    val completed_at: Instant? = null,
    val completions: List<CompletionDto> = emptyList(),
    val completed_count: Int,
    val points_to_award: Int,
    val actionable_by_me: Boolean,
)

@Serializable
data class DailyViewDto(
    val date: String,
    val tasks: List<DailyTaskDto> = emptyList(),
)

/**
 * The check-off response, which is three shapes in one JSON object.
 *
 * Decoded by [CheckResultParser] rather than as a polymorphic type, because the
 * backend does not tag it: `status` is COMPLETED or PARTIAL, `completed_count` is
 * present on one and absent on the other, and `noop` is only on the third.
 * `points_awarded` defaults to 0 because the PARTIAL and noop branches both send it
 * as 0 or omit it.
 */
@Serializable
data class CheckResponseDto(
    val instance_id: String,
    val status: String,
    val points_awarded: Int = 0,
    val completed_count: Int? = null,
    val noop: Boolean? = null,
    val current_streak: Int? = null,
    val longest_streak: Int? = null,
)

@Serializable
data class UncheckResponseDto(
    val instance_id: String,
    val status: String,
    val current_streak: Int? = null,
    val longest_streak: Int? = null,
)

// ---------------------------------------------------------------- calendar ---

@Serializable
data class CalendarDayDto(
    val date: String,
    val total_tasks: Int,
    val completed_tasks: Int,
    val duo_completed: Int,
    val completion_ratio: Double,
    val status: String,
    val points_earned: Int,
)

@Serializable
data class CalendarSummaryDto(
    val month: String,
    val days: List<CalendarDayDto> = emptyList(),
)

// ----------------------------------------------------------------- rewards ---

@Serializable
data class CreateRewardRequest(
    val title: String,
    val cost_points: Int,
)

@Serializable
data class RewardDto(
    val id: String,
    val couple_id: String,
    val created_by: String,
    val title: String,
    val cost_points: Int,
    val is_active: Boolean,
    val created_at: Instant,
)

@Serializable
data class RedeemRewardRequest(
    val idempotency_key: String? = null,
)

@Serializable
data class RedemptionDto(
    val id: String,
    val reward_id: String,
    val reward_title: String,
    val reward_cost_points: Int,
    val redeemed_by: String,
    val status: RedemptionStatus,
    val redeemed_at: Instant,
    val fulfilled_at: Instant? = null,
)

@Serializable
data class PointTransactionDto(
    val id: String,
    val user_id: String,
    val delta: Int,
    val reason: PointReason,
    val reference_id: String? = null,
    val created_at: Instant,
)

// ------------------------------------------------------------ check parsing ---

/**
 * [CheckResponseDto] → [CheckResult].
 *
 * `noop` is tested before `status`: a duplicate check reports COMPLETED with 0
 * points, and a UI that read that as a fresh completion would fire the animation
 * and the points toast for a check that had already happened.
 */
object CheckResultParser {
    fun parse(dto: CheckResponseDto): CheckResult = when {
        dto.noop == true -> CheckResult.AlreadyComplete(
            instanceId = dto.instance_id,
            currentStreak = dto.current_streak,
            longestStreak = dto.longest_streak,
        )

        dto.status == "PARTIAL" -> CheckResult.Partial(
            instanceId = dto.instance_id,
            completedCount = dto.completed_count ?: 1,
            currentStreak = dto.current_streak,
            longestStreak = dto.longest_streak,
        )

        else -> CheckResult.Completed(
            instanceId = dto.instance_id,
            pointsAwarded = dto.points_awarded,
            currentStreak = dto.current_streak,
            longestStreak = dto.longest_streak,
        )
    }
}
