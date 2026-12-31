//! `splitgoal-migrate` — apply, revert and inspect the SplitGoal SQL migrations.
//!
//! Usage:
//!   splitgoal-migrate [up | down | reset | status] [--all]
//!
//! Environment:
//!   SPLITGOAL_DB_URL | DATABASE_URL

use std::collections::HashSet;
use std::process::ExitCode;

use sqlx::PgPool;

use common::config::init_env;
use common::db::create_postgres_pool;
use common::migrations::{
    applied_versions, load_migrations, migrations_dir, rollback_all, rollback_last, run_migrations,
    Direction,
};

/// Service key used to resolve the migrations directory.
const SERVICE: &str = "splitgoal";

/// Pool size used by the CLI (migrations are serial, so two is plenty).
const MAX_CONNECTIONS: u32 = 2;

// Annotated because the `reset` arm uses `?`: without a target type the
// arm's block has no `FromResidual` to desugar against.
type CmdResult = Result<String, Box<dyn std::error::Error + Send + Sync>>;

#[tokio::main]
async fn main() -> ExitCode {
    init_env();

    let mut command: Option<String> = None;
    let mut all = false;

    for arg in std::env::args().skip(1) {
        match arg.as_str() {
            "--all" | "-a" => all = true,
            "up" | "down" | "reset" | "status" if command.is_none() => command = Some(arg),
            other => {
                if command.is_none() {
                    command = Some(other.to_string());
                } else {
                    eprintln!("warning: ignoring unrecognised argument `{other}`");
                }
            }
        }
    }

    let command = command.as_deref().unwrap_or("up");

    let db_url = match env_db_url() {
        Some(url) => url,
        None => {
            eprintln!("error: no database url configured");
            eprintln!("hint:  export SPLITGOAL_DB_URL=postgres://user:pass@localhost:5432/splitgoal");
            eprintln!("   or: export DATABASE_URL=postgres://user:pass@localhost:5432/splitgoal");
            return ExitCode::FAILURE;
        }
    };

    let pool = match create_postgres_pool(&db_url, MAX_CONNECTIONS).await {
        Ok(pool) => pool,
        Err(err) => {
            eprintln!("error: failed to connect to the database: {err}");
            return ExitCode::FAILURE;
        }
    };

    let result: CmdResult = match command {
        "up" => run_migrations(&pool, SERVICE)
            .await
            .map(|n| format!("applied {n} migration(s)")),
        "down" if all => rollback_all(&pool, SERVICE)
            .await
            .map(|n| format!("reverted {n} migration(s)")),
        "down" => rollback_last(&pool, SERVICE).await.map(|v| match v {
            Some(version) => format!("reverted {version}"),
            None => "nothing to revert".to_string(),
        }),
        "reset" => reset(&pool).await,
        "status" => status(&pool).await,
        other => Err(format!("unknown command `{other}` (up | down | reset | status)").into()),
    };

    match result {
        Ok(msg) => {
            println!("{msg}");
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("error: {e}");
            ExitCode::FAILURE
        }
    }
}

/// Reverts every applied migration and reapplies from scratch.
async fn reset(pool: &PgPool) -> CmdResult {
    let n = rollback_all(pool, SERVICE).await?;
    let up = run_migrations(pool, SERVICE).await?;
    Ok(format!("reverted {n}, reapplied {up}"))
}

/// Prints every `Up` migration with its applied/pending state and returns a summary.
async fn status(pool: &PgPool) -> CmdResult {
    let dir = migrations_dir(SERVICE);
    println!("service:    {SERVICE}");
    println!("migrations: {}", dir.display());

    let migrations = load_migrations(SERVICE)?;
    let applied: HashSet<String> = applied_versions(pool).await?.into_iter().collect();

    let mut total = 0usize;
    let mut done = 0usize;

    for m in migrations
        .iter()
        .filter(|m| matches!(m.direction, Direction::Up))
    {
        total += 1;
        let is_applied = applied.contains(&m.version);
        if is_applied {
            done += 1;
        }
        println!(
            "  {:<12} {:<10} {}",
            m.version,
            if is_applied { "[applied]" } else { "[pending]" },
            m.description
        );
    }

    let pending = total.saturating_sub(done);
    Ok(format!("{done}/{total} migration(s) applied, {pending} pending"))
}

/// `SPLITGOAL_DB_URL` wins over `DATABASE_URL`; blank values are ignored.
fn env_db_url() -> Option<String> {
    ["SPLITGOAL_DB_URL", "DATABASE_URL"]
        .into_iter()
        .filter_map(|key| std::env::var(key).ok())
        .find(|value| !value.trim().is_empty())
}
