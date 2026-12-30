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

    let bought = streaks::buy_freeze(&mut *conn, view.couple.id, user.user_id, state.config.streak_freeze_cost).await?;

    Ok(Json(StreakFreezeDto {
        points_balance: bought.points_balance,
        freeze_cost: state.config.streak_freeze_cost,
        streak_freezes_available: view.couple.streak_freezes_available + 1,
        current_streak: bought.current_streak,
        longest_streak: bought.longest_streak,
    }))
}

pub async fn me(State(state): State<AppState>, user: AuthUser) -> Result<Json<CoupleDto>, ApiError> {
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
    let mut conn = state.pool.acquire().await?;