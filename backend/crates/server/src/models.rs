//! SQLx row/DTO types.
//!
//! Row types are private-ish: they carry the exact column set a query selects and
//! are never serialized directly. DTO types carry `#[serde(rename_all)]` and are
//! what the wire carries. Keeping them separate is what stops a new column from
//! leaking into a response by accident.

use chrono::{DateTime, NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

// ---------------------------------------------------------------- enums ------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CoupleStatus {
    Pending,
    Active,
    Archived,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MemberRole {
    Creator,
    Partner,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TaskType {
    Solo,
    Duo,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum AssigneeMode {
    SpecificUser,
    Either,
    Both,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RecurrenceType {
    Daily,
    Weekly,
    OneOff,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum InstanceStatus {
    Pending,
    Partial,
    Completed,
    Skipped,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum PointReason {
    SoloTask,
    DuoTask,
    StreakBonus,
    RewardRedeem,
    StreakFreeze,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, sqlx::Type)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
#[sqlx(type_name = "TEXT", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RedemptionStatus {
    Pending,
    Fulfilled,
}

impl InstanceStatus {
    /// The wire label, for error messages that name a status.
    pub fn label(&self) -> &'static str {
        match self {
            InstanceStatus::Pending => "PENDING",
            InstanceStatus::Partial => "PARTIAL",
            InstanceStatus::Completed => "COMPLETED",
            InstanceStatus::Skipped => "SKIPPED",
        }
    }
}

// ----------------------------------------------------------------- rows ------

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct UserRow {
    pub id: Uuid,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub push_token: Option<String>,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct CoupleRow {
    pub id: Uuid,
    pub name: String,
    pub invite_code: Option<String>,
    pub invite_expires_at: Option<DateTime<Utc>>,
    pub timezone: String,
    pub couple_xp: i32,
    pub current_streak: i32,
    pub longest_streak: i32,
    pub streak_freezes_available: i32,
    /// Freezes already charged against a gap day. Not user-facing: it exists so a
    /// recalculation can charge only the difference. See V13.
    pub streak_freezes_spent: i32,
    pub status: CoupleStatus,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct CoupleMemberRow {
    pub couple_id: Uuid,
    pub user_id: Uuid,
    pub role: MemberRole,
    pub points_balance: i32,
    pub joined_at: DateTime<Utc>,
    pub display_name: Option<String>,
    pub avatar_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct TaskTemplateRow {
    pub id: Uuid,
    pub couple_id: Uuid,
    pub created_by: Uuid,
    pub title: String,
    pub description: Option<String>,
    pub task_type: TaskType,
    pub assignee_mode: AssigneeMode,
    pub assigned_user_id: Option<Uuid>,
    pub recurrence_type: RecurrenceType,
    pub recurrence_days: Option<Vec<i16>>,
    pub base_points: i32,
    pub is_active: bool,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct TaskInstanceRow {
    pub id: Uuid,
    pub template_id: Uuid,
    pub couple_id: Uuid,
    pub scheduled_date: NaiveDate,
    pub task_type: TaskType,
    pub status: InstanceStatus,
    pub points_awarded: i32,
    pub completed_at: Option<DateTime<Utc>>,
    // Joined from the template, for the daily view.
    pub title: Option<String>,
    pub description: Option<String>,
    pub assignee_mode: Option<AssigneeMode>,
    pub assigned_user_id: Option<Uuid>,
    pub recurrence_type: Option<RecurrenceType>,
    pub base_points: Option<i32>,
    // Completions on this instance, joined.
    pub completions: Option<serde_json::Value>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct CompletionRow {
    pub instance_id: Uuid,
    pub user_id: Uuid,
    pub completed_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct PointTransactionRow {
    pub id: Uuid,
    pub couple_id: Uuid,
    pub user_id: Uuid,
    pub delta: i32,
    pub reason: PointReason,
    pub reference_id: Option<Uuid>,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct RewardRow {
    pub id: Uuid,
    pub couple_id: Uuid,
    pub created_by: Uuid,
    pub title: String,
    pub cost_points: i32,
    pub is_active: bool,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct RewardRedemptionRow {
    pub id: Uuid,
    pub reward_id: Uuid,
    pub couple_id: Uuid,
    pub redeemed_by: Uuid,
    pub status: RedemptionStatus,
    pub redeemed_at: DateTime<Utc>,
    pub fulfilled_at: Option<DateTime<Utc>>,
    // Joined, for the list response.
    pub reward_title: Option<String>,
    pub reward_cost_points: Option<i32>,
}

#[derive(Debug, Clone, Serialize, sqlx::FromRow)]
pub struct NudgeRow {
    pub instance_id: Uuid,
    pub nudged_by: Uuid,
    pub nudged_at: DateTime<Utc>,
}

// ----------------------------------------------------------------- dtos ------

fn deserialize_double_option<'de, T, D>(deserializer: D) -> Result<Option<Option<T>>, D::Error>
where
    T: Deserialize<'de>,
    D: serde::Deserializer<'de>,
{
    Option::<T>::deserialize(deserializer).map(Some)
}

/// `POST /v1/users/sync` — idempotent upsert of the caller's own profile. The id
/// comes from the token's `sub`, never from the body (CON-001).
#[derive(Debug, Clone, Deserialize)]
pub struct SyncUserRequest {
    pub display_name: String,
    /// `None` = omitted (preserve existing); `Some(None)` = explicit `null` (clear).
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub avatar_url: Option<Option<String>>,
    /// FCM or APNs device token; explicit `null` clears it, omitted preserves it.
    #[serde(default, deserialize_with = "deserialize_double_option")]
    pub push_token: Option<Option<String>>,
    /// IANA zone, adopted as the couple's default on first pairing.
    #[serde(default)]
    pub timezone: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct UserDto {
    pub id: Uuid,
    pub display_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub avatar_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub push_token: Option<String>,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

impl UserDto {
    pub fn from_row(r: &UserRow) -> Self {
        Self {
            id: r.id,
            display_name: r.display_name.clone(),
            avatar_url: r.avatar_url.clone(),
            push_token: r.push_token.clone(),
            created_at: r.created_at,
            updated_at: r.updated_at,
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct CreateCoupleRequest {
    pub name: String,
    #[serde(default)]
    pub timezone: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct JoinCoupleRequest {
    pub invite_code: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct UpdateCoupleRequest {
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub timezone: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct MemberDto {
    pub user_id: Uuid,
    pub role: MemberRole,
    pub display_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub avatar_url: Option<String>,
    pub points_balance: i32,
    pub joined_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize)]
pub struct CoupleDto {
    pub id: Uuid,
    pub name: String,
    pub timezone: String,
    pub couple_xp: i32,
    pub current_streak: i32,
    pub longest_streak: i32,
    pub streak_freezes_available: i32,
    pub status: CoupleStatus,
    pub members: Vec<MemberDto>,
    /// Only while PENDING and unexpired.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub invite_code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub invite_expires_at: Option<DateTime<Utc>>,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize)]
pub struct StreakFreezeDto {
    /// The buyer's balance after the purchase.
    pub points_balance: i32,
    pub freeze_cost: i32,
    /// Freezes the couple can still spend.
    pub streak_freezes_available: i32,
    /// The streak the re-derivation produced. A couple that had just had one broken
    /// by a gap it could not bridge reads its streak restored here, which is the
    /// whole point of buying one.
    pub current_streak: i32,
    pub longest_streak: i32,
}

#[derive(Debug, Clone, Deserialize)]
pub struct CreateTemplateRequest {
    pub title: String,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default = "default_task_type")]
    pub task_type: TaskType,
    #[serde(default)]
    pub assignee_mode: Option<AssigneeMode>,
    #[serde(default)]
    pub assigned_user_id: Option<Uuid>,
    #[serde(default = "default_recurrence")]
    pub recurrence_type: RecurrenceType,
    #[serde(default)]
    pub recurrence_days: Option<Vec<i16>>,
    #[serde(default = "default_points")]
    pub base_points: i32,
}

fn default_task_type() -> TaskType {
    TaskType::Solo
}
fn default_recurrence() -> RecurrenceType {
    RecurrenceType::Daily
}
fn default_points() -> i32 {
    10
}

#[derive(Debug, Clone, Deserialize)]
pub struct UpdateTemplateRequest {
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub task_type: Option<TaskType>,
    #[serde(default)]
    pub assignee_mode: Option<AssigneeMode>,
    #[serde(default)]
    pub assigned_user_id: Option<Uuid>,
    #[serde(default)]
    pub recurrence_type: Option<RecurrenceType>,
    #[serde(default)]
    pub recurrence_days: Option<Vec<i16>>,
    #[serde(default)]
    pub base_points: Option<i32>,
    #[serde(default)]
    pub is_active: Option<bool>,
}

#[derive(Debug, Clone, Serialize)]
pub struct TemplateDto {
    pub id: Uuid,
    pub couple_id: Uuid,
    pub created_by: Uuid,
    pub title: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    pub task_type: TaskType,
    pub assignee_mode: AssigneeMode,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub assigned_user_id: Option<Uuid>,
    pub recurrence_type: RecurrenceType,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub recurrence_days: Option<Vec<i16>>,
    pub base_points: i32,
    pub is_active: bool,
    pub created_at: DateTime<Utc>,
}

impl TemplateDto {
    pub fn from_row(r: &TaskTemplateRow) -> Self {
        Self {
            id: r.id,
            couple_id: r.couple_id,
            created_by: r.created_by,
            title: r.title.clone(),
            description: r.description.clone(),
            task_type: r.task_type,
            assignee_mode: r.assignee_mode,
            assigned_user_id: r.assigned_user_id,
            recurrence_type: r.recurrence_type,
            recurrence_days: r.recurrence_days.clone(),
            base_points: r.base_points,
            is_active: r.is_active,
            created_at: r.created_at,
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct CheckInstanceRequest {
    #[serde(default)]
    pub proof_note: Option<String>,
    #[serde(default)]
    pub proof_image_url: Option<String>,
    /// CON-004: a retry after a dropped response reuses the key. Optional for
    /// check-off, which is already idempotent via `UNIQUE(instance_id, user_id)`.
    #[serde(default)]
    pub idempotency_key: Option<Uuid>,
}

#[derive(Debug, Clone, Serialize)]
pub struct CompletionDto {
    pub user_id: Uuid,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub proof_note: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub proof_image_url: Option<String>,
    pub completed_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Serialize)]
pub struct DailyTaskDto {
    pub instance_id: Uuid,
    pub template_id: Uuid,
    pub title: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub description: Option<String>,
    pub task_type: TaskType,
    pub assignee_mode: AssigneeMode,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub assigned_user_id: Option<Uuid>,
    pub recurrence_type: RecurrenceType,
    pub base_points: i32,
    pub status: InstanceStatus,
    pub points_awarded: i32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub completed_at: Option<DateTime<Utc>>,
    pub completions: Vec<CompletionDto>,
    /// REQ-003: how many of the two partners have checked in.
    pub completed_count: usize,
    /// REQ-003: points the completion is worth.
    pub points_to_award: i32,
    /// Is this mine to check off (REQ-002 / REQ-003)?
    pub actionable_by_me: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct DailyViewDto {
    pub date: String,
    pub tasks: Vec<DailyTaskDto>,
}

#[derive(Debug, Clone, Serialize)]
pub struct CalendarDayDto {
    pub date: String,
    pub total_tasks: i32,
    pub completed_tasks: i32,
    pub duo_completed: i32,
    /// `completed_tasks / total_tasks`, rounded to four places, or 0.0 when the day
    /// has no tasks. The status is this number thresholded, and the client draws the
    /// ring from it, so it is returned rather than left for the client to divide by a
    /// zero it has to guard.
    pub completion_ratio: f64,
    /// PERFECT | PARTIAL | MISSED | NONE (REQ-005).
    pub status: String,
    pub points_earned: i32,
}

#[derive(Debug, Clone, Serialize)]
pub struct CalendarSummaryDto {
    pub month: String,
    pub days: Vec<CalendarDayDto>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct CreateRewardRequest {
    pub title: String,
    pub cost_points: i32,
}

#[derive(Debug, Clone, Serialize)]
pub struct RewardDto {
    pub id: Uuid,
    pub couple_id: Uuid,
    pub created_by: Uuid,
    pub title: String,
    pub cost_points: i32,
    pub is_active: bool,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RedeemRewardRequest {
    /// CON-004. A retry of a dropped request reuses the key.
    #[serde(default)]
    pub idempotency_key: Option<Uuid>,
}

#[derive(Debug, Clone, Serialize)]
pub struct RedemptionDto {
    pub id: Uuid,
    pub reward_id: Uuid,
    pub reward_title: String,
    pub reward_cost_points: i32,
    pub redeemed_by: Uuid,
    pub status: RedemptionStatus,
    pub redeemed_at: DateTime<Utc>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fulfilled_at: Option<DateTime<Utc>>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct NudgeRequest {
    #[serde(default)]
    pub message: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct PointTransactionDto {
    pub id: Uuid,
    pub user_id: Uuid,
    pub delta: i32,
    pub reason: PointReason,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reference_id: Option<Uuid>,
    pub created_at: DateTime<Utc>,
}

impl TaskInstanceRow {
    pub fn status_label(&self) -> &'static str {
        self.status.label()
    }
}
