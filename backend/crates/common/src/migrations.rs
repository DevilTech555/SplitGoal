//! Hand-rolled up/down SQL migration runner backed by `schema_migrations`.
//!
//! Migration files live under `migrations/{service}/` and follow the naming
//! convention `V<num>__<Description>.sql` (up) and
//! `V<num>__<Description>.down.sql` (down).

use sqlx::postgres::PgPool;
use sqlx::Row;
use std::cmp::Ordering;
use std::collections::HashSet;
use std::path::{Path, PathBuf};

type DynError = Box<dyn std::error::Error + Send + Sync>;

/// Direction of a migration file. `Up` is ordered before `Down` so that both
/// files for the same version stay adjacent with the forward step first.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Direction {
    Up,
    Down,
}

/// Parsed migration file metadata.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Migration {
    /// Normalized uppercase version label (for example `"V1"`, `"V12"`).
    pub version: String,
    /// Numeric version extracted from the prefix after `V`/`v`.
    pub version_num: u64,
    /// Description segment following `__`.
    pub description: String,
    /// Up or down script.
    pub direction: Direction,
    /// Path on disk (relative or resolved).
    pub path: PathBuf,
}

impl Ord for Migration {
    fn cmp(&self, other: &Self) -> Ordering {
        (
            self.version_num,
            self.direction,
            &self.version,
            &self.description,
        )
            .cmp(&(
                other.version_num,
                other.direction,
                &other.version,
                &other.description,
            ))
    }
}

impl PartialOrd for Migration {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

/// Parses a migration filename such as `V1__Create_users.sql` or
/// `v12__Lower_case.down.sql`.
pub fn parse_migration_filename(name: &str) -> Option<Migration> {
    parse_path(Path::new(name))
}

/// Parses a migration path using its file name.
pub fn parse_path(path: &Path) -> Option<Migration> {
    let name = path.file_name()?.to_str()?;

    let (stem, direction) = if let Some(s) = name.strip_suffix(".down.sql") {
        (s, Direction::Down)
    } else if let Some(s) = name.strip_suffix(".sql") {
        (s, Direction::Up)
    } else {
        return None;
    };

    let (version_raw, description) = stem.split_once("__")?;
    if description.is_empty() {
        return None;
    }

    let digits = version_raw
        .strip_prefix('V')
        .or_else(|| version_raw.strip_prefix('v'))?;
    if digits.is_empty() || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }

    let version_num: u64 = digits.parse().ok()?;
    let version = format!("V{version_num}");

    Some(Migration {
        version,
        version_num,
        description: description.to_string(),
        direction,
        path: path.to_path_buf(),
    })
}

/// Resolves the migration directory for `service`.
pub fn migrations_dir(service: &str) -> PathBuf {
    let manifest_relative = Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../../migrations")
        .join(service);

    let candidates = [
        PathBuf::from("migrations").join(service),
        PathBuf::from("backend/migrations").join(service),
        PathBuf::from("../migrations").join(service),
        PathBuf::from("../../migrations").join(service),
        manifest_relative.clone(),
    ];

    candidates
        .into_iter()
        .find(|p| p.is_dir())
        .unwrap_or(manifest_relative)
}

/// Loads and sorts all recognized migration files for `service`.
pub fn load_migrations(service: &str) -> Result<Vec<Migration>, DynError> {
    let dir = migrations_dir(service);
    let mut migrations = Vec::new();

    for entry in std::fs::read_dir(&dir)
        .map_err(|e| format!("failed to read migrations directory `{}`: {e}", dir.display()))?
    {
        let entry = entry?;
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        if let Some(m) = parse_path(&path) {
            migrations.push(m);
        }
    }

    migrations.sort();
    Ok(migrations)
}

async fn ensure_table(pool: &PgPool) -> Result<(), DynError> {
    sqlx::query(
        r#"
        CREATE TABLE IF NOT EXISTS schema_migrations (
            version VARCHAR(32) PRIMARY KEY,
            description TEXT NOT NULL,
            applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
        )
        "#,
    )
    .execute(pool)
    .await?;
    Ok(())
}

fn version_sort_key(version: &str) -> u64 {
    version
        .strip_prefix('V')
        .or_else(|| version.strip_prefix('v'))
        .and_then(|d| d.parse::<u64>().ok())
        .unwrap_or(0)
}

/// Returns all applied migration versions ordered numerically ascending.
pub async fn applied_versions(pool: &PgPool) -> Result<Vec<String>, DynError> {
    ensure_table(pool).await?;

    let rows = sqlx::query("SELECT version FROM schema_migrations")
        .fetch_all(pool)
        .await?;

    let mut versions: Vec<String> = rows
        .into_iter()
        .map(|row| row.try_get::<String, _>("version"))
        .collect::<Result<_, _>>()?;

    versions.sort_by_key(|v| (version_sort_key(v), v.clone()));
    Ok(versions)
}

/// Applies all pending `Up` migrations for `service`, returning how many ran.
pub async fn run_migrations(pool: &PgPool, service: &str) -> Result<usize, DynError> {
    ensure_table(pool).await?;

    let applied: HashSet<String> = applied_versions(pool).await?.into_iter().collect();
    let up_migrations: Vec<Migration> = load_migrations(service)?
        .into_iter()
        .filter(|m| m.direction == Direction::Up)
        .collect();

    let mut count = 0usize;
    for migration in up_migrations {
        if applied.contains(&migration.version) {
            continue;
        }

        let sql = std::fs::read_to_string(&migration.path).map_err(|e| {
            format!(
                "failed to read migration `{}`: {e}",
                migration.path.display()
            )
        })?;

        let mut tx = pool.begin().await?;
        sqlx::raw_sql(&sql).execute(&mut *tx).await.map_err(|e| {
            format!("migration {} failed: {e}", migration.version)
        })?;
        sqlx::query("INSERT INTO schema_migrations (version, description) VALUES ($1, $2)")
            .bind(&migration.version)
            .bind(&migration.description)
            .execute(&mut *tx)
            .await?;
        tx.commit().await?;

        tracing::info!(version = %migration.version, description = %migration.description, "applied migration");
        count += 1;
    }

    Ok(count)
}

/// Reverts the most recently numbered applied migration, returning its version
/// if one was reverted.
pub async fn rollback_last(pool: &PgPool, service: &str) -> Result<Option<String>, DynError> {
    ensure_table(pool).await?;

    let applied = applied_versions(pool).await?;
    let Some(version) = applied.into_iter().last() else {
        return Ok(None);
    };

    let down = load_migrations(service)?
        .into_iter()
        .find(|m| m.direction == Direction::Down && m.version == version)
        .ok_or_else(|| format!("missing down migration for version `{version}`"))?;

    let sql = std::fs::read_to_string(&down.path)
        .map_err(|e| format!("failed to read down migration `{}`: {e}", down.path.display()))?;

    let mut tx = pool.begin().await?;
    sqlx::raw_sql(&sql)
        .execute(&mut *tx)
        .await
        .map_err(|e| format!("rollback of {version} failed: {e}"))?;
    sqlx::query("DELETE FROM schema_migrations WHERE version = $1")
        .bind(&version)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;

    tracing::info!(version = %version, description = %down.description, "reverted migration");
    Ok(Some(version))
}

/// Reverts all applied migrations in reverse version order, returning how many
/// were reverted.
pub async fn rollback_all(pool: &PgPool, service: &str) -> Result<usize, DynError> {
    let mut count = 0usize;
    while rollback_last(pool, service).await?.is_some() {
        count += 1;
    }
    Ok(count)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(name: &str) -> Option<Migration> {
        parse_migration_filename(name)
    }

    #[test]
    fn up_and_down_of_one_version_keep_their_versions_adjacent() {
        let mut files = ["V3__X.down.sql", "V3__X.sql"]
            .iter()
            .map(|f| parse(f).unwrap())
            .collect::<Vec<_>>();
        files.sort();
        assert_eq!(files[0].version, files[1].version);
        assert_eq!(
            files[0].direction,
            Direction::Up,
            "up sorts before down at the same version"
        );
        assert_eq!(files[1].direction, Direction::Down);
    }

    #[test]
    fn ignores_non_sql_and_malformed_names() {
        assert!(parse("README.md").is_none());
        assert!(parse("Create_users.sql").is_none(), "no version separator");
        // `V1__Only_version.sql` has `__` and a non-empty description segment.
        let parsed = parse("V1__Only_version.sql").expect("valid migration name");
        assert_eq!(parsed.version, "V1");
        assert_eq!(parsed.version_num, 1);
        assert_eq!(parsed.description, "Only_version");
        assert_eq!(parsed.direction, Direction::Up);
        assert!(parse("V1__").is_none());
        assert!(parse("V1__.sql").is_none());
        assert!(parse(".sql").is_none());
    }

    #[test]
    fn a_version_with_no_digits_is_rejected_not_treated_as_zero() {
        // Otherwise it would sort into the V0 slot and collide with a real one.
        assert!(parse("X__No_version.sql").is_none());
    }

    #[test]
    fn lowercase_prefixes_parse() {
        assert_eq!(parse("v12__Lower_case.sql").unwrap().version_num, 12);
    }

    #[test]
    fn a_date_stamped_prefix_is_rejected_not_collapsed() {
        // `2024-01-15` is not a version. Skipping to its first digit would sort
        // it at V2024; reading it as V0 would collide with a real V0. Rejected.
        assert!(parse("2024-01-15__Date_stamped.sql").is_none());
    }

    #[test]
    fn versions_sort_numerically_not_lexicographically() {
        let mut files = ["V10__Ten.sql", "V2__Two.sql", "V1__One.sql"]
            .iter()
            .map(|f| parse(f).unwrap())
            .collect::<Vec<_>>();
        files.sort();
        let nums: Vec<u64> = files.iter().map(|m| m.version_num).collect();
        assert_eq!(nums, vec![1, 2, 10]);
    }

    #[test]
    fn loads_splitgoal_migrations_up_and_down_pairs() {
        let dir = migrations_dir("splitgoal");
        assert!(dir.is_dir(), "expected migrations dir at {}", dir.display());

        let all = load_migrations("splitgoal").expect("load splitgoal migrations");
        let up_versions: Vec<u64> = all
            .iter()
            .filter(|m| m.direction == Direction::Up)
            .map(|m| m.version_num)
            .collect();
        let down_versions: Vec<u64> = all
            .iter()
            .filter(|m| m.direction == Direction::Down)
            .map(|m| m.version_num)
            .collect();

        assert_eq!(up_versions, (1..=14).collect::<Vec<_>>());
        assert_eq!(down_versions, (1..=14).collect::<Vec<_>>());
    }
}
