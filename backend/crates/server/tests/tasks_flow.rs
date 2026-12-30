//! TASK-007 / TASK-008 / TASK-009, exercised end to end against a real Postgres.
//!
//! Everything before this point was gated on SQL that ran: migrations applied and
//! reverted, the seed byte-identical across two runs, a pairing trigger that
//! actually rejected a third member. Phases 2 and 3 are the first gated on
//! *behaviour*, and none of it is reachable from a unit test:
//!
//!   * REQ-002 / REQ-003's payout only exists once two completions land on the same
//!     instance in the right order, and `points_awarded` on the instance is a
//!     separate write from the ledger rows that carry the points (CON-002) — so a
//!     route can look right and leave the two disagreeing.
//!   * The `FOR UPDATE OF i` in `check_off` is load-bearing for duo 2/2. Drop it and
//!     nothing in a single-threaded test changes: two partners checking at once both
//!     read 1/2, both find `count < 2`, both return `Partial`, and the duo never
//!     completes. The `concurrent_partner_checks_settle_once` test is the only thing
//!     that can catch it.
//!   * TASK-008's zero-duplicates claim is about `UNIQUE (template_id,
//!     scheduled_date)` doing its job under a repeat read, which a pure-logic test
//!     of `scheduled_date_for` cannot reach.
//!
//! So this stands the *router* up in-process and talks to it: real EdDSA tokens
//! through the production verifier rather than a mock, which is what `AppState
//! ::with_verifier` and `common::auth::encode_claims` exist for.
//!
//! Needs a database. `SPLITGOAL_TEST_DATABASE_URL`, falling back to `DATABASE_URL`;
//! without one each test reports itself as skipped so `cargo test` stays green on a
//! machine with no stack up.
//!
//! The fixture is `#[path]`-included from `support/fixture.rs`, which it shares with
//! `rewards_flow.rs`.

#[path = "support/fixture.rs"]
mod fixture;

use chrono::Datelike;
use fixture::{couple_fixture, ledger_drift, pool, require_db};
use serde_json::{json, Value};
use sqlx::Row;
use uuid::Uuid;

// ---------------------------------------------------------------- the gates ---

/// TASK-007. REQ-002's `SPECIFIC_USER` only means anything if the assignee is in
/// the couple, and REQ-003's duo only means anything if both partners are on it —
/// so both are 422s, not a `NOT NULL` and a shrug.
#[tokio::test]
async fn template_assignment_gates() {
    let url = require_db("template_assignment_gates").await;
    let fx = couple_fixture(&url, "assign").await;
    let outsider = Uuid::now_v7();

    // SPECIFIC_USER naming someone who is not a member.
    let (status, body) = fx
        .call("POST", "/v1/tasks/templates", &fx.alice, json!({
            "title": "Outsider", "task_type": "SOLO",
            "assignee_mode": "SPECIFIC_USER", "assigned_user_id": outsider,
        }))
        .await;
    assert_eq!(status, 422, "foreign assignee: {body}");
    assert_eq!(body["error"]["code"], "ASSIGNEE_NOT_IN_COUPLE", "{body}");

    // SPECIFIC_USER naming nobody.
    let (status, body) = fx
        .call("POST", "/v1/tasks/templates", &fx.alice, json!({
            "title": "Nobody", "task_type": "SOLO", "assignee_mode": "SPECIFIC_USER",
        }))
        .await;
    assert_eq!(status, 422, "assignee-less specific: {body}");
    assert_eq!(body["error"]["code"], "MISSING_ASSIGNEE", "{body}");
