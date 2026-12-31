//! Task domain: lazy materialization, check-off, uncheck, nudge.
//!
//! This is the heart of the plan and the only place the two invariants that are
//! easy to get subtly wrong live:
//!
//! **CON-002 (immutable ledger).** A points move is `INSERT point_transactions`
//! plus `UPDATE couple_members.points_balance` in the *same* transaction. Both
//! are wrapped in [`Tx`], so a caller cannot half-apply one.
//!
//! **CON-003 (timezone-safe daily boundaries).** A "day" is a date in the
//! couple's IANA zone, not a UTC date. `today_in` converts, and the materializer
//! keys on the resulting `NaiveDate`.
//!
//! **CON-004 (idempotency).** Check-off is idempotent through
//! `UNIQUE(instance_id, user_id)`: a second check is a no-op, not a double payout.

use crate::error::ApiError;
use crate::models::*;
use crate::state::AppState;
use chrono::{DateTime, Datelike, NaiveDate, Utc};
use sqlx::Connection;
use sqlx::Row;
use sqlx::PgConnection;
use uuid::Uuid;

/// Every helper in this module takes `&mut PgConnection` and is called from
/// inside a transaction the *caller* opened. `Transaction` derefs to the
/// connection, so a helper receives `&mut *tx` and the transaction stays the
/// caller's to commit or roll back.
///
/// This is why the check-off path can append a ledger row and move the balance in
/// one transaction without a `Tx`-shim or an `unsafe` re-acquire: the helpers
/// never own a transaction, they only borrow a connection that happens to be one.

// ------------------------------------------------------------- timezone ------

/// CON-003: "today" in the couple's zone. A couple in `Pacific/Auckland` at
/// 2026-12-30T23:00Z is already on 2026-12-31.
pub async fn today_in_conn(conn: &mut PgConnection, couple_id: Uuid) -> Result<NaiveDate, ApiError> {
    let now: DateTime<Utc> = Utc::now();
    Ok(now.with_timezone(&today_in_tz(conn, couple_id).await?).date_naive())
}

/// CON-003: the couple's zone, read from the row rather than derived.
///
/// Split out from [`today_in_conn`] so a caller that needs a *range* of days
/// rather than one day — the streak walk, the calendar — can anchor every day on
/// the same instant. Converting once and subtracting is what keeps a window from
/// straddling a DST boundary twice.
pub async fn today_in_tz(conn: &mut PgConnection, couple_id: Uuid) -> Result<chrono_tz::Tz, ApiError> {
    let timezone: String = sqlx::query_scalar("SELECT timezone FROM couples WHERE id = $1")
        .bind(couple_id)
        .fetch_optional(conn)
        .await?
        .ok_or_else(|| ApiError::not_found("COUPLE_NOT_FOUND", "Couple not found"))?;
    timezone
        .parse()
        .map_err(|_| ApiError::bad_request("INVALID_TIMEZONE", format!("`{timezone}` is not a valid IANA timezone")))
}

pub fn today_in(timezone: &str) -> Result<NaiveDate, ApiError> {
    let tz: chrono_tz::Tz = timezone
        .parse()
        .map_err(|_| ApiError::bad_request("INVALID_TIMEZONE", format!("`{timezone}` is not a valid IANA timezone")))?;
    let now: DateTime<Utc> = Utc::now();
    Ok(now.with_timezone(&tz).date_naive())
}

/// The `scheduled_date` a template's next instance falls on.
///
/// * `ONE_OFF` — the template's own creation date, so a one-off task is always
///   checkable on the day it was created and on no other.
/// * `WEEKLY` — today, but only if today's weekday is in `recurrence_days`;
///   otherwise no instance is due and the materializer skips it.
/// * `DAILY` — today, always.
pub fn scheduled_date_for(template: &TaskTemplateRow, today: NaiveDate) -> Option<NaiveDate> {
    match template.recurrence_type {
        RecurrenceType::Daily => Some(today),
        RecurrenceType::OneOff => Some(template.created_at.date_naive()),
        RecurrenceType::Weekly => {
            let weekday = iso_weekday(today);
            let days = template.recurrence_days.as_deref().unwrap_or(&[0, 1, 2, 3, 4, 5, 6]);
            days.iter().any(|d| *d as i64 == weekday).then_some(today)
        }
    }
}

/// 0 = Monday .. 6 = Sunday, matching the plan's `recurrence_days` range.
pub fn iso_weekday(date: NaiveDate) -> i64 {
    match date.weekday() {
        chrono::Weekday::Mon => 0,
        chrono::Weekday::Tue => 1,
        chrono::Weekday::Wed => 2,
        chrono::Weekday::Thu => 3,
        chrono::Weekday::Fri => 4,
        chrono::Weekday::Sat => 5,
        chrono::Weekday::Sun => 6,
    }
}

// ----------------------------------------------------------- materialize -----

/// TASK-008: lazily materialize every due instance for a couple on `date`.
///
/// Idempotent by construction: `UNIQUE(template_id, scheduled_date)` plus
/// `ON CONFLICT DO NOTHING`. Calling it a hundred times for the same date creates
/// zero duplicate rows, which is what makes `GET /v1/tasks/daily` safe to call
/// before every read.
pub async fn materialize_for_date(
    conn: &mut sqlx::PgConnection,
    couple_id: Uuid,
    date: NaiveDate,
) -> Result<u64, sqlx::Error> {
    let result = sqlx::query(
        r#"
        INSERT INTO task_instances (template_id, couple_id, scheduled_date, task_type, status, points_awarded)
        SELECT t.id, t.couple_id, $2, t.task_type, 'PENDING', 0
          FROM task_templates t
          JOIN couples c ON c.id = t.couple_id
         WHERE t.couple_id = $1
           AND t.is_active = TRUE
           AND (
                 t.recurrence_type = 'DAILY'
              OR (t.recurrence_type = 'WEEKLY' AND $3 = ANY (
                    SELECT unnest(COALESCE(t.recurrence_days, ARRAY[0,1,2,3,4,5,6]::SMALLINT[]))
                ))
              OR (t.recurrence_type = 'ONE_OFF' AND (t.created_at AT TIME ZONE c.timezone)::DATE = $2)
           )
        ON CONFLICT (template_id, scheduled_date) DO NOTHING
        "#,
    )
    .bind(couple_id)
    .bind(date)
    .bind(iso_weekday(date) as i16)
    .execute(&mut *conn)
    .await?;

    Ok(result.rows_affected())
}

/// Every active template's due instances for one date, as the daily view needs
/// them: template fields joined in, completions aggregated as JSON.
pub async fn daily_tasks(
    conn: &mut sqlx::PgConnection,
    couple_id: Uuid,
    date: NaiveDate,
) -> Result<Vec<TaskInstanceRow>, sqlx::Error> {
    sqlx::query_as::<_, TaskInstanceRow>(
        r#"
        SELECT i.id, i.template_id, i.couple_id, i.scheduled_date, i.task_type, i.status,
               i.points_awarded, i.completed_at,
               t.title, t.description, t.assignee_mode, t.assigned_user_id,
               t.recurrence_type, t.base_points,
               COALESCE(
                 (SELECT json_agg(json_build_object(
                     'user_id', c.user_id,
                     'proof_note', c.proof_note,
                     'proof_image_url', c.proof_image_url,
                     'completed_at', c.completed_at
                  ))
                    FROM task_completions c WHERE c.instance_id = i.id),
                 '[]'::json
               ) AS completions
          FROM task_instances i
          JOIN task_templates t ON t.id = i.template_id
         WHERE i.couple_id = $1
           AND i.scheduled_date = $2
         ORDER BY t.task_type DESC, i.id
        "#,
    )
    .bind(couple_id)
    .bind(date)
    .fetch_all(&mut *conn)
    .await
}

// ---------------------------------------------------------------- points -----

/// CON-002: append the ledger row and move the balance, in one call.
///
/// `reference_id` is the instance (or redemption) the delta belongs to, so the
/// ledger stays traceable back to its source without a join.
pub async fn append_ledger_entry(
    conn: &mut PgConnection,
    couple_id: Uuid,
    user_id: Uuid,
    delta: i32,
    reason: PointReason,
    // The row the points came from or went to — an instance, a reward. `None` for a
    // purchase with no such row, which is a streak freeze.
    reference_id: Option<Uuid>,
) -> Result<PointTransactionRow, sqlx::Error> {
    let row = sqlx::query_as::<_, PointTransactionRow>(
        r#"
        INSERT INTO point_transactions (couple_id, user_id, delta, reason, reference_id)
        VALUES ($1, $2, $3, $4, $5)
        RETURNING id, couple_id, user_id, delta, reason, reference_id, created_at
        "#,
    )
    .bind(couple_id)
    .bind(user_id)
    .bind(delta)
    .bind(reason)
    .bind(reference_id)
    .fetch_one(&mut *conn)
    .await?;

    sqlx::query(
        r#"
        UPDATE couple_members
           SET points_balance = points_balance + $2
         WHERE couple_id = $1 AND user_id = $3
        "#,
    )
    .bind(couple_id)
    .bind(delta)
    .bind(user_id)
    .execute(&mut *conn)
    .await?;

    Ok(row)
}

/// The points a completion is worth (REQ-002 / REQ-003).
pub fn points_for(task_type: TaskType, base_points: i32, duo_multiplier_bp: i64) -> i32 {
    match task_type {
        TaskType::Solo => base_points,
        // REQ-003: base_points * 1.5, rounded. Integer math so the result does not
        // depend on floating-point rounding.
        TaskType::Duo => ((base_points as i64 * duo_multiplier_bp + 50) / 100) as i32,
    }
}

// -------------------------------------------------------------- check-off ----

/// Outcome of a check-off, so the route can emit the right SSE event and the
/// client can render the right toast.
#[derive(Debug, Clone)]
pub enum CheckOutcome {
    /// A no-op: already complete, or the task is not the caller's to do.
    AlreadyComplete,
    /// Solo, or the second half of a duo. Points paid to `user_id`.
    Completed { instance_id: Uuid, points: i32, duo: bool },
    /// Duo 1/2. `PARTIAL`, zero points.
    Partial { instance_id: Uuid, completed_count: usize },
}

/// TASK-009: check off an instance, in one transaction.
///
/// The row is taken `FOR UPDATE` so two partners checking the same duo instance
/// concurrently serialize rather than both reading 1/2.
pub async fn check_off(
    conn: &mut PgConnection,
    state: &AppState,
    instance_id: Uuid,
    user_id: Uuid,
    proof: (Option<String>, Option<String>),
) -> Result<CheckOutcome, ApiError> {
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

    // REQ-003 gate: the instance must belong to a couple the caller is in.
    let is_member = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS (SELECT 1 FROM couple_members WHERE couple_id = $1 AND user_id = $2)",
    )
    .bind(instance.couple_id)
    .bind(user_id)
    .fetch_one(&mut *tx)
    .await?;
    if !is_member {
        return Err(ApiError::forbidden("NOT_A_MEMBER", "You are not a member of this task's couple"));
    }

    // REQ-002: is this instance mine to check off?
    let actionable = match instance.assignee_mode {
        Some(AssigneeMode::SpecificUser) => instance.assigned_user_id == Some(user_id),
        Some(AssigneeMode::Either) | Some(AssigneeMode::Both) | None => true,
    };
    if !actionable {
        return Err(ApiError::forbidden(
            "NOT_ASSIGNEE",
            "This task is assigned to your partner",
        ));
    }

    let already = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS (SELECT 1 FROM task_completions WHERE instance_id = $1 AND user_id = $2)",
    )
    .bind(instance_id)
    .bind(user_id)
    .fetch_one(&mut *tx)
    .await?;

    if already {
        return Ok(CheckOutcome::AlreadyComplete);
    }

    sqlx::query(
        r#"
        INSERT INTO task_completions (instance_id, user_id, proof_note, proof_image_url)
        VALUES ($1, $2, $3, $4)
        ON CONFLICT (instance_id, user_id) DO NOTHING
        "#,
    )
    .bind(instance_id)
    .bind(user_id)
    .bind(proof.0.as_deref())
    .bind(proof.1.as_deref())
    .execute(&mut *tx)
    .await?;

    let count = sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM task_completions WHERE instance_id = $1")
        .bind(instance_id)
        .fetch_one(&mut *tx)
        .await?;

    let base = instance.base_points.unwrap_or(0);
    let is_duo = instance.task_type == TaskType::Duo;
    let required = if is_duo { 2 } else { 1 };

    if count >= required as i64 {
        // REQ-003: duo 2/2 pays 1.5x to *both* completers, not just the one who
        // closed it out. The earlier completer's ledger entry is corrected here.
        let points = points_for(instance.task_type, base, state.config.duo_multiplier_bp);

        if is_duo {
            // One aggregate, not one round trip per completer: net ledger per user,
            // then paid = the shortfall, so a completer who was refunded comes back
            // for exactly what they were refunded and one who was never touched is
            // skipped. The instance total is derived from the same rows, which is
            // what makes it consistent with the ledger instead of merely adjacent.
            let owed: Vec<(Uuid, i64)> = sqlx::query(
                r#"
                SELECT c.user_id,
                       -- How much is still owed: the 1.5x figure less whatever this
                       -- user has already been paid for this instance. Zero for a
                       -- completer who was never touched, 30 for one who was refunded.
                       GREATEST($2::INT - COALESCE(SUM(pt.delta), 0)::INT, 0)::BIGINT AS owed
                  FROM task_completions c
                  LEFT JOIN point_transactions pt
                         ON pt.reference_id = $1
                        AND pt.user_id = c.user_id
                        AND pt.reason = 'DUO_TASK'
                 WHERE c.instance_id = $1
                 GROUP BY c.user_id
                 ORDER BY MIN(c.completed_at)
                "#,
            )
            .bind(instance_id)
            .bind(points)
            .fetch_all(&mut *tx)
            .await?
            .iter()
            .map(|r| {
                Ok((
                    r.try_get::<Uuid, _>("user_id")?,
                    r.try_get::<i64, _>("owed")?,
                ))
            })
            .collect::<Result<Vec<(Uuid, i64)>, sqlx::Error>>()
            .map_err(ApiError::from_pg)?;

            for (completer, owed) in &owed {
                if *owed == 0 {
                    continue;
                }
                append_ledger_entry(&mut *tx, instance.couple_id, *completer, *owed as i32, PointReason::DuoTask, Some(instance_id)).await?;
            }
        } else {
            append_ledger_entry(&mut *tx, instance.couple_id, user_id, points, PointReason::SoloTask, Some(instance_id)).await?;
        }

        // The instance total is the ledger's own net for this instance, read back
        // after the writes rather than counted from this round's payees. Counting
        // payees is what produced `points_awarded = 30` on a completed duo where
        // only one partner was paid *this time* but both had been paid across the
        // task's life. Derived from the ledger it cannot disagree with it, and a
        // refunded completer is already accounted for by their own -30.
        let awarded: i32 = sqlx::query_scalar(
            "SELECT COALESCE(SUM(delta), 0)::INT FROM point_transactions WHERE reference_id = $1",
        )
        .bind(instance_id)
        .fetch_one(&mut *tx)
        .await?;

        sqlx::query(
            r#"
            UPDATE task_instances
               SET status = 'COMPLETED', points_awarded = $2, completed_at = now()
             WHERE id = $1
            "#,
        )
        .bind(instance_id)
        .bind(awarded)
        .execute(&mut *tx)
        .await?;

        tx.commit().await?;

        return Ok(CheckOutcome::Completed { instance_id, points, duo: is_duo });
    }

    // Duo 1/2.
    sqlx::query("UPDATE task_instances SET status = 'PARTIAL' WHERE id = $1")
        .bind(instance_id)
        .execute(&mut *tx)
        .await?;

    tx.commit().await?;

    Ok(CheckOutcome::Partial { instance_id, completed_count: count as usize })
}

/// `POST /v1/tasks/instances/:id/uncheck` — same calendar day only, with an
/// offsetting ledger entry (CON-002).
pub async fn uncheck(
    conn: &mut PgConnection,
    _state: &AppState,
    instance_id: Uuid,
    user_id: Uuid,
) -> Result<InstanceStatus, ApiError> {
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

    // Verify membership before revealing scheduled_date / UNCHECK_PAST_DAY.
    let is_member = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS (SELECT 1 FROM couple_members WHERE couple_id = $1 AND user_id = $2)",
    )
    .bind(instance.couple_id)
    .bind(user_id)
    .fetch_one(&mut *tx)
    .await?;
    if !is_member {
        return Err(ApiError::forbidden(
            "NOT_A_MEMBER",
            "You are not a member of this task's couple",
        ));
    }

    let today = today_in_couple(&mut *tx, instance.couple_id).await?;
    if instance.scheduled_date != today {
        return Err(ApiError::unprocessable(
            "UNCHECK_PAST_DAY",
            format!(
                "Only today's instances can be unchecked (instance is {}, today is {})",
                instance.scheduled_date, today
            ),
        ));
    }

    let removal = sqlx::query(
        "DELETE FROM task_completions WHERE instance_id = $1 AND user_id = $2 RETURNING instance_id",
    )
    .bind(instance_id)
    .bind(user_id)
    .fetch_optional(&mut *tx)
    .await?;

    if removal.is_none() {
        return Ok(instance.status); // CON-004: already unchecked.
    }

    // Offset the ledger: find what was paid and cancel it. A negative delta is
    // allowed by the schema's `delta INTEGER NOT NULL` (no CHECK on sign).
    // Ordered by `seq DESC` (not `created_at`) so ties within a transaction resolve deterministically.
    let paid: Option<(PointReason, i32)> = sqlx::query_as(
        "SELECT reason, delta FROM point_transactions WHERE reference_id = $1 AND user_id = $2 ORDER BY seq DESC LIMIT 1",
    )
    .bind(instance_id)
    .bind(user_id)
    .fetch_optional(&mut *tx)
    .await?;

    if let Some((reason, delta)) = paid {
        append_ledger_entry(
            &mut *tx,
            instance.couple_id,
            user_id,
            -delta,
            reason,
            Some(instance_id),
        )
        .await?;
    }

    let remaining = sqlx::query_scalar::<_, i64>("SELECT COUNT(*) FROM task_completions WHERE instance_id = $1")
        .bind(instance_id)
        .fetch_one(&mut *tx)
        .await?;

    let new_status = if remaining == 0 {
        sqlx::query(
            r#"
            UPDATE task_instances
               SET status = 'PENDING', points_awarded = 0, completed_at = NULL
             WHERE id = $1
            "#,
        )
        .bind(instance_id)
        .execute(&mut *tx)
        .await?;
        InstanceStatus::Pending
    } else {
        // 2/2 -> 1/2. The ledger is undone one row at a time (above) and the
        // instance has to follow it: `points_awarded` is non-zero only on a
        // COMPLETED instance, because the only path that writes it is check_off
        // reaching the required count. Leaving the old total here read as
        // `status = 'PARTIAL', points_awarded = 60` on the daily list — 30 to each
        // of two completers, one of whom had just been refunded. `completed_at`
        // goes the same way, for the same reason the PENDING branch clears it.
        sqlx::query(
            r#"
            UPDATE task_instances
               SET status = 'PARTIAL', points_awarded = 0, completed_at = NULL
             WHERE id = $1
            "#,
        )
        .bind(instance_id)
        .execute(&mut *tx)
        .await?;
        InstanceStatus::Partial
    };

    tx.commit().await?;
    Ok(new_status)
}

pub async fn today_in_couple(conn: &mut sqlx::PgConnection, couple_id: Uuid) -> Result<NaiveDate, ApiError> {
    today_in_conn(conn, couple_id).await
}
