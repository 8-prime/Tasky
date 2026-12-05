//! Sharing meals between households: a share code, redeemed into a copy.

mod common;

use common::*;
use reqwest::StatusCode;
use serde_json::{Value, json};
use tasky_api::*;
use uuid::Uuid;

async fn ok(s: &TestServer, user: &TestUser, method: &str, path: &str, body: Value) -> Value {
    let (status, res) = s.raw(method, Some(&user.token), path, Some(body)).await;
    assert!(status.is_success(), "{method} {path}: {status} {res}");
    res
}

async fn create_meal(s: &TestServer, user: &TestUser, body: Value) -> Uuid {
    let meal = ok(
        s,
        user,
        "POST",
        &format!("/households/{}/meals", user.household),
        body,
    )
    .await;
    meal["id"].as_str().unwrap().parse().unwrap()
}

async fn share(s: &TestServer, user: &TestUser, meal_id: Uuid) -> MealShareResponse {
    s.post(
        Some(&user.token),
        &format!("/households/{}/meal-shares", user.household),
        &CreateMealShareRequest { meal_id },
    )
    .await
    .expect("share meal")
}

async fn redeem(
    s: &TestServer,
    user: &TestUser,
    code: &str,
) -> Result<RedeemMealShareResponse, (StatusCode, ErrorBody)> {
    s.post(
        Some(&user.token),
        &format!("/households/{}/meal-shares/redeem", user.household),
        &RedeemMealShareRequest { code: code.into() },
    )
    .await
}

async fn get_meal(s: &TestServer, user: &TestUser, id: Uuid) -> Value {
    let path = format!("/households/{}/meals/{id}", user.household);
    let (status, meal) = s.raw("GET", Some(&user.token), &path, None).await;
    assert_eq!(status, StatusCode::OK, "{meal}");
    meal
}

fn carbonara() -> Value {
    json!({
        "name": "Carbonara",
        "default_servings": 4,
        "notes": "Mix off the heat.",
        "url": "https://example.com/carbonara",
        "steps": [{"text": "Boil pasta", "section": null}, {"text": "Mix", "section": "Sauce"}],
        "prep_minutes": 10,
        "cook_minutes": 15,
        "image_url": "https://example.com/c.jpg",
        "tags": ["quick"],
        "course": ["Main"],
        "cuisine": "Italian",
        "diets": ["vegetarian"],
        "difficulty": "easy",
        "ingredients": [
            {"item_name": "Spaghetti", "amount": 400, "unit": "g"},
            {"item_name": "Eggs", "amount": 4, "unit": "pcs", "section": "Sauce"},
            {"item_name": "Pecorino", "amount": 50, "unit": "g", "note": "grated", "section": "Sauce"},
        ]
    })
}

/// Everything but the IDs, which differ between the original and the copy.
fn without_ids(meal: &Value) -> Value {
    let mut meal = meal.clone();
    meal.as_object_mut().unwrap().remove("id");
    for i in meal["ingredients"].as_array_mut().unwrap() {
        let i = i.as_object_mut().unwrap();
        i.remove("id");
        i.remove("item_id");
    }
    meal
}

#[tokio::test]
async fn redeeming_a_code_copies_the_meal_into_the_other_household() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ben = s.create_household("ben").await;
    // Ben's household already knows spaghetti.
    let spaghetti = Uuid::now_v7();
    s.sync(&ben, 0, vec![ben.op(spaghetti, item("spaghetti"))])
        .await;

    let original = create_meal(&s, &anna, carbonara()).await;
    let shared = share(&s, &anna, original).await;
    assert_eq!(shared.code.len(), 9);

    // Codes are forgiving about case and dashes, like invites.
    let code = shared.code.to_lowercase().replace('-', " ");
    let copy = redeem(&s, &ben, &code).await.expect("redeem");
    assert_eq!(copy.name, "Carbonara");
    assert_ne!(copy.meal_id, original);

    let original_json = get_meal(&s, &anna, original).await;
    let copy_json = get_meal(&s, &ben, copy.meal_id).await;
    assert_eq!(without_ids(&copy_json), {
        // Items are matched by name in the receiving household, so its spelling wins.
        let mut expected = without_ids(&original_json);
        expected["ingredients"][0]["item_name"] = json!("spaghetti");
        expected
    });
    assert_eq!(
        copy_json["ingredients"][0]["item_id"],
        spaghetti.to_string()
    );

    // The copy reaches Ben's apps through sync; nothing of it lands in Anna's household.
    let bens = s.snapshot(&ben).await;
    assert!(find(&bens, copy.meal_id).is_some());
    let annas = s.snapshot(&anna).await;
    assert!(find(&annas, copy.meal_id).is_none());
    let anna_items = annas
        .iter()
        .filter(|e| matches!(e.data, EntityData::Item(_)))
        .count();
    assert_eq!(anna_items, 3);

    // The copy is independent: editing it leaves the original alone.
    let path = format!("/households/{}/meals/{}", ben.household, copy.meal_id);
    ok(&s, &ben, "PATCH", &path, json!({"name": "Ben's carbonara"})).await;
    assert_eq!(get_meal(&s, &anna, original).await["name"], "Carbonara");
}

#[tokio::test]
async fn a_code_copies_the_current_version_and_can_be_used_again() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ben = s.create_household("ben").await;
    let carl = s.create_household("carl").await;

    let original = create_meal(&s, &anna, json!({"name": "Soup"})).await;
    let shared = share(&s, &anna, original).await;
    let path = format!("/households/{}/meals/{original}", anna.household);
    ok(&s, &anna, "PATCH", &path, json!({"name": "Tomato soup"})).await;

    assert_eq!(
        redeem(&s, &ben, &shared.code).await.unwrap().name,
        "Tomato soup"
    );
    assert_eq!(
        redeem(&s, &carl, &shared.code).await.unwrap().name,
        "Tomato soup"
    );
    // Redeeming twice simply makes a second copy.
    let again = redeem(&s, &ben, &shared.code).await.unwrap();
    get_meal(&s, &ben, again.meal_id).await;
}

#[tokio::test]
async fn unknown_expired_and_deleted_shares_are_refused() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ben = s.create_household("ben").await;

    let (status, err) = redeem(&s, &ben, "AAAA-AAAA").await.unwrap_err();
    assert_eq!(
        (status, err.error),
        (StatusCode::NOT_FOUND, ErrorCode::InvalidShareCode)
    );

    // Expired.
    let meal = create_meal(&s, &anna, json!({"name": "Soup"})).await;
    let shared = share(&s, &anna, meal).await;
    sqlx::query("UPDATE meal_shares SET expires_at = 0")
        .execute(&s.state.db.write)
        .await
        .unwrap();
    let (_, err) = redeem(&s, &ben, &shared.code).await.unwrap_err();
    assert_eq!(err.error, ErrorCode::InvalidShareCode);

    // The meal was deleted after sharing.
    let shared = share(&s, &anna, meal).await;
    let path = format!("/households/{}/meals/{meal}", anna.household);
    let (status, _) = s.raw("DELETE", Some(&anna.token), &path, None).await;
    assert!(status.is_success());
    let (_, err) = redeem(&s, &ben, &shared.code).await.unwrap_err();
    assert_eq!(err.error, ErrorCode::InvalidShareCode);
}

#[tokio::test]
async fn only_members_share_and_receive() {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let ben = s.create_household("ben").await;
    let meal = create_meal(&s, &anna, json!({"name": "Soup"})).await;

    // Ben can't share Anna's meal, neither from his household nor from hers.
    let err: (StatusCode, ErrorBody) = s
        .post::<_, MealShareResponse>(
            Some(&ben.token),
            &format!("/households/{}/meal-shares", ben.household),
            &CreateMealShareRequest { meal_id: meal },
        )
        .await
        .unwrap_err();
    assert_eq!(err.0, StatusCode::NOT_FOUND);
    let err = s
        .post::<_, MealShareResponse>(
            Some(&ben.token),
            &format!("/households/{}/meal-shares", anna.household),
            &CreateMealShareRequest { meal_id: meal },
        )
        .await
        .unwrap_err();
    assert_eq!(err.0, StatusCode::NOT_FOUND);

    // Nor redeem a code into Anna's household.
    let shared = share(&s, &anna, meal).await;
    let err = s
        .post::<_, RedeemMealShareResponse>(
            Some(&ben.token),
            &format!("/households/{}/meal-shares/redeem", anna.household),
            &RedeemMealShareRequest {
                code: shared.code.clone(),
            },
        )
        .await
        .unwrap_err();
    assert_eq!(err.0, StatusCode::NOT_FOUND);

    // A read-only token can't make a copy.
    let token = s.create_token(&ben, "reader", true).await.token;
    let reader = with_token(&ben, &token);
    let (status, err) = redeem(&s, &reader, &shared.code).await.unwrap_err();
    assert_eq!(
        (status, err.error),
        (StatusCode::FORBIDDEN, ErrorCode::ReadOnlyToken)
    );
}
