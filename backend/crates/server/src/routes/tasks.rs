//! Task endpoints: templates, the daily view, check/uncheck, nudge.

use crate::auth::AuthUser;
use crate::error::{parse_uuid, ApiError};
use crate::models::*;
use crate::services::tasks::{self, CheckOutcome};
use crate::services::{nudges, pairing, streaks};
use crate::state::AppState;
use axum::extract::{Path, Query, State};
use axum::http::StatusCode;
use axum::Json;
use uuid::Uuid;

// ----------------------------------------------------------- templates -------

pub async fn create_template(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<CreateTemplateRequest>,
) -> Result<(StatusCode, Json<TemplateDto>), ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let couple_id = view.couple.id;
    let member_ids: Vec<Uuid> = view.members.iter().map(|m| m.user_id).collect();

    validate_assignment(&body.task_type, body.assignee_mode.as_ref(), body.assigned_user_id, &member_ids)?;
    validate_recurrence(body.recurrence_type, body.recurrence_days.as_deref())?;

    let assignee_mode = body
        .assignee_mode
        .clone()
        .unwrap_or(if body.task_type == TaskType::Duo {
            AssigneeMode::Both
        } else {
            AssigneeMode::Either
        });

    let row = sqlx::query_as::<_, TaskTemplateRow>(
        r#"
        INSERT INTO task_templates
            (couple_id, created_by, title, description, task_type, assignee_mode,
             assigned_user_id, recurrence_type, recurrence_days, base_points)
        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)
        RETURNING id, couple_id, created_by, title, description, task_type, assignee_mode,
                  assigned_user_id, recurrence_type, recurrence_days, base_points, is_active, created_at
        "#,
    )
    .bind(couple_id)
    .bind(user.user_id)
    .bind(body.title.trim())
    .bind(body.description.as_deref())
    .bind(body.task_type)
    .bind(assignee_mode)
    .bind(body.assigned_user_id)
    .bind(body.recurrence_type)
    .bind(body.recurrence_days.as_deref())
    .bind(body.base_points)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    Ok((StatusCode::CREATED, Json(TemplateDto::from_row(&row))))
}

/// Partial patch for a task template. Omitted and `null` optional fields are
/// treated identically (the existing column value is preserved via `COALESCE`).
pub async fn update_template(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
    Json(body): Json<UpdateTemplateRequest>,
) -> Result<Json<TemplateDto>, ApiError> {
    let template_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;

    let trimmed_title = match body.title.as_deref() {
        Some(raw) => {
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                return Err(ApiError::unprocessable("INVALID_TITLE", "title must not be empty"));
            }
            Some(trimmed)
        }
        None => None,
    };

    if let Some(pts) = body.base_points {
        if pts <= 0 {
            return Err(ApiError::unprocessable("INVALID_POINTS", "base_points must be greater than 0"));
        }
    }

    let existing = sqlx::query_as::<_, TaskTemplateRow>(
        "SELECT id, couple_id, created_by, title, description, task_type, assignee_mode, assigned_user_id, recurrence_type, recurrence_days, base_points, is_active, created_at FROM task_templates WHERE id = $1",
    )
    .bind(template_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::not_found("TEMPLATE_NOT_FOUND", "Template not found"))?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    if view.couple.id != existing.couple_id {
        return Err(ApiError::forbidden("NOT_A_MEMBER", "This template belongs to another couple"));
    }
    let member_ids: Vec<Uuid> = view.members.iter().map(|m| m.user_id).collect();

    // Validate the *effective* assignment after the patch, not the patch alone.
    let eff_type = body.task_type.unwrap_or(existing.task_type);
    let eff_mode = body.assignee_mode.clone().unwrap_or(existing.assignee_mode);
    let eff_assigned = body.assigned_user_id.or(existing.assigned_user_id);
    let eff_recurrence = body.recurrence_type.unwrap_or(existing.recurrence_type);
    let eff_days = body.recurrence_days.clone().or(existing.recurrence_days.clone());

    validate_assignment(&eff_type, Some(&eff_mode), eff_assigned, &member_ids)?;
    validate_recurrence(eff_recurrence, eff_days.as_deref())?;

    let row = sqlx::query_as::<_, TaskTemplateRow>(
        r#"
        UPDATE task_templates SET
            title = COALESCE($2, title),
            description = COALESCE($3, description),
            task_type = COALESCE($4, task_type),
            assignee_mode = COALESCE($5, assignee_mode),
            assigned_user_id = COALESCE($6, assigned_user_id),
            recurrence_type = COALESCE($7, recurrence_type),
            recurrence_days = COALESCE($8, recurrence_days),
            base_points = COALESCE($9, base_points),
            is_active = COALESCE($10, is_active)
        WHERE id = $1
        RETURNING id, couple_id, created_by, title, description, task_type, assignee_mode,
                  assigned_user_id, recurrence_type, recurrence_days, base_points, is_active, created_at
        "#,
    )
    .bind(template_id)
    .bind(trimmed_title)
    .bind(body.description.as_deref())
    .bind(body.task_type)
    .bind(body.assignee_mode)
    .bind(body.assigned_user_id)
    .bind(body.recurrence_type)
    .bind(body.recurrence_days.as_deref())
    .bind(body.base_points)
    .bind(body.is_active)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    Ok(Json(TemplateDto::from_row(&row)))
}

/// TASK-007's 422 gate. The two rules:
///  * `SPECIFIC_USER` requires an `assigned_user_id` that is a member of the couple.
///  * `DUO` requires `assignee_mode = BOTH` (a duo is by definition both partners).
fn validate_assignment(
    task_type: &TaskType,
    assignee_mode: Option<&AssigneeMode>,
    assigned_user_id: Option<Uuid>,
    member_ids: &[Uuid],
) -> Result<(), ApiError> {
    let mode = assignee_mode.copied().unwrap_or(if *task_type == TaskType::Duo {
        AssigneeMode::Both
    } else {
        AssigneeMode::Either
    });

    if *task_type == TaskType::Duo && mode != AssigneeMode::Both {
        return Err(ApiError::unprocessable(
            "DUO_REQUIRES_BOTH",
            "A DUO task must use assignee_mode=BOTH",
        ));
    }

    if mode == AssigneeMode::SpecificUser {
        let uid = assigned_user_id.ok_or_else(|| {
            ApiError::unprocessable("MISSING_ASSIGNEE", "assignee_mode=SPECIFIC_USER requires assigned_user_id")
        })?;
        if !member_ids.contains(&uid) {
            return Err(ApiError::unprocessable(
                "ASSIGNEE_NOT_IN_COUPLE",
                format!("assigned_user_id {uid} is not a member of this couple"),
            ));
        }
    }

    Ok(())
}

fn validate_recurrence(recurrence: RecurrenceType, days: Option<&[i16]>) -> Result<(), ApiError> {
    if recurrence == RecurrenceType::Weekly {
        let days = days.unwrap_or(&[0, 1, 2, 3, 4, 5, 6]);
        if days.is_empty() {
            return Err(ApiError::unprocessable(
                "EMPTY_RECURRENCE_DAYS",
                "A WEEKLY task needs at least one recurrence_day",
            ));
        }
        if let Some(bad) = days.iter().find(|d| **d < 0 || **d > 6) {
            return Err(ApiError::unprocessable(
                "INVALID_RECURRENCE_DAY",
                format!("recurrence_days are 0 (Mon) .. 6 (Sun); got {bad}"),
            ));
        }
    }
    Ok(())
}

// ------------------------------------------------------------- daily ---------

#[derive(Debug, serde::Deserialize)]
pub struct DailyQuery {
    /// `YYYY-MM-DD` in the couple's zone. Defaults to today.
    #[serde(default)]
    pub date: Option<String>,
}

pub async fn daily(
    State(state): State<AppState>,
    user: AuthUser,
    Query(q): Query<DailyQuery>,
) -> Result<Json<DailyViewDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let couple_id = view.couple.id;
    let member_ids: Vec<Uuid> = view.members.iter().map(|m| m.user_id).collect();

    // CON-003: resolve the requested date in the couple's zone.
    let date = match &q.date {
        Some(raw) => chrono::NaiveDate::parse_from_str(raw, "%Y-%m-%d")
            .map_err(|_| ApiError::bad_request("INVALID_DATE", format!("`{raw}` is not YYYY-MM-DD")))?,
        None => tasks::today_in(&view.couple.timezone)?,
    };

    // TASK-008: materialize on read. Idempotent, so this is safe every call.
    tasks::materialize_for_date(&mut *conn, couple_id, date).await?;

    let instances = tasks::daily_tasks(&mut *conn, couple_id, date).await?;

    let tasks_out: Vec<DailyTaskDto> = instances
        .iter()
        .map(|i| {
            let base = i.base_points.unwrap_or(0);
            let points = tasks::points_for(i.task_type, base, state.config.duo_multiplier_bp);

            let completions: Vec<CompletionDto> = i
                .completions
                .as_ref()
                .and_then(|v| serde_json::from_value::<Vec<serde_json::Value>>(v.clone()).ok())
                .map(|raw| {
                    raw.iter()
                        .filter_map(|c| {
                            Some(CompletionDto {
                                user_id: c["user_id"].as_str()?.parse().ok()?,
                                proof_note: c["proof_note"].as_str().map(str::to_string),
                                proof_image_url: c["proof_image_url"].as_str().map(str::to_string),
                                completed_at: c["completed_at"].as_str()?.parse().ok()?,
                            })
                        })
                        .collect()
                })
                .unwrap_or_default();

            let count = completions.len();
            let actionable = match i.assignee_mode {
                Some(AssigneeMode::SpecificUser) => i.assigned_user_id == Some(user.user_id),
                _ => true,
            };

            DailyTaskDto {
                instance_id: i.id,
                template_id: i.template_id,
                title: i.title.clone().unwrap_or_default(),
                description: i.description.clone(),
                task_type: i.task_type,
                assignee_mode: i.assignee_mode.unwrap_or(AssigneeMode::Either),
                assigned_user_id: i.assigned_user_id,
                recurrence_type: i.recurrence_type.unwrap_or(RecurrenceType::Daily),
                base_points: base,
                status: i.status,
                points_awarded: i.points_awarded,
                completed_at: i.completed_at,
                completions,
                completed_count: count,
                points_to_award: points,
                actionable_by_me: actionable,
            }
        })
        .collect();

    let _ = &member_ids;

    Ok(Json(DailyViewDto { date: date.format("%Y-%m-%d").to_string(), tasks: tasks_out }))
}

// -------------------------------------------------------- check / uncheck ----

pub async fn check(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
    Json(body): Json<CheckInstanceRequest>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let instance_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;

    // Resolve the couple *before* the check so the SSE event can be scoped.
    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    // CON-004: `idempotency_key` is validated as a UUID by serde on deserialization;
    // check-off itself is already idempotent via `UNIQUE(instance_id, user_id)`.
    if let Some(key) = body.idempotency_key {
        tracing::debug!(instance_id = %instance_id, idempotency_key = %key, "check-off with idempotency key");
    }

    let outcome = tasks::check_off(
        &mut *conn,
        &state,
        instance_id,
        user.user_id,
        (body.proof_note.clone(), body.proof_image_url.clone()),
    )
    .await?;

    let json = match &outcome {
        CheckOutcome::Completed { points, .. } => serde_json::json!({
            "instance_id": instance_id,
            "status": "COMPLETED",
            "points_awarded": points,
        }),
        CheckOutcome::Partial { completed_count, .. } => serde_json::json!({
            "instance_id": instance_id,
            "status": "PARTIAL",
            "completed_count": completed_count,
            "points_awarded": 0,
        }),
        CheckOutcome::AlreadyComplete => serde_json::json!({
            "instance_id": instance_id,
            "status": "COMPLETED",
            "points_awarded": 0,
            "noop": true,
        }),
    };

    // TASK-017: emit after commit, not inside the transaction — a stream consumer
    // must never see an event for a transaction that then rolled back.
    //
    // `TASK_CHECKED` is the "this instance moved" signal and it fires for both task
    // types; `DUO_COMPLETED` is the *payout* signal and only for a duo, which is
    // why the guard is `duo` and not `points > 0`. A solo task pays exactly as much
    // as a duo does per task, so points alone cannot tell the two apart — gating on
    // them announced a duo payout after every solo check.
    match &outcome {
        CheckOutcome::Completed { points, duo, .. } => {
            let points = *points;
            state.events.publish(crate::events::ServerEvent::TaskChecked {
                couple_id: view.couple.id,
                instance_id,
                user_id: user.user_id,
                status: Some("COMPLETED".into()),
            });
            if *duo && points > 0 {
                state.events.publish(crate::events::ServerEvent::DuoCompleted {
                    couple_id: view.couple.id,
                    instance_id,
                    points_awarded_each: points,
                });
            }
        }
        CheckOutcome::Partial { .. } => {
            state.events.publish(crate::events::ServerEvent::TaskChecked {
                couple_id: view.couple.id,
                instance_id,
                user_id: user.user_id,
                status: Some("PARTIAL".into()),
            });
        }
        CheckOutcome::AlreadyComplete => {}
    }

    // TASK-010's lazy rollover. A check-off is the only thing that can move a
    // couple from "not counted today" to "counted today", so this is the moment the
    // streak is recomputed — no nightly job, and no window in which the couple has
    // completed a task but still reads as broken.
    //
    // Outside the transaction and after the events, like them: a streak that failed
    // to write must not roll back a completed task, and it must not be published
    // for one either. It is also best-effort by design — the value is re-derived
    // from the instances every time, so a failed write self-heals on the next
    // check-off.
    let mut json = json;
    if !matches!(outcome, CheckOutcome::AlreadyComplete) {
        match streaks::recalculate(&mut *conn, view.couple.id, streak_window_days()).await {
            Ok((current, longest)) => {
                json["current_streak"] = serde_json::json!(current);
                json["longest_streak"] = serde_json::json!(longest);
            }
            Err(e) => {
                tracing::warn!(couple_id = %view.couple.id, error = %e, "best-effort streak recalculation failed after check");
            }
        }
    }

    Ok(Json(json))
}

/// How far back the streak walk looks. A window shorter than the longest possible
/// streak would silently cap it, and one is 366 days; the extra week covers a
/// timezone that is a day ahead or behind.
fn streak_window_days() -> i64 {
    373
}

pub async fn uncheck(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
) -> Result<Json<serde_json::Value>, ApiError> {
    let instance_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;

    // Resolved before the uncheck, because the streak is only recomputed if there
    // is a couple to recompute it for.
    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let new_status = tasks::uncheck(&mut *conn, &state, instance_id, user.user_id).await?;
    let status_label = new_status.label();

    // An uncheck is the same instance moving, so it is the same event with a
    // different status — the four event types are the plan's, and `status` is
    // already the field that distinguishes them. Without this a partner watching a
    // duo go 2/2 -> 1/2 would keep seeing a completed task until they left the
    // screen, because nothing else on the wire says otherwise.
    state.events.publish(crate::events::ServerEvent::TaskChecked {
        couple_id: view.couple.id,
        instance_id,
        user_id: user.user_id,
        status: Some(status_label.into()),
    });

    // An uncheck can take a day from counted to not-counted, so it is a rollover
    // too — best-effort like `check()` so a streak write error cannot fail a
    // committed uncheck.
    let mut json = serde_json::json!({
        "instance_id": instance_id,
        "status": status_label,
    });
    match streaks::recalculate(&mut *conn, view.couple.id, streak_window_days()).await {
        Ok((current, longest)) => {
            json["current_streak"] = serde_json::json!(current);
            json["longest_streak"] = serde_json::json!(longest);
        }
        Err(e) => {
            tracing::warn!(couple_id = %view.couple.id, error = %e, "best-effort streak recalculation failed after uncheck");
        }
    }

    Ok(Json(json))
}

pub async fn nudge(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
    Json(body): Json<NudgeRequest>,
) -> Result<StatusCode, ApiError> {
    let instance_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    nudges::nudge(
        &mut *conn,
        instance_id,
        user.user_id,
        body.message.as_deref(),
        state.config.nudge_cooldown_hours,
    )
    .await?;

    state.events.publish(crate::events::ServerEvent::PartnerNudge {
        couple_id: view.couple.id,
        instance_id,
        nudged_by: user.user_id,
        message: body.message.clone(),
    });

    Ok(StatusCode::NO_CONTENT)
}
