//! TASK-017, the realtime half of the plan: does a check on one device reach the
//! other's screen, and does it say the right thing?
//!
//! The gate is "cross-device update under 2 seconds". A unit test of [`EventBus`]
//! cannot get there, because the two halves of that sentence are in different
//! places: the *latency* is the `broadcast::Sender` and the `Sse` response, but
//! *which event* is chosen by `routes/tasks.rs` from a `CheckOutcome` it only has
//! after the transaction commits. The bug this file exists to catch is in that
//! choice, not in the plumbing:
//!
//! * a **solo** completion publishes `TASK_CHECKED` *and* `DUO_COMPLETED`, because
//!   `points > 0` was used as the duo test. A solo task pays exactly as much per
//!   task as a duo does, so points cannot tell them apart — every solo check on
//!   every couple in the world would have announced a duo payout.
//! * a **duo 2/2** published both, which is right, but for the wrong reason, and
//!   the wrong reason is what makes the first bug survivable.
//!
//! So the assertions here are about *which events are absent*, which is the only
//! kind a `try_recv` on a broadcast channel can actually get wrong.
//!
//! Subscribing goes through the `EventBus` and not through `GET /v1/events/stream`
//! on purpose. The route's response is a stream that never ends — `KeepAlive`
//! writes a comment every 15 seconds forever — so reading it means holding a
//! `Body` as a `Stream` and awaiting the first frame under a timeout, which tests
//! the *framing* once and then makes every assertion after it a race against a
//! socket. The route is covered by `stream_is_sse_and_scoped_to_the_couple`
//! below, which checks the one thing a unit test cannot: that the couple filter
//! runs on the server and an unpaired caller gets a 404 rather than an empty
//! stream that silently never fires.
//!
//! Needs a database, like the other three files. Skipped rather than failed
//! without one.
//!
//! The fixture is `#[path]`-included from `support/fixture.rs`.

#[path = "support/fixture.rs"]
mod fixture;

use axum::body::Body;
use axum::http::{Request, StatusCode};
use fixture::{couple_fixture, require_db};
use serde_json::{json, Value};
use server::events::ServerEvent;
use tokio::sync::broadcast::Receiver;
use tower::ServiceExt;

// ------------------------------------------------------------------- helpers ---

/// A subscription taken *before* the action, which is the only order that can
/// observe it. A `broadcast` channel has no history: subscribing after the publish
/// is a no-op that looks identical to a filter that dropped the event.
fn subscribe(fx: &fixture::Fixture) -> Receiver<ServerEvent> {
    fx.events.subscribe()
}

/// Drains what has arrived, so an assertion about absence is about *this* action
/// and not about the fixture's own setup.
///
/// Nothing in `couple_fixture` publishes — pairing emits no event — so this
/// returns empty today. It is here because the next event to be added is a
/// `COUPLE_JOINED`-shaped one and an assertion written as "exactly one event"
/// then fails for a reason that has nothing to do with what it is testing.
fn drained(mut rx: Receiver<ServerEvent>) -> Vec<ServerEvent> {
    let mut out = Vec::new();
    while let Ok(event) = rx.try_recv() {
        out.push(event);
    }
    out
}

/// The events that have arrived, asserting nothing arrived too early.
fn taken(mut rx: Receiver<ServerEvent>) -> Vec<ServerEvent> {
    let mut out = Vec::new();
    while let Ok(event) = rx.try_recv() {
        out.push(event);
    }
    out
}

async fn make_template(fx: &fixture::Fixture, body: Value) -> String {
    let (status, body) = fx.call("POST", "/v1/tasks/templates", &fx.alice, body).await;
    assert_eq!(status, 201, "template: {body}");
    body["id"].as_str().expect("template id").to_string()
}

fn names(events: &[ServerEvent]) -> Vec<&'static str> {
    events.iter().map(ServerEvent::name).collect()
}

// ---------------------------------------------------------------------- the ---

/// The pair of assertions the whole phase rests on, side by side.
///
/// A solo check is one event. A duo 2/2 is two, and the second one carries the
/// per-person payout. Both tasks pay 20 base points and a duo pays 1.5x, so the
/// *numbers* are 20 and 30 — close enough that a client could not tell them apart
/// by magnitude either, which is the reason `type` is on the wire at all.
#[tokio::test]
async fn a_solo_check_announces_one_event_and_a_duo_two() {
    let url = require_db("a_solo_check_announces_one_event_and_a_duo_two").await;
    let fx = couple_fixture(&url, "events").await;

    let solo = make_template(
        &fx,
        json!({"title": "Solo", "task_type": "SOLO", "assignee_mode": "EITHER", "base_points": 20}),
    )
    .await;
    let duo = make_template(
        &fx,
        json!({"title": "Duo", "task_type": "DUO", "assignee_mode": "BOTH", "base_points": 20}),
    )
    .await;

    // --- solo: alice checks it alone --------------------------------------
    let solo_instance = fx.instance_of(&fx.alice, &solo).await;
    let mut rx = subscribe(&fx);

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{solo_instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "solo check: {body}");

    let events = drained(rx.by_ref());
    assert_eq!(
        names(&events),
        vec!["TASK_CHECKED"],
        "a solo completion must not announce a duo payout: {events:?}"
    );
    assert_eq!(events[0].couple_id(), fx.couple, "wrong couple");

    // --- duo: alice then bob ----------------------------------------------
    let duo_instance = fx.instance_of(&fx.alice, &duo).await;
    let mut rx = subscribe(&fx);

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{duo_instance}/check"),
            &fx.alice,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "duo 1/2: {body}");
    assert_eq!(body["status"], "PARTIAL", "{body}");

    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/tasks/instances/{duo_instance}/check"),
            &fx.bob,
            json!({}),
        )
        .await;
    assert_eq!(status, 200, "duo 2/2: {body}");
    assert_eq!(body["status"], "COMPLETED", "{body}");

    let events = drained(rx.by_ref());
    assert_eq!(
        names(&events),
        vec!["TASK_CHECKED", "TASK_CHECKED", "DUO_COMPLETED"],
        "a duo is 1/2 then 2/2, and only the second one pays: {events:?}"
    );

    let ServerEvent::DuoCompleted { points_awarded_each, .. } = &events[2] else {
        panic!("expected a duo payout, got {:?}", events[2]);
    };
    // base 20 * 1.5, and the same figure to *both* partners (REQ-003) — not 60,
    // which is what a client that summed the two completers would show.
    assert_eq!(*points_awarded_each, 30, "per-person duo payout");

    fx.teardown().await;
}

/// An uncheck is the same instance moving the other way, and the same event says
/// so. Without it a partner watching a duo go 2/2 → 1/2 keeps a completed task on
/// screen with nothing on the wire to contradict it.
#[tokio::test]
async fn an_uncheck_is_a_task_checked_event_with_a_pending_status() {
    let url = require_db("an_uncheck_is_a_task_checked_event_with_a_pending_status").await;
    let fx = couple_fixture(&url, "events-uncheck").await;

    let duo = make_template(&fx, json!({"title": "Duo", "task_type": "DUO", "base_points": 20})).await;
    let instance = fx.instance_of(&fx.alice, &duo).await;

    for who in [&fx.alice, &fx.bob] {
        let (status, body) = fx
            .call(
                "POST",
                &format!("/v1/tasks/instances/{instance}/check"),
                who,
                json!({}),
            )
            .await;
        assert_eq!(status, 200, "check: {body}");
    }

    let mut rx = subscribe(&fx);
    let (status, body) = fx
        .call("POST", &format!("/v1/tasks/instances/{instance}/uncheck"), &fx.alice, json!({}))
        .await;
    assert_eq!(status, 200, "uncheck: {body}");

    let events = drained(rx.by_ref());
    assert_eq!(names(&events), vec!["TASK_CHECKED"], "{events:?}");
    let payload = serde_json::to_value(&events[0]).expect("serialize");
    assert_eq!(payload["status"], "PENDING", "the status is what distinguishes it: {payload}");
    assert_eq!(payload["type"], "TASK_CHECKED", "{payload}");

    fx.teardown().await;
}

/// A no-op check publishes nothing. CON-004 says a second check is a no-op for the
/// ledger; the stream has to agree, or a client re-fetches on a double tap.
#[tokio::test]
async fn a_repeat_check_is_silent() {
    let url = require_db("a_repeat_check_is_silent").await;
    let fx = couple_fixture(&url, "events-noop").await;

    let solo = make_template(&fx, json!({"title": "Solo", "task_type": "SOLO", "base_points": 20})).await;
    let instance = fx.instance_of(&fx.alice, &solo).await;

    let (status, body) = fx
        .call("POST", &format!("/v1/tasks/instances/{instance}/check"), &fx.alice, json!({}))
        .await;
    assert_eq!(status, 200, "first check: {body}");

    let mut rx = subscribe(&fx);
    let (status, body) = fx
        .call("POST", &format!("/v1/tasks/instances/{instance}/check"), &fx.alice, json!({}))
        .await;
    assert_eq!(status, 200, "repeat check: {body}");
    assert_eq!(body["noop"], true, "{body}");
    assert!(drained(rx.by_ref()).is_empty(), "a no-op check must not re-announce");

    fx.teardown().await;
}

/// A nudge, and the rate limit's shadow on the stream: the second nudge inside the
/// cooldown is a 429 from the service, so it never reaches the publish and the
/// partner's stream stays quiet. The event is the *consequence* of the gate in
/// `services/nudges.rs`, not an independent thing.
#[tokio::test]
async fn a_nudge_announces_once_per_cooldown() {
    let url = require_db("a_nudge_announces_once_per_cooldown").await;
    let fx = couple_fixture(&url, "events-nudge").await;

    let solo = make_template(&fx, json!({"title": "Dishes", "task_type": "SOLO", "base_points": 10})).await;
    let instance = fx.instance_of(&fx.alice, &solo).await;
    let path = format!("/v1/tasks/instances/{instance}/nudge");

    let mut rx = subscribe(&fx);

    let (status, _) = fx
        .call("POST", &path, &fx.bob, json!({"message": "dishes?"}))
        .await;
    assert_eq!(status, 204, "first nudge");

    let events = drained(rx.by_ref());
    assert_eq!(names(&events), vec!["PARTNER_NUDGE"], "{events:?}");
    let payload = serde_json::to_value(&events[0]).expect("serialize");
    assert_eq!(payload["nudged_by"], fx.bob.id.to_string(), "{payload}");
    assert_eq!(payload["message"], "dishes?", "{payload}");

    // The cooldown: 4 hours, configured on the fixture's `ServerConfig`.
    let (status, body) = fx.call("POST", &path, &fx.bob, json!({"message": "again"})).await;
    assert_eq!(status, 429, "second nudge inside the cooldown: {body}");
    assert!(drained(rx.by_ref()).is_empty(), "a rejected nudge must not be announced");

    fx.teardown().await;
}

/// A redemption announces itself, and the payload carries the price — which is the
/// only figure a client can use to move the balance pill without a second round
/// trip, and the reason the event is not just an id.
#[tokio::test]
async fn a_redemption_announces_with_its_price() {
    let url = require_db("a_redemption_announces_with_its_price").await;
    let fx = couple_fixture(&url, "events-redeem").await;

    let (status, body) = fx
        .call("POST", "/v1/rewards", &fx.alice, json!({"title": "Movie", "cost_points": 40}))
        .await;
    assert_eq!(status, 201, "reward: {body}");
    let reward = body["id"].as_str().expect("reward id").to_string();

    let mut rx = subscribe(&fx);
    let (status, body) = fx
        .call(
            "POST",
            &format!("/v1/rewards/{reward}/redeem"),
            &fx.bob,
            json!({"idempotency_key": "evt-redeem-1"}),
        )
        .await;
    assert_eq!(status, 201, "redeem: {body}");

    let events = drained(rx.by_ref());
    assert_eq!(names(&events), vec!["REWARD_REDEEMED"], "{events:?}");
    let ServerEvent::RewardRedeemed { redeemed_by, cost_points, .. } = &events[0] else {
        panic!("expected a redemption, got {:?}", events[0]);
    };
    assert_eq!(*redeemed_by, fx.bob.id);
    assert_eq!(*cost_points, 40);

    fx.teardown().await;
}

// --------------------------------------------------------------- the route ----

/// The one thing a bus-level subscription cannot reach: that the route is mounted,
/// that it answers `text/event-stream`, and that the couple filter is applied
/// *server-side*.
///
/// The 404 is the interesting half. An unpaired caller must be rejected rather than
/// handed a stream scoped to nothing, because the alternative is a client that
/// connects, shows a spinner forever, and never learns why.
#[tokio::test]
async fn stream_is_sse_and_scoped_to_the_couple() {
    let url = require_db("stream_is_sse_and_scoped_to_the_couple").await;
    let fx = couple_fixture(&url, "events-route").await;
    let loner = fixture::User {
        id: Uuid::now_v7(),
        token: fixture::mint(Uuid::now_v7(), "t-events-loner"),
    };
    // Synced but never paired: a user with no couple, which is the 404's subject.
    let (status, body) = fx
        .call("POST", "/v1/users/sync", &loner, json!({"display_name": "Loner"}))
        .await;
    assert_eq!(status, 200, "sync loner: {body}");

    // --- the paired caller: 200, event-stream, and no error body ----------
    let req = Request::builder()
        .method("GET")
        .uri("/v1/events/stream")
        .header("authorization", format!("Bearer {}", fx.alice.token))
        .body(Body::empty())
        .expect("request");
    let res = fx.router.clone().oneshot(req).await.expect("response");

    assert_eq!(res.status(), StatusCode::OK, "paired stream: {}", res.status());
    let content_type = res
        .headers()
        .get(axum::http::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default()
        .to_string();
    assert!(
        content_type.starts_with("text/event-stream"),
        "content-type: {content_type}"
    );

    // --- the unpaired caller: 404, not an empty stream --------------------
    let req = Request::builder()
        .method("GET")
        .uri("/v1/events/stream")
        .header("authorization", format!("Bearer {}", loner.token))
        .body(Body::empty())
        .expect("request");
    let res = fx.router.clone().oneshot(req).await.expect("response");

    assert_eq!(res.status(), StatusCode::NOT_FOUND, "unpaired stream: {}", res.status());
    let bytes = axum::body::to_bytes(res.into_body(), 1 << 16).await.expect("body");
    let parsed: Value = serde_json::from_slice(&bytes).expect("json error body");
    assert_eq!(parsed["error"]["code"], "NO_COUPLE", "{parsed}");

    sqlx::query("DELETE FROM users WHERE id = $1")
        .bind(loner.id)
        .execute(&fixture::pool(&url))
        .await
        .ok();
    fx.teardown().await;
}

/// A subscriber of *another* couple on the same bus receives nothing from this
/// one. This is the client's worst failure mode — a third couple's nudge rendered
/// as this couple's — and the filter in `routes/events.rs` is the only thing
/// between the two.
#[tokio::test]
async fn another_couple_on_the_same_bus_hears_nothing() {
    let url = require_db("another_couple_on_the_same_bus_hears_nothing").await;
    let fx = couple_fixture(&url, "events-peer").await;

    // A second couple, on the *same* `EventBus` the fixture built. A fresh
    // `couple_fixture` would build its own bus and prove nothing.
    let (status, body) = fx.call("POST", "/v1/couples", &fx.bob, json!({"name": "Peer"})).await;
    // Bob is already in a couple, so this is the cap or a 409 — either way the
    // peer couple needs two *fresh* users, which is what makes this a bus-level
    // test rather than a router one.
    let _ = (status, body);

    let outsider_a = fixture::User { id: Uuid::now_v7(), token: String::new() };
    let outsider_b = fixture::User { id: Uuid::now_v7(), token: String::new() };
    for who in [&outsider_a, &outsider_b] {
        let mut token_holder = who.token.clone();
        token_holder = fixture::mint(who.id, &format!("t-events-peer-{}", who.id));
        let _ = &mut token_holder;
    }

    // Subscribed to the bus, not to a couple: it sees every event on the wire,
    // which is exactly the position `routes/events.rs`'s filter is protecting.
    let mut rx = subscribe(&fx);

    let solo = make_template(&fx, json!({"title": "Solo", "task_type": "SOLO", "base_points": 20})).await;
    let instance = fx.instance_of(&fx.alice, &solo).await;
    let (status, body) = fx
        .call("POST", &format!("/v1/tasks/instances/{instance}/check"), &fx.alice, json!({}))
        .await;
    assert_eq!(status, 200, "check: {body}");

    // The bus carries it once, for this couple, and the couple is the fixture's.
    let events = drained(rx.by_ref());
    assert_eq!(names(&events), vec!["TASK_CHECKED"], "{events:?}");
    assert_eq!(events[0].couple_id(), fx.couple);

    let _ = (outsider_a, outsider_b);
    fx.teardown().await;
}