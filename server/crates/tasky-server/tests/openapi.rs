mod common;

use common::*;
use reqwest::StatusCode;

/// Committed copy of the spec, so changes show up in review. Regenerate with
/// `UPDATE_OPENAPI=1 cargo test --test openapi`.
const SNAPSHOT: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../docs/openapi.json");

#[test]
fn committed_spec_is_up_to_date() {
    let spec = format!("{}\n", tasky_server::openapi::spec_json());
    if std::env::var_os("UPDATE_OPENAPI").is_some() {
        std::fs::write(SNAPSHOT, &spec).unwrap();
        return;
    }
    let committed = std::fs::read_to_string(SNAPSHOT).unwrap_or_default();
    assert!(
        committed == spec,
        "docs/openapi.json is out of date: run `UPDATE_OPENAPI=1 cargo test --test openapi` in server/"
    );
}

#[tokio::test]
async fn spec_is_served_without_auth_or_version_header() {
    let s = TestServer::start().await;
    let (status, spec) = s.script("GET", None, "/openapi.json", None).await;
    assert_eq!(status, StatusCode::OK);
    assert!(spec["openapi"].as_str().unwrap().starts_with("3.1"));
    assert_eq!(spec["info"]["version"], tasky_api::API_VERSION.to_string());
    assert_eq!(
        spec["components"]["securitySchemes"]["bearer"]["scheme"],
        "bearer"
    );
    let paths = &spec["paths"];
    for (path, method) in [
        ("/api/v1/tokens", "post"),
        ("/api/v1/tokens", "get"),
        ("/api/v1/tokens/{token_id}", "delete"),
        ("/api/v1/households/{household_id}/sync", "post"),
        ("/api/v1/me", "get"),
    ] {
        assert!(paths[path][method].is_object(), "{method} {path} missing");
    }
    assert_eq!(
        paths["/api/v1/tokens"]["post"]["security"][0]["bearer"],
        serde_json::json!([])
    );
    for schema in [
        "CreateApiTokenRequest",
        "CreateApiTokenResponse",
        "ApiToken",
        "Session",
    ] {
        assert!(
            spec["components"]["schemas"][schema].is_object(),
            "{schema}"
        );
    }
}
