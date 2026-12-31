//! REQ-001: couple creation, pairing, settings, and streak freeze purchase.

use axum::extract::State;
use axum::http::StatusCode;
use axum::Json;

use crate::auth::AuthUser;
use crate::error::ApiError;
use crate::models::*;
use crate::services::{pairing, streaks};
use crate::state::AppState;

pub async fn create(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<CreateCoupleRequest>,
) -> Result<(StatusCode, Json<CoupleDto>), ApiError> {
    let name = body.name.trim();
    if name.is_empty() {
        return Err(ApiError::bad_request(
            "INVALID_NAME",
            "Couple name is required",
        ));
    }

    let mut conn = state.pool.acquire().await?;
    let view = pairing::create_couple(
        &mut *conn,
        user.user_id,
        name,
        body.timezone.as_deref(),
        state.config.invite_ttl_hours,
        &state.config.default_timezone,
    )
    .await?;

    Ok((StatusCode::CREATED, Json(to_dto(&view))))
}

pub async fn join(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<JoinCoupleRequest>,
) -> Result<Json<CoupleDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let code = body.invite_code.trim();
    if code.len() != pairing::CODE_LENGTH {
        return Err(ApiError::bad_request(
            "INVALID_INVITE_CODE",
            format!("Invite codes are {} characters", pairing::CODE_LENGTH),
        ));
    }

    let view = pairing::join_by_code(&mut *conn, user.user_id, code).await?;
    Ok(Json(to_dto(&view)))
}

/// `POST /v1/couples/me/streak-freeze` — REQ-006's freeze, bought with points.
///
/// It lives under the couple rather than under rewards because it is not a reward:
/// nothing is created for the partner to fulfil, and the cost is a couple-level
/// setting (`streak_freeze_cost`), not a row a partner authors.
pub async fn buy_freeze(
    State(state): State<AppState>,
    user: AuthUser,
) -> Result<Json<StreakFreezeDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    if view.couple.status != CoupleStatus::Active {
        return Err(ApiError::unprocessable(
            "COUPLE_NOT_ACTIVE",
            "A streak freeze can only be bought once the couple is active",
        ));
    }

    let bought = streaks::buy_freeze(
        &mut *conn,
        view.couple.id,
        user.user_id,
        state.config.streak_freeze_cost,
    )
    .await?;

    Ok(Json(StreakFreezeDto {
        points_balance: bought.points_balance,
        freeze_cost: state.config.streak_freeze_cost,
        streak_freezes_available: bought.streak_freezes_available,
        current_streak: bought.current_streak,
        longest_streak: bought.longest_streak,
    }))
}

pub async fn me(
    State(state): State<AppState>,
    user: AuthUser,
) -> Result<Json<CoupleDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    Ok(Json(to_dto(&view)))
}

pub async fn update(
    State(state): State<AppState>,
    user: AuthUser,
    Json(body): Json<UpdateCoupleRequest>,
) -> Result<Json<CoupleDto>, ApiError> {
    if let Some(name) = body.name.as_deref() {
        if name.trim().is_empty() {
            return Err(ApiError::bad_request(
                "INVALID_NAME",
                "Couple name cannot be empty",
            ));
        }
    }

    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let updated = pairing::update_couple(
        &mut *conn,
        view.couple.id,
        user.user_id,
        body.name.as_deref().map(str::trim),
        body.timezone.as_deref(),
        &state.config.default_timezone,
    )
    .await?;

    let updated_view = match pairing::couple_for_user(&mut *conn, user.user_id).await? {
        Some(v) => v,
        None => pairing::PairingView {
            couple: updated,
            members: view.members,
        },
    };

    Ok(Json(to_dto(&updated_view)))
}

fn to_dto(view: &pairing::PairingView) -> CoupleDto {
    let pending = view.couple.status == CoupleStatus::Pending;
    let invite_live = view
        .couple
        .invite_expires_at
        .map(|e| e > chrono::Utc::now())
        .unwrap_or(false);
    let expose_invite = pending && invite_live;

    CoupleDto {
        id: view.couple.id,
        name: view.couple.name.clone(),
        timezone: view.couple.timezone.clone(),
        couple_xp: view.couple.couple_xp,
        current_streak: view.couple.current_streak,
        longest_streak: view.couple.longest_streak,
        streak_freezes_available: view.couple.streak_freezes_available,
        status: view.couple.status,
        members: view
            .members
            .iter()
            .map(|m| MemberDto {
                user_id: m.user_id,
                role: m.role,
                display_name: m.display_name.clone().unwrap_or_default(),
                avatar_url: m.avatar_url.clone(),
                points_balance: m.points_balance,
                joined_at: m.joined_at,
            })
            .collect(),
        invite_code: if expose_invite {
            view.couple.invite_code.clone()
        } else {
            None
        },
        invite_expires_at: if expose_invite {
            view.couple.invite_expires_at
        } else {
            None
        },
        created_at: view.couple.created_at,
    }
}
