//! `PgPool` construction with a development convenience: if the target database
//! does not exist yet (SQLSTATE `3D000`), connect to `/postgres` and create it.
//!
//! Vendored from `auth_service`'s `common::db`. SplitGoal keeps it because the
//! Docker Compose dev stack only guarantees a server; the `splitgoal` database
//! is created here on first run.

use sqlx::postgres::{PgPool, PgPoolOptions};
use std::time::Duration;
use tracing::{info, warn};

pub async fn create_postgres_pool(
    database_url: &str,
    max_connections: u32,
) -> Result<PgPool, sqlx::Error> {
    match connect(database_url, max_connections).await {
        Ok(pool) => Ok(pool),
        Err(err) => {
            let is_db_missing = matches!(&err, sqlx::Error::Database(e) if e.code().as_deref() == Some("3D000"));
            if !is_db_missing {
                return Err(err);
            }

            let (admin_url, db_name) =
                match get_admin_url_and_db_name(database_url) {
                    Some(pair) => pair,
                    None => return Err(err),
                };

            warn!("Database \"{db_name}\" does not exist (code 3D000). Attempting to auto-create it via maintenance connection...");
            let admin_pool = PgPoolOptions::new()
                .max_connections(1)
                .acquire_timeout(Duration::from_secs(5))
                .connect(&admin_url)
                .await
                .map_err(|_| err)?;

            use sqlx::Executor;
            let create_sql = format!("CREATE DATABASE \"{}\"", db_name.replace('"', "\"\""));
            match admin_pool.execute(create_sql.as_str()).await {
                Ok(_) => info!("Successfully auto-created database \"{db_name}\"."),
                Err(e) => warn!("Failed to auto-create database \"{db_name}\": {e}"),
            }
            let _ = admin_pool.close().await;

            connect(database_url, max_connections).await
        }
    }
}

async fn connect(database_url: &str, max_connections: u32) -> Result<PgPool, sqlx::Error> {
    PgPoolOptions::new()
        .max_connections(max_connections)
        .acquire_timeout(Duration::from_secs(5))
        .idle_timeout(Duration::from_secs(300))
        .connect(database_url)
        .await
}

/// Splits `.../splitgoal?sslmode=disable` into (`.../postgres?sslmode=disable`, `splitgoal`).
///
/// Returns `None` for a URL with no path or one that already points at a
/// maintenance database — there is nothing sensible to create in that case.
fn get_admin_url_and_db_name(url_str: &str) -> Option<(String, String)> {
    let parts: Vec<&str> = url_str.splitn(2, '?').collect();
    let base = parts[0];
    let query_param = parts.get(1).map(|q| format!("?{q}")).unwrap_or_default();

    let last_slash_idx = base.rfind('/')?;
    let db_name = base[last_slash_idx + 1..].to_string();
    if db_name.is_empty() || db_name == "postgres" || db_name == "template1" {
        return None;
    }

    let prefix = &base[..last_slash_idx];
    Some((format!("{prefix}/postgres{query_param}"), db_name))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn admin_url_swaps_database_and_keeps_query() {
        let (url, db) = get_admin_url_and_db_name("postgres://u:p@localhost:5432/splitgoal?sslmode=disable")
            .expect("split");
        assert_eq!(db, "splitgoal");
        assert_eq!(url, "postgres://u:p@localhost:5432/postgres?sslmode=disable");
    }

    #[test]
    fn admin_url_handles_missing_query() {
        let (url, db) = get_admin_url_and_db_name("postgresql://localhost/splitgoal").expect("split");
        assert_eq!(url, "postgresql://localhost/postgres");
        assert_eq!(db, "splitgoal");
    }

    #[test]
    fn maintenance_databases_are_not_recreated() {
        assert!(get_admin_url_and_db_name("postgres://localhost:5432/postgres").is_none());
        assert!(get_admin_url_and_db_name("postgres://localhost:5432/template1").is_none());
        assert!(get_admin_url_and_db_name("postgres://localhost:5432/").is_none());
    }

    #[test]
    fn quoted_database_name_is_escaped_by_caller() {
        // The escaping lives at the CREATE DATABASE call site; verify the name
        // round-trips through the split intact.
        let (_, db) = get_admin_url_and_db_name("postgres://localhost/my\"db").expect("split");
        assert_eq!(db, "my\"db");
        assert_eq!(db.replace('"', "\"\""), "my\"\"db");
    }
}