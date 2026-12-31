//! REQ-005 / TASK-012: the monthly summary.
//!
//! One aggregate query over `idx_instances_couple_date`, not a per-day round trip.
//! A future date is never `MISSED` — REQ-005's `NONE` covers it.

use crate::error::ApiError;
use crate::models::*;
use chrono::NaiveDate;
use sqlx::PgConnection;
use uuid::Uuid;

#[derive(Debug, Clone, sqlx::FromRow)]
struct DayAggregate {
    day: NaiveDate,
    total_tasks: i64,
    completed_tasks: i64,
    duo_completed: i64,
    points_earned: i64,
}

pub async fn month_summary(
    conn: &mut PgConnection,
    couple_id: Uuid,
    year: i32,
    month: u32,
) -> Result<CalendarSummaryDto, ApiError> {
    if !(1970..=9999).contains(&year) || !(1..=12).contains(&month) {
        return Err(ApiError::bad_request("INVALID_MONTH", format!("{year}-{month:02}")));
    }
    let first = NaiveDate::from_ymd_opt(year, month, 1)
        .ok_or_else(|| ApiError::bad_request("INVALID_MONTH", format!("{year}-{month:02}")))?;
    let next_month_start = if month == 12 {
        NaiveDate::from_ymd_opt(year + 1, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(year, month + 1, 1)
    }
    .ok_or_else(|| ApiError::bad_request("INVALID_MONTH", format!("{year}-{month:02}")))?;
    let last = next_month_start - chrono::Duration::days(1);

    let rows = sqlx::query_as::<_, DayAggregate>(
        r#"
        SELECT i.scheduled_date AS day,
               COUNT(*) AS total_tasks,
               COUNT(*) FILTER (WHERE i.status = 'COMPLETED') AS completed_tasks,
               COUNT(*) FILTER (WHERE i.status = 'COMPLETED' AND i.task_type = 'DUO') AS duo_completed,
               COALESCE(SUM(i.points_awarded), 0) AS points_earned
          FROM task_instances i
         WHERE i.couple_id = $1
           AND i.scheduled_date BETWEEN $2 AND $3
         GROUP BY i.scheduled_date
         ORDER BY i.scheduled_date
        "#,
    )
    .bind(couple_id)
    .bind(first)
    .bind(last)
    .fetch_all(&mut *conn)
    .await
    .map_err(ApiError::from_pg)?;

    let by_date: std::collections::HashMap<NaiveDate, DayAggregate> = rows.into_iter().map(|r| (r.day, r)).collect();
    let today = crate::services::tasks::today_in_couple(conn, couple_id).await?;

    let mut days = Vec::new();
    let mut cursor = first;
    while cursor <= last {
        let agg = by_date.get(&cursor);
        let (total, completed, duo, points) = match agg {
            Some(a) => (a.total_tasks, a.completed_tasks, a.duo_completed, a.points_earned),
            None => (0, 0, 0, 0),
        };

        let ratio = if total == 0 {
            0.0
        } else {
            ((completed as f64 / total as f64) * 10_000.0).round() / 10_000.0
        };

        let status = if total == 0 {
            "NONE"
        } else if completed >= total {
            "PERFECT"
        } else if completed > 0 {
            "PARTIAL"
        } else if cursor < today {
            "MISSED"
        } else {
            // A future (or current) day with nothing done is not a miss yet.
            "NONE"
        };

        days.push(CalendarDayDto {
            date: cursor.format("%Y-%m-%d").to_string(),
            total_tasks: total as i32,
            completed_tasks: completed as i32,
            duo_completed: duo as i32,
            completion_ratio: ratio,
            status: status.to_string(),
            points_earned: points as i32,
        });
        cursor += chrono::Duration::days(1);
    }

    Ok(CalendarSummaryDto { month: first.format("%Y-%m").to_string(), days })
}
