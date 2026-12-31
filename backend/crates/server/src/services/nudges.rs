//! REQ-008: partner nudges, rate-limited to 1 per 4 hours per task.
//!
//! The rate limit is a `task_nudges` row count inside the same transaction as the
//! insert, which is why the common crate carries no Redis rate limiter.

use crate::error::ApiError;
use crate::models::*;
use sqlx::Connection;
use sqlx::PgConnection;
use uuid::Uuid;

pub async fn nudge(
    conn: &mut PgConnection,
    instance_id: Uuid,
    nudged_by: Uuid,
    message: Option<&str>,
    cooldown_hours: i64,
) -> Result<(), ApiError> {
    let mut tx = conn.begin().await?;

    let instance = sqlx::query_as::<_, TaskInstanceRow>(
        r#"
        SELECT i.id, i.template_id, i.couple_id, i.scheduled_date, i.task_type, i.status,
               i.points_awarded, i.completed_at,
               t.title, t.description, t.assignee_mode, t.assigned_user_id,
               t.recurrence_type, t.base_points, NULL AS completions
          FROM task_instances i
          JOIN task_templates t ON t.id = i.template_id
         WHERE i.id = $1
           FOR UPDATE OF i
        "#,
    )
    .bind(instance_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(|| ApiError::not_found("INSTANCE_NOT_FOUND", "Task instance not found"))?;

    // Verify caller belongs to this instance's couple before revealing status.
    let is_member = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS (SELECT 1 FROM couple_members WHERE couple_id = $1 AND user_id = $2)",
    )
    .bind(instance.couple_id)
    .bind(nudged_by)
    .fetch_one(&mut *tx)
    .await?;

    if !is_member {
        return Err(ApiError::forbidden(
            "NOT_A_MEMBER",
            "You are not a member of this task's couple",
        ));
    }

    // REQ-008: only a PARTIAL duo task can be nudged.
    if instance.status != InstanceStatus::Partial {
        return Err(ApiError::unprocessable(
            "NOT_PARTIAL",
            format!("Only a PARTIAL duo task can be nudged (status is {})", instance.status_label()),
        ));
    }

    let recent = sqlx::query_scalar::<_, i64>(
        r#"
        SELECT COUNT(*) FROM task_nudges
         WHERE instance_id = $1
           AND nudged_at > now() - ($2 || ' hours')::INTERVAL
        "#,
    )
    .bind(instance_id)
    .bind(cooldown_hours)
    .fetch_one(&mut *tx)
    .await?;

    if recent > 0 {
        return Err(ApiError::conflict(
            "NUDGE_TOO_SOON",
            format!("This task was nudged within the last {cooldown_hours} hours"),
        ));
    }

    sqlx::query(
        "INSERT INTO task_nudges (instance_id, couple_id, nudged_by) VALUES ($1, $2, $3)",
    )
    .bind(instance_id)
    .bind(instance.couple_id)
    .bind(nudged_by)
    .execute(&mut *tx)
    .await?;

    tx.commit().await?;

    let _ = message; // carried on the SSE event, not persisted.
    Ok(())
}
