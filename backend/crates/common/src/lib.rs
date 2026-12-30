//! SplitGoal's shared backend primitives.
//!
//! Vendored from `/mnt/i/Projects/auth_service/servers_rust/crates/common` — the
//! crate every auth_server-family service pulls in to agree on one token contract,
//! one pool configuration, and one migration runner — trimmed to what SplitGoal
//! actually uses (no Redis-backed rate limiter, no QR helper).
//!
//! * [`auth`] — stateless Ed25519 access-token verification against the auth
//!   server's public key, plus the SplitGoal audience policy on top.
//! * [`config`] — `.env` discovery and small env helpers.
//! * [`db`] — `PgPool` construction with auto-create-database for local dev.
//! * [`migrations`] — hand-rolled up/down migration runner.
//! * [`middleware`] — CORS, request-id, and tracing layers.

pub mod auth;
pub mod config;
pub mod db;
pub mod middleware;
pub mod migrations;