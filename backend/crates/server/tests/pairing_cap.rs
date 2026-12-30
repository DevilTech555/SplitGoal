use sqlx::{postgres::PgPoolOptions, PgConnection, PgPool, Row};
use uuid::Uuid;

/// A pool against the test database, or `None` when no stack is reachable.
///
/// Migrations are a precondition rather than something to re-derive: running
/// sqlx's migrator here would fight the `splitgoal-migrate` binary over the
/// `_sqlx_migrations` ledger, and anything running this suite is far more likely
/// to have a migrated dev database than a clean one.
async fn pool() -> Option<PgPool> {
    let url = std::env::var("SPLITGOAL_TEST_DATABASE_URL")
        .ok()
        .or_else(|| std::env::var("DATABASE_URL").ok())?;

    let pool = PgPoolOptions::new()
        .max_connections(4)
        .acquire_timeout(std::time::Duration::from_secs(5))
        .connect(&url)
        .await
        .ok()?;

    // Two traps in one line, both found by this file's own first run:
    //
    //   * `to_regprocedure`, not `to_regclass` — a *function* is not a relation,
    //     and `to_regclass('f()')` returns NULL for it;
    //   * an explicit `IS NOT NULL` cast to boolean, because `regprocedure` is not
    //     a `TEXT` and decoding it as one is a `ColumnDecode` error that a bare
    //     `.ok()?` would turn back into "no database".
    //
    // Either one alone made all three tests skip while reporting green, which is
    // the exact failure mode this file exists to catch.
    let migrated = sqlx::query("SELECT to_regprocedure('public.couple_member_active_cap()') IS NOT NULL AS f")
        .fetch_one(&pool)
        .await
        .ok()?
        .try_get::<bool, _>("f")
        .ok()?;

    migrated.then_some(pool)
}

/// A one-line skip notice. A test that passes without running is indistinguishable