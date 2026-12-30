//! Auth guard: token -> `AuthUser` extractor.
//!
//! CON-001: SplitGoal issues no tokens. It verifies the auth_service EdDSA access
//! token and takes `sub` as the user id. The audience question is answered by
//! [`SplitGoalPolicy`] in `common::auth`, because no in-the-wild token ever
//! carries `aud: ["splitgoal"]` — `audience_for_scopes` is a closed match over
//! four services.
//!
//! The extractor is the only place a token is read. Handlers take `AuthUser` and
//! never see the header (KMP-003 on the server side).

use axum::extract::{FromRequestParts, State};
use axum::http::request::Parts;
use axum::response::{IntoResponse, Response};
use axum::Json;
use crate::state::AppState;
use common::auth::{bearer_token, is_legacy, AuthError, Claims, JwtVerifier, SplitGoalPolicy};
use serde_json::json;
use uuid::Uuid;

/// The authenticated caller. `user_id` is the token's `sub` (CON-001), guaranteed
/// to be a plain user UUID rather than an `sdk-app:` or `client:` sub.
#[derive(Debug, Clone)]
pub struct AuthUser {
    pub user_id: Uuid,
    pub username: String,
    pub roles: Vec<String>,
}

impl AuthUser {
    pub fn has_role(&self, role: &str) -> bool {
        self.roles.iter().any(|r| r.eq_ignore_ascii_case(role))
    }
}

/// The guard's state, injected as an extension by [`crate::routes::AuthGuardLayer`]
/// so the extractor can reach it from `Parts` alone.
///
/// (The alternative is to name the state concretely — `impl FromRequestParts<AppState>`
/// — which works, since every handler here runs on `Router<AppState>`. The extension
/// is kept so the extractor stays valid for any state type; [`AppStateSource`] is
/// what brings the pool in without giving that up.)
///
/// `verifier` is an `Option` because `verifier_from_env` returns `Ok(None)` when
/// no key is configured — the documented enforcement-off state.
#[derive(Clone)]
pub struct AuthGuardState {
    pub verifier: Option<std::sync::Arc<JwtVerifier>>,
    pub policy: SplitGoalPolicy,
    /// When true, a request with no Bearer header passes through with a synthetic
    /// caller. Development only; refused at boot in production by
    /// [`AuthGuardState::validate`].
    pub allow_no_auth: bool,
}

impl AuthGuardState {
    pub fn new(verifier: Option<std::sync::Arc<JwtVerifier>>, policy: SplitGoalPolicy, allow_no_auth: bool) -> Self {
        Self { verifier, policy, allow_no_auth }
    }

    /// Whether a token is actually verified.
    ///
    /// Deliberately *not* `verifier.is_some() || allow_no_auth`. With no key and
    /// `allow_no_auth=true` the guard is "on" only in the sense that it is
    /// configured, and it admits anonymous callers — reporting `enforcing: true`
    /// from `/v1/health/auth` in that state is a lie an operator would trust.
    /// `accepts_anonymous` below is the other half of the picture.
    pub fn is_enforcing(&self) -> bool {
        self.verifier.is_some()
    }

    /// Whether a request with no `Authorization` header is admitted. Only true in
    /// the development posture: a key configured *and* the flag set still
    /// requires a token, because the point of setting the key was to check it.
    pub fn accepts_anonymous(&self) -> bool {
        self.allow_no_auth && self.verifier.is_none()
    }

    /// Returns `Err` when the configuration cannot be trusted: a policy with no
    /// audiences would reject every token, and no-auth with no verifier would
    /// silently accept anything in production.
    pub fn validate(&self, is_production: bool) -> Result<(), String> {
        if self.policy.audiences.is_empty() && self.policy.scopes.is_empty() {
            return Err("SPLITGOAL_JWT_AUDIENCE and SPLITGOAL_JWT_SCOPE are both empty; every token would be rejected".to_string());
        }
        if self.verifier.is_none() && is_production && !self.allow_no_auth {
            return Err(
                "JWT_PUBLIC_KEY_PEM is unset in production. Set it, or set SPLITGOAL_ALLOW_NO_AUTH=true to accept unauthenticated requests.".to_string(),
            );
        }
        Ok(())
    }
}

/// The caller the no-auth path synthesises. Only reachable when
/// `SPLITGOAL_ALLOW_NO_AUTH=true` and no key is configured.
pub fn synthetic_dev_user() -> Uuid {
    uuid::Uuid::nil()
}

/// The minimum the [`AuthUser`] extractor needs from the router's state.
///
/// A trait rather than `impl FromRequestParts<AppState>` so the extractor keeps
/// working for any state type, while still reaching the pool to TASK-003's
/// auto-upsert. `PgPool` is an `Arc` underneath, so cloning it per call is free.
pub trait AppStateSource: Send + Sync {
    fn pool(&self) -> sqlx::postgres::PgPool;
}

impl AppStateSource for AppState {
    fn pool(&self) -> sqlx::postgres::PgPool {
        self.pool.clone()
    }
}

/// Whether a method writes.
///
/// The user row is only ensured ahead of writes, which keeps a read a read: a GET
/// stays side-effect free, and `GET /v1/users/me` keeps returning its
/// "call `/v1/users/sync` first" 404 for someone who has never synced — a message
/// that is only true, and only useful, while the ensure does not run on reads.
fn is_write(method: axum::http::Method) -> bool {
    !matches!(method, axum::http::Method::GET | axum::http::Method::HEAD | axum::http::Method::OPTIONS)
}

/// TASK-003's auto-trigger: the `users` row for a verified caller.
///
/// Every table that references a user has an FK to `users.id`, so an
/// authenticated-but-never-synced caller used to fail on the *first write* with
/// `Referenced row no longer exists (couple_members_user_id_fkey)` — a 500 whose
/// message names a constraint, not the thing to do about it. The client's contract
/// is to call `/v1/users/sync` on every valid session, but a deep link that opens
/// straight into pairing beats that call, and the FK is not going to know that.
///
/// The auth server is the authority on identity (CON-001), so a verified `sub` is
/// enough to create the row. `display_name` is a placeholder until `sync` arrives
/// and overwrites it — that upsert is `DO UPDATE`, so this never wins a conflict,
/// it only loses one.
///
/// Failures are logged rather than turned into a rejection: if this cannot write,
/// the handler cannot either, and letting the request through means the caller
/// sees the *real* error instead of one invented here.
async fn ensure_user(state: &impl AppStateSource, user: &AuthUser) {
    let conn = state.pool();
    let result = sqlx::query(
        "INSERT INTO users (id, display_name) VALUES ($1, $2) ON CONFLICT (id) DO NOTHING",
    )
    .bind(user.user_id)
    .bind(user.username.trim())
    .execute(&conn)
    .await;

    if let Err(e) = result {
        tracing::warn!(
            error = %e,
            user_id = %user.user_id,
            "could not ensure the user row; the handler will surface the real error"
        );
    }
}

impl<S: AppStateSource> FromRequestParts<S> for AuthUser {
    type Rejection = AuthRejection;

    async fn from_request_parts(parts: &mut Parts, state: &S) -> Result<Self, Self::Rejection> {
        let guard = parts
            .extensions
            .get::<AuthGuardState>()
            .cloned()
            .ok_or(AuthRejection::Misconfigured(
                "AuthGuardState is not in the request extensions; the auth layer is missing from the router",
            ))?;

        let header = parts
            .headers
            .get(axum::http::header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok());

        // Shared with the rest of the codebase rather than reimplemented here: the
        // inline version this replaced split the header itself and forgot the
        // scheme, so the *whole* `Bearer <jwt>` string went to the base64 decoder
        // and every valid token failed with a decode error that named the space at
        // offset 6 of "Bearer " as the offending symbol.
        let token = bearer_token(&parts.headers);

        // A header that is present but malformed is not the same as one that is
        // absent: the anonymous path is for the development posture, and silently
        // taking it because someone typo'd `Beares` would hide that.
        let Some(token) = token else {
            if !header.is_some() && guard.accepts_anonymous() {
                let dev = Self {
                    user_id: synthetic_dev_user(),
                    username: "dev".to_string(),
                    roles: vec!["admin".to_string()],
                };
                // Ensured too, not skipped: the nil-uuid dev caller is a caller
                // like any other, and a dev stack that 500s on its first POST
                // because nobody ever synced is the same bug with extra steps.
                if is_write(parts.method.clone()) {
                    ensure_user(state, &dev).await;
                }
                return Ok(dev);
            }
            return Err(AuthRejection::Unauthorized(AuthError::unauthorized(
                if header.is_some() {
                    "Expected an `Authorization: Bearer <token>` header"
                } else {
                    "Missing Authorization: Bearer <token> header"
                },
            )));
        };

        let verifier = guard.verifier.as_ref().ok_or(AuthRejection::Misconfigured(
            "A Bearer token was presented but no JWT verifier is configured (JWT_PUBLIC_KEY_PEM unset?)",
        ))?;

        // 1. Signature, issuer, expiry.
        let claims = verifier.verify(&token).map_err(AuthRejection::Unauthorized)?;

        // 2. SplitGoal's own audience/scope policy.
        //
        //    This is the *only* claim-level gate, and it subsumes the legacy check
        //    that used to sit here. A legacy token is one with both `aud` and
        //    `scopes` empty, which cannot satisfy `any()` over a non-empty policy,
        //    so it is already refused — it merely used to be refused by a separate
        //    branch with a vaguer message and the wrong status code. What the
        //    legacy case needs is a message that says so, not a second gate:
        //    "no audience and no scopes" is a different debugging session from
        //    "audience mismatch" and should be distinguishable in one place.
        let policy = guard.policy.clone();
        let audience_ok = claims.aud.iter().any(|a| policy.audiences.iter().any(|p| p == a));
        let scope_ok = claims
            .scopes
            .iter()
            .any(|s| s == "*" || policy.scopes.iter().any(|p| p == s));

        if !audience_ok || !scope_ok {
            // A legacy token is refused by this check on the merits — an empty
            // `aud` cannot satisfy `any()` — unless the operator opened the
            // escape hatch. Report which of the two happened, because "no claims
            // at all" and "claims that don't match" are different bugs.
            if is_legacy(&claims) && policy.allow_legacy {
                // Falls through: signature, issuer and expiry were all verified
                // above, and the claims name a real user. Only the audience is
                // missing, which is exactly the pre-migration shape.
            } else if is_legacy(&claims) {
                return Err(AuthRejection::Forbidden(AuthError::forbidden(
                    "Legacy token: no `aud` and no `scopes` claims, so it carries no audience to authorize against. Set JWT_ALLOW_LEGACY_TOKENS=true to admit it, or point SplitGoal at an auth server that mints audenced tokens.".to_string(),
                )));
            } else {
                return Err(AuthRejection::Forbidden(AuthError::forbidden(format!(
                    "Token claims do not name an audience and scope SplitGoal accepts (audiences {:?} vs {:?}; scopes {:?} vs {:?})",
                    claims.aud, policy.audiences, claims.scopes, policy.scopes
                ))));
            }
        }

        let user_id = claims.user_uuid().ok_or_else(|| {
            AuthRejection::Forbidden(AuthError::forbidden(format!("`{}` is a service sub, not a user", claims.sub)))
        })?;

        let user = Self {
            user_id,
            username: claims.username,
            roles: claims.roles,
        };

        // TASK-003's auto-trigger. Ahead of the handler rather than inside it so
        // every write endpoint is covered by one call site — `couples`, `tasks`,
        // `rewards` and `point_transactions` all hang an FK off `users.id`.
        if is_write(parts.method.clone()) {
            ensure_user(state, &user).await;
        }

        Ok(user)
    }
}

#[derive(Debug, thiserror::Error)]
pub enum AuthRejection {
    #[error("{0}")]
    Unauthorized(AuthError),
    #[error("{0}")]
    Forbidden(AuthError),
    #[error("auth misconfigured: {0}")]
    Misconfigured(&'static str),
}

impl AuthRejection {
    fn to_response(&self) -> Response {
        match self {
            Self::Unauthorized(e) => (axum::http::StatusCode::UNAUTHORIZED, Json(json!({
                "error": { "code": "UNAUTHORIZED", "message": e.message }
            }))).into_response(),
            Self::Forbidden(e) => (axum::http::StatusCode::FORBIDDEN, Json(json!({
                "error": { "code": "FORBIDDEN", "message": e.message }
            }))).into_response(),
            Self::Misconfigured(msg) => {
                tracing::error!(target: "splitgoal::auth", "{msg}");
                (
                    axum::http::StatusCode::INTERNAL_SERVER_ERROR,
                    Json(json!({
                        "error": { "code": "AUTH_MISCONFIGURED", "message": msg }
                    })),
                )
                    .into_response()
            }
        }
    }
}

impl IntoResponse for AuthRejection {
    fn into_response(self) -> Response {
        self.to_response()
    }
}

/// Health check that proves the wiring, not just the process: TASK-002's gate is
/// `401` without a token and `200` with a valid one.
///
/// Takes `State<AppState>` and not `State<AuthGuardState>` on purpose. This is the
/// router's *first* `.route()` call, so its state is the one that pins the whole
/// chain: `State<AuthGuardState>` would fix `S = AuthGuardState` for every route
/// after it and turn each `State<AppState>` handler into a mismatch.
pub async fn health_auth(State(state): State<AppState>, user: Result<AuthUser, AuthRejection>) -> Response {
    let guard = &state.auth;
    match user {
        Ok(u) => (
            axum::http::StatusCode::OK,
            Json(json!({
                "status": "ok",
                "user_id": u.user_id,
                "username": u.username,
                "roles": u.roles,
                "enforcing": guard.is_enforcing(),
                "anonymous_allowed": guard.accepts_anonymous(),
            })),
        )
            .into_response(),
        Err(rejection) => rejection.to_response(),
    }
}

/// The claims a verified token carried, for `/v1/auth/claims` debugging.
pub struct VerifiedClaims(pub Claims);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_synthetic_dev_user_is_the_nil_uuid() {
        // Not a random value: a test that sees a nil user id can tell the
        // no-auth path from a real one.
        assert_eq!(synthetic_dev_user(), Uuid::nil());
    }

    #[test]
    fn a_role_check_is_case_insensitive() {
        let u = AuthUser { user_id: Uuid::nil(), username: "x".into(), roles: vec!["Admin".into()] };
        assert!(u.has_role("admin"));
        assert!(u.has_role("ADMIN"));
        assert!(!u.has_role("user"));
    }
}
