//! Shared authentication primitives for the SplitGoal backend.
//!
//! This module contains:
//!
//! * [`SplitGoalPolicy`] - the audience / scope policy used by the API gateway
//!   and the resource servers.
//! * [`AuthError`] - a small error type carrying a human readable message.
//! * [`Claims`] - the JWT payload (with a tolerant `aud` deserializer that
//!   accepts a single string, an array, or nothing at all).
//! * [`bearer_token`] / [`is_legacy`] - request level helpers.
//! * [`JwtVerifier`] - EdDSA (Ed25519) JWT verification built on top of
//!   `jsonwebtoken`.
//! * [`encode_claims`] - a test/fixture helper that signs a [`Claims`] payload
//!   without pulling `ed25519-dalek` into the regular dependency graph.

use axum::http::HeaderMap;
use base64::Engine as _;
use serde::{Deserialize, Serialize};

/// Audience identifier of the SplitGoal service itself.
pub const SERVICE_SPLITGOAL: &str = "splitgoal-service";

/// Audience identifier of the auth service.
pub const SERVICE_AUTH: &str = "auth-service";

/// Default audiences accepted when nothing is configured.
const DEFAULT_AUDIENCES: [&str; 2] = [SERVICE_SPLITGOAL, SERVICE_AUTH];

/// Default scopes accepted when nothing is configured.
const DEFAULT_SCOPES: [&str; 2] = ["profile:read", "profile:write"];

/// SubjectPublicKeyInfo (SPKI) DER prefix for an Ed25519 public key.
///
/// `SEQUENCE { SEQUENCE { OID 1.3.101.110 }, BIT STRING }`
const ED25519_SPKI_PREFIX: [u8; 12] = [
    0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
];

/// PKCS#8 v1 DER prefix for an Ed25519 private key (RFC 8410).
///
/// `SEQUENCE { INTEGER 0, SEQUENCE { OID 1.3.101.110 }, OCTET STRING (32) }`
const ED25519_PKCS8_PREFIX: [u8; 16] = [
    0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20,
];

/// Raw Ed25519 public key length in bytes.
const ED25519_RAW_PUBLIC_KEY_LEN: usize = 32;

/// SPKI DER encoded Ed25519 public key length in bytes.
const ED25519_SPKI_PUBLIC_KEY_LEN: usize = 44;

/// Clock skew (in seconds) tolerated when validating `exp` / `nbf`.
const JWT_LEEWAY_SECONDS: u64 = 60;

/// Audience / scope policy applied to incoming bearer tokens.
#[derive(Debug, Clone)]
pub struct SplitGoalPolicy {
    /// Accepted `aud` values.
    pub audiences: Vec<String>,
    /// Accepted `scopes` (a token is allowed when it holds at least one).
    pub scopes: Vec<String>,
    /// Whether tokens without `aud` and `scopes` (legacy tokens) are accepted.
    pub allow_legacy: bool,
}

impl Default for SplitGoalPolicy {
    fn default() -> Self {
        Self {
            audiences: DEFAULT_AUDIENCES
                .iter()
                .map(|audience| (*audience).to_string())
                .collect(),
            scopes: DEFAULT_SCOPES
                .iter()
                .map(|scope| (*scope).to_string())
                .collect(),
            allow_legacy: false,
        }
    }
}

impl SplitGoalPolicy {
    /// Builds the policy from the environment, falling back to the defaults.
    pub fn from_env() -> Self {
        use crate::config::{get_env_bool, get_env_list};
        Self {
            audiences: get_env_list("SPLITGOAL_JWT_AUDIENCE", &DEFAULT_AUDIENCES),
            scopes: get_env_list("SPLITGOAL_JWT_SCOPE", &DEFAULT_SCOPES),
            allow_legacy: get_env_bool("JWT_ALLOW_LEGACY_TOKENS", false),
        }
    }
}

/// Authentication failure carrying a message suitable for logs and responses.
#[derive(Debug, Clone, thiserror::Error)]
#[error("{message}")]
pub struct AuthError {
    /// Human readable description of the failure.
    pub message: String,
}

impl AuthError {
    /// 401-style failure (missing / malformed / expired credentials).
    pub fn unauthorized(msg: impl Into<String>) -> Self {
        Self {
            message: msg.into(),
        }
    }

    /// 403-style failure (valid credentials, insufficient audience/scope).
    pub fn forbidden(msg: impl Into<String>) -> Self {
        Self {
            message: msg.into(),
        }
    }
}

/// JWT payload shared by every SplitGoal service.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Claims {
    /// Subject: either a user UUID or a service identifier such as `sdk-app:x`.
    pub sub: String,

    /// Display name of the user (optional in legacy tokens).
    #[serde(default)]
    pub username: String,

    /// Expiration time (seconds since the epoch).
    pub exp: i64,

    /// Issued at time (seconds since the epoch).
    #[serde(default)]
    pub iat: i64,

    /// Unique token identifier.
    #[serde(default)]
    pub jti: String,

    /// Realm roles.
    #[serde(default)]
    pub roles: Vec<String>,

    /// Accepted audiences; a single JSON string is normalized to a one element
    /// vector and `null` / missing values become an empty vector.
    #[serde(default, deserialize_with = "deserialize_aud")]
    pub aud: Vec<String>,

    /// Granted scopes.
    #[serde(default)]
    pub scopes: Vec<String>,

    /// `access` or `refresh`.
    #[serde(default)]
    pub token_type: String,

    /// Issuer.
    #[serde(default)]
    pub iss: String,
}

impl Claims {
    /// Parses `sub` as a user UUID.
    ///
    /// Service principals (`sdk-app:...`, `client:...`, ...) contain a `:` and
    /// are therefore rejected.
    pub fn user_uuid(&self) -> Option<uuid::Uuid> {
        let trimmed = self.sub.trim();
        if trimmed.is_empty() || trimmed.contains(':') {
            return None;
        }
        uuid::Uuid::parse_str(trimmed).ok()
    }
}

/// A token is "legacy" when it carries neither audiences nor scopes.
pub fn is_legacy(claims: &Claims) -> bool {
    claims.aud.is_empty() && claims.scopes.is_empty()
}

/// Extracts the bearer token from the `Authorization` header.
///
/// Accepts `Bearer <token>` with a case-insensitive scheme and surrounding
/// whitespace; rejects a missing header, a non UTF-8 value, a wrong scheme, an
/// empty token and any extra whitespace separated segment.
pub fn bearer_token(headers: &HeaderMap) -> Option<String> {
    let raw = headers
        .get(axum::http::header::AUTHORIZATION)?
        .to_str()
        .ok()?;

    let mut parts = raw.split_whitespace();

    let scheme = parts.next()?;
    if !scheme.eq_ignore_ascii_case("bearer") {
        return None;
    }

    let token = parts.next()?;
    if token.is_empty() {
        return None;
    }

    if parts.next().is_some() {
        return None;
    }

    Some(token.to_string())
}

/// Ed25519 JWT verifier.
#[derive(Clone)]
pub struct JwtVerifier {
    decoding_key: jsonwebtoken::DecodingKey,
}

impl JwtVerifier {
    /// Builds a verifier from a raw 32 byte Ed25519 public key.
    pub fn from_public_key_bytes(bytes: &[u8]) -> Self {
        Self {
            decoding_key: jsonwebtoken::DecodingKey::from_ed_der(bytes),
        }
    }

    /// Builds a verifier from a PEM document or from a bare base64 encoded key.
    ///
    /// Accepted inputs:
    ///
    /// * a PEM document (`-----BEGIN ... -----`) with real or escaped newlines,
    /// * base64 of a 44 byte SPKI DER structure,
    /// * base64 of a raw 32 byte Ed25519 public key.
    pub fn from_pem(pem: &str) -> Result<Self, String> {
        let normalized = pem.replace("\\n", "\n");
        let normalized = normalized.trim();

        if normalized.is_empty() {
            return Err("JWT public key is empty".to_string());
        }

        if normalized.contains("-----BEGIN") {
            let decoding_key =
                jsonwebtoken::DecodingKey::from_ed_pem(normalized.as_bytes())
                    .map_err(|e| format!("Failed to parse JWT public key PEM: {e}"))?;
            return Ok(Self { decoding_key });
        }

        let stripped: String = normalized
            .chars()
            .filter(|c| !c.is_ascii_whitespace())
            .collect();

        let raw = base64::engine::general_purpose::STANDARD
            .decode(stripped.as_bytes())
            .map_err(|e| format!("Failed to base64-decode JWT public key: {e}"))?;

        if raw.len() == ED25519_RAW_PUBLIC_KEY_LEN {
            return Ok(Self {
                decoding_key: jsonwebtoken::DecodingKey::from_ed_der(&raw),
            });
        }

        if raw.len() == ED25519_SPKI_PUBLIC_KEY_LEN
            && raw.starts_with(&ED25519_SPKI_PREFIX)
        {
            return Ok(Self {
                decoding_key: jsonwebtoken::DecodingKey::from_ed_der(&raw[12..]),
            });
        }

        Err(format!(
            "Unsupported JWT public key: expected {} raw bytes or {} SPKI DER bytes, got {} bytes",
            ED25519_RAW_PUBLIC_KEY_LEN,
            ED25519_SPKI_PUBLIC_KEY_LEN,
            raw.len()
        ))
    }

    /// Verifies the signature and the time based claims of `token`.
    ///
    /// Audience and scope checks are delegated to [`SplitGoalPolicy`] so that
    /// `validate_aud` is disabled here.
    pub fn verify(&self, token: &str) -> Result<Claims, AuthError> {
        let mut validation = jsonwebtoken::Validation::new(jsonwebtoken::Algorithm::EdDSA);
        validation.leeway = JWT_LEEWAY_SECONDS;
        validation.validate_aud = false;

        jsonwebtoken::decode::<Claims>(token, &self.decoding_key, &validation)
            .map(|data| data.claims)
            .map_err(|e| AuthError::unauthorized(format!("Invalid token: {e}")))
    }
}

/// Builds a [`JwtVerifier`] from `JWT_PUBLIC_KEY_PEM`.
///
/// Returns `Ok(None)` when the variable is unset so that callers can decide
/// whether verification is mandatory.
pub fn verifier_from_env() -> Result<Option<JwtVerifier>, String> {
    match crate::config::get_env("JWT_PUBLIC_KEY_PEM") {
        None => Ok(None),
        Some(pem) => JwtVerifier::from_pem(&pem).map(Some),
    }
}

/// Signs `claims` with the Ed25519 private key described by `seed`.
///
/// The 32 byte seed is wrapped into an RFC 8410 PKCS#8 v1 DER structure so that
/// no additional crypto dependency is required.
pub fn encode_claims(claims: &Claims, seed: &[u8; 32]) -> Result<String, String> {
    let mut pkcs8_der = Vec::with_capacity(ED25519_PKCS8_PREFIX.len() + seed.len());
    pkcs8_der.extend_from_slice(&ED25519_PKCS8_PREFIX);
    pkcs8_der.extend_from_slice(seed);

    let encoding_key = jsonwebtoken::EncodingKey::from_ed_der(&pkcs8_der);

    jsonwebtoken::encode(
        &jsonwebtoken::Header::new(jsonwebtoken::Algorithm::EdDSA),
        claims,
        &encoding_key,
    )
    .map_err(|e| format!("Failed to encode JWT: {e}"))
}

/// Tolerant `aud` deserializer: `null` / missing -> empty, string -> one
/// element vector, array -> vector.
fn deserialize_aud<'de, D>(deserializer: D) -> Result<Vec<String>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let value = serde_json::Value::deserialize(deserializer)?;
    Ok(match value {
        serde_json::Value::Null => Vec::new(),
        serde_json::Value::String(single) => vec![single],
        serde_json::Value::Array(items) => items
            .into_iter()
            .filter_map(|item| match item {
                serde_json::Value::String(single) => Some(single),
                other => Some(other.to_string()),
            })
            .collect(),
        other => vec![other.to_string()],
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::{HeaderMap, HeaderValue};
    use ed25519_dalek::SigningKey;

    const TEST_SEED: [u8; 32] = [42u8; 32];
    const OTHER_SEED: [u8; 32] = [7u8; 32];

    fn auth_headers(value: &str) -> HeaderMap {
        let mut headers = HeaderMap::new();
        headers.insert(
            axum::http::header::AUTHORIZATION,
            HeaderValue::from_str(value).expect("valid header value"),
        );
        headers
    }

    fn sample_claims() -> Claims {
        let now = chrono::Utc::now().timestamp();
        Claims {
            sub: "11111111-2222-3333-4444-555555555555".to_string(),
            username: "tester".to_string(),
            exp: now + 3600,
            iat: now,
            jti: "jti-123".to_string(),
            roles: vec!["user".to_string(), "admin".to_string()],
            aud: vec![SERVICE_SPLITGOAL.to_string()],
            scopes: vec!["profile:read".to_string()],
            token_type: "access".to_string(),
            iss: "splitgoal".to_string(),
        }
    }

    fn signing_key(seed: &[u8; 32]) -> SigningKey {
        SigningKey::from_bytes(seed)
    }

    fn spki_der(public: &[u8; 32]) -> Vec<u8> {
        let mut der = Vec::with_capacity(ED25519_SPKI_PREFIX.len() + public.len());
        der.extend_from_slice(&ED25519_SPKI_PREFIX);
        der.extend_from_slice(public);
        der
    }

    fn pem_from_der(der: &[u8]) -> String {
        let encoded = base64::engine::general_purpose::STANDARD.encode(der);
        let mut pem = String::from("-----BEGIN PUBLIC KEY-----\n");
        for chunk in encoded.as_bytes().chunks(64) {
            pem.push_str(std::str::from_utf8(chunk).expect("ascii chunk"));
            pem.push('\n');
        }
        pem.push_str("-----END PUBLIC KEY-----\n");
        pem
    }

    fn verifier_for(seed: &[u8; 32]) -> JwtVerifier {
        JwtVerifier::from_public_key_bytes(&signing_key(seed).verifying_key().to_bytes())
    }

    #[test]
    fn bearer_token_extracts_token() {
        let headers = auth_headers("Bearer abc.def.ghi");
        assert_eq!(bearer_token(&headers).as_deref(), Some("abc.def.ghi"));
    }

    #[test]
    fn bearer_token_accepts_lowercase_scheme() {
        let headers = auth_headers("bearer abc.def.ghi");
        assert_eq!(bearer_token(&headers).as_deref(), Some("abc.def.ghi"));
    }

    #[test]
    fn bearer_token_tolerates_extra_whitespace() {
        let headers = auth_headers("   BeArEr    abc.def.ghi   ");
        assert_eq!(bearer_token(&headers).as_deref(), Some("abc.def.ghi"));
    }

    #[test]
    fn bearer_token_rejects_missing_header() {
        let headers = HeaderMap::new();
        assert_eq!(bearer_token(&headers), None);
    }

    #[test]
    fn bearer_token_rejects_wrong_scheme() {
        let headers = auth_headers("Basic abc.def.ghi");
        assert_eq!(bearer_token(&headers), None);
    }

    #[test]
    fn bearer_token_rejects_empty_token() {
        let headers = auth_headers("Bearer ");
        assert_eq!(bearer_token(&headers), None);
    }

    #[test]
    fn bearer_token_rejects_extra_segment() {
        let headers = auth_headers("Bearer abc.def.ghi extra");
        assert_eq!(bearer_token(&headers), None);
    }

    #[test]
    fn is_legacy_detects_tokens_without_aud_and_scopes() {
        let mut claims = sample_claims();
        assert!(!is_legacy(&claims));

        claims.aud.clear();
        claims.scopes.clear();
        assert!(is_legacy(&claims));

        claims.aud.push(SERVICE_AUTH.to_string());
        assert!(!is_legacy(&claims));

        let mut claims = sample_claims();
        claims.aud.clear();
        claims.scopes.push("profile:write".to_string());
        assert!(!is_legacy(&claims));
    }

    #[test]
    fn user_uuid_parses_plain_uuid() {
        let claims = sample_claims();
        assert_eq!(
            claims.user_uuid(),
            Some(uuid::Uuid::parse_str("11111111-2222-3333-4444-555555555555").unwrap())
        );
    }

    #[test]
    fn user_uuid_rejects_service_principals() {
        let mut claims = sample_claims();
        claims.sub = "sdk-app:0f0f0f0f-0000-0000-0000-000000000000".to_string();
        assert_eq!(claims.user_uuid(), None);

        claims.sub = "client:mobile".to_string();
        assert_eq!(claims.user_uuid(), None);
    }

    #[test]
    fn user_uuid_rejects_invalid_string() {
        let mut claims = sample_claims();
        claims.sub = "not-a-uuid".to_string();
        assert_eq!(claims.user_uuid(), None);
    }

    #[test]
    fn claims_aud_accepts_string_array_and_missing() {
        let as_string: Claims = serde_json::from_str(
            r#"{"sub":"u","exp":1,"aud":"splitgoal-service"}"#,
        )
        .expect("string aud");
        assert_eq!(as_string.aud, vec![SERVICE_SPLITGOAL.to_string()]);

        let as_array: Claims = serde_json::from_str(
            r#"{"sub":"u","exp":1,"aud":["splitgoal-service","auth-service"]}"#,
        )
        .expect("array aud");
        assert_eq!(
            as_array.aud,
            vec![SERVICE_SPLITGOAL.to_string(), SERVICE_AUTH.to_string()]
        );

        let omitted: Claims = serde_json::from_str(r#"{"sub":"u","exp":1}"#)
            .expect("omitted aud");
        assert!(omitted.aud.is_empty());

        let null: Claims = serde_json::from_str(r#"{"sub":"u","exp":1,"aud":null}"#)
            .expect("null aud");
        assert!(null.aud.is_empty());
    }

    #[test]
    fn policy_defaults_are_applied() {
        let policy = SplitGoalPolicy::default();
        assert_eq!(
            policy.audiences,
            vec![SERVICE_SPLITGOAL.to_string(), SERVICE_AUTH.to_string()]
        );
        assert_eq!(
            policy.scopes,
            vec!["profile:read".to_string(), "profile:write".to_string()]
        );
        assert!(!policy.allow_legacy);
    }

    #[test]
    fn encode_and_verify_roundtrip() {
        let verifier = verifier_for(&TEST_SEED);
        let claims = sample_claims();
        let token = encode_claims(&claims, &TEST_SEED).expect("encode claims");

        let decoded = verifier.verify(&token).expect("verify token");
        assert_eq!(decoded.sub, claims.sub);
        assert_eq!(decoded.username, claims.username);
        assert_eq!(decoded.exp, claims.exp);
        assert_eq!(decoded.iat, claims.iat);
        assert_eq!(decoded.jti, claims.jti);
        assert_eq!(decoded.roles, claims.roles);
        assert_eq!(decoded.aud, claims.aud);
        assert_eq!(decoded.scopes, claims.scopes);
        assert_eq!(decoded.token_type, claims.token_type);
        assert_eq!(decoded.iss, claims.iss);
    }

    #[test]
    fn verify_rejects_token_signed_with_another_key() {
        let verifier = verifier_for(&TEST_SEED);
        let token = encode_claims(&sample_claims(), &OTHER_SEED).expect("encode claims");
        let err = verifier.verify(&token).expect_err("wrong key");
        assert!(err.message.starts_with("Invalid token:"));
    }

    #[test]
    fn from_pem_accepts_spki_pem() {
        let public = signing_key(&TEST_SEED).verifying_key().to_bytes();
        let pem = pem_from_der(&spki_der(&public));

        let verifier = JwtVerifier::from_pem(&pem).expect("spki pem");
        let token = encode_claims(&sample_claims(), &TEST_SEED).expect("encode claims");
        assert!(verifier.verify(&token).is_ok());
    }

    #[test]
    fn from_pem_accepts_escaped_newlines() {
        let public = signing_key(&TEST_SEED).verifying_key().to_bytes();
        let pem = pem_from_der(&spki_der(&public));
        let escaped = pem.replace('\n', "\\n");

        let verifier = JwtVerifier::from_pem(&escaped).expect("escaped pem");
        let token = encode_claims(&sample_claims(), &TEST_SEED).expect("encode claims");
        assert!(verifier.verify(&token).is_ok());
    }

    #[test]
    fn from_pem_accepts_bare_base64_spki() {
        let public = signing_key(&TEST_SEED).verifying_key().to_bytes();
        let encoded = base64::engine::general_purpose::STANDARD.encode(spki_der(&public));

        let verifier = JwtVerifier::from_pem(&encoded).expect("bare spki base64");
        let token = encode_claims(&sample_claims(), &TEST_SEED).expect("encode claims");
        assert!(verifier.verify(&token).is_ok());
    }

    #[test]
    fn from_pem_accepts_bare_base64_raw_key() {
        let public = signing_key(&TEST_SEED).verifying_key().to_bytes();
        let encoded = base64::engine::general_purpose::STANDARD.encode(public);

        let verifier = JwtVerifier::from_pem(&encoded).expect("bare raw base64");
        let token = encode_claims(&sample_claims(), &TEST_SEED).expect("encode claims");
        assert!(verifier.verify(&token).is_ok());
    }

    #[test]
    fn from_pem_rejects_invalid_input() {
        assert!(JwtVerifier::from_pem("").is_err());
        assert!(JwtVerifier::from_pem("   \n  ").is_err());
        assert!(JwtVerifier::from_pem("not base64 !!!").is_err());

        let wrong_length =
            base64::engine::general_purpose::STANDARD.encode([1u8; 16]);
        assert!(JwtVerifier::from_pem(&wrong_length).is_err());

        let broken_pem = "-----BEGIN PUBLIC KEY-----\n!!!!\n-----END PUBLIC KEY-----";
        assert!(JwtVerifier::from_pem(broken_pem).is_err());
    }

    #[test]
    fn verify_rejects_token_expired_beyond_leeway() {
        let now = chrono::Utc::now().timestamp();
        let mut claims = sample_claims();
        claims.iat = now - 7200;
        claims.exp = now - 120;

        let token = encode_claims(&claims, &TEST_SEED).expect("encode claims");
        let verifier = verifier_for(&TEST_SEED);

        let err = verifier.verify(&token).expect_err("expired token");
        assert!(err.message.contains("Invalid token"));
    }

    #[test]
    fn verify_accepts_token_within_leeway() {
        let now = chrono::Utc::now().timestamp();
        let mut claims = sample_claims();
        claims.iat = now - 7200;
        claims.exp = now - 30;

        let token = encode_claims(&claims, &TEST_SEED).expect("encode claims");
        let verifier = verifier_for(&TEST_SEED);

        let decoded = verifier.verify(&token).expect("token within leeway");
        assert_eq!(decoded.sub, claims.sub);
    }
}
