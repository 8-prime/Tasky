//! Recipe import: reading the fixture pages, and `POST /recipes/parse` against a local site.

mod common;

use axum::{
    Router,
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Redirect},
    routing::get,
};
use common::*;
use serde_json::json;
use tasky_api::{Diet, ErrorCode, IngredientDraft, RecipeDraft, RecipeStep};
use tasky_server::recipe_import::extract::draft;

fn fixture(name: &str) -> String {
    let path = format!(
        "{}/tests/fixtures/recipes/{name}.html",
        env!("CARGO_MANIFEST_DIR")
    );
    std::fs::read_to_string(path).unwrap()
}

fn parse_fixture(name: &str, url: &str) -> RecipeDraft {
    draft(&fixture(name), &url.parse().unwrap())
}

fn ingredient(
    raw: &str,
    amount: Option<f64>,
    unit: Option<&str>,
    name: &str,
    note: Option<&str>,
    section: Option<&str>,
) -> IngredientDraft {
    IngredientDraft {
        raw: raw.into(),
        amount,
        unit: unit.map(Into::into),
        name: name.into(),
        note: note.map(Into::into),
        section: section.map(Into::into),
    }
}

fn step(text: &str, section: Option<&str>) -> RecipeStep {
    RecipeStep {
        text: text.into(),
        section: section.map(Into::into),
    }
}

#[test]
fn wordpress_yoast_graph_with_wp_recipe_maker() {
    let d = parse_fixture(
        "wordpress_yoast_wprm",
        "https://www.weeknight-kitchen.example/creamy-tomato-pasta/?utm_source=x",
    );
    assert!(d.recipe_found);
    assert_eq!(d.name, "Creamy Tomato Pasta");
    assert_eq!(
        d.source_url,
        "https://www.weeknight-kitchen.example/creamy-tomato-pasta/"
    );
    assert_eq!(d.servings, Some(4));
    assert_eq!((d.prep_minutes, d.cook_minutes), (Some(10), Some(20)));
    // `{"@id": …#primaryimage}` resolved through the graph.
    assert_eq!(
        d.image_url.as_deref(),
        Some("https://www.weeknight-kitchen.example/wp-content/uploads/creamy-tomato-pasta.jpg")
    );
    assert_eq!(d.course, ["Main Course"]);
    assert_eq!(d.cuisine.as_deref(), Some("Italian"));
    // Without the name, course and cuisine, and without repeats.
    assert_eq!(d.tags, ["weeknight dinner", "pasta", "quick"]);
    assert_eq!(d.diets, [Diet::Vegetarian]);
    assert_eq!(d.difficulty, None);
    assert_eq!(
        d.steps,
        [
            step("Cook the spaghetti in salted water until al dente.", None),
            step(
                "Fry the onion and garlic in the olive oil for 5 minutes.",
                None
            ),
            step(
                "Add the tomatoes and chili, simmer 10 minutes, then stir in the cream & season.",
                None
            ),
            step("Toss with the pasta and top with basil.", None),
        ]
    );
    assert_eq!(
        d.ingredients,
        [
            ingredient(
                "400 g spaghetti",
                Some(400.0),
                Some("g"),
                "spaghetti",
                None,
                None
            ),
            ingredient(
                "2 tbsp olive oil",
                Some(2.0),
                Some("tbsp"),
                "olive oil",
                None,
                None
            ),
            ingredient(
                "1 onion, finely chopped",
                Some(1.0),
                None,
                "onion",
                Some("finely chopped"),
                None
            ),
            ingredient(
                "3 cloves garlic, minced",
                Some(3.0),
                Some("clove"),
                "garlic",
                Some("minced"),
                None
            ),
            ingredient(
                "1 (400 g) can crushed tomatoes",
                Some(1.0),
                Some("can"),
                "crushed tomatoes",
                Some("400 g"),
                None
            ),
            ingredient(
                "½ cup heavy cream",
                Some(0.5),
                Some("cup"),
                "heavy cream",
                None,
                None
            ),
            ingredient(
                "1/2 tsp chili flakes (optional)",
                Some(0.5),
                Some("tsp"),
                "chili flakes",
                Some("optional"),
                None
            ),
            ingredient(
                "Salt and pepper, to taste",
                None,
                None,
                "Salt and pepper",
                Some("to taste"),
                None
            ),
            ingredient("Fresh basil", None, None, "Fresh basil", None, None),
        ]
    );
}

#[test]
fn how_to_sections_and_ingredient_headings() {
    let d = parse_fixture("howto_sections", "https://nonnas-table.example/lasagne");
    assert!(d.recipe_found);
    assert_eq!(d.name, "Lasagne al forno");
    assert_eq!(d.source_url, "https://nonnas-table.example/lasagne");
    assert_eq!(d.servings, Some(6));
    assert_eq!((d.prep_minutes, d.cook_minutes), (Some(45), Some(75)));
    assert_eq!(
        d.image_url.as_deref(),
        Some("https://nonnas-table.example/img/lasagne.jpg")
    );
    assert_eq!(d.cuisine.as_deref(), Some("Italian"));
    assert_eq!(d.course, ["Main"]);
    assert_eq!(d.tags, ["lasagne", "freezes well", "Sunday"]);
    assert_eq!(
        d.steps,
        [
            step("Brown the beef with the carrot.", Some("Ragù")),
            step("Add the tomatoes and simmer for 90 minutes.", Some("Ragù")),
            step(
                "Melt the butter, stir in the flour, whisk in the milk.",
                Some("Béchamel")
            ),
            step("Layer pasta, ragù and béchamel.", Some("Assembly")),
            step("Bake at 180 °C for 30 minutes.", Some("Assembly")),
        ]
    );
    let sections: Vec<_> = d
        .ingredients
        .iter()
        .map(|i| (i.name.as_str(), i.section.as_deref()))
        .collect();
    assert_eq!(
        sections,
        [
            ("minced beef", Some("For the ragù")),
            ("carrot", Some("For the ragù")),
            ("chopped tomatoes", Some("For the ragù")),
            ("butter", Some("For the béchamel")),
            ("flour", Some("For the béchamel")),
            ("milk", Some("For the béchamel")),
            ("nutmeg", Some("For the béchamel")),
            ("lasagne sheets", Some("To assemble")),
            ("parmesan", Some("To assemble")),
        ]
    );
    assert_eq!(d.ingredients[8].note.as_deref(), Some("grated"));
    assert_eq!(d.ingredients[6].unit.as_deref(), Some("pinch"));
}

#[test]
fn plain_string_instructions_and_broken_json() {
    let d = parse_fixture(
        "plain_string_instructions",
        "https://bakes.example/banana-bread",
    );
    assert!(
        d.recipe_found,
        "raw newlines and trailing commas are repaired"
    );
    assert_eq!(d.name, "Banana Bread");
    assert_eq!(d.servings, Some(8));
    // Only a total time: it becomes the cooking time.
    assert_eq!((d.prep_minutes, d.cook_minutes), (None, Some(70)));
    assert_eq!(
        d.image_url.as_deref(),
        Some("https://bakes.example/uploads/banana-bread.jpg")
    );
    assert_eq!(d.tags, ["baking", "snack"]);
    assert_eq!(
        d.steps,
        [
            step("Preheat the oven to 175 °C.", None),
            step("Mash the bananas and mix in the butter.", None),
            step("Stir in sugar, egg and baking soda, then the flour.", None),
            step("Bake for 60 minutes.", None),
        ]
    );
    assert_eq!(d.ingredients.len(), 6);
    assert_eq!(
        d.ingredients[3],
        ingredient(
            "1 egg, beaten",
            Some(1.0),
            None,
            "egg",
            Some("beaten"),
            None
        )
    );
}

#[test]
fn german_units_and_comma_decimals() {
    let d = parse_fixture(
        "german_comma_decimals",
        "https://omas-kueche.example/rezepte/kaesespaetzle",
    );
    assert!(d.recipe_found);
    assert_eq!(d.name, "Käsespätzle mit Röstzwiebeln");
    assert_eq!(d.servings, Some(4));
    assert_eq!((d.prep_minutes, d.cook_minutes), (Some(30), Some(25)));
    assert_eq!(
        d.image_url.as_deref(),
        Some("https://omas-kueche.example/bilder/kaesespaetzle-16x9.jpg")
    );
    assert_eq!(d.course, ["Hauptspeise"]);
    assert_eq!(d.cuisine.as_deref(), Some("Deutschland"));
    assert_eq!(d.tags, ["Käse", "einfach", "Nudeln"]);
    assert_eq!(d.diets, [Diet::Vegetarian]);
    assert_eq!(d.steps.len(), 4);
    let parsed: Vec<_> = d
        .ingredients
        .iter()
        .map(|i| {
            (
                i.amount,
                i.unit.as_deref(),
                i.name.as_str(),
                i.note.as_deref(),
            )
        })
        .collect();
    assert_eq!(
        parsed,
        [
            (Some(400.0), Some("g"), "Mehl", None),
            (Some(4.0), None, "Ei", None),
            (Some(1.0), Some("tsp"), "Salz", None),
            (Some(125.0), Some("ml"), "Wasser", Some("kalt")),
            (Some(200.0), Some("g"), "Bergkäse", Some("gerieben")),
            (Some(2.0), None, "Zwiebel", None),
            (Some(2.0), Some("tbsp"), "Butter", None),
            (Some(0.5), Some("tsp"), "Muskat", None),
            (Some(1.5), Some("tbsp"), "Schnittlauch", None),
            (Some(1.0), Some("pinch"), "Pfeffer", None),
            (Some(3.0), Some("tbsp"), "Öl", None),
        ]
    );
}

#[test]
fn top_level_array_with_image_objects() {
    let d = parse_fixture("array_with_organization", "https://greenpot.example/r/123");
    assert!(d.recipe_found);
    assert_eq!(d.name, "Chickpea & Spinach Curry");
    assert_eq!(
        d.source_url,
        "https://greenpot.example/recipes/chickpea-curry"
    );
    assert_eq!(d.servings, Some(4));
    assert_eq!((d.prep_minutes, d.cook_minutes), (Some(20), Some(120)));
    assert_eq!(
        d.image_url.as_deref(),
        Some("https://greenpot.example/img/curry-wide.jpg")
    );
    assert_eq!(d.course, ["Dinner", "Main"]);
    assert_eq!(d.cuisine.as_deref(), Some("Indian"));
    assert_eq!(d.diets, [Diet::Vegan, Diet::GlutenFree]);
    assert_eq!(d.tags, ["curry", "vegan", "one pot"]);
    assert_eq!(
        d.steps,
        [
            step("Fry the curry paste for a minute.", None),
            step("Add chickpeas and coconut milk; simmer.", None),
            step("Stir in the spinach and lime juice.", None),
        ]
    );
    assert_eq!(
        d.ingredients[0],
        ingredient(
            "2 x 400g cans chickpeas",
            Some(2.0),
            Some("can"),
            "chickpeas",
            Some("400g"),
            None
        )
    );
    assert_eq!(d.ingredients[1].amount, Some(1.5));
    assert_eq!(d.ingredients[3].note.as_deref(), Some("400 ml"));
    assert_eq!(d.ingredients[4].amount, None);
    assert_eq!(d.ingredients[4].name, "Juice of ½ lime");
}

#[test]
fn pages_without_a_recipe_fall_back_to_title_and_image() {
    let d = parse_fixture("no_json_ld", "https://myblog.example/pie?ref=feed");
    assert_eq!(
        d,
        RecipeDraft {
            recipe_found: false,
            source_url: "https://myblog.example/pie?ref=feed".into(),
            name: "Grandma's apple pie".into(),
            image_url: Some("https://myblog.example/pie.jpg".into()),
            ..Default::default()
        }
    );

    let d = parse_fixture("article_only", "https://bakery.example/tips");
    assert!(!d.recipe_found);
    assert_eq!(d.name, "10 tips for better bread");
    assert_eq!(d.image_url, None);
    assert!(d.steps.is_empty() && d.ingredients.is_empty());
}

// ───────────────────────────── Endpoint ─────────────────────────────

/// A local "recipe site".
async fn start_site() -> String {
    let html = |name: &'static str| {
        let page = fixture(name);
        move || async move { ([(header::CONTENT_TYPE, "text/html; charset=utf-8")], page) }
    };
    let app = Router::new()
        .route("/pasta", get(html("wordpress_yoast_wprm")))
        .route("/blog", get(html("no_json_ld")))
        .route("/old", get(|| async { Redirect::permanent("/hop") }))
        .route("/hop", get(|| async { Redirect::to("/blog") }))
        .route("/loop", get(|| async { Redirect::temporary("/loop") }))
        .route(
            "/missing",
            get(|| async { (StatusCode::NOT_FOUND, "nope") }),
        )
        .route(
            "/photo.jpg",
            get(|| async { ([(header::CONTENT_TYPE, "image/jpeg")], vec![0u8; 16]) }),
        )
        .route(
            "/huge",
            get(|| async {
                let mut headers = HeaderMap::new();
                headers.insert(header::CONTENT_TYPE, "text/html".parse().unwrap());
                (headers, "<p>".repeat(1_100_000)).into_response()
            }),
        )
        .route(
            "/ua",
            get(|headers: HeaderMap| async move {
                let ua = headers[header::USER_AGENT].to_str().unwrap().to_owned();
                (
                    [(header::CONTENT_TYPE, "text/html")],
                    format!("<title>{ua}</title>"),
                )
            }),
        );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    format!("http://{addr}")
}

async fn parse_url(
    s: &TestServer,
    token: &str,
    url: &str,
) -> (reqwest::StatusCode, serde_json::Value) {
    s.raw(
        "POST",
        Some(token),
        "/recipes/parse",
        Some(json!({ "url": url })),
    )
    .await
}

#[track_caller]
fn assert_error(res: &(reqwest::StatusCode, serde_json::Value), status: u16, code: ErrorCode) {
    assert_eq!(res.0.as_u16(), status, "{}", res.1);
    assert_eq!(
        res.1["error"],
        serde_json::to_value(code).unwrap(),
        "{}",
        res.1
    );
}

#[tokio::test]
async fn parses_pages_from_a_site_when_private_addresses_are_allowed() {
    let s = TestServer::start_with(|c| c.recipe_import_allow_private = true).await;
    let site = start_site().await;
    let anna = s.create_household("anna").await;

    let (status, body) = parse_url(&s, &anna.token, &format!("{site}/pasta")).await;
    assert_eq!(status, reqwest::StatusCode::OK, "{body}");
    let d: RecipeDraft = serde_json::from_value(body).unwrap();
    assert!(d.recipe_found);
    assert_eq!(d.name, "Creamy Tomato Pasta");
    assert_eq!(d.ingredients.len(), 9);
    assert_eq!(d.steps.len(), 4);

    // The draft becomes a meal as docs/API.md shows (the `jq` mapping), and nothing was saved
    // before that.
    let meals = format!("/households/{}/meals", anna.household);
    let (_, before) = s.raw("GET", Some(&anna.token), &meals, None).await;
    assert_eq!(before, json!([]));
    let draft = serde_json::to_value(&d).unwrap();
    let ingredients: Vec<_> = d
        .ingredients
        .iter()
        .map(|i| json!({"item_name": i.name, "amount": i.amount, "unit": i.unit, "note": i.note, "section": i.section}))
        .collect();
    let new_meal = json!({
        "name": d.name, "url": d.source_url, "default_servings": d.servings.unwrap_or(2),
        "prep_minutes": draft["prep_minutes"], "cook_minutes": draft["cook_minutes"],
        "image_url": draft["image_url"], "tags": draft["tags"], "course": draft["course"],
        "cuisine": draft["cuisine"], "diets": draft["diets"], "steps": draft["steps"],
        "ingredients": ingredients,
    });
    let (status, meal) = s
        .raw("POST", Some(&anna.token), &meals, Some(new_meal))
        .await;
    assert_eq!(status, reqwest::StatusCode::CREATED, "{meal}");
    assert_eq!(meal["ingredients"].as_array().unwrap().len(), 9);
    assert_eq!(meal["diets"], json!(["vegetarian"]));

    // Redirects are followed, and the final URL is the source.
    let (status, body) = parse_url(&s, &anna.token, &format!("{site}/old")).await;
    assert_eq!(status, reqwest::StatusCode::OK, "{body}");
    assert_eq!(body["recipe_found"], false);
    assert_eq!(body["name"], "Grandma's apple pie");
    assert_eq!(body["source_url"], format!("{site}/blog"));

    // A browser-like User-Agent naming Tasky.
    let (_, body) = parse_url(&s, &anna.token, &format!("{site}/ua")).await;
    let ua = body["name"].as_str().unwrap();
    assert!(
        ua.starts_with("Mozilla/5.0") && ua.contains("Tasky/"),
        "{ua}"
    );

    // Read-only API tokens may parse too: nothing is written.
    // Scripts send no version header.
    let token = s.create_token(&anna, "importer", true).await.token;
    let (status, _) = s
        .script(
            "POST",
            Some(&token),
            "/recipes/parse",
            Some(json!({"url": format!("{site}/pasta")})),
        )
        .await;
    assert_eq!(status, reqwest::StatusCode::OK);

    assert_error(
        &parse_url(&s, &anna.token, &format!("{site}/loop")).await,
        502,
        ErrorCode::FetchFailed,
    );
    assert_error(
        &parse_url(&s, &anna.token, &format!("{site}/missing")).await,
        502,
        ErrorCode::FetchFailed,
    );
    assert_error(
        &parse_url(&s, &anna.token, &format!("{site}/photo.jpg")).await,
        422,
        ErrorCode::NotHtml,
    );
    assert_error(
        &parse_url(&s, &anna.token, &format!("{site}/huge")).await,
        502,
        ErrorCode::TooLarge,
    );
    assert_error(
        &parse_url(&s, &anna.token, "ftp://example.com/recipe").await,
        400,
        ErrorCode::InvalidUrl,
    );
    assert_error(
        &parse_url(&s, &anna.token, "https://me:secret@example.com/").await,
        400,
        ErrorCode::InvalidUrl,
    );
}

#[tokio::test]
async fn private_addresses_are_blocked_by_default() {
    let s = TestServer::start().await;
    assert!(!s.state.config.recipe_import_allow_private);
    let site = start_site().await;
    let anna = s.create_household("anna").await;

    for url in [
        format!("{site}/pasta"),
        site.replace("127.0.0.1", "localhost") + "/pasta",
        "http://[::ffff:127.0.0.1]/".into(),
        "http://169.254.169.254/latest/meta-data/".into(),
        "http://192.168.0.1/".into(),
    ] {
        assert_error(
            &parse_url(&s, &anna.token, &url).await,
            400,
            ErrorCode::BlockedAddress,
        );
    }
}

#[tokio::test]
async fn needs_a_signed_in_user() {
    let s = TestServer::start().await;
    let (status, body) = s
        .raw(
            "POST",
            None,
            "/recipes/parse",
            Some(json!({"url": "https://example.com/"})),
        )
        .await;
    assert_eq!(status, reqwest::StatusCode::UNAUTHORIZED, "{body}");

    let anna = s.create_household("anna").await;
    let (status, body) = s
        .raw("POST", Some(&anna.token), "/recipes/parse", Some(json!({})))
        .await;
    assert_eq!(status, reqwest::StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"], "bad_request");
}
