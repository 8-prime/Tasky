//! API version negotiation: apps send the protocol version they speak, and the server refuses
//! apps that are too old with `426 client_outdated` instead of sending data they can't read.
//! Every response states the server's own versions, so apps also notice when the server is
//! older than they need.

use axum::{
    extract::Request,
    http::HeaderValue,
    middleware::Next,
    response::{IntoResponse, Response},
};
use tasky_api::{
    API_VERSION, API_VERSION_HEADER, ErrorCode, MIN_CLIENT_API_VERSION,
    MIN_CLIENT_API_VERSION_HEADER, SERVER_API_VERSION_HEADER,
};

use crate::{
    auth::{API_TOKEN_PREFIX, bearer_token},
    error::AppError,
    rest,
};

/// API version a client speaks, from its request header.
///
/// A missing header normally means version 1: the app sent it from version 2 on, so an app
/// without it is too old. Scripts and LLM tools don't speak the sync protocol and never send
/// it, so for them a missing header means the current version. They are recognized by
/// [`header_optional`]. An explicit header is always checked.
pub fn client_api_version(req: &Request) -> Option<i32> {
    match req.headers().get(API_VERSION_HEADER) {
        None if header_optional(req) => Some(API_VERSION),
        None => Some(1),
        Some(v) => v.to_str().ok()?.trim().parse().ok(),
    }
}

/// Requests that may leave out the version header: those with an API token (`tsk_a_…`; apps
/// only ever hold `tsk_s_…` session tokens) and those to the REST API for scripts
/// (`/households/{id}/meals` etc., which apps don't use). App behaviour doesn't change.
fn header_optional(req: &Request) -> bool {
    bearer_token(req.headers()).is_some_and(|t| t.starts_with(API_TOKEN_PREFIX))
        || is_rest_path(req.uri().path())
}

/// `…/households/{id}/<resource>[/…]` for a resource of the REST API.
fn is_rest_path(path: &str) -> bool {
    let mut segments = path.split('/').skip_while(|s| *s != "households").skip(2);
    segments
        .next()
        .is_some_and(|resource| rest::RESOURCES.contains(&resource))
}

/// Routes that answer whatever version the client speaks: `GET /server-info`, so apps can
/// find out why they were refused, and the OpenAPI spec.
fn exempt(req: &Request) -> bool {
    let path = req.uri().path();
    path.ends_with("/server-info") || path.ends_with("/openapi.json")
}

/// Middleware for `/api/v1`.
pub async fn check(req: Request, next: Next) -> Response {
    let exempt = exempt(&req);
    let mut response = match client_api_version(&req) {
        _ if exempt => next.run(req).await,
        None => AppError::new(
            ErrorCode::BadRequest,
            format!("{API_VERSION_HEADER} must be a number"),
        )
        .into_response(),
        Some(v) if v < MIN_CLIENT_API_VERSION => AppError::new(
            ErrorCode::ClientOutdated,
            format!(
                "This version of the Tasky app is too old for this server. Please update the app. \
                 (app API version {v}, server needs at least {MIN_CLIENT_API_VERSION})"
            ),
        )
        .into_response(),
        Some(_) => next.run(req).await,
    };
    let headers = response.headers_mut();
    headers.insert(SERVER_API_VERSION_HEADER, HeaderValue::from(API_VERSION));
    headers.insert(
        MIN_CLIENT_API_VERSION_HEADER,
        HeaderValue::from(MIN_CLIENT_API_VERSION),
    );
    response
}

#[cfg(test)]
mod tests {
    use super::is_rest_path;

    #[test]
    fn recognizes_rest_paths() {
        let id = "0193a4f1-c2d0-7000-8000-000000000001";
        for path in [
            "meals",
            "meals/x",
            "items",
            "lists/x/entries",
            "plan",
            "categories",
        ] {
            assert!(
                is_rest_path(&format!("/api/v1/households/{id}/{path}")),
                "{path}"
            );
            assert!(is_rest_path(&format!("/households/{id}/{path}")), "{path}");
        }
        for path in ["sync", "live", "invites", ""] {
            assert!(
                !is_rest_path(&format!("/api/v1/households/{id}/{path}")),
                "{path}"
            );
        }
        assert!(!is_rest_path("/api/v1/me"));
        assert!(!is_rest_path(&format!("/api/v1/households/{id}")));
    }
}
