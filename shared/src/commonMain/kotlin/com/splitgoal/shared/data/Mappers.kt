package com.splitgoal.shared.data

import com.splitgoal.shared.domain.CalendarDay
import com.splitgoal.shared.domain.CalendarSummary
import com.splitgoal.shared.domain.Completion
import com.splitgoal.shared.domain.Couple
import com.splitgoal.shared.domain.DailyTask
import com.splitgoal.shared.domain.DailyView
import com.splitgoal.shared.domain.DayStatus
import com.splitgoal.shared.domain.Member
import com.splitgoal.shared.domain.PointTransaction
import com.splitgoal.shared.domain.Reward
import com.splitgoal.shared.domain.Redemption
import com.splitgoal.shared.domain.StreakFreezePurchase
import com.splitgoal.shared.domain.TaskTemplate
import com.splitgoal.shared.domain.User
import kotlinx.datetime.LocalDate

/**
 * The only place a wire type becomes a domain type.
 *
 * Every function here is total: no `as` casts, no `require`, nothing that throws on
 * a shape the server is allowed to send. The two places that could break are the
 * date strings and [DayStatus], and both are handled at the bottom of the file.
 */

fun UserDto.map(): User = User(
    id = id,
    displayName = display_name,
    avatarUrl = avatar_url,
    pushToken = push_token,
    createdAt = created_at,
    updatedAt = updated_at,
)

fun MemberDto.map(): Member = Member(
    userId = user_id,
    role = role,
    displayName = display_name,
    avatarUrl = avatar_url,
    pointsBalance = points_balance,
    joinedAt = joined_at,
)

fun CoupleDto.map(): Couple = Couple(
    id = id,
    name = name,
    timezone = timezone,
    coupleXp = couple_xp,
    currentStreak = current_streak,
    longestStreak = longest_streak,
    streakFreezesAvailable = streak_freezes_available,
    status = status,
    members = members.map(MemberDto::map),
    inviteCode = invite_code,
    inviteExpiresAt = invite_expires_at,
    createdAt = created_at,
)

fun TemplateDto.map(): TaskTemplate = TaskTemplate(
    id = id,
    coupleId = couple_id,
    createdBy = created_by,
    title = title,
    description = description,
    taskType = task_type,
    assigneeMode = assignee_mode,
    assignedUserId = assigned_user_id,
    recurrenceType = recurrence_type,
    recurrenceDays = recurrence_days,
    basePoints = base_points,
    isActive = is_active,
    createdAt = created_at,
)

fun CompletionDto.map(): Completion = Completion(
    userId = user_id,
    proofNote = proof_note,
    proofImageUrl = proof_image_url,
    completedAt = completed_at,
)

fun DailyTaskDto.map(): DailyTask = DailyTask(
    instanceId = instance_id,
    templateId = template_id,
    title = title,
    description = description,
    taskType = task_type,
    assigneeMode = assignee_mode,
    assignedUserId = assigned_user_id,
    recurrenceType = recurrence_type,
    basePoints = base_points,
    status = status,
    pointsAwarded = points_awarded,
    completedAt = completed_at,
    completions = completions.map(CompletionDto::map),
    completedCount = completed_count,
    pointsToAward = points_to_award,
    actionableByMe = actionable_by_me,
)

fun DailyViewDto.map(): DailyView = DailyView(
    date = parseDate(date),
    tasks = tasks.map(DailyTaskDto::map),
)

fun CalendarDayDto.map(): CalendarDay = CalendarDay(
    date = parseDate(date),
    totalTasks = total_tasks,
    completedTasks = completed_tasks,
    duoCompleted = duo_completed,
    completionRatio = completion_ratio,
    status = status.toDayStatus(),
    pointsEarned = points_earned,
)

fun CalendarSummaryDto.map(): CalendarSummary = CalendarSummary(
    month = month,
    days = days.map(CalendarDayDto::map),
)

fun RewardDto.map(): Reward = Reward(
    id = id,
    coupleId = couple_id,
    createdBy = created_by,
    title = title,
    costPoints = cost_points,
    isActive = is_active,
    createdAt = created_at,
)

fun RedemptionDto.map(): Redemption = Redemption(
    id = id,
    rewardId = reward_id,
    rewardTitle = reward_title,
    rewardCostPoints = reward_cost_points,
    redeemedBy = redeemed_by,
    status = status,
    redeemedAt = redeemed_at,
    fulfilledAt = fulfilled_at,
)

fun PointTransactionDto.map(): PointTransaction = PointTransaction(
    id = id,
    userId = user_id,
    delta = delta,
    reason = reason,
    referenceId = reference_id,
    createdAt = created_at,
)

fun StreakFreezeDto.map(): StreakFreezePurchase = StreakFreezePurchase(
    pointsBalance = points_balance,
    freezeCost = freeze_cost,
    streakFreezesAvailable = streak_freezes_available,
    currentStreak = current_streak,
    longestStreak = longest_streak,
)

// ----------------------------------------------------------------- tolerances -

/**
 * `YYYY-MM-DD` → [LocalDate], and a parse failure degrades to the 1st of the
 * month rather than throwing.
 *
 * Years outside `1970..9999` (matching the backend's calendar validation) or
 * non-four-digit year segments fall back to `1970` so malformed input cannot throw
 * or fabricate extreme dates.
 *
 * Public for the same reason as [toDayStatus] below.
 */
fun parseDate(value: String): LocalDate {
    val trimmed = value.trim()
    runCatching { LocalDate.parse(trimmed) }.getOrNull()
        ?.takeIf { it.year in 1970..9999 }
        ?.let { return it }

    val parts = trimmed.split('-')
    val year = parts.getOrNull(0)
        ?.takeIf { it.length == 4 }
        ?.toIntOrNull()
        ?.takeIf { it in 1970..9999 }
        ?: 1970
    val month = parts.getOrNull(1)
        ?.take(2)
        ?.toIntOrNull()
        ?.coerceIn(1, 12)
        ?: 1
    return runCatching { LocalDate(year, month, 1) }.getOrElse { LocalDate(1970, 1, 1) }
}

/**
 * The backend's day status → [DayStatus].
 *
 * `CalendarDayDto.status` is a bare Rust `String`, not an enum, so an unknown value
 * is a live possibility — a newer backend than the shipped client, say. It maps to
 * [DayStatus.NONE], which the grid draws as an empty cell: the least alarming thing
 * to show when the client does not know what the day was.
 *
 * Public rather than `internal` only because [DtosContractTest] asserts the fallback
 * directly; nothing outside this package should need it.
 */
fun String.toDayStatus(): DayStatus = when (this) {
    "PERFECT" -> DayStatus.PERFECT
    "PARTIAL" -> DayStatus.PARTIAL
    "MISSED" -> DayStatus.MISSED
    else -> DayStatus.NONE
}