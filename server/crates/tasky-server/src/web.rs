//! The web client: static files embedded into the binary (with the `web` feature) and served
//! at `/`. API routes and the plain HTML pages keep priority; any other GET that doesn't name a
//! file gets `index.html`, so the client's own routes (`/lists/…`) work on reload.
//!
//! Also lets browsers authenticate the live WebSocket, since they can't set headers on it.

use std::{collections::HashMap, sync::OnceLock};

use axum::{
    extract::Request,
    http::{HeaderMap, HeaderValue, Method, StatusCode, header},
    middleware::Next,
    response::{IntoResponse, Response},
};
use sha2::{Digest, Sha256};
use tasky_api::API_VERSION_HEADER;

#[cfg(feature = "web")]
mod assets {
    include!(concat!(env!("OUT_DIR"), "/web_assets.rs"));
}

#[cfg(not(feature = "web"))]
mod assets {
    pub static ASSETS: &[(&str, &[u8])] = &[("index.html", PLACEHOLDER.as_bytes())];

    const PLACEHOLDER: &str = r#"<!doctype html>
<html lang="en">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Tasky</title>
<style>:root { color-scheme: light dark; font-family: system-ui, sans-serif; line-height: 1.5; } body { max-width: 40rem; margin: 3rem auto; padding: 0 1rem; }</style>
</head>
<body>
<h1>Tasky</h1>
<p>This server is running, but its web client isn't part of this build.</p>
<p>To include it, build the web client (<code>cd web &amp;&amp; npm ci &amp;&amp; npm run build</code>) and then the server with
<code>cargo build --release --features web</code>. The Docker image always includes it.</p>
</body>
</html>
"#;
}

/// Whether the real web client is embedded (rather than the placeholder page).
pub const EMBEDDED: bool = cfg!(feature = "web");

struct Asset {
    bytes: &'static [u8],
    etag: HeaderValue,
}

fn assets() -> &'static HashMap<&'static str, Asset> {
    static MAP: OnceLock<HashMap<&'static str, Asset>> = OnceLock::new();
    MAP.get_or_init(|| {
        assets::ASSETS
            .iter()
            .map(|&(path, bytes)| {
                let hash = hex::encode(&Sha256::digest(bytes)[..12]);
                let etag = HeaderValue::from_str(&format!("\"{hash}\"")).expect("valid etag");
                (path, Asset { bytes, etag })
            })
            .collect()
    })
}

fn content_type(path: &str) -> &'static str {
    match path.rsplit_once('.').map(|(_, ext)| ext) {
        Some("html") => "text/html; charset=utf-8",
        Some("js" | "mjs") => "text/javascript; charset=utf-8",
        Some("css") => "text/css; charset=utf-8",
        Some("svg") => "image/svg+xml",
        Some("png") => "image/png",
        Some("ico") => "image/x-icon",
        Some("webp") => "image/webp",
        Some("json" | "map") => "application/json",
        Some("webmanifest") => "application/manifest+json",
        Some("woff2") => "font/woff2",
        Some("txt") => "text/plain; charset=utf-8",
        _ => "application/octet-stream",
    }
}

/// Vite puts content-hashed files under `assets/`: they never change, so cache them for good.
/// `index.html` must always be revalidated so a server update reaches every browser.
fn cache_control(path: &str) -> &'static str {
    if path.starts_with("assets/") {
        "public, max-age=31536000, immutable"
    } else if path == "index.html" {
        "no-cache"
    } else {
        "public, max-age=86400"
    }
}

// Meal pictures are links to other sites (the server stores no images), so images may come
// from anywhere; they're requested without a referrer (`referrerpolicy="no-referrer"`).
// `blob:` is for the receipt photo shown next to a scanned receipt's items (an object URL of
// the picked file; it never leaves the browser except for the scan request).
const CSP: &str = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; \
                   img-src 'self' data: blob: https: http:; connect-src 'self'; base-uri 'none'; form-action 'self'; \
                   frame-ancestors 'none'";

/// Fallback for every request no route matched.
pub async fn serve(method: Method, uri: axum::http::Uri, headers: HeaderMap) -> Response {
    let path = uri.path();
    // Unknown API paths stay plain 404s; so does anything but GET/HEAD.
    if (method != Method::GET && method != Method::HEAD)
        || path == "/api"
        || path.starts_with("/api/")
    {
        return StatusCode::NOT_FOUND.into_response();
    }
    let rel = path.trim_start_matches('/');
    let (rel, asset) = match assets().get(rel) {
        Some(a) if !rel.is_empty() => (rel, a),
        _ => {
            // A missing file is a 404; anything else is a client-side route.
            let last = rel.rsplit('/').next().unwrap_or("");
            if last.contains('.') {
                return StatusCode::NOT_FOUND.into_response();
            }
            match assets().get("index.html") {
                Some(a) => ("index.html", a),
                None => return StatusCode::NOT_FOUND.into_response(),
            }
        }
    };

    let mut response = if headers
        .get(header::IF_NONE_MATCH)
        .is_some_and(|v| v.as_bytes() == asset.etag.as_bytes())
    {
        StatusCode::NOT_MODIFIED.into_response()
    } else {
        let mut r = asset.bytes.into_response();
        r.headers_mut().insert(
            header::CONTENT_TYPE,
            HeaderValue::from_static(content_type(rel)),
        );
        r
    };
    let h = response.headers_mut();
    h.insert(header::ETAG, asset.etag.clone());
    h.insert(
        header::CACHE_CONTROL,
        HeaderValue::from_static(cache_control(rel)),
    );
    h.insert(
        header::X_CONTENT_TYPE_OPTIONS,
        HeaderValue::from_static("nosniff"),
    );
    if rel.ends_with(".html") {
        h.insert(
            header::CONTENT_SECURITY_POLICY,
            HeaderValue::from_static(CSP),
        );
        h.insert(
            header::REFERRER_POLICY,
            HeaderValue::from_static("no-referrer"),
        );
    }
    response
}

/// Subprotocol the server answers browser live connections with.
pub const LIVE_PROTOCOL: &str = "tasky";
const BEARER_PROTOCOL_PREFIX: &str = "tasky.bearer.";
const VERSION_PROTOCOL_PREFIX: &str = "tasky.v";

/// Browsers can't set headers on a WebSocket, so the web client offers its API version and
/// session token as subprotocols instead: `tasky, tasky.v2, tasky.bearer.<token>`. This turns
/// them into the `x-tasky-api-version` and `Authorization` headers the live route reads, and
/// answers with the `tasky` subprotocol, which browsers require when they offered any.
/// Requests that already carry the headers (the Android app) are left alone.
pub async fn browser_live_auth(mut req: Request, next: Next) -> Response {
    let is_live = req.method() == Method::GET
        && req.uri().path().starts_with("/api/v1/households/")
        && req.uri().path().ends_with("/live");
    let offered = is_live
        && req
            .headers()
            .get(header::SEC_WEBSOCKET_PROTOCOL)
            .and_then(|v| v.to_str().ok())
            .is_some_and(|v| v.split(',').any(|p| p.trim() == LIVE_PROTOCOL));
    if !offered {
        return next.run(req).await;
    }

    let protocols = req
        .headers()
        .get(header::SEC_WEBSOCKET_PROTOCOL)
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default()
        .to_owned();
    let headers = req.headers_mut();
    for p in protocols.split(',').map(str::trim) {
        if let Some(token) = p.strip_prefix(BEARER_PROTOCOL_PREFIX) {
            if !headers.contains_key(header::AUTHORIZATION)
                && let Ok(v) = HeaderValue::from_str(&format!("Bearer {token}"))
            {
                headers.insert(header::AUTHORIZATION, v);
            }
        } else if let Some(version) = p.strip_prefix(VERSION_PROTOCOL_PREFIX)
            && !headers.contains_key(API_VERSION_HEADER)
            && let Ok(v) = HeaderValue::from_str(version)
        {
            headers.insert(API_VERSION_HEADER, v);
        }
    }

    let mut response = next.run(req).await;
    if response.status() == StatusCode::SWITCHING_PROTOCOLS {
        response.headers_mut().insert(
            header::SEC_WEBSOCKET_PROTOCOL,
            HeaderValue::from_static(LIVE_PROTOCOL),
        );
    }
    response
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_types_and_caching() {
        assert_eq!(content_type("index.html"), "text/html; charset=utf-8");
        assert_eq!(
            content_type("assets/index-AbC123.js"),
            "text/javascript; charset=utf-8"
        );
        assert_eq!(
            content_type("assets/index-AbC123.css"),
            "text/css; charset=utf-8"
        );
        assert_eq!(content_type("favicon.svg"), "image/svg+xml");
        assert_eq!(content_type("apple-touch-icon.png"), "image/png");
        assert_eq!(content_type("README"), "application/octet-stream");
        assert_eq!(
            cache_control("assets/index-AbC123.js"),
            "public, max-age=31536000, immutable"
        );
        assert_eq!(cache_control("index.html"), "no-cache");
        assert_eq!(cache_control("favicon.svg"), "public, max-age=86400");
    }

    #[test]
    fn always_has_an_index() {
        assert!(assets().contains_key("index.html"));
    }
}
