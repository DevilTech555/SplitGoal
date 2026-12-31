//! HTTP error type and the `{"error": {"code", "message"}}` envelope.

use axum::http::{HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::json;

#[derive(Debug, thiserror::Error)]
pub enum ApiError {
    #[error("{code}: {message}")]
    Status {
        status: StatusCode,
        code: &'static str,
        message: String,
    },
    #[error("database error: {0}")]
    Db(sqlx::Error),
    #[error("{0}")]
    Internal(String),
}

impl ApiError {
    pub fn bad_request(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::BAD_REQUEST,
            code,
            message: message.into(),
        }
    }

    pub fn unauthorized(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::UNAUTHORIZED,
            code,
            message: message.into(),
        }
    }

    pub fn forbidden(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::FORBIDDEN,
            code,
            message: message.into(),
        }
    }

    pub fn not_found(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::NOT_FOUND,
            code,
            message: message.into(),
        }
    }

    pub fn conflict(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::CONFLICT,
            code,
            message: message.into(),
        }
    }

    pub fn unprocessable(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::UNPROCESSABLE_ENTITY,
            code,
            message: message.into(),
        }
    }

    pub fn internal(code: &'static str, message: impl Into<String>) -> Self {
        Self::Status {
            status: StatusCode::INTERNAL_SERVER_ERROR,
            code,
            message: message.into(),
        }
    }

    pub fn code(&self) -> &'static str {
        match self {
            Self::Status { code, .. } => code,
            Self::Db(_) | Self::Internal(_) => "INTERNAL",
        }
    }

    pub fn status(&self) -> StatusCode {
        match self {
            Self::Status { status, .. } => *status,
            Self::Db(_) | Self::Internal(_) => StatusCode::INTERNAL_SERVER_ERROR,
        }
    }

    /// The `{"error": {"code", "message"}}` envelope.
    fn body(&self) -> serde_json::Value {
        let (code, message): (&str, std::borrow::Cow<'_, str>) = match self {
            Self::Status { code, message, .. } => (*code, std::borrow::Cow::Borrowed(message.as_str())),
            Self::Db(e) => ("INTERNAL", std::borrow::Cow::Owned(db_message(e))),
            Self::Internal(e) => ("INTERNAL", std::borrow::Cow::Owned(e.to_string())),
        };
        json!({ "error": { "code": code, "message": message.as_ref() } })
    }
}

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        let status = self.status();
        let code = self.code();
        let body = self.body();
        let mut resp = (status, axum::Json(body)).into_response();
        // `x-error-code` so clients can branch without parsing the body.
        resp.headers_mut()
            .insert("x-error-code", HeaderValue::from_static(code));
        resp
    }
}

impl From<uuid::Error> for ApiError {
    fn from(e: uuid::Error) -> Self {
        Self::internal("INVALID_UUID", e.to_string())
    }
}

impl From<std::convert::Infallible> for ApiError {
    fn from(e: std::convert::Infallible) -> Self {
        match e {}
    }
}

impl From<sqlx::Error> for ApiError {
    fn from(err: sqlx::Error) -> Self {
        Self::from_pg(err)
    }
}

/// Parses a path UUID parameter, returning `400 INVALID_ID` on malformed input.
pub fn parse_uuid(raw: &str) -> Result<uuid::Uuid, ApiError> {
    uuid::Uuid::parse_str(raw.trim())
        .map_err(|_| ApiError::bad_request("INVALID_ID", format!("`{raw}` is not a valid UUID")))
}

/// Renders a `sqlx::Error` as the message clients see.
///
/// The interesting cases are the ones that carry a domain meaning rather than a
/// database one: the pairing-cap constraint (REQ-001) and the check-off UNIQUE
/// (CON-004) both surface as a `23514`/`23505` from a constraint the handler
/// cannot see, because the trigger and the unique index fire inside the same
/// transaction as the insert.
fn db_message(err: &sqlx::Error) -> String {
    match err {
        sqlx::Error::Database(d) => {
            let constraint = d.constraint().unwrap_or_default();
            let code = d.code().unwrap_or_default();
            let message = d.message();

            if code == "23505" {
                if constraint.contains("idempotency") || constraint.contains("redemption") {
                    return "Reward already redeemed with this idempotency key".to_string();
                }
                if constraint.contains("completion") || constraint.contains("instance") {
                    return "Task already completed".to_string();
                }
                if constraint.contains("invite_code") {
                    return "Invite code collision, retry the request".to_string();
                }
                format!("Duplicate value in {constraint}")
            } else if code == "23514" {
                if constraint.contains("member") || message.contains("2 active members") {
                    return "Couple already has 2 active members".to_string();
                }
                message.to_string()
            } else if code == "23503" {
                format!("Referenced row no longer exists ({constraint})")
            } else {
                message.to_string()
            }
        }
        other => other.to_string(),
    }
}

/// Maps a Postgres error to the domain error the route returns, so a handler can
/// `map_err(ApiError::from_pg)` at the end of a transaction.
impl ApiError {
    /// `sqlx::Error` is not `Clone`, so inspecting it by reference and then
    /// owning it needs an explicit handoff on the fall-through arms.
    pub fn from_pg(err: sqlx::Error) -> Self {
        let classified = match &err {
            sqlx::Error::Database(d) => {
                let code = d.code().unwrap_or_default();
                let constraint = d.constraint().unwrap_or_default();
                match code.as_ref() {
                    "23505" if constraint.contains("idempotency") || constraint.contains("redemption") => {
                        Some(ApiError::conflict("DUPLICATE_REDEMPTION", db_message(&err)))
                    }
                    "23505" if constraint.contains("completion") || constraint.contains("instance") => {
                        Some(ApiError::conflict("ALREADY_COMPLETED", db_message(&err)))
                    }
                    "23505" if constraint.contains("invite_code") => {
                        Some(ApiError::conflict("INVITE_CODE_TAKEN", db_message(&err)))
                    }
                    "23514" if constraint.contains("member") => {
                        Some(ApiError::conflict("COUPLE_FULL", db_message(&err)))
                    }
                    "23503" => Some(ApiError::conflict("REFERENCED_ROW_MISSING", db_message(&err))),
                    _ => None,
                }
            }
            _ => None,
        };
        classified.unwrap_or(Self::Db(err))
    }
}
