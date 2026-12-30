package com.splitgoal.shared.domain

/**
 * The domain enums, spelled exactly as the backend spells them on the wire.
 *
 * The Rust side renames every one of these with `#[serde(rename_all = "SCREAMING_SNAKE_CASE")]`,
 * so `SPECIFIC_USER` on the wire is `AssigneeMode::SpecificUser` in Rust and
 * `AssigneeMode.SPECIFIC_USER` here. Spelling the Kotlin constants the same as the
 * wire rather than idiomatically CamelCase is what lets [com.splitgoal.shared.data.Dtos]
 * and this file share a single set of constants instead of two that a mapper has to
 * keep in step. The trade is un-idiomatic naming for a mapping table that cannot
 * drift.
 */

/** PENDING until both partners have accepted, then ACTIVE (REQ-001). */
enum class CoupleStatus { PENDING, ACTIVE, ARCHIVED }

enum class MemberRole { CREATOR, PARTNER }

/** REQ-002 solo, REQ-003 duo. */
enum class TaskType { SOLO, DUO }

/**
 * REQ-002/003. `BOTH` is only legal on a DUO template; the backend rejects the
 * combination with a 422 rather than quietly reading it as EITHER.
 */
enum class AssigneeMode { SPECIFIC_USER, EITHER, BOTH }

enum class RecurrenceType { DAILY, WEEKLY, ONE_OFF }

/**
 * A task *instance*'s state. REQ-003's ladder is PENDING → PARTIAL (1 of 2) →
 * COMPLETED (2 of 2); PARTIAL therefore only ever appears on a duo.
 */
enum class InstanceStatus { PENDING, PARTIAL, COMPLETED, SKIPPED }

/** Why a [PointTransaction] moved. Append-only; never rewritten (CON-002). */
enum class PointReason { SOLO_TASK, DUO_TASK, STREAK_BONUS, REWARD_REDEEM, STREAK_FREEZE }

enum class RedemptionStatus { PENDING, FULFILLED }

/**
 * REQ-005. `NONE` is "no tasks were scheduled", which is not the same as `MISSED`
 * — a day with nothing on it is not a failure, and the calendar must not paint it
 * red. The backend also never returns MISSED for a day that has not happened yet.
 */
enum class DayStatus { PERFECT, PARTIAL, MISSED, NONE }