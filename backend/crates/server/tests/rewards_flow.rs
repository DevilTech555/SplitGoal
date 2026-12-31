//! REQ-007 (reward store) & REQ-006 (streak freeze purchase) integration tests
//! against a real migrated Postgres database.
//!
//! Shares `support/fixture.rs` via `#[path]`.

#[path = "support/fixture.rs"]
mod fixture;

use fixture::{couple_fixture, ledger_drift, mint, pool, require_db, Fixture, User};
use serde_json::{json, Value};
use uuid::Uuid;

// ----------------------------------------------------------------- helpers ----

async fn make_solo_and_check(fx: &Fixture, who: &User, title: &str, base_points: i32) {
    let (status, body) = fx
        .call(
            "POST",
            "/v1/tasks/templates",
            who,
            json!({
                "title": title,
                "task_type": "SOLO",
                "assignee_mode": "EITHER",
                "recurrence_type": "DAILY",
                "base_points": base_points
            }),
        )
        .await;
    assert_eq!(status, 201, "create solo template {title}: {body}");
    let template = body["id"].as_str().expect("template id").to_string();
    let instance = fx.instance_of(who, &template).await;

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{instance}/check"),
            who,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "check solo {title}: {body}");
}

async fn create_reward(fx: &Fixture, who: &User, title: &str, cost_points: i32) -> String {
    let (status, body) = fx
        .call(
            "POST",
            "/v1/rewards",
            who,
            json!({ "title": title, "cost_points": cost_points }),
        )
        .await;
    assert_eq!(status, 201, "create reward {title}: {body}");
    body["id"].as_str().expect("reward id").to_string()
}

async fn pair_second_couple(fx: &Fixture, tag: &str) -> (Uuid, User, User) {
    let carol_id = Uuid::now_v7();
    let dave_id = Uuid::now_v7();
    let carol = User {
        id: carol_id,
        token: mint(carol_id, &format!("t-{tag}-c")),
    };
    let dave = User {
        id: dave_id,
        token: mint(dave_id, &format!("t-{tag}-d")),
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
        assert_eq!(status, 200, "sync {}: {body}", who.id);
    }

    let (status, body) = fx
        .call(
            "POST",
            "/v1/couples",
            &carol,
            json!({ "name": format!("Peer {tag}") }),
        )
        .await;
    assert_eq!(status, 201, "create peer couple: {body}");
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
    assert_eq!(status, 200, "join peer couple: {body}");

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

// ------------------------------------------------------------------- tests ----

#[tokio::test]
async fn create_earn_redeem_idempotent_and_fulfill_flow() {
    let url = require_db("create_earn_redeem_idempotent_and_fulfill_flow").await;
    let fx = couple_fixture(&url, "rewards-flow").await;

    let reward_id = create_reward(&fx, &fx.alice, "Coffee date", 40).await;

    // Earn 50 points for Bob.
    make_solo_and_check(&fx, &fx.bob, "Laundry", 50).await;

    // Redeem with an idempotency UUID.
    let idem_key = Uuid::now_v7();
    let (status, first) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward_id}/redeem"),
            &fx.bob,
            json!({ "idempotency_key": idem_key }),
        )
        .await;
    assert_eq!(status, 201, "redeem: {first}");
    assert_eq!(first["status"], "PENDING", "{first}");
    assert_eq!(first["reward_cost_points"], 40, "{first}");
    let voucher_id = first["id"].as_str().expect("voucher id").to_string();

    // Balance debited from 50 -> 10, ledger agrees.
    let (balance, ledger) = ledger_drift(&url, fx.couple, fx.bob.id).await;
    assert_eq!((balance, ledger), (10, 10), "balance debited once");

    // Retry with the same idempotency_key returns the same voucher without double debit.
    let (status, retry) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward_id}/redeem"),
            &fx.bob,
            json!({ "idempotency_key": idem_key }),
        )
        .await;
    assert_eq!(status, 201, "idempotent retry: {retry}");
    assert_eq!(retry["id"], voucher_id, "same voucher returned on retry");
    let (balance, ledger) = ledger_drift(&url, fx.couple, fx.bob.id).await;
    assert_eq!((balance, ledger), (10, 10), "retry did not double-debit");

    // Redeemer cannot self-fulfill (422).
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/redemptions/{voucher_id}/fulfill"),
            &fx.bob,
            json!({}),
        )
        .await;
    assert_eq!(status, 422, "self-fulfill: {body}");
    assert_eq!(body["error"]["code"], "SELF_FULFILL", "{body}");

    // Partner fulfills -> 200 FULFILLED with fulfilled_at.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/redemptions/{voucher_id}/fulfill"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "partner fulfill: {body}");
    assert_eq!(body["status"], "FULFILLED", "{body}");
    assert!(body["fulfilled_at"].is_string(), "fulfilled_at set: {body}");

    // Double-fulfill returns 409.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/redemptions/{voucher_id}/fulfill"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 409, "double fulfill: {body}");
    assert_eq!(body["error"]["code"], "ALREADY_FULFILLED", "{body}");

    fx.teardown().await;
}

#[tokio::test]
async fn insufficient_points_returns_409() {
    let url = require_db("insufficient_points_returns_409").await;
    let fx = couple_fixture(&url, "rewards-low").await;

    let reward_id = create_reward(&fx, &fx.alice, "Dinner out", 60).await;
    make_solo_and_check(&fx, &fx.bob, "Sweep", 20).await;

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward_id}/redeem"),
            &fx.bob,
            json!({ "idempotency_key": Uuid::now_v7() }),
        )
        .await;
    assert_eq!(status, 409, "insufficient points: {body}");
    assert_eq!(body["error"]["code"], "REWARD_INSUFFICIENT_POINTS", "{body}");

    let (balance, ledger) = ledger_drift(&url, fx.couple, fx.bob.id).await;
    assert_eq!((balance, ledger), (20, 20), "balance unchanged after 409");

    fx.teardown().await;
}

#[tokio::test]
async fn cross_couple_idempotency_key_and_fulfill_isolation() {
    let url = require_db("cross_couple_idempotency_key_and_fulfill_isolation").await;
    let fx = couple_fixture(&url, "rewards-iso-1").await;
    let (peer_couple, carol, dave) = pair_second_couple(&fx, "rewards-iso-2").await;

    let reward_1 = create_reward(&fx, &fx.alice, "Massage", 25).await;
    let reward_2 = create_reward(&fx, &carol, "Movie night", 25).await;

    make_solo_and_check(&fx, &fx.bob, "Task A", 30).await;
    make_solo_and_check(&fx, &dave, "Task B", 30).await;

    // Both couples send the exact same idempotency UUID.
    let shared_key = Uuid::now_v7();
    let (status, v1) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward_1}/redeem"),
            &fx.bob,
            json!({ "idempotency_key": shared_key }),
        )
        .await;
    assert_eq!(status, 201, "couple 1 redeem: {v1}");
    let voucher_1 = v1["id"].as_str().expect("v1 id").to_string();

    let (status, v2) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward_2}/redeem"),
            &dave,
            json!({ "idempotency_key": shared_key }),
        )
        .await;
    assert_eq!(status, 201, "couple 2 redeem with same key: {v2}");
    let voucher_2 = v2["id"].as_str().expect("v2 id").to_string();

    assert_ne!(
        voucher_1, voucher_2,
        "idempotency keys must be scoped per couple"
    );

    // Non-member fulfill returns 403.
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/redemptions/{voucher_1}/fulfill"),
            &carol,
            json!({}),
        )
        .await;
    assert_eq!(status, 403, "cross-couple fulfill: {body}");
    assert_eq!(body["error"]["code"], "NOT_A_MEMBER", "{body}");

    // Ensure couple 1 voucher is still listed for couple 1 and untouched.
    let (status, list) = fx
        .call("GET", "/v1/rewards/redemptions", &fx.alice, Value::Null)
        .await;
    assert_eq!(status, 200, "list redemptions: {list}");
    assert_eq!(list[0]["id"], voucher_1, "{list}");
    assert_eq!(list[0]["status"], "PENDING", "{list}");

    cleanup_couple(&url, peer_couple, &[&carol, &dave]).await;
    fx.teardown().await;
}

#[tokio::test]
async fn streak_freeze_buy_flow() {
    let url = require_db("streak_freeze_buy_flow").await;
    let fx = couple_fixture(&url, "rewards-freeze").await;

    // Not enough points yet (freeze cost is 50 in fixture ServerConfig).
    let (status, body) = fx
        .call("POST", "/v1/couples/me/streak-freeze", &fx.alice, json!({}))
        .await;
    assert_eq!(status, 409, "freeze without points: {body}");
    assert_eq!(body["error"]["code"], "FREEZE_INSUFFICIENT_POINTS", "{body}");

    let initial_freezes: i32 =
        sqlx::query_scalar("SELECT streak_freezes_available FROM couples WHERE id = $1")
            .bind(fx.couple)
            .fetch_one(&pool(&url))
            .await
            .expect("initial freezes");

    make_solo_and_check(&fx, &fx.alice, "Deep clean", 60).await;

    let (status, body) = fx
        .call("POST", "/v1/couples/me/streak-freeze", &fx.alice, json!({}))
        .await;
    assert_eq!(status, 200, "buy freeze: {body}");
    assert_eq!(body["points_balance"], 10, "{body}");
    assert_eq!(body["freeze_cost"], 50, "{body}");
    assert_eq!(
        body["streak_freezes_available"],
        initial_freezes + 1,
        "{body}"
    );

    let (balance, ledger) = ledger_drift(&url, fx.couple, fx.alice.id).await;
    assert_eq!((balance, ledger), (10, 10), "ledger matches balance after freeze");

    let freeze_rows: i64 = sqlx::query_scalar(
        "SELECT COUNT(*) FROM point_transactions WHERE couple_id = $1 AND user_id = $2 AND reason = 'STREAK_FREEZE'",
    )
    .bind(fx.couple)
    .bind(fx.alice.id)
    .fetch_one(&pool(&url))
    .await
    .expect("count freeze ledger rows");
    assert_eq!(freeze_rows, 1, "one STREAK_FREEZE ledger row");

    fx.teardown().await;
}
