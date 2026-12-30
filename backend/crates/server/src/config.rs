use common::auth::SplitGoalPolicy;
use common::config::{get_env, get_env_bool, get_env_list, get_env_or_default, init_env};

#[derive(Debug, Clone)]
pub struct ServerConfig {
    pub port: u16,
    pub database_url: String,
    pub db_max_connections: u32,
    /// `Option`, not a `bool`: an unset key means "no verifier configured", which
    /// is the documented enforcement-off state from `verifier_from_env`. A missing
    /// key and a present-but-empty one must not be conflated.
    pub jwt_public_key_pem: Option<String>,
    /// Refuse to boot with auth enforcement off outside of development.
    pub allow_no_auth: bool,
    pub jwt_policy: SplitGoalPolicy,
    /// Default IANA zone for a couple that does not state one.
    pub default_timezone: String,
    pub cors_origins: Vec<String>,
    /// REQ-008: hours between nudges on the same instance.
    pub nudge_cooldown_hours: i64,
    /// REQ-001: hours an invite code stays valid.
    pub invite_ttl_hours: i64,
    /// REQ-003: duo multiplier, as a percentage (150 = 1.5x).
    pub duo_multiplier_bp: i64,
    /// REQ-006: points a freeze costs.
    pub streak_freeze_cost: i32,
    pub run_migrations_on_boot: bool,
}

impl ServerConfig {
    pub fn from_env() -> Result<Self, String> {
        init_env();

        let database_url = get_env("SPLITGOAL_DB_URL")
            .or_else(|| get_env("DATABASE_URL"))
            .ok_or("`SPLITGOAL_DB_URL` (or `DATABASE_URL`) is required")?;

        let jwt_public_key_pem = get_env("JWT_PUBLIC_KEY_PEM");
        let allow_no_auth = get_env_bool("SPLITGOAL_ALLOW_NO_AUTH", false);

        Ok(Self {
            port: get_env_or_default("SPLITGOAL_SERVER_PORT", "8084").parse().map_err(|e| format!("SPLITGOAL_SERVER_PORT: {e}"))?,
            database_url,
            db_max_connections: get_env_or_default("SPLITGOAL_DB_MAX_CONNECTIONS", "10").parse().map_err(|e| format!("SPLITGOAL_DB_MAX_CONNECTIONS: {e}"))?,
            jwt_public_key_pem,
            allow_no_auth,
            jwt_policy: SplitGoalPolicy::from_env(),
            default_timezone: get_env_or_default("SPLITGOAL_DEFAULT_TIMEZONE", "UTC").to_string(),
            cors_origins: get_env_list("SPLITGOAL_CORS_ORIGINS", &["*"]),
            nudge_cooldown_hours: get_env_or_default("SPLITGOAL_NUDGE_COOLDOWN_HOURS", "4").parse().map_err(|e| format!("SPLITGOAL_NUDGE_COOLDOWN_HOURS: {e}"))?,
            invite_ttl_hours: get_env_or_default("SPLITGOAL_INVITE_TTL_HOURS", "48").parse().map_err(|e| format!("SPLITGOAL_INVITE_TTL_HOURS: {e}"))?,
            duo_multiplier_bp: get_env_or_default("SPLITGOAL_DUO_MULTIPLIER_BP", "150").parse().map_err(|e| format!("SPLITGOAL_DUO_MULTIPLIER_BP: {e}"))?,
            streak_freeze_cost: get_env_or_default("SPLITGOAL_STREAK_FREEZE_COST", "50").parse().map_err(|e| format!("SPLITGOAL_STREAK_FREEZE_COST: {e}"))?,
            run_migrations_on_boot: get_env_bool("SPLITGOAL_RUN_MIGRATIONS", true),
        })
    }

    /// A config that boots with no JWT key and no database requirement, for the
    /// integration tests that stand up the router in-process.
    #[cfg(test)]
    pub fn test_default(port: u16, database_url: String) -> Self {
        Self {
            port,
            database_url,
            db_max_connections: 5,
            jwt_public_key_pem: None,
            allow_no_auth: true,
            jwt_policy: SplitGoalPolicy::from_env(),
            default_timezone: "UTC".to_string(),
            cors_origins: vec!["*".to_string()],
            nudge_cooldown_hours: 4,
            invite_ttl_hours: 48,
            duo_multiplier_bp: 150,
            streak_freeze_cost: 50,
            run_migrations_on_boot: true,
        }
    }
}