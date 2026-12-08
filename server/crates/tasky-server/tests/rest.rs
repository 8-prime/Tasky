//! The REST API for scripts and LLM tools, used the way a script would: an API token and no
//! version header.

mod common;

use common::*;
use futures::StreamExt;
use reqwest::StatusCode;
use serde_json::{Value, json};
use tasky_api::*;
use tokio_tungstenite::tungstenite::{Message, client::IntoClientRequest};
use uuid::Uuid;

/// A household with a device user (`anna`) and a full API token of theirs.
async fn setup() -> (TestServer, TestUser, String) {
    let s = TestServer::start().await;
    let anna = s.create_household("anna").await;
    let token = s.create_token(&anna, "script", false).await.token;
    (s, anna, token)
}

fn path(user: &TestUser, rest: &str) -> String {
    format!("/households/{}/{rest}", user.household)
}

async fn ok(s: &TestServer, method: &str, token: &str, path: &str, body: Option<Value>) -> Value {
    let (status, res) = s.script(method, Some(token), path, body).await;
    assert!(status.is_success(), "{method} {path}: {status} {res}");
    res
}

fn ingredient_names(meal: &Value) -> Vec<String> {
    meal["ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["item_name"].as_str().unwrap().to_owned())
        .collect()
}

fn id(v: &Value) -> Uuid {
    v["id"].as_str().unwrap().parse().unwrap()
}

#[tokio::test]
async fn meals_with_ingredients_reuse_items_by_name() {
    let (s, anna, token) = setup().await;
    // The app already knows spaghetti.
    let spaghetti = Uuid::now_v7();
    s.sync(&anna, 0, vec![anna.op(spaghetti, item("Spaghetti"))])
        .await;

    let (status, meal) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!({
                "name": " Carbonara ",
                "notes": "  Mix off the heat. ",
                "ingredients": [
                    {"item_name": "  spaghetti ", "amount": 200, "unit": "g"},
                    {"item_name": "Eggs", "amount": 2, "unit": "pcs"},
                    {"item_name": "Pecorino", "amount": 50, "unit": "g", "note": "grated"},
                ]
            })),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{meal}");
    assert_eq!(meal["name"], "Carbonara");
    assert_eq!(meal["default_servings"], 2);
    assert_eq!(meal["notes"], "Mix off the heat.");
    assert_eq!(ingredient_names(&meal), ["Spaghetti", "Eggs", "Pecorino"]);
    assert_eq!(meal["ingredients"][0]["item_id"], spaghetti.to_string());
    assert_eq!(meal["ingredients"][2]["note"], "grated");
    assert!(meal.get("hlc").is_none() && meal["ingredients"][0].get("meal_id").is_none());

    // Seeding many at once: an array in, an array out. Items are shared by name.
    let (status, meals) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!([
                {"name": "Omelette", "default_servings": 1,
                 "ingredients": [{"item_name": "EGGS", "amount": 3}, {"item_name": "Butter"}]},
                {"name": "Cacio e pepe", "url": "https://example.com/cacio",
                 "ingredients": [{"item_name": "Spaghetti"}, {"item_name": "pecorino"}]},
            ])),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{meals}");
    assert_eq!(meals.as_array().unwrap().len(), 2);
    assert_eq!(
        meals[0]["ingredients"][0]["item_id"],
        meal["ingredients"][1]["item_id"]
    );
    assert_eq!(
        meals[1]["ingredients"][1]["item_id"],
        meal["ingredients"][2]["item_id"]
    );

    let items = ok(&s, "GET", &token, &path(&anna, "items"), None).await;
    let names: Vec<&str> = items
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["name"].as_str().unwrap())
        .collect();
    assert_eq!(names, ["Butter", "Eggs", "Pecorino", "Spaghetti"]);
    // Units given with a new item become its default unit.
    let eggs = items
        .as_array()
        .unwrap()
        .iter()
        .find(|i| i["name"] == "Eggs")
        .unwrap();
    assert_eq!(eggs["default_unit"], "pcs");

    let all = ok(&s, "GET", &token, &path(&anna, "meals"), None).await;
    let names: Vec<&str> = all
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["name"].as_str().unwrap())
        .collect();
    assert_eq!(names, ["Cacio e pepe", "Carbonara", "Omelette"]);
    let one = ok(
        &s,
        "GET",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        None,
    )
    .await;
    assert_eq!(one, meal);

    // The app sees the same thing through sync.
    let snapshot = s.snapshot(&anna).await;
    let count = |kind: EntityKind| snapshot.iter().filter(|e| e.data.kind() == kind).count();
    assert_eq!(count(EntityKind::Meal), 3);
    assert_eq!(count(EntityKind::MealIngredient), 7);
    assert_eq!(count(EntityKind::Item), 4);

    // A bad meal in a batch names itself and nothing of the batch is kept.
    let (status, err) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!([
                {"name": "Toast", "ingredients": [{"item_name": "Bread"}]},
                {"name": "Soup", "ingredients": [{"item_name": "Water", "amount": -1}]},
            ])),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(err["error"], "validation");
    let message = err["message"].as_str().unwrap();
    assert!(
        message.contains("meal [1] (Soup): ingredient [0]") && message.contains("amount"),
        "{message}"
    );
    let (status, err) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!([{"name": 5}])),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(err["error"], "bad_request");
    assert_eq!(
        ok(&s, "GET", &token, &path(&anna, "meals"), None)
            .await
            .as_array()
            .unwrap()
            .len(),
        3
    );
    assert_eq!(
        ok(&s, "GET", &token, &path(&anna, "items"), None)
            .await
            .as_array()
            .unwrap()
            .len(),
        4
    );
}

#[tokio::test]
async fn patch_replaces_ingredients_in_place() {
    let (s, anna, token) = setup().await;
    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({
            "name": "Pasta", "notes": "old", "url": "https://example.com",
            "ingredients": [
                {"item_name": "Spaghetti", "amount": 200, "unit": "g"},
                {"item_name": "Tomatoes", "amount": 4, "unit": "pcs"},
                {"item_name": "Basil"},
            ]
        })),
    )
    .await;
    let old = &meal["ingredients"];

    let patched = ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        Some(json!({
            "default_servings": 4,
            "notes": null,
            "ingredients": [
                {"item_name": "spaghetti", "amount": 400, "unit": "g"},
                {"item_name": "Garlic", "amount": 2, "unit": "pcs", "note": "minced"},
                {"item_name": "Basil"},
            ]
        })),
    )
    .await;
    assert_eq!(patched["name"], "Pasta");
    assert_eq!(patched["default_servings"], 4);
    assert_eq!(patched["notes"], Value::Null);
    assert_eq!(patched["url"], "https://example.com");
    let new = &patched["ingredients"];
    assert_eq!(ingredient_names(&patched), ["Spaghetti", "Basil", "Garlic"]);
    // Kept ingredients keep their IDs; changed fields are updated.
    assert_eq!(new[0]["id"], old[0]["id"]);
    assert_eq!(new[0]["amount"], 400.0);
    assert_eq!(new[1]["id"], old[2]["id"]);
    assert_eq!(new[2]["note"], "minced");

    // Tomatoes' ingredient is a tombstone the app learns about.
    let tomatoes: Uuid = old[1]["id"].as_str().unwrap().parse().unwrap();
    let res = s.sync(&anna, 0, vec![]).await;
    assert!(res.changes.iter().all(|e| e.id != tomatoes));
    let snapshot = s.snapshot(&anna).await;
    let ingredients = snapshot
        .iter()
        .filter(|e| e.data.kind() == EntityKind::MealIngredient)
        .count();
    assert_eq!(ingredients, 3);

    // Fields left out stay; ingredients left out stay too.
    let renamed = ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        Some(json!({"name": "Pasta pomodoro"})),
    )
    .await;
    assert_eq!(renamed["ingredients"], patched["ingredients"]);
    assert_eq!(renamed["default_servings"], 4);

    // Unknown meals are 404.
    let (status, _) = s
        .script(
            "PATCH",
            Some(&token),
            &path(&anna, &format!("meals/{}", Uuid::now_v7())),
            Some(json!({"name": "x"})),
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn rest_edits_win_over_earlier_edits_from_a_fast_clock() {
    let (s, anna, token) = setup().await;
    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({"name": "Soup"})),
    )
    .await;
    // A phone whose clock runs two minutes ahead renames it.
    let ahead = hlc_at(
        chrono::Utc::now().timestamp_millis() + 120_000,
        0,
        "fastphone",
    );
    let op = Op {
        entity_id: id(&meal),
        hlc: ahead,
        action: OpAction::SetMeal(MealField::Name("Phone soup".into())),
    };
    assert!(s.sync(&anna, 0, vec![op]).await.rejected.is_empty());
    // A later REST edit still wins.
    let patched = ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        Some(json!({"name": "Script soup"})),
    )
    .await;
    assert_eq!(patched["name"], "Script soup");
    let snapshot = s.snapshot(&anna).await;
    match &find(&snapshot, id(&meal)).unwrap().data {
        EntityData::Meal(m) => assert_eq!(m.name, "Script soup"),
        other => panic!("{other:?}"),
    }
}

#[tokio::test]
async fn deleting_a_meal_keeps_plan_entries_readable() {
    let (s, anna, token) = setup().await;
    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({"name": "Chili", "ingredients": [{"item_name": "Beans"}]})),
    )
    .await;
    let entry = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "plan"),
        Some(json!({"date": "2026-12-07", "slot": "dinner", "meal_id": meal["id"]})),
    )
    .await;
    let (status, _) = s
        .script(
            "DELETE",
            Some(&token),
            &path(&anna, &format!("meals/{}", id(&meal))),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let plan = ok(
        &s,
        "GET",
        &token,
        &path(&anna, "plan?from=2026-12-07&to=2026-12-07"),
        None,
    )
    .await;
    assert_eq!(plan[0]["id"], entry["id"]);
    assert_eq!(plan[0]["meal_id"], Value::Null);
    assert_eq!(plan[0]["free_text"], "Chili");
    assert_eq!(
        ok(&s, "GET", &token, &path(&anna, "meals"), None).await,
        json!([])
    );
    let (status, _) = s
        .script(
            "GET",
            Some(&token),
            &path(&anna, &format!("meals/{}", id(&meal))),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let snapshot = s.snapshot(&anna).await;
    assert!(
        !snapshot
            .iter()
            .any(|e| e.data.kind() == EntityKind::MealIngredient)
    );
}

#[tokio::test]
async fn plan_entries_can_be_created_listed_and_deleted() {
    let (s, anna, token) = setup().await;
    let bob = s.join(&anna, "bob").await;
    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({"name": "Curry"})),
    )
    .await;
    let plan = path(&anna, "plan");

    let dinner = ok(
        &s,
        "POST",
        &token,
        &plan,
        Some(json!({"date": "2026-12-08", "slot": "dinner", "meal_id": meal["id"], "servings": 4})),
    )
    .await;
    assert_eq!(dinner["meal_name"], "Curry");
    assert_eq!(dinner["servings"], 4);
    assert_eq!(dinner["owner_user_id"], Value::Null);
    let lunch = ok(
        &s,
        "POST",
        &token,
        &plan,
        Some(
            json!({"date": "2026-12-08", "slot": "lunch", "free_text": " Leftovers ",
                    "owner_user_id": bob.user.id}),
        ),
    )
    .await;
    assert_eq!(lunch["free_text"], "Leftovers");
    ok(
        &s,
        "POST",
        &token,
        &plan,
        Some(json!({"date": "2026-12-15", "slot": "breakfast", "free_text": "Toast"})),
    )
    .await;

    let week = ok(
        &s,
        "GET",
        &token,
        &format!("{plan}?from=2026-12-07&to=2026-12-13"),
        None,
    )
    .await;
    let ids: Vec<&Value> = week.as_array().unwrap().iter().map(|e| &e["id"]).collect();
    assert_eq!(ids, [&lunch["id"], &dinner["id"]]);

    // The app sees the entry.
    let snapshot = s.snapshot(&anna).await;
    match &find(&snapshot, id(&dinner)).unwrap().data {
        EntityData::PlanEntry(e) => {
            assert_eq!(e.date, "2026-12-08");
            assert_eq!(e.slot, MealSlot::Dinner);
            assert_eq!(e.meal_id, Some(id(&meal)));
        }
        other => panic!("{other:?}"),
    }

    // Deleting an entry also removes what it put on the list and isn't checked off yet.
    let list = default_list(&snapshot);
    let rice = Uuid::now_v7();
    let (open, bought) = (Uuid::now_v7(), Uuid::now_v7());
    let mut bought_op = contribution(list, rice, 1.0, "kg", Some(id(&dinner)));
    if let OpAction::Create(EntityData::Contribution(c)) = &mut bought_op {
        c.purchased = true;
    }
    s.sync(
        &anna,
        0,
        vec![
            anna.op(rice, item("Rice")),
            anna.op(open, contribution(list, rice, 1.0, "kg", Some(id(&dinner)))),
            anna.op(bought, bought_op),
        ],
    )
    .await;
    let (status, _) = s
        .script(
            "DELETE",
            Some(&token),
            &format!("{plan}/{}", id(&dinner)),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let snapshot = s.snapshot(&anna).await;
    assert!(find(&snapshot, id(&dinner)).is_none());
    assert!(find(&snapshot, open).is_none());
    assert!(find(&snapshot, bought).is_some());
    let week = ok(
        &s,
        "GET",
        &token,
        &format!("{plan}?from=2026-12-07&to=2026-12-13"),
        None,
    )
    .await;
    assert_eq!(week.as_array().unwrap().len(), 1);
    let (status, _) = s
        .script(
            "DELETE",
            Some(&token),
            &format!("{plan}/{}", id(&dinner)),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Validation.
    for (body, code) in [
        (
            json!({"date": "2026-12-08", "slot": "dinner"}),
            "validation",
        ),
        (
            json!({"date": "8.12.2026", "slot": "dinner", "free_text": "x"}),
            "validation",
        ),
        (
            json!({"date": "2026-12-08", "slot": "brunch", "free_text": "x"}),
            "bad_request",
        ),
        (
            json!({"date": "2026-12-08", "slot": "dinner", "meal_id": Uuid::now_v7()}),
            "validation",
        ),
        (
            json!({"date": "2026-12-08", "slot": "dinner", "free_text": "x", "owner_user_id": Uuid::now_v7()}),
            "validation",
        ),
    ] {
        let (status, err) = s
            .script("POST", Some(&token), &plan, Some(body.clone()))
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
        assert_eq!(err["error"], code, "{body}: {err}");
    }
    for query in [
        "",
        "?from=2026-12-07",
        "?from=2026-12-07&to=2026-12-01",
        "?from=2026-01-01&to=2027-06-01",
        "?from=x&to=y",
    ] {
        let (status, _) = s
            .script("GET", Some(&token), &format!("{plan}{query}"), None)
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{query}");
    }
}

#[tokio::test]
async fn list_entries_follow_the_list_kind() {
    let (s, anna, token) = setup().await;
    let lists = ok(&s, "GET", &token, &path(&anna, "lists"), None).await;
    assert_eq!(lists.as_array().unwrap().len(), 1);
    assert_eq!(lists[0]["kind"], "grocery");
    let groceries = path(&anna, &format!("lists/{}", id(&lists[0])));

    // Grocery list: items by name, amounts add up per line on the client.
    let milk = Uuid::now_v7();
    s.sync(&anna, 0, vec![anna.op(milk, item("Milk"))]).await;
    let res = ok(
        &s,
        "POST",
        &token,
        &format!("{groceries}/entries"),
        Some(json!({"item_name": "milk", "amount": 1, "unit": "l"})),
    )
    .await;
    assert_eq!(res["contributions"][0]["item_id"], milk.to_string());
    ok(
        &s,
        "POST",
        &token,
        &format!("{groceries}/entries"),
        Some(json!({"text": "Oat milk", "note": "for Bob"})),
    )
    .await;
    let list = ok(
        &s,
        "POST",
        &token,
        &format!("{groceries}/entries"),
        Some(json!({"item_name": "MILK", "amount": 0.5, "unit": "l"})),
    )
    .await;
    let lines = list["contributions"].as_array().unwrap();
    assert_eq!(lines.len(), 3);
    assert_eq!(
        lines
            .iter()
            .filter(|c| c["item_id"] == milk.to_string())
            .count(),
        2
    );
    assert!(list.get("entries").is_none() && list.get("body").is_none());
    let items = ok(&s, "GET", &token, &path(&anna, "items"), None).await;
    assert_eq!(items.as_array().unwrap().len(), 2);

    // Archived ("cleared") contributions are hidden.
    let snapshot = s.snapshot(&anna).await;
    let first = id(&lines[0]);
    s.sync(
        &anna,
        0,
        vec![anna.op(
            first,
            OpAction::SetContribution(ContributionField::Archived(true)),
        )],
    )
    .await;
    let list = ok(&s, "GET", &token, &groceries, None).await;
    assert_eq!(list["contributions"].as_array().unwrap().len(), 2);
    let snapshot_contribution = snapshot.iter().find(|e| e.id == first).unwrap();
    assert!(!as_contribution(snapshot_contribution).archived);

    // Checklist and note lists, made in the app.
    let (todo, note) = (Uuid::now_v7(), Uuid::now_v7());
    let list_op = |name: &str, kind, body: Option<&str>| {
        OpAction::Create(EntityData::List(ListData {
            name: name.into(),
            kind: Some(kind),
            body: body.map(Into::into),
        }))
    };
    s.sync(
        &anna,
        0,
        vec![
            anna.op(todo, list_op("To do", ListKind::Checklist, None)),
            anna.op(note, list_op("Ideas", ListKind::Note, Some("Tacos"))),
        ],
    )
    .await;
    let todo_path = path(&anna, &format!("lists/{todo}"));
    ok(
        &s,
        "POST",
        &token,
        &format!("{todo_path}/entries"),
        Some(json!({"text": "Descale kettle"})),
    )
    .await;
    let list = ok(
        &s,
        "POST",
        &token,
        &format!("{todo_path}/entries"),
        Some(json!({"text": "Buy stamps"})),
    )
    .await;
    assert_eq!(list["kind"], "checklist");
    let texts: Vec<&str> = list["entries"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["text"].as_str().unwrap())
        .collect();
    assert_eq!(texts, ["Descale kettle", "Buy stamps"]);
    assert_eq!(list["entries"][0]["checked"], false);

    let note_path = path(&anna, &format!("lists/{note}"));
    let list = ok(
        &s,
        "POST",
        &token,
        &format!("{note_path}/entries"),
        Some(json!({"text": "Ramen"})),
    )
    .await;
    assert_eq!(list["body"], "Tacos\nRamen");

    let lists = ok(&s, "GET", &token, &path(&anna, "lists"), None).await;
    let names: Vec<&str> = lists
        .as_array()
        .unwrap()
        .iter()
        .map(|l| l["name"].as_str().unwrap())
        .collect();
    assert_eq!(names, ["Groceries", "Ideas", "To do"]);

    // Missing text, unknown list.
    let (status, _) = s
        .script(
            "POST",
            Some(&token),
            &format!("{todo_path}/entries"),
            Some(json!({"text": "  "})),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    let (status, _) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, &format!("lists/{}/entries", Uuid::now_v7())),
            Some(json!({"text": "x"})),
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn items_and_categories() {
    let (s, anna, token) = setup().await;
    let categories = ok(&s, "GET", &token, &path(&anna, "categories"), None).await;
    let categories = categories.as_array().unwrap();
    assert_eq!(categories.len(), BUILTIN_CATEGORIES.len());
    assert_eq!(categories[0]["key"], "produce");
    let dairy = categories.iter().find(|c| c["key"] == "dairy").unwrap();

    let (status, cheese) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "items"),
            Some(json!({"name": "Cheese", "category_id": dairy["id"]})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED);
    assert_eq!(cheese["category_id"], dairy["id"]);
    // Same name again: the existing item, with the unit filled in.
    let (status, again) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "items"),
            Some(json!({"name": " cheese", "default_unit": "g"})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(again["id"], cheese["id"]);
    assert_eq!(again["default_unit"], "g");
    assert_eq!(again["category_id"], dairy["id"]);

    let (status, err) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "items"),
            Some(json!({"name": "Ham", "category_id": Uuid::now_v7()})),
        )
        .await;
    assert_eq!(
        (status, err["error"].as_str()),
        (StatusCode::BAD_REQUEST, Some("validation"))
    );
}

#[tokio::test]
async fn access_rules_apply() {
    let (s, anna, _) = setup().await;
    let reader = s.create_token(&anna, "reader", true).await.token;
    let eve = s.create_household("eve").await;
    let eves = s.create_token(&eve, "eve's", false).await.token;

    // Read-only tokens read but don't write.
    ok(&s, "GET", &reader, &path(&anna, "meals"), None).await;
    for (method, rest, body) in [
        ("POST", "meals", json!({"name": "x"})),
        ("POST", "items", json!({"name": "x"})),
        (
            "POST",
            "plan",
            json!({"date": "2026-12-08", "slot": "dinner", "free_text": "x"}),
        ),
    ] {
        let (status, err) = s
            .script(method, Some(&reader), &path(&anna, rest), Some(body))
            .await;
        assert_eq!(status, StatusCode::FORBIDDEN, "{method} {rest}");
        assert_eq!(err["error"], "read_only_token");
    }
    // Other households are invisible.
    for rest in [
        "meals",
        "items",
        "lists",
        "categories",
        "plan?from=2026-12-01&to=2026-12-02",
    ] {
        let (status, _) = s.script("GET", Some(&eves), &path(&anna, rest), None).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{rest}");
    }
    let (status, _) = s
        .script(
            "POST",
            Some(&eves),
            &path(&anna, "meals"),
            Some(json!({"name": "x"})),
        )
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = s.script("GET", None, &path(&anna, "meals"), None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    // The REST routes don't need the version header even with an app session.
    ok(&s, "GET", &anna.token, &path(&anna, "meals"), None).await;
}

async fn next<S>(ws: &mut S) -> LiveEvent
where
    S: futures::Stream<Item = Result<Message, tokio_tungstenite::tungstenite::Error>> + Unpin,
{
    loop {
        let msg = tokio::time::timeout(std::time::Duration::from_secs(5), ws.next())
            .await
            .expect("timed out waiting for event")
            .unwrap()
            .unwrap();
        if let Message::Text(text) = msg {
            return serde_json::from_str(&text).unwrap();
        }
    }
}

#[tokio::test]
async fn connected_apps_are_told_about_rest_changes() {
    let (s, anna, token) = setup().await;
    let cursor = s.sync(&anna, 0, vec![]).await.cursor;

    let url = format!(
        "{}/households/{}/live",
        s.url("").replace("http", "ws"),
        anna.household
    );
    let mut req = url.into_client_request().unwrap();
    req.headers_mut()
        .insert(API_VERSION_HEADER, API_VERSION.to_string().parse().unwrap());
    req.headers_mut().insert(
        "authorization",
        format!("Bearer {}", anna.token).parse().unwrap(),
    );
    let (mut ws, _) = tokio_tungstenite::connect_async(req).await.unwrap();
    assert_eq!(next(&mut ws).await.kind, LiveEventKind::Hello);

    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({"name": "Pancakes", "ingredients": [{"item_name": "Flour", "amount": 250, "unit": "g"}]})),
    )
    .await;
    let event = next(&mut ws).await;
    assert_eq!(event.kind, LiveEventKind::Changed);
    assert!(event.cursor > cursor);

    let res = s.sync(&anna, cursor, vec![]).await;
    assert_eq!(res.cursor, event.cursor);
    let kinds: Vec<EntityKind> = res.changes.iter().map(|e| e.data.kind()).collect();
    assert_eq!(
        kinds,
        [
            EntityKind::Meal,
            EntityKind::Item,
            EntityKind::MealIngredient
        ]
    );
    let stored = find(&res.changes, id(&meal)).unwrap();
    assert_eq!(stored.updated_by, Some(anna.user.id));
    match &stored.data {
        EntityData::Meal(m) => assert_eq!((m.name.as_str(), m.default_servings), ("Pancakes", 2)),
        other => panic!("{other:?}"),
    }

    // Reads and no-op writes don't wake anyone up; the next change does.
    ok(&s, "GET", &token, &path(&anna, "meals"), None).await;
    ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        Some(json!({"name": "Pancakes"})),
    )
    .await;
    ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{}", id(&meal))),
        Some(json!({"name": "Crêpes"})),
    )
    .await;
    let event2 = next(&mut ws).await;
    assert_eq!(event2.kind, LiveEventKind::Changed);
    assert_eq!(event2.cursor, event.cursor + 1);
}

#[tokio::test]
async fn recipes_round_trip_and_patch_field_by_field() {
    let (s, anna, token) = setup().await;
    let (status, meal) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!({
                "name": "Pizza margherita",
                "default_servings": 4,
                "steps": [
                    {"text": " Mix flour, water, yeast and salt. ", "section": " Dough "},
                    {"text": "Rest for 2 hours.", "section": "Dough"},
                    {"text": "Spread the tomatoes, add mozzarella and bake."}
                ],
                "prep_minutes": 150,
                "cook_minutes": 10,
                "image_url": "https://example.com/pizza.jpg",
                "tags": [" weekend ", "kid-friendly", "weekend", ""],
                "course": ["Main"],
                "cuisine": "Italian",
                "diets": ["vegetarian", "vegetarian"],
                "difficulty": "medium",
                "ingredients": [
                    {"item_name": "Flour", "amount": 500, "unit": "g", "section": "Dough"},
                    {"item_name": "Mozzarella", "amount": 250, "unit": "g", "section": " Topping "},
                    {"item_name": "Salt"}
                ]
            })),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{meal}");
    let meal_id = id(&meal);
    assert_eq!(
        meal["steps"],
        json!([
            {"text": "Mix flour, water, yeast and salt.", "section": "Dough"},
            {"text": "Rest for 2 hours.", "section": "Dough"},
            {"text": "Spread the tomatoes, add mozzarella and bake.", "section": null}
        ])
    );
    assert_eq!(
        (meal["prep_minutes"].as_i64(), meal["cook_minutes"].as_i64()),
        (Some(150), Some(10))
    );
    assert_eq!(meal["image_url"], "https://example.com/pizza.jpg");
    assert_eq!(meal["tags"], json!(["weekend", "kid-friendly"]));
    assert_eq!(meal["course"], json!(["Main"]));
    assert_eq!(meal["cuisine"], "Italian");
    assert_eq!(meal["diets"], json!(["vegetarian"]));
    assert_eq!(meal["difficulty"], "medium");
    let sections: Vec<&Value> = meal["ingredients"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| &i["section"])
        .collect();
    assert_eq!(sections, [&json!("Dough"), &json!("Topping"), &Value::Null]);

    // The app sees the same recipe through sync.
    let snap = s.snapshot(&anna).await;
    let EntityData::Meal(synced) = &find(&snap, meal_id).unwrap().data else {
        panic!()
    };
    assert_eq!(synced.steps.len(), 3);
    assert_eq!(synced.difficulty, Some(RecipeDifficulty::Medium));
    assert_eq!(synced.diets, [Diet::Vegetarian]);

    // PATCH: only sent fields change; null clears, [] empties a list.
    let patched = ok(
        &s,
        "PATCH",
        &token,
        &path(&anna, &format!("meals/{meal_id}")),
        Some(json!({
            "cook_minutes": 12,
            "image_url": null,
            "difficulty": null,
            "tags": [],
            "steps": [{"text": "Buy a pizza."}],
            "ingredients": [
                {"item_name": "flour", "amount": 500, "unit": "g", "section": "Base"},
                {"item_name": "Mozzarella", "amount": 250, "unit": "g", "section": null}
            ]
        })),
    )
    .await;
    assert_eq!(patched["cook_minutes"], 12);
    assert_eq!(patched["prep_minutes"], 150);
    assert_eq!(patched["image_url"], Value::Null);
    assert_eq!(patched["difficulty"], Value::Null);
    assert_eq!(patched["tags"], json!([]));
    assert_eq!(patched["course"], json!(["Main"]));
    assert_eq!(patched["cuisine"], "Italian");
    assert_eq!(patched["diets"], json!(["vegetarian"]));
    assert_eq!(
        patched["steps"],
        json!([{"text": "Buy a pizza.", "section": null}])
    );
    assert_eq!(ingredient_names(&patched), ["Flour", "Mozzarella"]);
    // Kept ingredients are updated in place.
    assert_eq!(
        patched["ingredients"][0]["id"],
        meal["ingredients"][0]["id"]
    );
    assert_eq!(patched["ingredients"][0]["section"], "Base");
    assert_eq!(patched["ingredients"][1]["section"], Value::Null);

    let got = ok(
        &s,
        "GET",
        &token,
        &path(&anna, &format!("meals/{meal_id}")),
        None,
    )
    .await;
    assert_eq!(got, patched);

    // Invalid recipe fields are refused, and nothing is applied.
    for bad in [
        json!({"prep_minutes": -1}),
        json!({"cook_minutes": 1_000_000}),
        json!({"steps": [{"text": "  "}]}),
        json!({"cuisine": "x".repeat(65)}),
        json!({"course": ["x".repeat(65)]}),
    ] {
        let (status, res) = s
            .script(
                "PATCH",
                Some(&token),
                &path(&anna, &format!("meals/{meal_id}")),
                Some(bad.clone()),
            )
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{bad}: {res}");
        assert_eq!(res["error"], "validation", "{bad}: {res}");
    }
    let (status, res) = s
        .script(
            "POST",
            Some(&token),
            &path(&anna, "meals"),
            Some(json!({"name": "Keto bowl", "diets": ["keto"]})),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{res}");
    let got2 = ok(
        &s,
        "GET",
        &token,
        &path(&anna, &format!("meals/{meal_id}")),
        None,
    )
    .await;
    assert_eq!(got2, patched);
}

#[tokio::test]
async fn meals_export_as_pdf() {
    let (s, anna, token) = setup().await;
    let meal = ok(
        &s,
        "POST",
        &token,
        &path(&anna, "meals"),
        Some(json!({
            "name": "Crème brûlée",
            "default_servings": 4,
            "steps": [{"text": "Bake in a water bath."}],
            "ingredients": [{"item_name": "Cream", "amount": 500, "unit": "ml"}],
        })),
    )
    .await;
    let url = s.url(&path(&anna, &format!("meals/{}/pdf", id(&meal))));
    let client = reqwest::Client::new();

    let res = client
        .get(format!("{url}?servings=2"))
        .bearer_auth(&token)
        .send()
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(res.headers()["content-type"], "application/pdf");
    assert_eq!(
        res.headers()["content-disposition"],
        "attachment; filename=\"Cr_me br_l_e.pdf\"; \
         filename*=UTF-8''Cr%C3%A8me%20br%C3%BBl%C3%A9e.pdf"
    );
    assert!(res.bytes().await.unwrap().starts_with(b"%PDF-"));

    let bad = client
        .get(format!("{url}?servings=0"))
        .bearer_auth(&token)
        .send()
        .await
        .unwrap();
    assert_eq!(bad.status(), StatusCode::BAD_REQUEST);
    let anon = client.get(&url).send().await.unwrap();
    assert_eq!(anon.status(), StatusCode::UNAUTHORIZED);
}
