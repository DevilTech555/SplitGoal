//! A shared fixture for the integration gates: an in-process router, a real
//! two-person couple, and the ledger assertions both files need.
//!
//! It is a `#[path]` module rather than a sibling file because every file directly
//! under `tests/` is its own crate root. A plain `mod fixture;` there would compile
//! as a *second* integration test binary; `#[path]` puts it inside the including
//! crate instead, which is the only way two test files can share a fixture.
//!
//! Which also means a helper one file does not happen to use is dead code *in that
//! file's crate*. The lints are about the file, not the fixture.
#![allow(dead_code)]

use common::auth::{encode_claims, Claims, JwtVerifier, SplitGoalPolicy};
use ed25519_dalek::SigningKey;
use server::auth::AuthGuardState;
use server::config::ServerConfig;
use server::events::EventBus;
use server::state::AppState;
use serde_json::{json, Value};
use sqlx::{postgres::PgPoolOptions, PgPool, Row};
use std::collections::HashMap;
use std::sync::Arc;
use tower::ServiceExt;
use uuid::Uuid;

pub const SEED: [u8; 32] = [
    0x53, 0x47, 0x20, 0x74, 0x65, 0x73, 0x74, 0x20, 0x6b, 0x65, 0x79, 0x20, 0x30, 0x31, 0x32, 0x33,
    0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x01, 0x02, 0x03, 0x04,
];

// ------------------------------------------------------------- the harness ----

/// The same resolution order as `pairing_cap.rs`: environment, then `backend/.env`.
/// Parsed by hand rather than with `dotenvy`, which is a regular dependency and so
/// is not visible from an integration test.
pub fn db_url() -> Option<String> {
    for key in ["SPLITGOAL_TEST_DATABASE_URL", "DATABASE_URL", "SPLITGOAL_DB_URL"] {
        if let Ok(v) = std::env::var(key) {
            if !v.trim().is_empty() {
                return Some(v);
            }
        }
    }

    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../.env");
    let contents = std::fs::read_to_string(path).ok()?;

    contents.lines().find_map(|line| {
        let (key, value) = line.trim().split_once('=')?;
        (key.trim() == "SPLITGOAL_DB_URL")
            .then(|| value.trim().trim_matches('"').to_string())
            .filter(|v| !v.is_empty())
    })
}

/// A pool for the *test's own* assertions.
///
/// Separate from the one the router holds, and that is deliberate: the four tests
/// below share one database and `cargo test` runs them in parallel, so a pool is
/// the only way to read state without holding a connection the router might need.
pub fn pool(url: &str) -> PgPool {
    PgPoolOptions::new()
        .max_connections(8)
        .acquire_timeout(std::time::Duration::from_secs(5))
        .connect_lazy(url)
        .expect("lazy pool")
}

/// Migrations are a precondition rather than something re-derived here — running
/// sqlx's migrator would fight the `splitgoal-migrate` binary over the ledger.
///
/// Both failure modes are reported by name, because "skipped" and "not migrated"
/// are different fixes and a bare `?` conflates them into a green suite.
pub async fn require_db(test: &str) -> String {
    let url = db_url().unwrap_or_else(|| {
        eprintln!("SKIP {test}: no test database (SPLITGOAL_TEST_DATABASE_URL / DATABASE_URL / SPLITGOAL_DB_URL)");
        std::process::exit(0);
    });

    let reachable = sqlx::query("SELECT to_regprocedure('public.couple_member_active_cap()') IS NOT NULL AS f")
        .fetch_one(&pool(&url))
        .await
        .map(|r| r.try_get::<bool, _>("f").unwrap_or(false))
        .unwrap_or(false);
    if !reachable {
        eprintln!("SKIP {test}: not migrated (run `splitgoal-migrate up`)");
        std::process::exit(0);
    }

    url
}

pub struct User {
    pub id: Uuid,
    pub token: String,
}

pub struct Fixture {
    pub url: String,
    pub couple: Uuid,
    pub alice: User,
    pub bob: User,
    pub router: axum::Router,
    /// The same bus the router publishes to, held so a test can subscribe without
    /// reading the SSE body off a stream that never ends.
    pub events: Arc<EventBus>,
}

impl Fixture {
    /// A request through the router. Returns `(status, body-or-error-text)`.
    pub async fn call(&self, method: &str, path: &str, who: &User, body: Value) -> (u16, Value) {
        use axum::body::Body;
        use axum::http::Request;

        let mut builder = Request::builder().method(method).uri(path);
        {
            let headers = builder.headers_mut().expect("headers");
            headers.insert("authorization", format!("Bearer {}", who.token).parse().expect("header"));
            if method != "GET" {
                headers.insert("content-type", "application/json".parse().expect("header"));
            }
        }
        let payload = if method == "GET" { Body::empty() } else { Body::from(body.to_string()) };
        let req = builder.body(payload).expect("request");

        let res = self.router.clone().oneshot(req).await.expect("response");
        let status = res.status().as_u16();
        let bytes = axum::body::to_bytes(res.into_body(), 1 << 20).await.expect("body");
        let text = String::from_utf8_lossy(&bytes).to_string();
        let parsed = serde_json::from_str::<Value>(&text).unwrap_or(Value::String(text));
        (status, parsed)
    }

    /// `GET /v1/tasks/daily`, keyed by `template_id`.
    pub async fn daily(&self, who: &User) -> HashMap<String, Value> {
        let (status, body) = self.call("GET", "/v1/tasks/daily", who, Value::Null).await;
        assert_eq!(status, 200, "daily: {body}");
        body["tasks"]
            .as_array()
            .unwrap_or_else(|| panic!("tasks array in {body}"))
            .iter()
            .map(|t| (t["template_id"].as_str().expect("template_id").to_string(), t.clone()))
            .collect()
    }

    pub async fn instance_of(&self, who: &User, template: &str) -> String {
        self.daily(who).await.get(template)
            .unwrap_or_else(|| panic!("no instance for template {template}"))["instance_id"]
            .as_str()
            .expect("instance_id")
            .to_string()
    }

    /// Removes the couple and both users. The couple cascades to members,
    /// templates, instances, completions, ledger and redemptions; only `users` is
    /// named, and by id rather than by name pattern, for the same reason the
    /// inserts are per-test.
    pub async fn teardown(&self) {
        let p = pool(&self.url);
        sqlx::query("DELETE FROM couples WHERE id = $1")
            .bind(self.couple)
            .execute(&p)
            .await
            .expect("delete couple");
        for u in [&self.alice, &self.bob] {
            sqlx::query("DELETE FROM users WHERE id = $1")
                .bind(u.id)
                .execute(&p)
                .await
                .ok();
        }
    }
}

/// The whole pairing flow, reached through the API the way the plan describes: a
/// creator, then a partner joining by code.
///
/// Both users are minted as real tokens first, so `sub` — and therefore
/// `users.id` — is decided by the JWT, not by a fixture that happens to agree
/// with it. TASK-003's auto-upsert is what creates the rows.
pub async fn couple_fixture(url: &str, tag: &str) -> Fixture {
    let config = ServerConfig {
        port: 0,
        database_url: url.to_string(),
        db_max_connections: 8,
        jwt_public_key_pem: None,
        allow_no_auth: false,
        jwt_policy: SplitGoalPolicy {
            audiences: vec!["auth-service".into()],
            scopes: vec!["profile:read".into(), "profile:write".into()],
            allow_legacy: false,
        },
        default_timezone: "UTC".into(),
        cors_origins: vec!["*".into()],
        nudge_cooldown_hours: 4,
        invite_ttl_hours: 48,
        duo_multiplier_bp: 150,
        streak_freeze_cost: 50,
        // `splitgoal-migrate` is the authority; boot must not fight it.
        run_migrations_on_boot: false,
    };

    let state = AppState {
        config: Arc::new(config),
        pool: pool(url),
        auth: Arc::new(AuthGuardState::new(None, SplitGoalPolicy::default(), false)),
        events: Arc::new(EventBus::new()),
    };
    let state = server::state::with_verifier(
        state,
        Some(Arc::new(
            JwtVerifier::from_public_key_bytes(&SigningKey::from_bytes(&SEED).verifying_key().to_bytes()),
        )),
    );
    let events = state.events.clone();
    let router = server::routes::router(Arc::new(state));

    // One uuid per person, minted *before* the token: the token's `sub` is the
    // user id, and generating it inline in the token call is a second uuid the
    // fixture never learns about.
    let alice_id = Uuid::now_v7();
    let bob_id = Uuid::now_v7();
    let alice = User { id: alice_id, token: mint(alice_id, &format!("t-{tag}-a")) };
    let bob = User { id: bob_id, token: mint(bob_id, &format!("t-{tag}-b")) };

    let fx = Fixture { url: url.to_string(), couple: Uuid::nil(), alice, bob, router, events };

    for who in [&fx.alice, &fx.bob] {
        let (status, body) = fx.call("POST", "/v1/users/sync", who, json!({"display_name": who.id.to_string()})).await;
        assert_eq!(status, 200, "sync {}: {body}", who.id);
    }

    let (status, body) = fx.call("POST", "/v1/couples", &fx.alice, json!({"name": format!("Tasks {tag}")})).await;
    assert_eq!(status, 201, "create couple: {body}");
    let couple = body["id"].as_str().expect("couple id").parse().expect("uuid");
    let code = body["invite_code"].as_str().expect("invite_code").to_string();

    let (status, body) = fx.call("POST", "/v1/couples/join", &fx.bob, json!({"invite_code": code})).await;
    assert_eq!(status, 200, "join couple: {body}");

    Fixture { couple, ..fx }
}

/// A token that looks exactly like what the Rust auth server hands a `user`-role
/// login: EdDSA, `aud: ["auth-service"]`, the `profile:*` pair, `iss:
/// "auth_service"`. The `sub` is the user id SplitGoal will use (CON-001).
pub fn mint(id: Uuid, username: &str) -> String {
    let now = chrono::Utc::now().timestamp();
    let claims = Claims {
        // The token's `sub` *is* the user id SplitGoal keys on (CON-001), so it is
        // minted from the same uuid the fixture will use — not from a placeholder
        // that happens to be swapped out later.
        sub: id.to_string(),
        username: username.into(),
        exp: now + 3600,
        iat: now,
        jti: Uuid::now_v7().to_string(),
        roles: vec!["user".into()],
        aud: vec!["auth-service".into()],
        scopes: vec!["profile:read".into(), "profile:write".into()],
        token_type: "ACCESS".into(),
        iss: "auth_service".into(),
    };
    encode_claims(&claims, &SEED).expect("sign")
}

/// CON-002, asserted per member: the balance is the sum of its ledger.
///
/// This is the check that would catch `points_awarded` moving without a ledger row,
/// or a ledger row written without the balance moving.
pub async fn ledger_drift(url: &str, couple: Uuid, user: Uuid) -> (i64, i64) {
    let row = sqlx::query(
        r#"
        SELECT m.points_balance,
               COALESCE((SELECT SUM(pt.delta) FROM point_transactions pt
                          WHERE pt.couple_id = m.couple_id AND pt.user_id = m.user_id), 0) AS ledger
          FROM couple_members m
         WHERE m.couple_id = $1 AND m.user_id = $2
        "#,
    )
    .bind(couple)
    .bind(user)
    .fetch_one(&pool(url))
    .await
    .expect("ledger");

    let balance: i32 = row.try_get("points_balance").expect("points_balance");
    let ledger: i64 = row.try_get("ledger").expect("ledger");
    (balance.into(), ledger)
}
