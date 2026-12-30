use crate::auth::AuthGuardState;
use crate::config::ServerConfig;
use common::db::create_postgres_pool;
use sqlx::postgres::PgPool;
use std::sync::Arc;

use crate::events::EventBus;

#[derive(Clone)]
pub struct AppState {
    pub config: Arc<ServerConfig>,
    pub pool: PgPool,
    pub auth: Arc<AuthGuardState>,
    pub events: Arc<EventBus>,
}

impl AppState {
    pub async fn connect(config: ServerConfig) -> Result<Self, Box<dyn std::error::Error + Send + Sync>> {
        let pool = create_postgres_pool(&config.database_url, config.db_max_connections).await?;

        if config.run_migrations_on_boot {
            match common::migrations::run_migrations(&pool, "splitgoal").await {
                Ok(n) if n > 0 => tracing::info!(count = n, "applied migrations on boot"),
                Ok(_) => {}
                Err(e) => {
                    // Warn, not abort: a read-only replica or a locked
                    // schema_migrations should not take the API down, and the
                    // explicit `splitgoal-migrate` binary is the authority.
                    tracing::warn!(error = %e, "boot migrations failed; run `splitgoal-migrate up`");
                }
            }
        }

        Ok(Self {
            config: Arc::new(config),
            pool,
            auth: Arc::new(AuthGuardState::new(None, common::auth::SplitGoalPolicy::from_env(), false)),
            events: Arc::new(EventBus::new()),
        })
    }
}

/// Rebuilds the state with a configured verifier. Split from `connect` so the
/// tests can stand the router up without a real auth key.
pub fn with_verifier(mut state: AppState, verifier: Option<Arc<common::auth::JwtVerifier>>) -> AppState {
    let policy = state.config.jwt_policy.clone();
    let allow_no_auth = state.auth.allow_no_auth;
    state.auth = Arc::new(AuthGuardState::new(verifier, policy, allow_no_auth));
    state
}
