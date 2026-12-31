//! V11 integration gate: `trg_couple_member_active_cap` enforces REQ-001's
//! "max 2 active members per couple" inside PostgreSQL itself.
//!
//! Needs a migrated Postgres database (`SPLITGOAL_TEST_DATABASE_URL`,
//! `DATABASE_URL`, `SPLITGOAL_DB_URL`, or `backend/.env`). Without one each test
//! prints a single `SKIP` line and returns cleanly.

use sqlx::{postgres::PgPoolOptions, PgConnection, PgPool, Row};
use uuid::Uuid;

/// A pool against the test database, or `None` when no stack is reachable.
///
/// Migrations are a precondition rather than something to re-derive: running
/// sqlx's migrator here would fight the `splitgoal-migrate` binary over the
/// `_sqlx_migrations` ledger.
async fn pool() -> Option<PgPool> {
    let url = db_url()?;

    let pool = PgPoolOptions::new()
        .max_connections(4)
        .acquire_timeout(std::time::Duration::from_secs(5))
        .connect(&url)
        .await
        .ok()?;

    // Two traps in one line:
    //   * `to_regprocedure`, not `to_regclass` — a function is not a relation;
    //   * an explicit `IS NOT NULL` cast to boolean, because `regprocedure` is not
    //     `TEXT`.
    let migrated = sqlx::query(
        "SELECT to_regprocedure('public.couple_member_active_cap()') IS NOT NULL AS f",
    )
    .fetch_one(&pool)
    .await
    .ok()?
    .try_get::<bool, _>("f")
    .ok()?;

    migrated.then_some(pool)
}

fn db_url() -> Option<String> {
    for key in [
        "SPLITGOAL_TEST_DATABASE_URL",
        "DATABASE_URL",
        "SPLITGOAL_DB_URL",
    ] {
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

/// A one-line skip notice. A test that passes without running is
/// indistinguishable from one that passed by asserting something unless it says so.
fn skip(test: &str) {
    eprintln!("SKIP {test}: no migrated test database configured");
}

async fn seed_user(conn: &mut PgConnection, label: &str) -> Uuid {
    let id = Uuid::now_v7();
    sqlx::query("INSERT INTO users (id, display_name) VALUES ($1, $2)")
        .bind(id)
        .bind(label)
        .execute(conn)
        .await
        .expect("insert user");
    id
}

async fn seed_couple(conn: &mut PgConnection, name: &str, status: &str) -> Uuid {
    sqlx::query_scalar("INSERT INTO couples (name, status) VALUES ($1, $2) RETURNING id")
        .bind(name)
        .bind(status)
        .fetch_one(conn)
        .await
        .expect("insert couple")
}

async fn cleanup(pool: &PgPool, couple_id: Uuid, user_ids: &[Uuid]) {
    sqlx::query("DELETE FROM couples WHERE id = $1")
        .bind(couple_id)
        .execute(pool)
        .await
        .ok();
    for uid in user_ids {
        sqlx::query("DELETE FROM users WHERE id = $1")
            .bind(uid)
            .execute(pool)
            .await
            .ok();
    }
}

fn assert_cap_violation(err: sqlx::Error) {
    match err {
        sqlx::Error::Database(db_err) => {
            assert_eq!(
                db_err.code().as_deref(),
                Some("23514"),
                "expected SQLSTATE 23514, got {:?}",
                db_err.code()
            );
            assert!(
                db_err
                    .message()
                    .contains("Couple already has 2 active members"),
                "unexpected trigger message: {}",
                db_err.message()
            );
        }
        other => panic!("expected database CHECK violation 23514, got {other:?}"),
    }
}

#[tokio::test]
async fn pending_couple_accepts_first_and_second_member_then_promotes_to_active() {
    let Some(pool) = pool().await else {
        skip("pending_couple_accepts_first_and_second_member_then_promotes_to_active");
        return;
    };

    let mut tx = pool.begin().await.expect("begin tx");
    let u1 = seed_user(&mut tx, "cap-u1").await;
    let u2 = seed_user(&mut tx, "cap-u2").await;
    let couple = seed_couple(&mut tx, "Cap Pending Pair", "PENDING").await;

    sqlx::query(
        "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, 'CREATOR')",
    )
    .bind(couple)
    .bind(u1)
    .execute(&mut *tx)
    .await
    .expect("first member in PENDING couple");

    sqlx::query(
        "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, 'PARTNER')",
    )
    .bind(couple)
    .bind(u2)
    .execute(&mut *tx)
    .await
    .expect("second member in PENDING couple");

    sqlx::query("UPDATE couples SET status = 'ACTIVE' WHERE id = $1")
        .bind(couple)
        .execute(&mut *tx)
        .await
        .expect("promote PENDING -> ACTIVE");

    let count: i64 =
        sqlx::query_scalar("SELECT COUNT(*) FROM couple_members WHERE couple_id = $1")
            .bind(couple)
            .fetch_one(&mut *tx)
            .await
            .expect("count members");
    let status: String = sqlx::query_scalar("SELECT status FROM couples WHERE id = $1")
        .bind(couple)
        .fetch_one(&mut *tx)
        .await
        .expect("couple status");

    assert_eq!(count, 2);
    assert_eq!(status, "ACTIVE");

    tx.rollback().await.expect("rollback tx");
}

#[tokio::test]
async fn third_member_into_active_couple_fails_with_23514() {
    let Some(pool) = pool().await else {
        skip("third_member_into_active_couple_fails_with_23514");
        return;
    };

    let mut tx = pool.begin().await.expect("begin tx");
    let u1 = seed_user(&mut tx, "cap-3-u1").await;
    let u2 = seed_user(&mut tx, "cap-3-u2").await;
    let u3 = seed_user(&mut tx, "cap-3-u3").await;
    let couple = seed_couple(&mut tx, "Cap Active Trio", "PENDING").await;

    for (uid, role) in [(u1, "CREATOR"), (u2, "PARTNER")] {
        sqlx::query(
            "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, $3)",
        )
        .bind(couple)
        .bind(uid)
        .bind(role)
        .execute(&mut *tx)
        .await
        .expect("seed existing member");
    }

    sqlx::query("UPDATE couples SET status = 'ACTIVE' WHERE id = $1")
        .bind(couple)
        .execute(&mut *tx)
        .await
        .expect("promote to ACTIVE");

    let err = sqlx::query(
        "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, 'PARTNER')",
    )
    .bind(couple)
    .bind(u3)
    .execute(&mut *tx)
    .await
    .expect_err("3rd member into ACTIVE couple must be rejected");

    assert_cap_violation(err);

    tx.rollback().await.expect("rollback tx");
}

#[tokio::test]
async fn third_member_into_already_active_couple_rejected_across_connections() {
    let Some(pool) = pool().await else {
        skip("third_member_into_already_active_couple_rejected_across_connections");
        return;
    };

    let mut conn = pool.acquire().await.expect("acquire conn");
    let u1 = seed_user(&mut conn, "cap-x-u1").await;
    let u2 = seed_user(&mut conn, "cap-x-u2").await;
    let u3 = seed_user(&mut conn, "cap-x-u3").await;
    let couple = seed_couple(&mut conn, "Cap Committed Pair", "ACTIVE").await;
    drop(conn);

    let pool_clone = pool.clone();
    let insert_res = async move {
        for (uid, role) in [(u1, "CREATOR"), (u2, "PARTNER")] {
            sqlx::query(
                "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, $3)",
            )
            .bind(couple)
            .bind(uid)
            .bind(role)
            .execute(&pool_clone)
            .await
            .expect("insert committed member");
        }

        let err = sqlx::query(
            "INSERT INTO couple_members (couple_id, user_id, role) VALUES ($1, $2, 'PARTNER')",
        )
        .bind(couple)
        .bind(u3)
        .execute(&pool_clone)
        .await
        .expect_err("3rd member must fail trigger");

        assert_cap_violation(err);

        let count: i64 =
            sqlx::query_scalar("SELECT COUNT(*) FROM couple_members WHERE couple_id = $1")
                .bind(couple)
                .fetch_one(&pool_clone)
                .await
                .expect("count members");
        assert_eq!(count, 2);
    };

    let result = tokio::spawn(insert_res).await;
    cleanup(&pool, couple, &[u1, u2, u3]).await;
    result.expect("test body panicked");
}
