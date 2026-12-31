//! REQ-007: the reward store.
//!
//! Redemption deducts the redeemer's points and creates a `PENDING` voucher for
//! the partner to mark `FULFILLED`.
//!
//! The balance is taken `FOR UPDATE` on `couple_members` *before* the debit, so
//! two concurrent redemptions of a reward the balance covers exactly once serialize
//! and the second gets a 409 rather than a negative balance. `points_balance >= 0`
//! is the backstop.

use crate::error::ApiError;
use crate::models::*;
use sqlx::Connection;
use sqlx::PgConnection;
use uuid::Uuid;

pub async fn list_rewards(conn: &mut PgConnection, couple_id: Uuid) -> Result<Vec<RewardRow>, ApiError> {
    sqlx::query_as::<_, RewardRow>(
        "SELECT id, couple_id, created_by, title, cost_points, is_active, created_at
           FROM rewards WHERE couple_id = $1 ORDER BY created_at DESC",
    )
    .bind(couple_id)
    .fetch_all(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}

pub async fn create_reward(
    conn: &mut PgConnection,
    couple_id: Uuid,
    created_by: Uuid,
    title: &str,
    cost_points: i32,
) -> Result<RewardRow, ApiError> {
    if cost_points <= 0 {
        return Err(ApiError::unprocessable("INVALID_COST", "cost_points must be greater than 0"));
    }
    sqlx::query_as::<_, RewardRow>(
        r#"
        INSERT INTO rewards (couple_id, created_by, title, cost_points)
        VALUES ($1, $2, $3, $4)
        RETURNING id, couple_id, created_by, title, cost_points, is_active, created_at
        "#,
    )
    .bind(couple_id)
    .bind(created_by)
    .bind(title)
    .bind(cost_points)
    .fetch_one(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}

/// `POST /v1/rewards/:id/redeem`.
///
/// `FOR UPDATE` on the member row is the concurrency gate. Without it, two
/// concurrent redemptions both read a balance of 10 and both spend it.
pub async fn redeem(
    conn: &mut PgConnection,
    _state: &crate::state::AppState,
    reward_id: Uuid,
    user_id: Uuid,
    idempotency_key: Option<Uuid>,
) -> Result<RewardRedemptionRow, ApiError> {
    let mut tx = conn.begin().await?;

    let reward = sqlx::query_as::<_, RewardRow>(
        "SELECT id, couple_id, created_by, title, cost_points, is_active, created_at FROM rewards WHERE id = $1 FOR UPDATE",
    )
    .bind(reward_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(|| ApiError::not_found("REWARD_NOT_FOUND", "Reward not found"))?;

    let member = sqlx::query_as::<_, CoupleMemberRow>(
        r#"
        SELECT m.couple_id, m.user_id, m.role, m.points_balance, m.joined_at,
               u.display_name, u.avatar_url
          FROM couple_members m
          JOIN users u ON u.id = m.user_id
         WHERE m.couple_id = $1 AND m.user_id = $2
         FOR UPDATE OF m
        "#,
    )
    .bind(reward.couple_id)
    .bind(user_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(|| ApiError::forbidden("NOT_A_MEMBER", "You are not a member of this couple"))?;

    // CON-004: a retry with the same key returns the original voucher.
    // Scoped to the caller's couple and user so another couple's voucher can never leak.
    if let Some(key) = idempotency_key {
        let existing = sqlx::query_as::<_, RewardRedemptionRow>(
            r#"
            SELECT r.id, r.reward_id, r.couple_id, r.redeemed_by, r.status, r.redeemed_at, r.fulfilled_at,
                   w.title AS reward_title, w.cost_points AS reward_cost_points
              FROM reward_redemptions r
              JOIN rewards w ON w.id = r.reward_id
             WHERE r.idempotency_key = $1
               AND r.couple_id = $2
               AND r.redeemed_by = $3
            "#,
        )
        .bind(key)
        .bind(reward.couple_id)
        .bind(user_id)
        .fetch_optional(&mut *tx)
        .await?;

        if let Some(row) = existing {
            tx.commit().await?;
            return Ok(row);
        }
    }

    if !reward.is_active {
        return Err(ApiError::unprocessable("REWARD_INACTIVE", "Reward is no longer active"));
    }

    if member.points_balance < reward.cost_points {
        return Err(ApiError::conflict(
            "REWARD_INSUFFICIENT_POINTS",
            format!(
                "You have {} points, this reward costs {}",
                member.points_balance, reward.cost_points
            ),
        ));
    }

    // CON-002: ledger entry + balance move in one transaction.
    crate::services::tasks::append_ledger_entry(
        &mut *tx,
        reward.couple_id,
        user_id,
        -reward.cost_points,
        PointReason::RewardRedeem,
        Some(reward.id),
    )
    .await?;

    let redemption = sqlx::query_as::<_, RewardRedemptionRow>(
        r#"
        INSERT INTO reward_redemptions (reward_id, couple_id, redeemed_by, status, idempotency_key)
        VALUES ($1, $2, $3, 'PENDING', $4)
        RETURNING id, reward_id, couple_id, redeemed_by, status, redeemed_at, fulfilled_at,
                  NULL AS reward_title, NULL AS reward_cost_points
        "#,
    )
    .bind(reward.id)
    .bind(reward.couple_id)
    .bind(user_id)
    .bind(idempotency_key)
    .fetch_one(&mut *tx)
    .await
    .map_err(|e| {
        // A unique violation on the idempotency key is a concurrent retry of the
        // same request, not a real conflict.
        match &e {
            sqlx::Error::Database(d)
                if d.code().as_deref() == Some("23505")
                    && d.constraint().is_some_and(|c| c.contains("idempotency")) =>
            {
                ApiError::conflict("DUPLICATE_REDEMPTION", "A redemption with this idempotency key already exists")
            }
            _ => ApiError::from_pg(e),
        }
    })?;

    tx.commit().await?;

    Ok(RewardRedemptionRow {
        reward_title: Some(reward.title.clone()),
        reward_cost_points: Some(reward.cost_points),
        ..redemption
    })
}

/// `POST /v1/rewards/redemptions/:id/fulfill` — the *partner* marks it done.
///
/// REQ-007: the redeemer cannot fulfil their own voucher.
pub async fn fulfill(
    conn: &mut PgConnection,
    redemption_id: Uuid,
    user_id: Uuid,
) -> Result<RewardRedemptionRow, ApiError> {
    let redemption = sqlx::query_as::<_, RewardRedemptionRow>(
        r#"
        SELECT r.id, r.reward_id, r.couple_id, r.redeemed_by, r.status, r.redeemed_at, r.fulfilled_at,
               w.title AS reward_title, w.cost_points AS reward_cost_points
          FROM reward_redemptions r
          JOIN rewards w ON w.id = r.reward_id
         WHERE r.id = $1
        "#,
    )
    .bind(redemption_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::not_found("REDEMPTION_NOT_FOUND", "Redemption not found"))?;

    crate::services::pairing::require_member(conn, redemption.couple_id, user_id).await?;

    if redemption.redeemed_by == user_id {
        return Err(ApiError::unprocessable(
            "SELF_FULFILL",
            "The redeemer cannot fulfil their own reward",
        ));
    }

    if redemption.status != RedemptionStatus::Pending {
        return Err(ApiError::conflict(
            "ALREADY_FULFILLED",
            "Redemption has already been fulfilled",
        ));
    }

    let fulfilled_at: chrono::DateTime<chrono::Utc> = sqlx::query_scalar(
        "UPDATE reward_redemptions SET status = 'FULFILLED', fulfilled_at = now() WHERE id = $1 AND status = 'PENDING' RETURNING fulfilled_at",
    )
    .bind(redemption_id)
    .fetch_optional(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::conflict("ALREADY_FULFILLED", "Redemption has already been fulfilled"))?;

    Ok(RewardRedemptionRow {
        status: RedemptionStatus::Fulfilled,
        fulfilled_at: Some(fulfilled_at),
        ..redemption
    })
}

pub async fn list_redemptions(conn: &mut PgConnection, couple_id: Uuid) -> Result<Vec<RewardRedemptionRow>, ApiError> {
    sqlx::query_as::<_, RewardRedemptionRow>(
        r#"
        SELECT r.id, r.reward_id, r.couple_id, r.redeemed_by, r.status, r.redeemed_at, r.fulfilled_at,
               w.title AS reward_title, w.cost_points AS reward_cost_points
          FROM reward_redemptions r
          JOIN rewards w ON w.id = r.reward_id
         WHERE r.couple_id = $1
         ORDER BY r.redeemed_at DESC
        "#,
    )
    .bind(couple_id)
    .fetch_all(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}
