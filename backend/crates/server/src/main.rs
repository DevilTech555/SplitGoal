//! Entry point.

use common::auth::JwtVerifier;
use server::config::ServerConfig;
use server::routes;
use server::state::AppState;
use std::sync::Arc;
use tokio::net::TcpListener;
use tokio::signal;
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| "splitgoal_server=info,server=info,tower_http=info".into()),
        )
        .init();

    let config = ServerConfig::from_env().map_err(|e| format!("config: {e}"))?;

    let verifier = config
        .jwt_public_key_pem
        .as_deref()
        .map(JwtVerifier::from_pem)
        .transpose()
        .map_err(|e| format!("JWT_PUBLIC_KEY_PEM: {e}"))?;

    let auth_state = server::auth::AuthGuardState::new(
        verifier.map(Arc::new),
        config.jwt_policy.clone(),
        config.allow_no_auth,
    );

    if let Err(e) = auth_state.validate(common::config::is_production_mode()) {
        if common::config::is_production_mode() {
            return Err(format!("auth: {e}").into());
        }
        tracing::warn!(target: "splitgoal::auth", "auth policy: {e}");
    }

    let port = config.port;

    let mut state = AppState::connect(config).await?;
    state.auth = Arc::new(auth_state);

    let app = routes::router(Arc::new(state));

    let addr = format!("0.0.0.0:{port}");
    let listener = TcpListener::bind(&addr).await?;
    tracing::info!("SplitGoal listening on {addr}");

    axum::serve(listener, app)
        .with_graceful_shutdown(shutdown_signal())
        .await?;

    tracing::info!("shutdown complete");
    Ok(())
}

async fn shutdown_signal() {
    let ctrl_c = async {
        signal::ctrl_c().await.expect("installing ctrl_c handler");
    };

    #[cfg(unix)]
    let terminate = async {
        signal::unix::signal(signal::unix::SignalKind::terminate())
            .expect("installing SIGTERM handler")
            .recv()
            .await;
    };

    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate => {},
    }
}
