//! `GET /v1/events/stream` — SSE (TASK-017).
//!
//! Filtered to the caller's couple server-side, so a client only ever sees events
//! meant for it and a dropped connection cannot leak another couple's nudges.

use crate::auth::AuthUser;
use crate::error::ApiError;
use crate::services::pairing;
use crate::state::AppState;
use axum::extract::State;
use axum::response::{IntoResponse, Response, Sse};
use axum::response::sse::{Event, KeepAlive};
use tokio_stream::StreamExt;
use tokio_stream::wrappers::BroadcastStream;

pub async fn stream(State(state): State<AppState>, user: AuthUser) -> Result<Response, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let couple_id = view.couple.id;
    let rx = state.events.subscribe();

    // `Sse` wants a `TryStream`, so `filter_map` would need an async closure
    // returning `Option<Result<..>>` for no reason. `filter` the event, then
    // `map` onto the wire format: two plain passes, same result.
    let stream = BroadcastStream::new(rx)
        .filter_map(|received| received.ok())
        .filter(move |event| event.couple_id() == couple_id)
        // `Sse` needs a `TryStream`, so the last step has to yield a `Result`.
        .map(|event| serde_json::to_string(&event).map(|payload| Event::default().event(event.name()).data(payload)));

    let sse = Sse::new(stream).keep_alive(KeepAlive::default());
    Ok(sse.into_response())
}
