package com.splitgoal.shared.domain

import kotlinx.datetime.LocalDate
import kotlin.time.Instant

data class User(
    val id: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val pushToken: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class Member(
    val userId: String,
    val role: MemberRole,
    val displayName: String,
    val avatarUrl: String? = null,
    val pointsBalance: Int,
    val joinedAt: Instant,
)

data class Couple(
    val id: String,
    val name: String,
    val timezone: String,
    val coupleXp: Int,
    val currentStreak: Int,
    val longestStreak: Int,
    val streakFreezesAvailable: Int,
    val status: CoupleStatus,
    val members: List<Member>,
    val inviteCode: String? = null,
    val inviteExpiresAt: Instant? = null,
    val createdAt: Instant,
) {
    /** True once both partners have joined and the couple is active (REQ-001). */
    fun isPaired(): Boolean = status == CoupleStatus.ACTIVE

    /** The other member of the couple relative to [meId], or null while pending. */
    fun partner(meId: String): Member? = members.firstOrNull { it.userId != meId }
}

data class StreakFreezePurchase(
    val pointsBalance: Int,
    val freezeCost: Int,
    val streakFreezesAvailable: Int,
    val currentStreak: Int,
    val longestStreak: Int,
)

data class TaskTemplate(
    val id: String,
    val coupleId: String,
    val createdBy: String,
    val title: String,
    val description: String? = null,
    val taskType: TaskType,
    val assigneeMode: AssigneeMode,
    val assignedUserId: String? = null,
    val recurrenceType: RecurrenceType,
    val recurrenceDays: List<Int>? = null,
    val basePoints: Int,
    val isActive: Boolean,
    val createdAt: Instant,
)

data class Completion(
    val userId: String,
    val proofNote: String? = null,
    val proofImageUrl: String? = null,
    val completedAt: Instant,
)

data class DailyTask(
    val instanceId: String,
    val templateId: String,
    val title: String,
    val description: String? = null,
    val taskType: TaskType,
    val assigneeMode: AssigneeMode,
    val assignedUserId: String? = null,
    val recurrenceType: RecurrenceType,
    val basePoints: Int,
    val status: InstanceStatus,
    val pointsAwarded: Int,
    val completedAt: Instant? = null,
    val completions: List<Completion> = emptyList(),
    val completedCount: Int = 0,
    val pointsToAward: Int = basePoints,
    val actionableByMe: Boolean = true,
)

data class DailyView(
    val date: LocalDate,
    val tasks: List<DailyTask>,
)

data class CalendarDay(
    val date: LocalDate,
    val totalTasks: Int,
    val completedTasks: Int,
    val duoCompleted: Int,
    val completionRatio: Double,
    val status: DayStatus,
    val pointsEarned: Int,
)

data class CalendarSummary(
    val month: String,
    val days: List<CalendarDay>,
) {
    /** Look up a single day's summary, or null when nothing is recorded for [date]. */
    fun dayFor(date: LocalDate): CalendarDay? = days.firstOrNull { it.date == date }
}

data class Reward(
    val id: String,
    val coupleId: String,
    val createdBy: String,
    val title: String,
    val costPoints: Int,
    val isActive: Boolean,
    val createdAt: Instant,
)

data class Redemption(
    val id: String,
    val rewardId: String,
    val rewardTitle: String,
    val rewardCostPoints: Int,
    val redeemedBy: String,
    val status: RedemptionStatus,
    val redeemedAt: Instant,
    val fulfilledAt: Instant? = null,
)

/** The ledger. Append-only (CON-002); `delta` is signed. */
data class PointTransaction(
    val id: String,
    val userId: String,
    val delta: Int,
    val reason: PointReason,
    val referenceId: String? = null,
    val createdAt: Instant,
)

/** Result of checking off a task instance (REQ-002 / REQ-003). */
sealed interface CheckResult {
    val instanceId: String
    val currentStreak: Int?
    val longestStreak: Int?

    data class Completed(
        override val instanceId: String,
        val pointsAwarded: Int,
        override val currentStreak: Int? = null,
        override val longestStreak: Int? = null,
    ) : CheckResult

    data class Partial(
        override val instanceId: String,
        val completedCount: Int,
        override val currentStreak: Int? = null,
        override val longestStreak: Int? = null,
    ) : CheckResult

    data class AlreadyComplete(
        override val instanceId: String,
        override val currentStreak: Int? = null,
        override val longestStreak: Int? = null,
    ) : CheckResult
}
