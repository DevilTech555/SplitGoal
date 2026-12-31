//! `POST /v1/users/sync` (TASK-003) and `GET /v1/users/me`.
//!
//! The id comes from the token's `sub`, never the body (CON-001). Sync is an
//! idempotent upsert: the client calls it on every valid session, so a second call
//! must not duplicate or reset `created_at`.

use crate::auth::AuthUser;
use crate::error::ApiError;
use crate::models::*;
use crate::state::AppState;
use axum::extract::State;
use axum::http::StatusCode;
use axum::Json;

pub async fn sync(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<SyncUserRequest>,
) -> Result<(StatusCode, Json<UserDto>), ApiError> {
    let mut conn = state.pool.acquire().await?;

    let name = body.display_name.trim();
    if name.is_empty() {
        return Err(ApiError::bad_request("INVALID_DISPLAY_NAME", "display_name must not be empty"));
    }

    // CON-001: the timezone is adopted as the couple's default only while the
    // couple is still PENDING. Once ACTIVE, changing it is a PATCH on the couple,
    // because a mid-flight timezone change would re-key every materialized
    // instance's "today".
    if let Some(tz) = body.timezone.as_deref() {
        let tz = tz.trim();
        tz.parse::<chrono_tz::Tz>()
            .map_err(|_| ApiError::bad_request("INVALID_TIMEZONE", format!("`{tz}` is not a valid IANA timezone")))?;

        sqlx::query(
            r#"
            UPDATE couples
               SET timezone = $2
             WHERE id IN (SELECT couple_id FROM couple_members WHERE user_id = $1)
               AND status = 'PENDING'
            "#,
        )
        .bind(user.user_id)
        .bind(tz)
        .execute(&mut *conn)
        .await?;
    }

    let avatar_set = body.avatar_url.is_some();
    let avatar_val = body.avatar_url.as_ref().and_then(|v| v.as_deref());
    let push_set = body.push_token.is_some();
    let push_val = body.push_token.as_ref().and_then(|v| v.as_deref());

    let row = sqlx::query_as::<_, UserRow>(
        r#"
        INSERT INTO users (id, display_name, avatar_url, push_token)
        VALUES ($1, $2, $3, $4)
        ON CONFLICT (id) DO UPDATE
           SET display_name = EXCLUDED.display_name,
               avatar_url   = CASE WHEN $5 THEN EXCLUDED.avatar_url ELSE users.avatar_url END,
               push_token   = CASE WHEN $6 THEN EXCLUDED.push_token ELSE users.push_token END,
               updated_at   = now()
        RETURNING id, display_name, avatar_url, push_token, created_at, updated_at
        "#,
    )
    .bind(user.user_id)
    .bind(name)
    .bind(avatar_val)
    .bind(push_val)
    .bind(avatar_set)
    .bind(push_set)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    Ok((StatusCode::OK, Json(UserDto::from_row(&row))))
}

pub async fn me(State(state): State<AppState>, user: AuthUser) -> Result<Json<UserDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let row = sqlx::query_as::<_, UserRow>(
        "SELECT id, display_name, avatar_url, push_token, created_at, updated_at FROM users WHERE id = $1",
    )
    .bind(user.user_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::not_found("USER_NOT_FOUND", "Call /v1/users/sync first"))?;

    Ok(Json(UserDto::from_row(&row)))
}
