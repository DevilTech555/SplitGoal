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
use fixture::{couple_fixture, ledger_drift, mint, pool, require_db, User};
use serde_json::json;
use uuid::Uuid;

// ---------------------------------------------------------------- helpers ----

fn iso_weekday(date: chrono::NaiveDate) -> i16 {
    match date.weekday() {
        chrono::Weekday::Mon => 0,
        chrono::Weekday::Tue => 1,
        chrono::Weekday::Wed => 2,
        chrono::Weekday::Thu => 3,
        chrono::Weekday::Fri => 4,
        chrono::Weekday::Sat => 5,
        chrono::Weekday::Sun => 6,
    }
}

async fn make_outsider_couple(fx: &fixture::Fixture, tag: &str) -> (Uuid, User, User) {
    let c_id = Uuid::now_v7();
    let d_id = Uuid::now_v7();
    let carol = User {
        id: c_id,
        token: mint(c_id, &format!("t-{tag}-c")),
    };
    let dave = User {
        id: d_id,
        token: mint(d_id, &format!("t-{tag}-d")),
    };

    for who in [&carol, &dave] {
        let (status, body) = fx
            .call(
                "POST",
                "/v1/users/sync",
                who,
                json!({ "display_name": who.id.to_string() }),
            )
            .await;
        assert_eq!(status, 200, "sync outsider: {body}");
    }

    let (status, body) = fx
        .call(
            "POST",
            "/v1/couples",
            &carol,
            json!({ "name": format!("Outsider {tag}") }),
        )
        .await;
    assert_eq!(status, 201, "create outsider couple: {body}");
    let couple: Uuid = body["id"].as_str().expect("couple id").parse().expect("uuid");
    let code = body["invite_code"].as_str().expect("invite_code").to_string();

    let (status, body) = fx
        .call(
            "POST",
            "/v1/couples/join",
            &dave,
            json!({ "invite_code": code }),
        )
        .await;
    assert_eq!(status, 200, "join outsider couple: {body}");

    (couple, carol, dave)
}

async fn cleanup_couple(url: &str, couple: Uuid, users: &[&User]) {
    let p = pool(url);
    sqlx::query("DELETE FROM couples WHERE id = $1")
        .bind(couple)
        .execute(&p)
        .await
        .ok();
    for u in users {
        sqlx::query("DELETE FROM users WHERE id = $1")
            .bind(u.id)
            .execute(&p)
            .await
            .ok();
    }
}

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
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Outsider", "task_type": "SOLO",
                "assignee_mode": "SPECIFIC_USER", "assigned_user_id": outsider,
            }),
        )
        .await;
    assert_eq!(status, 422, "foreign assignee: {body}");
    assert_eq!(body["error"]["code"], "ASSIGNEE_NOT_IN_COUPLE", "{body}");

    // SPECIFIC_USER naming nobody.
    let (status, body) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Nobody", "task_type": "SOLO", "assignee_mode": "SPECIFIC_USER",
            }),
        )
        .await;
    assert_eq!(status, 422, "assignee-less specific: {body}");
    assert_eq!(body["error"]["code"], "MISSING_ASSIGNEE", "{body}");

    // DUO without BOTH.
    let (status, body) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Half duo", "task_type": "DUO", "assignee_mode": "EITHER",
            }),
        )
        .await;
    assert_eq!(status, 422, "duo non-both: {body}");
    assert_eq!(body["error"]["code"], "DUO_REQUIRES_BOTH", "{body}");

    // Valid DAILY, WEEKLY, and ONE_OFF templates.
    let today_wd = iso_weekday(chrono::Utc::now().date_naive());
    let other_wd = (today_wd + 1) % 7;

    let (status, daily_tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Daily Stretch", "task_type": "SOLO",
                "recurrence_type": "DAILY", "base_points": 10
            }),
        )
        .await;
    assert_eq!(status, 201, "daily tpl: {daily_tpl}");
    let daily_id = daily_tpl["id"].as_str().expect("id").to_string();

    let (status, weekly_due) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Weekly Due Today", "task_type": "SOLO",
                "recurrence_type": "WEEKLY", "recurrence_days": [today_wd], "base_points": 15
            }),
        )
        .await;
    assert_eq!(status, 201, "weekly due: {weekly_due}");
    let weekly_due_id = weekly_due["id"].as_str().expect("id").to_string();

    let (status, weekly_skip) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Weekly Not Today", "task_type": "SOLO",
                "recurrence_type": "WEEKLY", "recurrence_days": [other_wd], "base_points": 15
            }),
        )
        .await;
    assert_eq!(status, 201, "weekly skip: {weekly_skip}");
    let weekly_skip_id = weekly_skip["id"].as_str().expect("id").to_string();

    let (status, one_off_tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "One Off Today", "task_type": "SOLO",
                "recurrence_type": "ONE_OFF", "base_points": 20
            }),
        )
        .await;
    assert_eq!(status, 201, "one-off tpl: {one_off_tpl}");
    let one_off_id = one_off_tpl["id"].as_str().expect("id").to_string();

    // Repeat daily reads are idempotent and materialize only due templates.
    let d1 = fx.daily(&fx.alice).await;
    let d2 = fx.daily(&fx.alice).await;
    assert_eq!(d1.len(), 3, "daily + weekly_due + one_off materialized: {d1:?}");
    assert_eq!(d2.len(), 3, "no duplicates on repeat read");
    assert!(d1.contains_key(&daily_id));
    assert!(d1.contains_key(&weekly_due_id));
    assert!(d1.contains_key(&one_off_id));
    assert!(!d1.contains_key(&weekly_skip_id));
    assert_eq!(d1[&daily_id]["instance_id"], d2[&daily_id]["instance_id"]);

    let row_count: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM task_instances WHERE couple_id = $1")
            .bind(fx.couple)
            .fetch_one(&pool(&url))
            .await
            .expect("instance count");
    assert_eq!(row_count, 3, "UNIQUE(template_id, scheduled_date) prevented duplicates");

    fx.teardown().await;
}

#[tokio::test]
async fn solo_check_and_uncheck_keep_ledger_exact() {
    let url = require_db("solo_check_and_uncheck_keep_ledger_exact").await;
    let fx = couple_fixture(&url, "solo-flow").await;

    let (status, tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Water plants", "task_type": "SOLO",
                "assignee_mode": "EITHER", "base_points": 15
            }),
        )
        .await;
    assert_eq!(status, 201, "tpl: {tpl}");
    let instance = fx.instance_of(&fx.alice, tpl["id"].as_str().unwrap()).await;

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "check: {body}");
    assert_eq!(body["status"], "COMPLETED");
    assert_eq!(body["points_awarded"], 15);
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (15, 15));

    // Repeat check is a no-op.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "repeat check: {body}");
    assert_eq!(body["noop"], true);
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (15, 15));

    // Uncheck reverses ledger entry and resets instance status.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/uncheck"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "uncheck: {body}");
    assert_eq!(body["status"], "PENDING");
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (0, 0));

    fx.teardown().await;
}

#[tokio::test]
async fn duo_check_pays_multiplier_and_uncheck_reverts_to_partial() {
    let url = require_db("duo_check_pays_multiplier_and_uncheck_reverts_to_partial").await;
    let fx = couple_fixture(&url, "duo-flow").await;

    let (status, tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Evening walk", "task_type": "DUO",
                "assignee_mode": "BOTH", "base_points": 20
            }),
        )
        .await;
    assert_eq!(status, 201, "duo tpl: {tpl}");
    let tpl_id = tpl["id"].as_str().unwrap().to_string();
    let instance = fx.instance_of(&fx.alice, &tpl_id).await;

    // 1/2 -> PARTIAL, 0 points.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "duo 1/2: {body}");
    assert_eq!(body["status"], "PARTIAL");
    assert_eq!(body["points_awarded"], 0);
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (0, 0));
    assert_eq!(ledger_drift(&url, fx.couple, fx.bob.id).await, (0, 0));

    // 2/2 -> COMPLETED, 1.5x (30) paid to EACH partner.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.bob,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "duo 2/2: {body}");
    assert_eq!(body["status"], "COMPLETED");
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (30, 30));
    assert_eq!(ledger_drift(&url, fx.couple, fx.bob.id).await, (30, 30));

    let awarded: i32 = sqlx::query_scalar("SELECT points_awarded FROM task_instances WHERE id = $1::UUID")
        .bind(&instance)
        .fetch_one(&pool(&url))
        .await
        .expect("points_awarded");
    assert_eq!(awarded, 60, "total instance payout matches ledger sum");

    // Uncheck by Alice reverts to PARTIAL, clears points_awarded, refunds Alice.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/uncheck"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "duo uncheck: {body}");
    assert_eq!(body["status"], "PARTIAL");
    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (0, 0));
    assert_eq!(ledger_drift(&url, fx.couple, fx.bob.id).await, (30, 30));

    let daily = fx.daily(&fx.bob).await;
    assert_eq!(daily[&tpl_id]["status"], "PARTIAL");
    assert_eq!(daily[&tpl_id]["points_awarded"], 0);

    fx.teardown().await;
}

#[tokio::test]
async fn concurrent_partner_checks_settle_once() {
    let url = require_db("concurrent_partner_checks_settle_once").await;
    let fx = couple_fixture(&url, "duo-race").await;

    let (status, tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Sync stretch", "task_type": "DUO",
                "assignee_mode": "BOTH", "base_points": 20
            }),
        )
        .await;
    assert_eq!(status, 201, "duo tpl: {tpl}");
    let instance = fx.instance_of(&fx.alice, tpl["id"].as_str().unwrap()).await;
    let path = format!("/v1/tasks/instances/{instance}/check");

    let (r1, r2) = tokio::join!(
        fx.call("POST", &path, &fx.alice, json!({})),
        fx.call("POST", &path, &fx.bob, json!({})),
    );
    assert_eq!(r1.0, 200, "alice check: {:?}", r1.1);
    assert_eq!(r2.0, 200, "bob check: {:?}", r2.1);

    assert_eq!(ledger_drift(&url, fx.couple, fx.alice.id).await, (30, 30));
    assert_eq!(ledger_drift(&url, fx.couple, fx.bob.id).await, (30, 30));

    let status_db: String =
        sqlx::query_scalar("SELECT status FROM task_instances WHERE id = $1::UUID")
            .bind(&instance)
            .fetch_one(&pool(&url))
            .await
            .expect("status");
    assert_eq!(status_db, "COMPLETED");

    fx.teardown().await;
}

#[tokio::test]
async fn nudge_requires_partial_enforces_cooldown_and_blocks_outsiders() {
    let url = require_db("nudge_requires_partial_enforces_cooldown_and_blocks_outsiders").await;
    let fx = couple_fixture(&url, "nudge-idor").await;
    let (peer_couple, carol, dave) = make_outsider_couple(&fx, "nudge-idor-out").await;

    let (status, tpl) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            &fx.alice,
            json!({
                "title": "Cook dinner", "task_type": "DUO",
                "assignee_mode": "BOTH", "base_points": 20
            }),
        )
        .await;
    assert_eq!(status, 201, "duo tpl: {tpl}");
    let instance = fx.instance_of(&fx.alice, tpl["id"].as_str().unwrap()).await;
    let nudge_path = format!("/v1/tasks/instances/{instance}/nudge");

    // PENDING cannot be nudged -> 422 NOT_PARTIAL.
    let (status, body) = fx.call("POST", &nudge_path, &fx.bob, json!({})).await;
    assert_eq!(status, 422, "pending nudge: {body}");
    assert_eq!(body["error"]["code"], "NOT_PARTIAL", "{body}");

    // Cross-couple IDOR on nudge before Alice checks -> 403 NOT_A_MEMBER (does not leak status).
    let (status, body) = fx.call("POST", &nudge_path, &carol, json!({})).await;
    assert_eq!(status, 403, "outsider nudge: {body}");
    assert_eq!(body["error"]["code"], "NOT_A_MEMBER", "{body}");

    // Cross-couple IDOR on uncheck -> 403 NOT_A_MEMBER.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/uncheck"),
            &carol,
            json!({}),
        )
        .await;
    assert_eq!(status, 403, "outsider uncheck: {body}");
    assert_eq!(body["error"]["code"], "NOT_A_MEMBER", "{body}");

    // Alice checks -> PARTIAL.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "alice check: {body}");
    assert_eq!(body["status"], "PARTIAL");

    // First nudge on PARTIAL succeeds (204).
    let (status, _) = fx
        .call("POST", &nudge_path, &fx.alice, json!({ "message": "your turn!" }))
        .await;
    assert_eq!(status, 204, "first nudge");

    // Second nudge inside 4h cooldown returns 409 NUDGE_TOO_SOON.
    let (status, body) = fx
        .call("POST", &nudge_path, &fx.alice, json!({ "message": "again" }))
        .await;
    assert_eq!(status, 409, "cooldown nudge: {body}");
    assert_eq!(body["error"]["code"], "NUDGE_TOO_SOON", "{body}");

    // Once completed, nudge is rejected with 422 NOT_PARTIAL.
    let (status, _) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            &fx.bob,
            json!({}),
        )
        .await;
    assert_eq!(status, 200);
    let (status, body) = fx.call("POST", &nudge_path, &fx.alice, json!({})).await;
    assert_eq!(status, 422, "completed nudge: {body}");
    assert_eq!(body["error"]["code"], "NOT_PARTIAL", "{body}");

    cleanup_couple(&url, peer_couple, &[&carol, &dave]).await;
    fx.teardown().await;
}
