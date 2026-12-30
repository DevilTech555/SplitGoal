//! SplitGoal backend.
//!
//! Axum HTTP + SSE over PostgreSQL. Auth is delegated to the sibling
//! `auth_service`: SplitGoal verifies the EdDSA access token and takes `sub` as the
//! user id (CON-001). The token contract lives in `common::auth`.
//!
//! Layout:
//! * [`config`]    — environment.
//! * [`error`]     — [`ApiError`] and the `{"error":{code,message}}` envelope.
//! * [`models`]    — sqlx row types and wire DTOs.
//! * [`auth`]      — [`AuthUser`] extractor and [`AuthGuardState`].
//! * [`state`]     — [`AppState`]: pool, config, auth, event bus.
//! * [`events`]    — in-process SSE fan-out.
//! * `services::`  — the domain. [`services::tasks`] holds check/uncheck and the
//!   points ledger; the rest are one file per concern.
//! * `routes::`    — one file per resource, thin over the services.

pub mod auth;
pub mod config;
pub mod error;
pub mod events;
pub mod models;
pub mod routes;
pub mod services;
pub mod state;

pub use error::ApiError;
pub use state::AppState;
