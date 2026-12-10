//! The web client at `/`: fallback routing, caching headers, and browser live connections.

mod common;

use common::*;
use reqwest::StatusCode;
use tasky_api::*;
use tokio_tungstenite::tungstenite::{Message, client::IntoClientRequest};

#[tokio::test]
async fn serves_the_web_client_without_shadowing_existing_routes() {
    let s = TestServer::start().await;
    let get = |path: &str| s.http.get(format!("{}{path}", s.base)).send();

    let index = get("/").await.unwrap();
    assert_eq!(index.status(), StatusCode::OK);
    assert_eq!(index.headers()["content-type"], "text/html; charset=utf-8");
    assert_eq!(index.headers()["cache-control"], "no-cache");
    let csp = index.headers()["content-security-policy"].to_str().unwrap();
    // Meal pictures are links to other sites.
    assert!(
        csp.contains("img-src 'self' data: blob: https: http:"),
        "{csp}"
    );
    let etag = index.headers()["etag"].clone();
    let body = index.text().await.unwrap();
    assert!(body.contains("<title>Tasky</title>"));

    // Client-side routes get index.html, so reloading a deep link works.
    let deep = get("/lists/0193a4f1-c2d0-7000-8000-000000000001")
        .await
        .unwrap();
    assert_eq!(deep.status(), StatusCode::OK);
    assert_eq!(deep.text().await.unwrap(), body);

    // Revalidation.
    let again = s
        .http
        .get(format!("{}/", s.base))
        .header("if-none-match", etag)
        .send()
        .await
        .unwrap();
    assert_eq!(again.status(), StatusCode::NOT_MODIFIED);

    // Missing files and unknown API paths are 404s, not the app.
    assert_eq!(
        get("/assets/missing-123.js").await.unwrap().status(),
        StatusCode::NOT_FOUND
    );
    assert_eq!(
        get("/api/v1/nope").await.unwrap().status(),
        StatusCode::NOT_FOUND
    );
    assert_eq!(
        get("/api/nope").await.unwrap().status(),
        StatusCode::NOT_FOUND
    );
    let post = s
        .http
        .post(format!("{}/lists", s.base))
        .send()
        .await
        .unwrap();
    assert_eq!(post.status(), StatusCode::NOT_FOUND);

    // Existing routes keep priority.
    assert_eq!(get("/healthz").await.unwrap().text().await.unwrap(), "ok");
    assert!(
        get("/privacy")
            .await
            .unwrap()
            .text()
            .await
            .unwrap()
            .contains("Privacy policy")
    );
    assert!(
        get("/delete-account")
            .await
            .unwrap()
            .text()
            .await
            .unwrap()
            .contains("Delete your Tasky account")
    );
    let info = get("/api/v1/server-info").await.unwrap();
    assert_eq!(info.status(), StatusCode::OK);
    assert_eq!(
        info.json::<ServerInfo>().await.unwrap().api_version,
        API_VERSION
    );
}

fn live_request(
    s: &TestServer,
    household: uuid::Uuid,
) -> tokio_tungstenite::tungstenite::handshake::client::Request {
    format!(
        "{}/households/{household}/live",
        s.url("").replace("http", "ws")
    )
    .into_client_request()
    .unwrap()
}

#[tokio::test]
async fn browsers_authenticate_live_with_subprotocols() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;

    // What the web client sends: no headers, the token and version as subprotocols.
    let mut req = live_request(&s, anna.household);
    req.headers_mut().insert(
        "sec-websocket-protocol",
        format!("tasky, tasky.v{API_VERSION}, tasky.bearer.{}", anna.token)
            .parse()
            .unwrap(),
    );
    let (mut ws, response) = tokio_tungstenite::connect_async(req).await.unwrap();
    assert_eq!(response.headers()["sec-websocket-protocol"], "tasky");
    let msg = tokio::time::timeout(
        std::time::Duration::from_secs(5),
        futures::StreamExt::next(&mut ws),
    )
    .await
    .unwrap()
    .unwrap()
    .unwrap();
    let Message::Text(text) = msg else {
        panic!("expected text, got {msg:?}")
    };
    assert_eq!(
        serde_json::from_str::<LiveEvent>(&text).unwrap().kind,
        LiveEventKind::Hello
    );

    // A wrong token is still refused.
    let mut bad = live_request(&s, anna.household);
    bad.headers_mut().insert(
        "sec-websocket-protocol",
        format!("tasky, tasky.v{API_VERSION}, tasky.bearer.tsk_s_wrong")
            .parse()
            .unwrap(),
    );
    let err = tokio_tungstenite::connect_async(bad).await.unwrap_err();
    let tokio_tungstenite::tungstenite::Error::Http(r) = err else {
        panic!("expected HTTP error, got {err:?}")
    };
    assert_eq!(r.status(), 401);

    // Without a version the request counts as an old app.
    let mut old = live_request(&s, anna.household);
    old.headers_mut().insert(
        "sec-websocket-protocol",
        format!("tasky, tasky.bearer.{}", anna.token)
            .parse()
            .unwrap(),
    );
    let err = tokio_tungstenite::connect_async(old).await.unwrap_err();
    let tokio_tungstenite::tungstenite::Error::Http(r) = err else {
        panic!("expected HTTP error, got {err:?}")
    };
    assert_eq!(r.status(), 426);
}

/// With the real client embedded, its hashed assets are served long-cached.
#[cfg(feature = "web")]
#[tokio::test]
async fn embedded_assets_are_cached_for_good() {
    let s = TestServer::start().await;
    let index = s
        .http
        .get(format!("{}/", s.base))
        .send()
        .await
        .unwrap()
        .text()
        .await
        .unwrap();
    let script = index
        .split('"')
        .find(|p| p.starts_with("/assets/") && p.ends_with(".js"))
        .expect("index.html references a script under /assets/");
    let js = s
        .http
        .get(format!("{}{script}", s.base))
        .send()
        .await
        .unwrap();
    assert_eq!(js.status(), StatusCode::OK);
    assert_eq!(
        js.headers()["content-type"],
        "text/javascript; charset=utf-8"
    );
    assert_eq!(
        js.headers()["cache-control"],
        "public, max-age=31536000, immutable"
    );
    let icon = s
        .http
        .get(format!("{}/favicon.svg", s.base))
        .send()
        .await
        .unwrap();
    assert_eq!(icon.headers()["content-type"], "image/svg+xml");
}
