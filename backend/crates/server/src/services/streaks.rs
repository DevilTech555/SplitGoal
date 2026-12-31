//! REQ-006: streaks and freezes.
//!
//! A day *counts* when the couple completed at least one DUO task that day, or
//! completed at least 50% of that day's tasks. Freezes bridge a gap without
//! incrementing.
//!
//! `current_streak` counts back from today (or from yesterday, if today is not yet
//! counted — a streak is never broken at midnight). `longest_streak` is the
//! historic maximum and only ever moves up.

use crate::error::ApiError;
use crate::models::*;
use sqlx::Connection;
use sqlx::PgConnection;
use uuid::Uuid;
use chrono::NaiveDate;

/// Per-day counts for a window, in ascending date order.
#[derive(Debug, Clone, sqlx::FromRow)]
pub struct DayCounts {
    pub day: NaiveDate,
    pub total: i64,
    pub completed: i64,
    pub duo_completed: i64,
}

impl DayCounts {
    /// REQ-006's "counts" predicate.
    pub fn counts_towards_streak(&self) -> bool {
        if self.duo_completed > 0 {
            return true;
        }
        self.total > 0 && (self.completed as f64 / self.total as f64) >= 0.5
    }
}

pub async fn day_counts(
    conn: &mut PgConnection,
    couple_id: Uuid,
    from: NaiveDate,
    to: NaiveDate,
) -> Result<Vec<DayCounts>, ApiError> {
    sqlx::query_as::<_, DayCounts>(
        r#"
        SELECT i.scheduled_date AS day,
               COUNT(*) AS total,
               COUNT(*) FILTER (WHERE i.status = 'COMPLETED') AS completed,
               COUNT(*) FILTER (WHERE i.status = 'COMPLETED' AND i.task_type = 'DUO') AS duo_completed
          FROM task_instances i
         WHERE i.couple_id = $1
           AND i.scheduled_date BETWEEN $2 AND $3
         GROUP BY i.scheduled_date
         ORDER BY i.scheduled_date
        "#,
    )
    .bind(couple_id)
    .bind(from)
    .bind(to)
    .fetch_all(&mut *conn)
    .await
    .map_err(ApiError::from_pg)
}

/// Walks the window backwards from `today`, counting streak days and spending a
/// freeze on each gap.
///
/// Returns `(current, longest, freezes_spent)`.
pub fn evaluate_streak(days: &[DayCounts], today: NaiveDate, freezes_available: i32) -> (i32, i32, i32) {
    let by_date: std::collections::HashMap<NaiveDate, &DayCounts> = days.iter().map(|d| (d.day, d)).collect();

    let counts = |d: NaiveDate| by_date.get(&d).map(|c| c.counts_towards_streak()).unwrap_or(false);

    // Start at today; if today is not yet counted, start at yesterday so a couple
    // that has not checked in this morning keeps its streak.
    let mut cursor = if counts(today) { today } else { today - chrono::Duration::days(1) };

    let mut current = 0i32;
    let mut freezes_spent = 0i32;
    let mut longest = 0i32;
    let mut run = 0i32;

    // Walk forward through the whole window to find the longest run, and backwards
    // from the cursor for the current one.
    let mut sorted: Vec<NaiveDate> = days.iter().map(|d| d.day).collect();
    sorted.sort();

    // Only days that appear in `days` are considered: a day with no rows had no
    // tasks, so it neither counts nor breaks. A day that *did* have tasks but
    // nothing was completed breaks the run.
    for d in &sorted {
        let row = by_date[&d];
        if row.counts_towards_streak() {
            run += 1;
            longest = longest.max(run);
        } else if row.total > 0 {
            run = 0;
        }
    }

    while cursor >= sorted.first().copied().unwrap_or(today) {
        if counts(cursor) {
            current += 1;
        } else if let Some(day_row) = by_date.get(&cursor) {
            // A day with tasks but nothing counted is a genuine gap: a freeze
            // bridges it only if one is available.
            if day_row.total > 0 && freezes_spent < freezes_available {
                freezes_spent += 1;
            } else {
                break;
            }
        } else {
            // No tasks at all: a quiet day, not a break.
        }
        cursor -= chrono::Duration::days(1);
    }

    (current, longest.max(current), freezes_spent)
}

/// Recomputes and persists the couple's streak columns.
///
/// This is TASK-010's "lazy rollover": it is called from the check and uncheck
/// paths rather than from a nightly job, so a couple that checks in at 23:59 and
/// one that checks in at 00:01 are both measured against the day that was current
/// for them. Nothing else needs to run.
///
/// The freeze arithmetic is the reason `couples.streak_freezes_spent` exists. The
/// walk is given the total the couple has *earned* — available plus spent — because
/// the budget has to be the same on every call or the same window evaluates
/// differently depending on how many times it has already been walked. The charge
/// is then only the part not already charged.
pub async fn recalculate(
    conn: &mut PgConnection,
    couple_id: Uuid,
    window_days: i64,
) -> Result<(i32, i32), ApiError> {
    let mut tx = conn.begin().await?;

    let couple = sqlx::query_as::<_, CoupleRow>(
        "SELECT id, name, invite_code, invite_expires_at, timezone, couple_xp, current_streak, longest_streak, streak_freezes_available, streak_freezes_spent, status, created_at FROM couples WHERE id = $1 FOR UPDATE",
    )
    .bind(couple_id)
    .fetch_optional(&mut *tx)
    .await
    .map_err(ApiError::from_pg)?
    .ok_or_else(|| ApiError::not_found("COUPLE_NOT_FOUND", "Couple not found"))?;

    let today = crate::services::tasks::today_in(&couple.timezone)?;
    let from = today - chrono::Duration::days(window_days);
    let days = day_counts(&mut *tx, couple_id, from, today).await?;

    let earned = couple.streak_freezes_available + couple.streak_freezes_spent;
    let (current, longest, spent_in_window) = evaluate_streak(&days, today, earned);
    let longest = longest.max(couple.longest_streak);

    // Recompute both spent and available from the earned budget so filling a past
    // gap restores the freeze that had been spent bridging it. Keeping `spent`
    // monotonic with `GREATEST` meant a retroactive completion never refunded the
    // freeze even though the gap no longer existed.
    // Trade-off: if an unbridged gap ever ages out of `window_days` (373d), its
    // freeze returns to `available`.
    let new_spent = spent_in_window;
    let new_available = (earned - new_spent).max(0);

    sqlx::query(
        r#"
        UPDATE couples
           SET current_streak = $2,
               longest_streak = $3,
               streak_freezes_available = $4,
               streak_freezes_spent = $5
         WHERE id = $1
        "#,
    )
    .bind(couple_id)
    .bind(current)
    .bind(longest)
    .bind(new_available)
    .bind(new_spent)
    .execute(&mut *tx)
    .await?;

    tx.commit().await?;

    Ok((current, longest))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn day(d: i64, total: i64, completed: i64, duo: i64) -> DayCounts {
        DayCounts {
            day: NaiveDate::from_ymd_opt(2026, 12, 1).unwrap() + chrono::Duration::days(d),
            total,
            completed,
            duo_completed: duo,
        }
    }

    #[test]
    fn a_duo_completion_alone_counts_the_day() {
        let d = day(0, 5, 1, 1);
        assert!(d.counts_towards_streak(), ">=1 duo task counts regardless of the 50% rule");
    }

    #[test]
    fn fifty_percent_of_daily_tasks_counts() {
        assert!(day(0, 4, 2, 0).counts_towards_streak());
        assert!(day(0, 2, 1, 0).counts_towards_streak());
        assert!(!day(0, 4, 1, 0).counts_towards_streak());
    }

    #[test]
    fn a_day_with_no_tasks_does_not_break_the_streak() {
        // Day 0 has nothing. Days -1 and -2 are counted.
        let days = vec![day(-1, 2, 2, 0), day(-2, 2, 2, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, _, _) = evaluate_streak(&days, today, 0);
        assert_eq!(current, 2, "a quiet day is not a break");
    }

    #[test]
    fn a_missed_day_with_a_freeze_is_preserved() {
        // Day -1 had tasks and nothing was done; a freeze bridges it.
        let days = vec![day(-1, 3, 0, 0), day(-2, 3, 3, 0), day(-3, 3, 3, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, _, freezes) = evaluate_streak(&days, today, 1);
        assert_eq!(current, 2, "the freeze bridges the gap so -2 and -3 still count");
        assert_eq!(freezes, 1);
    }

    #[test]
    fn a_missed_day_without_a_freeze_resets_to_zero() {
        let days = vec![day(-1, 3, 0, 0), day(-2, 3, 3, 0), day(-3, 3, 3, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, _, freezes) = evaluate_streak(&days, today, 0);
        assert_eq!(current, 0, "no freeze, so the gap breaks the streak");
        assert_eq!(freezes, 0);
    }

    #[test]
    fn consecutive_days_increment() {
        // TASK-010's first named case: every day counted extends the run by one.
        let days = vec![day(-1, 2, 2, 0), day(-2, 2, 2, 0), day(-3, 2, 2, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, longest, _) = evaluate_streak(&days, today, 0);
        assert_eq!(current, 3, "three counted days back to back");
        assert_eq!(longest, 3);

        // ...and today counts too, when it is counted.
        let days = vec![day(0, 2, 2, 0), day(-1, 2, 2, 0), day(-2, 2, 2, 0)];
        let (current, _, _) = evaluate_streak(&days, day(0, 0, 0, 0).day, 0);
        assert_eq!(current, 3, "today counts, not just yesterday");
    }

    #[test]
    fn a_run_is_broken_by_a_day_that_had_tasks_and_nothing_done() {
        let days = vec![day(-1, 2, 2, 0), day(-2, 3, 0, 0), day(-3, 2, 2, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, longest, _) = evaluate_streak(&days, today, 0);
        assert_eq!(current, 1, "only -1 survives the gap");
        assert_eq!(longest, 1, "and the longest run is broken too, not just the current one");
    }

    #[test]
    fn a_freeze_does_not_extend_a_streak_it_only_bridges() {
        // The freeze bridges the gap; it does not make the gap a counted day.
        let days = vec![day(-1, 3, 0, 0), day(-2, 3, 3, 0), day(-3, 3, 3, 0)];
        let today = day(0, 0, 0, 0).day;
        let (current, _, freezes) = evaluate_streak(&days, today, 5);
        assert_eq!(current, 2, "a budget of 5 spends 1, not 3");
        assert_eq!(freezes, 1);
    }

    #[test]
    fn the_longest_streak_never_exceeds_the_window_of_counted_days() {
        let days = vec![day(-1, 2, 2, 0), day(-2, 2, 2, 0), day(-3, 2, 2, 0)];
        let today = day(0, 0, 0, 0).day;
        let (_, longest, _) = evaluate_streak(&days, today, 0);
        assert_eq!(longest, 3);
    }
}

#[derive(Debug, Clone, Copy)]
pub struct FreezePurchase {
    pub points_balance: i32,
    pub streak_freezes_available: i32,
    pub current_streak: i32,
    pub longest_streak: i32,
}

/// `POST /v1/couples/me/streak-freeze` — buy one freeze with points.
///
/// REQ-006's other half. `streak_freezes_available` was, until this, a column
/// nothing wrote: it defaulted to 1 and the walk only ever spent it, so a couple
/// that missed a day had one bridge and then never again.
///
/// The member row is taken `FOR UPDATE` before the debit, for the same reason the
/// reward redemption does it: two purchases in flight would otherwise both read the
/// same balance and both spend it. The ledger entry and the inventory move are one
/// transaction (CON-002).
pub async fn buy_freeze(
    conn: &mut PgConnection,
    couple_id: Uuid,
    user_id: Uuid,
    cost: i32,
) -> Result<FreezePurchase, ApiError> {
    if cost <= 0 {
        return Err(ApiError::unprocessable("INVALID_FREEZE_COST", "A freeze must cost more than 0 points"));
    }

    let mut tx = conn.begin().await?;

    let balance: i32 = sqlx::query_scalar(
        "SELECT points_balance FROM couple_members WHERE couple_id = $1 AND user_id = $2 FOR UPDATE",
    )
    .bind(couple_id)
    .bind(user_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(|| ApiError::forbidden("NOT_A_MEMBER", "You are not a member of this couple"))?;

    if balance < cost {
        return Err(ApiError::conflict(
            "FREEZE_INSUFFICIENT_POINTS",
            format!("You have {balance} points, a streak freeze costs {cost}"),
        ));
    }

    // `reference_id` stays NULL: unlike a task award or a redemption there is no
    // row to point at, and a freeze purchase is not tied to a day. The reason is
    // what identifies it.
    crate::services::tasks::append_ledger_entry(
        &mut *tx,
        couple_id,
        user_id,
        -cost,
        PointReason::StreakFreeze,
        None,
    )
    .await?;

    sqlx::query(
        "UPDATE couples SET streak_freezes_available = streak_freezes_available + 1 WHERE id = $1",
    )
    .bind(couple_id)
    .execute(&mut *tx)
    .await?;

    tx.commit().await?;

    // Re-derive the streak so a freeze bought after a gap bridges it right away
    // and the returned inventory reflects any newly charged freeze.
    let (current_streak, longest_streak) = recalculate(conn, couple_id, 373).await?;
    let streak_freezes_available: i32 = sqlx::query_scalar(
        "SELECT streak_freezes_available FROM couples WHERE id = $1",
    )
    .bind(couple_id)
    .fetch_one(&mut *conn)
    .await?;

    Ok(FreezePurchase {
        points_balance: balance - cost,
        streak_freezes_available,
        current_streak,
        longest_streak,
    })
}
