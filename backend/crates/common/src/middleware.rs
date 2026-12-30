//! Standard HTTP layers: permissive CORS, request-id, and tracing.
//!
//! CORS is open because the only real clients are a Compose app and a browser
//! dev harness; the API is protected by bearer tokens, not by origin.

use axum::http::{HeaderName, Method};
use tower_http::cors::{Any, CorsLayer};
use tower_http::request_id::{MakeRequestUuid, PropagateRequestIdLayer, SetRequestIdLayer};
use tower_http::trace::TraceLayer;

pub static REQUEST_ID_HEADER: HeaderName = HeaderName::from_static("x-request-id");

/// Standard permissive CORS layer allowing all standard methods, common auth
/// headers, and exposing `x-request-id` and `content-type`.
pub fn cors_layer() -> CorsLayer {
    CorsLayer::new()
        .allow_origin(Any)
        .allow_methods([
            Method::GET,
            Method::POST,
            Method::PUT,
            Method::PATCH,
            Method::DELETE,
            Method::OPTIONS,
        ])
        .allow_headers(Any)
        .expose_headers([
            REQUEST_ID_HEADER.clone(),
            HeaderName::from_static("content-type"),
        ])
}

/// Request logging with latency; server errors are classified as failures.
pub fn trace_layer() -> TraceLayer<tower_http::classify::SharedClassifier<tower_http::classify::ServerErrorsAsFailures>> {
    TraceLayer::new_for_http()
}

/// Generates a UUID v4 request id for every incoming request.
pub fn set_request_id_layer() -> SetRequestIdLayer<MakeRequestUuid> {
    SetRequestIdLayer::new(REQUEST_ID_HEADER.clone(), MakeRequestUuid)
}

/// Echoes the request's `x-request-id` back on the response.
pub fn propagate_request_id_layer() -> PropagateRequestIdLayer {
    PropagateRequestIdLayer::new(REQUEST_ID_HEADER.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn request_id_header_is_x_request_id() {
        assert_eq!(REQUEST_ID_HEADER.as_str(), "x-request-id");
    }

    #[test]
    fn layers_construct_without_panic() {
        let _ = cors_layer();
        let _ = trace_layer();
        let _ = set_request_id_layer();
        let _ = propagate_request_id_layer();
    }
}