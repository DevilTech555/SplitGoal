//! `GET /v1/calendar/summary?month=YYYY-MM`

use crate::auth::AuthUser;
use crate::error::ApiError;
use crate::models::*;
use crate::services::{calendar as svc, pairing};
use crate::state::AppState;
use axum::extract::{Query, State};
use axum::Json;
use chrono::Datelike;

#[derive(Debug, serde::Deserialize)]
pub struct SummaryQuery {
    pub month: Option<String>,
}

pub async fn summary(
    State(state): State<AppState>,
    user: AuthUser,
    Query(q): Query<SummaryQuery>,
) -> Result<Json<CalendarSummaryDto>, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let (year, month) = match &q.month {
        Some(raw) => {
            let mut parts = raw.split('-');
            let y: i32 = parts
                .next()
                .and_then(|s| s.parse().ok())
                .ok_or_else(|| ApiError::bad_request("INVALID_MONTH", format!("`{raw}` is not YYYY-MM")))?;
            let m: u32 = parts
                .next()
                .and_then(|s| s.parse().ok())
                .ok_or_else(|| ApiError::bad_request("INVALID_MONTH", format!("`{raw}` is not YYYY-MM")))?;
            if parts.next().is_some() {
                return Err(ApiError::bad_request("INVALID_MONTH", format!("`{raw}` is not YYYY-MM")));
            }
            if !(1970..=9999).contains(&y) {
                return Err(ApiError::bad_request("INVALID_MONTH", format!("year {y} is out of range (1970..=9999)")));
            }
            if !(1..=12).contains(&m) {
                return Err(ApiError::bad_request("INVALID_MONTH", format!("month {m} is out of range")));
            }
            (y, m)
        }
        None => {
            let today = tasks_today(&view.couple.timezone)?;
            (today.year(), today.month())
        }
    };

    let dto = svc::month_summary(&mut *conn, view.couple.id, year, month).await?;
    Ok(Json(dto))
}

fn tasks_today(tz: &str) -> Result<chrono::NaiveDate, ApiError> {
    crate::services::tasks::today_in(tz)
}
