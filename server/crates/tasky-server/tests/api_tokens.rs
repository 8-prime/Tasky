mod common;

use common::*;
use reqwest::StatusCode;
use serde_json::json;
use tasky_api::*;
use uuid::Uuid;

#[tokio::test]
async fn tokens_can_be_created_listed_and_revoked() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;

    let full = s.create_token(&anna, "  Recipe importer ", false).await;
    let ro = s.create_token(&anna, "Reader", true).await;
    assert!(full.token.starts_with("tsk_a_"), "{}", full.token);
    assert_eq!(full.api_token.name, "Recipe importer");
    assert!(!full.api_token.read_only);
    assert!(ro.api_token.read_only);

    let tokens: Vec<ApiToken> = s.get(&anna.token, "/tokens").await.unwrap();
    let mut names: Vec<_> = tokens
        .iter()
        .map(|t| (t.name.as_str(), t.read_only))
        .collect();
    names.sort();
    assert_eq!(names, [("Reader", true), ("Recipe importer", false)]);

    // Tokens are sessions: they work everywhere and show up next to the devices.
    let me: MeResponse = s.get(&full.token, "/me").await.unwrap();
    assert_eq!(me.user.id, anna.user.id);
    let sessions: Vec<Session> = s.get(&anna.token, "/sessions").await.unwrap();
    assert_eq!(sessions.len(), 3);
    let device = sessions.iter().find(|x| x.current).unwrap();
    assert_eq!(device.kind, Some(SessionKind::Device));
    assert_eq!(device.read_only, Some(false));
    let api = sessions.iter().find(|x| x.id == ro.api_token.id).unwrap();
    assert_eq!(api.kind, Some(SessionKind::Api));
    assert_eq!(api.read_only, Some(true));
    assert_eq!(api.device_name, "Reader");

    // Revoke: the token stops working at once.
    let (status, _) = s
        .raw(
            "DELETE",
            Some(&anna.token),
            &format!("/tokens/{}", full.api_token.id),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let err = s.get::<MeResponse>(&full.token, "/me").await.unwrap_err();
    assert_eq!(err.0, StatusCode::UNAUTHORIZED);
    let tokens: Vec<ApiToken> = s.get(&anna.token, "/tokens").await.unwrap();
    assert_eq!(tokens.len(), 1);

    // Revoking again, a device session or someone else's token is "not found".
    let bob = s.join(&anna, "bob").await;
    let bobs = s.create_token(&bob, "bob's", false).await;
    let sessions: Vec<Session> = s.get(&anna.token, "/sessions").await.unwrap();
    let device_id = sessions.iter().find(|x| x.current).unwrap().id;
    for id in [
        full.api_token.id,
        device_id,
        bobs.api_token.id,
        Uuid::now_v7(),
    ] {
        let (status, body) = s
            .raw("DELETE", Some(&anna.token), &format!("/tokens/{id}"), None)
            .await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{id}");
        assert_eq!(body["error"], "not_found");
    }
    s.get::<MeResponse>(&bobs.token, "/me").await.unwrap();
    s.get::<MeResponse>(&anna.token, "/me").await.unwrap();
}

#[tokio::test]
async fn token_names_are_validated() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    for name in ["", "   ", &"x".repeat(101)] {
        let (status, body) = s
            .raw(
                "POST",
                Some(&anna.token),
                "/tokens",
                Some(json!({ "name": name })),
            )
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{name:?}");
        assert_eq!(body["error"], "validation");
    }
    // `read_only` may be left out and defaults to false.
    let (status, body) = s
        .raw(
            "POST",
            Some(&anna.token),
            "/tokens",
            Some(json!({ "name": "script" })),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["api_token"]["read_only"], false);
}

#[tokio::test]
async fn read_only_tokens_cannot_write() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ro = s.create_token(&anna, "reader", true).await;
    let reader = with_token(&anna, &ro.token);
    let hh = anna.household;

    // Reading works: a full sync, household details, the live feed's auth.
    let snapshot = s.snapshot(&reader).await;
    assert!(!snapshot.is_empty());
    s.get::<HouseholdDetails>(&ro.token, &format!("/households/{hh}"))
        .await
        .unwrap();

    // Ops are refused as a whole, and nothing is applied.
    let err = s
        .try_sync(
            &reader,
            0,
            vec![reader.op(Uuid::now_v7(), item("Milk"))],
            None,
        )
        .await
        .unwrap_err();
    assert_eq!(err.0, StatusCode::FORBIDDEN);
    assert_eq!(err.1.error, ErrorCode::ReadOnlyToken);
    assert_eq!(s.snapshot(&anna).await.len(), snapshot.len());

    let (status, body) = s
        .raw(
            "PATCH",
            Some(&ro.token),
            &format!("/households/{hh}"),
            Some(json!({"name": "Mine"})),
        )
        .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["error"], "read_only_token");
    let details: HouseholdDetails = s
        .get(&anna.token, &format!("/households/{hh}"))
        .await
        .unwrap();
    assert_eq!(details.household.name, "Home");

    // A full token can write.
    let writer = with_token(&anna, &s.create_token(&anna, "writer", false).await.token);
    let res = s
        .sync(&writer, 0, vec![writer.op(Uuid::now_v7(), item("Milk"))])
        .await;
    assert!(res.rejected.is_empty());
}

#[tokio::test]
async fn api_tokens_cannot_manage_the_account() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let token = s.create_token(&anna, "script", false).await;
    let t = Some(token.token.as_str());
    let hh = anna.household;
    let device_id = s
        .get::<Vec<Session>>(&anna.token, "/sessions")
        .await
        .unwrap()
        .iter()
        .find(|x| x.current)
        .unwrap()
        .id;

    let forbidden = [
        (
            "POST",
            "/tokens".to_owned(),
            Some(json!({"name": "another"})),
        ),
        ("GET", "/tokens".to_owned(), None),
        ("DELETE", format!("/tokens/{}", token.api_token.id), None),
        (
            "PATCH",
            "/me".to_owned(),
            Some(json!({"display_name": "Mallory"})),
        ),
        (
            "POST",
            "/me/password".to_owned(),
            Some(json!({"current_password": "correct horse", "new_password": "hijacked!"})),
        ),
        (
            "POST",
            "/me/delete".to_owned(),
            Some(json!({"password": "correct horse"})),
        ),
        ("DELETE", format!("/sessions/{device_id}"), None),
        ("POST", format!("/households/{hh}/invites"), None),
        (
            "POST",
            "/auth/create-household".to_owned(),
            Some(json!({
                "setup_token": s.setup_token(), "household_name": "Other", "username": "other",
                "display_name": "Other", "password": "correct horse", "device_name": "x"
            })),
        ),
    ];
    for (method, path, body) in forbidden {
        let (status, res) = s.raw(method, t, &path, body).await;
        assert_eq!(status, StatusCode::FORBIDDEN, "{method} {path}: {res}");
        assert_eq!(res["error"], "forbidden", "{method} {path}");
    }

    // Joining with an API token is refused too, and the invite stays usable.
    let invite = s.invite(&anna).await;
    let join = json!({
        "invite_code": invite.code, "username": "bob", "display_name": "Bob",
        "password": "correct horse", "device_name": "x"
    });
    let (status, _) = s.raw("POST", t, "/auth/join", Some(join.clone())).await;
    assert_eq!(status, StatusCode::FORBIDDEN);

    // Nothing happened: same name, password, sessions and token; setup token and invite unused.
    let me: MeResponse = s.get(&anna.token, "/me").await.unwrap();
    assert_eq!(me.user.display_name, "anna");
    let _: AuthResponse = s
        .post(
            None,
            "/auth/login",
            &LoginRequest {
                username: "anna".into(),
                password: "correct horse".into(),
                device_name: "laptop".into(),
            },
        )
        .await
        .unwrap();
    s.get::<MeResponse>(&token.token, "/me").await.unwrap();
    assert_eq!(
        s.get::<Vec<ApiToken>>(&anna.token, "/tokens")
            .await
            .unwrap()
            .len(),
        1
    );
    let (status, _) = s.raw("POST", None, "/auth/join", Some(join)).await;
    assert_eq!(status, StatusCode::OK);
    s.create_household("carl").await;

    // An API token may sign itself out (that revokes it).
    let (status, _) = s.raw("POST", t, "/auth/logout", None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        s.get::<MeResponse>(&token.token, "/me")
            .await
            .unwrap_err()
            .0,
        StatusCode::UNAUTHORIZED
    );
}

#[tokio::test]
async fn changing_the_password_revokes_api_tokens() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let token = s.create_token(&anna, "script", false).await;
    let _: serde_json::Value = s
        .post(
            Some(&anna.token),
            "/me/password",
            &ChangePasswordRequest {
                current_password: "correct horse".into(),
                new_password: "battery staple".into(),
            },
        )
        .await
        .unwrap();
    assert_eq!(
        s.get::<MeResponse>(&token.token, "/me")
            .await
            .unwrap_err()
            .0,
        StatusCode::UNAUTHORIZED
    );
}

#[tokio::test]
async fn api_tokens_work_without_the_version_header() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let token = s.create_token(&anna, "curl", false).await;
    let t = Some(token.token.as_str());
    let hh = anna.household;

    let (status, me) = s.script("GET", t, "/me", None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(me["user"]["username"], "anna");

    let op = with_token(&anna, &token.token).op(Uuid::now_v7(), item("Eggs"));
    let (status, res) = s
        .script(
            "POST",
            t,
            &format!("/households/{hh}/sync"),
            Some(json!({ "since": 0, "ops": [op] })),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{res}");
    assert_eq!(res["rejected"], json!([]));

    // An explicit outdated version is still refused, as for apps.
    let res = reqwest::Client::new()
        .get(s.url("/me"))
        .header(API_VERSION_HEADER, (MIN_CLIENT_API_VERSION - 1).to_string())
        .bearer_auth(&token.token)
        .send()
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::UPGRADE_REQUIRED);

    // App sessions without the header still count as version 1.
    let (status, body) = s.script("GET", Some(&anna.token), "/me", None).await;
    assert_eq!(status, StatusCode::UPGRADE_REQUIRED);
    assert_eq!(body["error"], "client_outdated");
}
