//! `.env` discovery and small environment helpers.
//!
//! Mirrors `auth_service`'s `common::config` so the two repos behave the same
//! way when a developer points both at one checkout.

use std::env;
use std::path::Path;

/// Load `.env` from the current directory, searching upwards for a repo root.
///
/// SplitGoal's backend runs from `backend/`, so the repo-root `.env` is found by
/// the `../.env` probe before falling back to `dotenvy`'s own upward search.
pub fn init_env() {
    for candidate in [".env", "../.env", "../../.env"] {
        if Path::new(candidate).exists() {
            let _ = dotenvy::from_path(candidate);
            return;
        }
    }
    let _ = dotenvy::dotenv();
}

/// Reads an environment variable, treating blank and whitespace-only as unset.
pub fn get_env(key: &str) -> Option<String> {
    env::var(key).ok().filter(|v| !v.trim().is_empty())
}

pub fn get_env_or_default(key: &str, default: &str) -> String {
    get_env(key).unwrap_or_else(|| default.to_string())
}

/// Parses a boolean-ish environment variable. `false`/`0`/`no`/`off` are false;
/// anything unrecognised keeps `default` rather than guessing.
pub fn get_env_bool(key: &str, default: bool) -> bool {
    match get_env(key) {
        Some(v) => match v.trim().to_ascii_lowercase().as_str() {
            "true" | "1" | "yes" | "on" => true,
            "false" | "0" | "no" | "off" => false,
            _ => default,
        },
        None => default,
    }
}

/// Comma-separated list, trimmed, with blanks and duplicates removed.
/// Order is preserved because several of these are policies, not sets.
pub fn get_env_list(key: &str, default: &[&str]) -> Vec<String> {
    let raw = match get_env(key) {
        Some(v) => v,
        None => return default.iter().map(|s| s.to_string()).collect(),
    };
    let mut out: Vec<String> = Vec::new();
    for item in raw.split(',') {
        let trimmed = item.trim();
        if trimmed.is_empty() {
            continue;
        }
        if !out.iter().any(|v| v == trimmed) {
            out.push(trimmed.to_string());
        }
    }
    if out.is_empty() { default.iter().map(|s| s.to_string()).collect() } else { out }
}

/// Returns true when the service is running in production mode.
/// Checks `APP_ENV=production` or `DEVELOPMENT_MODE=false`.
pub fn is_production_mode() -> bool {
    let app_env = get_env_or_default("APP_ENV", "development").to_ascii_lowercase();
    let dev_mode = get_env("DEVELOPMENT_MODE").map(|v| v.to_ascii_lowercase());
    app_env == "production" || matches!(dev_mode.as_deref(), Some("false" | "0" | "no"))
}

/// Fail-fast validation for required secrets in production mode.
pub fn ensure_non_default_secret(
    name: &str,
    value: &str,
    forbidden_defaults: &[&str],
) -> Result<(), String> {
    let trimmed = value.trim();
    if trimmed.is_empty() || forbidden_defaults.contains(&trimmed) {
        return Err(format!(
            "Refusing to start in production: {name} is missing or still set to a well-known default."
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    static ENV_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn get_env_treats_blank_as_unset() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        env::set_var("SG_TEST_GET_ENV", "value");
        assert_eq!(get_env("SG_TEST_GET_ENV").as_deref(), Some("value"));
        env::set_var("SG_TEST_GET_ENV", "  ");
        assert_eq!(get_env("SG_TEST_GET_ENV"), None);
        env::remove_var("SG_TEST_GET_ENV");
    }

    #[test]
    fn get_env_list_preserves_order_and_dedupes() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        env::set_var("SG_TEST_LIST", " beta , alpha , beta ,, ");
        assert_eq!(get_env_list("SG_TEST_LIST", &["x"]), vec!["beta", "alpha"]);

        env::set_var("SG_TEST_LIST", " , , ");
        assert_eq!(get_env_list("SG_TEST_LIST", &["x", "y"]), vec!["x", "y"]);
        env::remove_var("SG_TEST_LIST");
    }

    #[test]
    fn get_env_bool_keeps_default_on_unrecognised_values() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        env::remove_var("SG_TEST_BOOL");
        assert!(get_env_bool("SG_TEST_BOOL", true));
        env::set_var("SG_TEST_BOOL", "maybe");
        assert!(!get_env_bool("SG_TEST_BOOL", false));
        for flag in ["true", "1", "YES", "on"] {
            env::set_var("SG_TEST_BOOL", flag);
            assert!(get_env_bool("SG_TEST_BOOL", false), "{flag} is true");
        }
        for flag in ["false", "0", "No", "off"] {
            env::set_var("SG_TEST_BOOL", flag);
            assert!(!get_env_bool("SG_TEST_BOOL", true), "{flag} is false");
        }
        env::remove_var("SG_TEST_BOOL");
    }

    #[test]
    fn is_production_mode_reads_app_env_and_development_mode() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        env::remove_var("APP_ENV");
        env::remove_var("DEVELOPMENT_MODE");
        assert!(!is_production_mode(), "defaults to development");

        env::set_var("APP_ENV", "production");
        assert!(is_production_mode());

        env::remove_var("APP_ENV");
        for flag in ["false", "0", "no"] {
            env::set_var("DEVELOPMENT_MODE", flag);
            assert!(is_production_mode(), "DEVELOPMENT_MODE={flag} means production");
        }
        for flag in ["true", "1", "yes"] {
            env::set_var("DEVELOPMENT_MODE", flag);
            assert!(!is_production_mode(), "DEVELOPMENT_MODE={flag} stays development");
        }
        env::remove_var("APP_ENV");
        env::remove_var("DEVELOPMENT_MODE");
    }
}