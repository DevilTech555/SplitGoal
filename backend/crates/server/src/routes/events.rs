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
use tokio_stream::wrappers::errors::BroadcastStreamRecvError;

pub async fn stream(State(state): State<AppState>, user: AuthUser) -> Result<Response, ApiError> {
    let mut conn = state.pool.acquire().await?;

    let view = pairing::couple_for_user(&mut *conn, user.user_id)
        .await?
        .ok_or_else(|| ApiError::not_found("NO_COUPLE", "You are not in a couple yet"))?;

    let couple_id = view.couple.id;
    let rx = state.events.subscribe();

    // `Sse` wants a `TryStream` yielding `Result<Event, _>`. When a slow consumer
    // falls behind the broadcast buffer, log the gap and emit a synthetic `RESYNC`
    // event so the client knows to re-fetch state instead of silently losing updates.
    let stream = BroadcastStream::new(rx).filter_map(move |received| match received {
        Ok(event) if event.couple_id() == couple_id => Some(
            serde_json::to_string(&event)
                .map(|payload| Event::default().event(event.name()).data(payload)),
        ),
        Ok(_) => None,
        Err(BroadcastStreamRecvError::Lagged(skipped)) => {
            tracing::warn!(
                couple_id = %couple_id,
                skipped,
                "SSE consumer lagged behind broadcast buffer; emitting RESYNC"
            );
            let payload = serde_json::json!({
                "type": "RESYNC",
                "couple_id": couple_id,
                "skipped": skipped,
            });
            Some(Ok(Event::default().event("RESYNC").data(payload.to_string())))
        }
    });

    let sse = Sse::new(stream).keep_alive(KeepAlive::default());
    Ok(sse.into_response())
}
