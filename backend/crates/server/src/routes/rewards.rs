//! REQ-007 reward endpoints.

use crate::auth::AuthUser;
use crate::error::{parse_uuid, ApiError};
use crate::models::*;
use crate::services::{pairing, rewards as svc};
use crate::state::AppState;
use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::Json;

fn to_dto(r: &RewardRow) -> RewardDto {
    RewardDto {
        id: r.id,
        couple_id: r.couple_id,
        created_by: r.created_by,
        title: r.title.clone(),
        cost_points: r.cost_points,
        is_active: r.is_active,
        created_at: r.created_at,
    }
}

fn to_redemption_dto(r: &RewardRedemptionRow) -> RedemptionDto {
    RedemptionDto {
        id: r.id,
        reward_id: r.reward_id,
        reward_title: r.reward_title.clone().unwrap_or_default(),
        reward_cost_points: r.reward_cost_points.unwrap_or(0),
        redeemed_by: r.redeemed_by,
        status: r.status,
        redeemed_at: r.redeemed_at,
        fulfilled_at: r.fulfilled_at,
    }
}

pub async fn list(
    State(state): State<AppState>,
    user: AuthUser,
) -> Result<Json<Vec<RewardDto>>, ApiError> {
    let mut conn = state.pool.acquire().await?;
    let view = require_coupled(&state, &user, &mut conn).await?;
    let rows = svc::list_rewards(&mut *conn, view.couple.id).await?;
    Ok(Json(rows.iter().map(to_dto).collect()))
}

pub async fn create(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<CreateRewardRequest>,
) -> Result<(StatusCode, Json<RewardDto>), ApiError> {
    let mut conn = state.pool.acquire().await?;
    let view = require_coupled(&state, &user, &mut conn).await?;

    let title = body.title.trim();
    if title.is_empty() {
        return Err(ApiError::bad_request("INVALID_TITLE", "Reward title must not be empty"));
    }

    let row = svc::create_reward(&mut *conn, view.couple.id, user.user_id, title, body.cost_points).await?;
    Ok((StatusCode::CREATED, Json(to_dto(&row))))
}

pub async fn list_redemptions(
    State(state): State<AppState>,
    user: AuthUser,
) -> Result<Json<Vec<RedemptionDto>>, ApiError> {
    let mut conn = state.pool.acquire().await?;
    let view = require_coupled(&state, &user, &mut conn).await?;
    let rows = svc::list_redemptions(&mut *conn, view.couple.id).await?;
    Ok(Json(rows.iter().map(to_redemption_dto).collect()))
}

pub async fn redeem(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
    Json(body): Json<RedeemRewardRequest>,
) -> Result<(StatusCode, Json<RedemptionDto>), ApiError> {
    let reward_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;

    let view = require_coupled(&state, &user, &mut conn).await?;

    let row = svc::redeem(&mut *conn, &state, reward_id, user.user_id, body.idempotency_key).await?;

    state.events.publish(crate::events::ServerEvent::RewardRedeemed {
        couple_id: view.couple.id,
        redemption_id: row.id,
        reward_id: row.reward_id,
        redeemed_by: user.user_id,
        cost_points: row.reward_cost_points.unwrap_or(0),
    });

    Ok((StatusCode::CREATED, Json(to_redemption_dto(&row))))
}

pub async fn fulfill(
    State(state): State<AppState>,
    user: AuthUser,
    Path(id): Path<String>,
) -> Result<Json<RedemptionDto>, ApiError> {
    let redemption_id = parse_uuid(&id)?;
    let mut conn = state.pool.acquire().await?;
    let _view = require_coupled(&state, &user, &mut conn).await?;

    let row = svc::fulfill(&mut *conn, redemption_id, user.user_id).await?;
    Ok(Json(to_redemption_dto(&row)))
}

async fn require_coupled(
    _state: &AppState,
    user: &AuthUser,
    conn: &mut sqlx::PgConnection,
) -> Result<pairing::PairingView, ApiError> {
    pairing::couple_for_user(conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))
}
