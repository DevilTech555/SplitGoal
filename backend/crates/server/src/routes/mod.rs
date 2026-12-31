//! Router assembly.
//!
//! Everything under `/v1` sits behind the auth guard; `/v1/health/auth` is inside
//! it on purpose (TASK-002's gate is 401 without a token, 200 with one).

use crate::auth::{health_auth, AuthGuardState};
use crate::state::AppState;
use axum::extract::Request;
use axum::response::Response;
use axum::routing::{get, patch, post};
use axum::Router;
use tower::{Layer, Service};
use std::sync::Arc;

pub mod calendar;
pub mod couples;
pub mod events;
pub mod rewards;
pub mod tasks;
pub mod users;

/// Stashes the auth guard in the request extensions, where the `AuthUser`
/// extractor reads it.
///
/// A hand-rolled `Layer`/`Service` pair rather than `middleware::from_fn`:
/// `from_fn`'s state is only reachable through the request, and a `Layer` that
/// closes over the guard gets it without a second extension round-trip.
#[derive(Clone)]
struct AuthGuardLayer {
    guard: AuthGuardState,
}

impl<S> Layer<S> for AuthGuardLayer
where
    S: Service<Request, Response = Response> + Clone + Send + Sync + 'static,
    S::Future: Send + 'static,
{
    type Service = AuthGuardService<S>;

    fn layer(&self, inner: S) -> Self::Service {
        AuthGuardService { inner, guard: self.guard.clone() }
    }
}

#[derive(Clone)]
struct AuthGuardService<S> {
    inner: S,
    guard: AuthGuardState,
}

impl<S> Service<Request> for AuthGuardService<S>
where
    S: Service<Request, Response = Response> + Clone + Send + Sync + 'static,
    S::Future: Send + 'static,
{
    type Response = Response;
    type Error = S::Error;
    type Future = std::pin::Pin<Box<dyn std::future::Future<Output = Result<Response, S::Error>> + Send>>;

    fn poll_ready(&mut self, cx: &mut std::task::Context<'_>) -> std::task::Poll<Result<(), Self::Error>> {
        self.inner.poll_ready(cx)
    }

    fn call(&mut self, mut req: Request) -> Self::Future {
        req.extensions_mut().insert(self.guard.clone());
        // `clone()` before the await: `call` takes `&mut self`, and the inner
        // service is only borrowed for the duration of this one request.
        let mut inner = self.inner.clone();
        Box::pin(async move { inner.call(req).await })
    }
}

pub fn router(state: Arc<AppState>) -> Router {
    // The state is pinned with an ascription *before* `.layer()` runs. Without it
    // the compiler back-infers the state from the `Layer<S>` impl, which is
    // satisfied by anything that looks like a request service, and every
    // `State<AppState>` handler turns into a mismatch.
    let api: Router<AppState> = Router::new()
        // --- auth / users -------------------------------------------------
        .route("/v1/health/auth", get(health_auth))
        .route("/v1/users/sync", post(users::sync))
        .route("/v1/users/me", get(users::me))
        // --- pairing ------------------------------------------------------
        .route("/v1/couples", post(couples::create))
        .route("/v1/couples/join", post(couples::join))
        .route("/v1/couples/me", get(couples::me).patch(couples::update))
        .route("/v1/couples/me/streak-freeze", post(couples::buy_freeze))
        // --- tasks ---------------------------------------------------------
        .route("/v1/tasks/templates", post(tasks::create_template))
        .route("/v1/tasks/templates/{id}", patch(tasks::update_template))
        .route("/v1/tasks/daily", get(tasks::daily))
        .route("/v1/tasks/instances/{id}/check", post(tasks::check))
        .route("/v1/tasks/instances/{id}/uncheck", post(tasks::uncheck))
        .route("/v1/tasks/instances/{id}/nudge", post(tasks::nudge))
        // --- calendar ------------------------------------------------------
        .route("/v1/calendar/summary", get(calendar::summary))
        // --- rewards -------------------------------------------------------
        .route("/v1/rewards", get(rewards::list).post(rewards::create))
        .route("/v1/rewards/redemptions", get(rewards::list_redemptions))
        .route("/v1/rewards/{id}/redeem", post(rewards::redeem))
        .route("/v1/rewards/redemptions/{id}/fulfill", post(rewards::fulfill))
        // --- realtime / liveness -------------------------------------------
        .route("/v1/events/stream", get(events::stream))
        .route("/health", get(|| async { axum::Json(serde_json::json!({ "status": "ok" })) }));

    api.layer(AuthGuardLayer { guard: (*state.auth).clone() })
        .layer(common::middleware::trace_layer())
        .layer(common::middleware::propagate_request_id_layer())
        .layer(common::middleware::set_request_id_layer())
        .layer(common::middleware::cors_layer())
        .with_state((*state).clone())
}
