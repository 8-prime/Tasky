//! Turns a page into a [`RecipeDraft`]: the schema.org `Recipe` from its JSON-LD, or, without
//! one, the page's title and preview image.

use std::collections::HashMap;

use reqwest::Url;
use serde_json::Value;
use tasky_api::{Diet, IngredientDraft, RecipeDraft, RecipeStep};

use super::{
    html::{Html, clean_text, decode_entities, text_lines},
    ingredient,
};

/// Most tags taken from `keywords`.
pub const MAX_TAGS: usize = 10;
/// Longer keywords are usually sentences, not tags.
const MAX_TAG_LEN: usize = 40;

/// Reads the recipe from a page fetched from `url` (the final URL after redirects).
pub fn draft(page: &str, url: &Url) -> RecipeDraft {
    let html = Html::new(page);
    let source_url = html
        .canonical()
        .and_then(|c| absolute(&c, url))
        .unwrap_or_else(|| url.to_string());
    let values: Vec<Value> = html
        .json_ld_blocks()
        .into_iter()
        .flat_map(parse_lenient)
        .collect();
    let mut draft = match find_recipe(&values) {
        Some(recipe) => from_recipe(recipe, &Ids::new(&values), url),
        None => RecipeDraft::default(),
    };
    draft.source_url = source_url;
    if draft.name.is_empty() {
        draft.name = html
            .meta(&["og:title", "twitter:title"])
            .or_else(|| html.title())
            .unwrap_or_default();
    }
    if draft.image_url.is_none() {
        draft.image_url = html
            .meta(&["og:image", "og:image:url", "twitter:image"])
            .and_then(|i| absolute(&i, url));
    }
    draft
}

// ───────────────────────────── JSON-LD ─────────────────────────────

/// Parses a JSON-LD block, forgiving what real sites get wrong: HTML comment or CDATA
/// wrappers, raw line breaks and tabs inside strings, `\'` and other invalid escapes,
/// trailing commas, and several values in one block.
pub fn parse_lenient(block: &str) -> Vec<Value> {
    let mut s = block.trim();
    for (open, close) in [
        ("<!--", "-->"),
        ("<![CDATA[", "]]>"),
        ("//<![CDATA[", "//]]>"),
    ] {
        s = s.strip_prefix(open).unwrap_or(s).trim();
        s = s.strip_suffix(close).unwrap_or(s).trim();
    }
    let values = parse_all(s);
    if !values.is_empty() {
        return values;
    }
    parse_all(&repair(s))
}

fn parse_all(s: &str) -> Vec<Value> {
    let mut out = Vec::new();
    for value in serde_json::Deserializer::from_str(s).into_iter::<Value>() {
        match value {
            Ok(v) => out.push(v),
            Err(_) => break,
        }
    }
    out
}

fn repair(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 16);
    let mut in_string = false;
    let mut escaped = false;
    let mut chars = s.chars().peekable();
    while let Some(c) = chars.next() {
        if in_string {
            if escaped {
                escaped = false;
                if matches!(c, '"' | '\\' | '/' | 'b' | 'f' | 'n' | 'r' | 't' | 'u') {
                    out.push(c);
                } else {
                    // Invalid escape like `\'`: drop the backslash.
                    out.pop();
                    push_string_char(&mut out, c);
                }
                continue;
            }
            match c {
                '\\' => {
                    escaped = true;
                    out.push(c);
                }
                '"' => {
                    in_string = false;
                    out.push(c);
                }
                c => push_string_char(&mut out, c),
            }
        } else {
            match c {
                '"' => {
                    in_string = true;
                    out.push(c);
                }
                ',' => {
                    let mut ahead = chars.clone();
                    let next = ahead.find(|c| !c.is_whitespace());
                    if !matches!(next, Some('}' | ']')) {
                        out.push(c);
                    }
                }
                c => out.push(c),
            }
        }
    }
    out
}

fn push_string_char(out: &mut String, c: char) {
    match c {
        '\n' => out.push_str("\\n"),
        '\r' => out.push_str("\\r"),
        '\t' => out.push_str("\\t"),
        c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
        c => out.push(c),
    }
}

/// Whether a node's `@type` is (or includes) `name`, also as `schema:Recipe` or a full URL.
fn has_type(v: &Value, name: &str) -> bool {
    let is = |t: &Value| {
        t.as_str().is_some_and(|t| {
            t.rsplit(['/', ':', '#'])
                .next()
                .unwrap_or(t)
                .eq_ignore_ascii_case(name)
        })
    };
    match v.get("@type") {
        Some(Value::Array(types)) => types.iter().any(is),
        Some(t) => is(t),
        None => false,
    }
}

/// The first `Recipe` node anywhere: a single object, an array, `@graph`, or nested (e.g. in
/// `mainEntity`).
fn find_recipe(values: &[Value]) -> Option<&Value> {
    fn walk(v: &Value) -> Option<&Value> {
        match v {
            Value::Object(map) => {
                if has_type(v, "Recipe") {
                    return Some(v);
                }
                map.values().find_map(walk)
            }
            Value::Array(items) => items.iter().find_map(walk),
            _ => None,
        }
    }
    values.iter().find_map(walk)
}

/// Nodes by `@id`, so references like `"image": {"@id": "…#primaryimage"}` (Yoast) resolve.
struct Ids<'a>(HashMap<&'a str, &'a Value>);

impl<'a> Ids<'a> {
    fn new(values: &'a [Value]) -> Self {
        fn walk<'a>(v: &'a Value, ids: &mut HashMap<&'a str, &'a Value>) {
            match v {
                Value::Object(map) => {
                    if let Some(id) = map.get("@id").and_then(Value::as_str)
                        && map.len() > 1
                    {
                        ids.entry(id).or_insert(v);
                    }
                    map.values().for_each(|v| walk(v, ids));
                }
                Value::Array(items) => items.iter().for_each(|v| walk(v, ids)),
                _ => {}
            }
        }
        let mut ids = HashMap::new();
        values.iter().for_each(|v| walk(v, &mut ids));
        Ids(ids)
    }

    /// The node a bare `{"@id": …}` reference points to, or the value itself.
    fn resolve<'b>(&'b self, v: &'b Value) -> &'b Value {
        match v.as_object() {
            Some(map) if map.len() == 1 => map
                .get("@id")
                .and_then(Value::as_str)
                .and_then(|id| self.0.get(id).copied())
                .unwrap_or(v),
            _ => v,
        }
    }
}

// ───────────────────────────── Recipe → draft ─────────────────────────────

fn from_recipe(recipe: &Value, ids: &Ids, url: &Url) -> RecipeDraft {
    let field = |name: &str| recipe.get(name).map(|v| ids.resolve(v));
    let name = field("name").map(text).unwrap_or_default();

    let prep = field("prepTime").and_then(duration_value);
    let cook = field("cookTime").and_then(duration_value);
    let total = field("totalTime").and_then(duration_value);
    let cook = cook.or_else(|| match (total, prep) {
        (Some(t), Some(p)) if t > p => Some(t - p),
        (Some(_), Some(_)) => None,
        (t, None) => t,
        (None, _) => None,
    });

    let course = split_list(field("recipeCategory"), ids);
    let cuisine = split_list(field("recipeCuisine"), ids).into_iter().next();
    let tags = tags(field("keywords"), ids, &name, &course, cuisine.as_deref());

    let mut steps = Vec::new();
    if let Some(v) = field("recipeInstructions") {
        collect_steps(v, ids, None, &mut steps);
    }

    RecipeDraft {
        recipe_found: true,
        source_url: String::new(),
        servings: field("recipeYield")
            .or_else(|| field("yield"))
            .and_then(servings),
        prep_minutes: prep,
        cook_minutes: cook,
        image_url: field("image")
            .and_then(|v| image(v, ids, url))
            .or_else(|| field("thumbnailUrl").and_then(|v| image(v, ids, url))),
        tags,
        course,
        cuisine,
        diets: diets(field("suitableForDiet"), ids),
        difficulty: None,
        steps,
        ingredients: ingredients(field("recipeIngredient").or_else(|| field("ingredients"))),
        name,
    }
}

fn text(v: &Value) -> String {
    match v {
        Value::String(s) => clean_text(s),
        Value::Number(n) => n.to_string(),
        Value::Array(items) => items.first().map(text).unwrap_or_default(),
        Value::Object(map) => map.get("name").map(text).unwrap_or_default(),
        _ => String::new(),
    }
}

/// Strings from a string, an array of strings, or objects with a `name`.
fn strings(v: Option<&Value>, ids: &Ids) -> Vec<String> {
    let mut out = Vec::new();
    fn walk(v: &Value, ids: &Ids, out: &mut Vec<String>) {
        match ids.resolve(v) {
            Value::Array(items) => items.iter().for_each(|i| walk(i, ids, out)),
            v => out.push(text(v)),
        }
    }
    if let Some(v) = v {
        walk(v, ids, &mut out);
    }
    out
}

/// Comma-separated or array values, trimmed, without blanks and repeats (ignoring case).
fn split_list(v: Option<&Value>, ids: &Ids) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for s in strings(v, ids) {
        for part in s.split(',') {
            let part = part.trim();
            if !part.is_empty() && !out.iter().any(|o| o.eq_ignore_ascii_case(part)) {
                out.push(part.to_owned());
            }
        }
    }
    out
}

/// Tags from `keywords`, without ones that repeat the name, course or cuisine, and without
/// sentences; at most [`MAX_TAGS`].
fn tags(
    v: Option<&Value>,
    ids: &Ids,
    name: &str,
    course: &[String],
    cuisine: Option<&str>,
) -> Vec<String> {
    let same = |a: &str, b: &str| a.to_lowercase() == b.to_lowercase();
    split_list(v, ids)
        .into_iter()
        .filter(|t| t.chars().count() <= MAX_TAG_LEN)
        .filter(|t| !same(t, name))
        .filter(|t| !course.iter().any(|c| same(c, t)))
        .filter(|t| !cuisine.is_some_and(|c| same(c, t)))
        .take(MAX_TAGS)
        .collect()
}

fn diets(v: Option<&Value>, ids: &Ids) -> Vec<Diet> {
    let mut out = Vec::new();
    for s in strings(v, ids) {
        let key = s
            .rsplit(['/', ':', '#'])
            .next()
            .unwrap_or(&s)
            .to_lowercase();
        let diet = match key.as_str() {
            "vegetariandiet" => Diet::Vegetarian,
            "vegandiet" => Diet::Vegan,
            "glutenfreediet" => Diet::GlutenFree,
            "pescatariandiet" | "pescetariandiet" => Diet::Pescatarian,
            "dairyfreediet" => Diet::DairyFree,
            _ => continue,
        };
        if !out.contains(&diet) {
            out.push(diet);
        }
    }
    out
}

/// Servings from `recipeYield`: a number, or the first number in the first text that has one
/// ("4 servings", "Serves 4-6" → 4). Between 1 and 1000, like `default_servings`.
fn servings(v: &Value) -> Option<i32> {
    match v {
        Value::Number(n) => n.as_f64().map(|f| f.round() as i64),
        Value::String(s) => {
            let digits: String = s
                .chars()
                .skip_while(|c| !c.is_ascii_digit())
                .take_while(char::is_ascii_digit)
                .collect();
            digits.parse().ok()
        }
        Value::Array(items) => return items.iter().find_map(servings),
        _ => None,
    }
    .filter(|n| (1..=1000).contains(n))
    .map(|n| n as i32)
}

fn duration_value(v: &Value) -> Option<i32> {
    match v {
        Value::String(s) => parse_duration(s),
        Value::Number(n) => n.as_f64().and_then(|m| minutes(m * 60.0)),
        Value::Array(items) => items.iter().find_map(duration_value),
        _ => None,
    }
}

/// Minutes in an ISO 8601 duration (`PT1H15M`, `P0DT45M`, `PT0.5H`, `PT90S`, `P1D`), rounded.
/// A bare number counts as minutes. Zero and nonsense give `None`.
pub fn parse_duration(s: &str) -> Option<i32> {
    let s = s.trim();
    if let Ok(n) = s.parse::<f64>() {
        return minutes(n * 60.0);
    }
    let body = s.strip_prefix(['P', 'p'])?;
    let mut seconds = 0.0;
    let mut in_time = false;
    let mut number = String::new();
    let mut any = false;
    for c in body.chars() {
        match c.to_ascii_uppercase() {
            'T' if number.is_empty() => in_time = true,
            c if c.is_ascii_digit() || c == '.' || c == ',' => {
                number.push(if c == ',' { '.' } else { c })
            }
            unit => {
                let n: f64 = number.parse().ok()?;
                number.clear();
                any = true;
                seconds += n * match (unit, in_time) {
                    ('W', false) => 7.0 * 86400.0,
                    ('D', false) => 86400.0,
                    ('H', true) => 3600.0,
                    ('M', true) => 60.0,
                    ('S', true) => 1.0,
                    // Years and months make no sense for a recipe.
                    _ => return None,
                };
            }
        }
    }
    if !number.is_empty() || !any {
        return None;
    }
    minutes(seconds)
}

fn minutes(seconds: f64) -> Option<i32> {
    let m = (seconds / 60.0).round();
    (m.is_finite() && (1.0..=1_000_000.0).contains(&m)).then_some(m as i32)
}

/// The first usable picture: a URL, an array (first that works), or an `ImageObject`.
fn image(v: &Value, ids: &Ids, base: &Url) -> Option<String> {
    match ids.resolve(v) {
        Value::String(s) => absolute(s, base),
        Value::Array(items) => items.iter().find_map(|i| image(i, ids, base)),
        Value::Object(map) => ["url", "contentUrl", "@id"]
            .iter()
            .find_map(|k| map.get(*k).and_then(Value::as_str))
            .and_then(|s| absolute(s, base)),
        _ => None,
    }
}

/// An `http(s)` URL, resolved against the page.
fn absolute(s: &str, base: &Url) -> Option<String> {
    let s = decode_entities(s.trim());
    if s.is_empty() {
        return None;
    }
    base.join(&s)
        .ok()
        .filter(|u| matches!(u.scheme(), "http" | "https"))
        .map(String::from)
}

fn collect_steps(v: &Value, ids: &Ids, section: Option<&str>, out: &mut Vec<RecipeStep>) {
    let mut push = |text: String| {
        let text = strip_numbering(&text);
        if !text.is_empty() {
            out.push(RecipeStep {
                text: text.to_owned(),
                section: section.map(str::to_owned),
            });
        }
    };
    match ids.resolve(v) {
        Value::String(s) => text_lines(s).into_iter().for_each(push),
        Value::Array(items) => items
            .iter()
            .for_each(|i| collect_steps(i, ids, section, out)),
        node @ Value::Object(map) => {
            let list = map.get("itemListElement");
            if has_type(node, "HowToSection") || (list.is_some() && !has_type(node, "HowToStep")) {
                let name = map.get("name").map(text).filter(|n| !n.is_empty());
                if let Some(list) = list {
                    collect_steps(list, ids, name.as_deref().or(section), out);
                }
                return;
            }
            if let Some(item) = map.get("item") {
                // ListItem wrapper.
                return collect_steps(item, ids, section, out);
            }
            let text = ["text", "description", "name"]
                .iter()
                .find_map(|k| map.get(*k).and_then(Value::as_str))
                .map(|t| text_lines(t).join(" "))
                .filter(|t| !t.is_empty());
            match (text, list) {
                (Some(text), _) => push(text),
                (None, Some(list)) => collect_steps(list, ids, section, out),
                (None, None) => {}
            }
        }
        _ => {}
    }
}

/// "1. Preheat the oven" → "Preheat the oven"; "Step 2: Stir" → "Stir".
fn strip_numbering(s: &str) -> &str {
    let s = s.trim();
    let rest = s
        .strip_prefix("Step ")
        .or_else(|| s.strip_prefix("Schritt "))
        .unwrap_or(s);
    let digits = rest.chars().take_while(char::is_ascii_digit).count();
    if (1..=2).contains(&digits) {
        let after = &rest[digits..];
        if let Some(after) = after.strip_prefix(['.', ')', ':'])
            && after.starts_with(' ')
        {
            return after.trim_start();
        }
        if rest.len() != s.len() && after.starts_with(' ') {
            return after.trim_start();
        }
    }
    s
}

/// Ingredient lines. A line without an amount that ends in `:` ("For the sauce:") is a
/// heading for the lines after it.
fn ingredients(v: Option<&Value>) -> Vec<IngredientDraft> {
    let lines: Vec<String> = match v {
        Some(Value::Array(items)) => items
            .iter()
            .filter_map(|i| match i {
                Value::String(s) => Some(clean_text(s)),
                Value::Object(map) => map.get("name").and_then(Value::as_str).map(clean_text),
                _ => None,
            })
            .collect(),
        Some(Value::String(s)) => text_lines(s),
        _ => Vec::new(),
    };
    let mut section: Option<String> = None;
    let mut out = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        if let Some(heading) = line.strip_suffix(':')
            && !heading.starts_with(|c: char| c.is_ascii_digit())
            && heading.chars().count() <= 60
        {
            section = Some(heading.trim().to_owned()).filter(|h| !h.is_empty());
            continue;
        }
        out.push(ingredient::parse(&line, section.clone()));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn durations() {
        assert_eq!(parse_duration("PT15M"), Some(15));
        assert_eq!(parse_duration("PT1H15M"), Some(75));
        assert_eq!(parse_duration("PT2H"), Some(120));
        assert_eq!(parse_duration("P0DT1H30M"), Some(90));
        assert_eq!(parse_duration("P1D"), Some(1440));
        assert_eq!(parse_duration("P1DT2H"), Some(1560));
        assert_eq!(parse_duration("PT0.5H"), Some(30));
        assert_eq!(parse_duration("PT90S"), Some(2));
        assert_eq!(parse_duration("PT1H0M0S"), Some(60));
        assert_eq!(parse_duration("pt20m"), Some(20));
        assert_eq!(parse_duration(" PT45M "), Some(45));
        assert_eq!(parse_duration("30"), Some(30));
        assert_eq!(parse_duration("PT0M"), None);
        assert_eq!(parse_duration("PT"), None);
        assert_eq!(parse_duration("P1M"), None);
        assert_eq!(parse_duration("PT-5M"), None);
        assert_eq!(parse_duration("PT20"), None);
        assert_eq!(parse_duration("20 minutes"), None);
        assert_eq!(parse_duration(""), None);
    }

    #[test]
    fn yields() {
        use serde_json::json;
        assert_eq!(servings(&json!("4")), Some(4));
        assert_eq!(servings(&json!(6)), Some(6));
        assert_eq!(servings(&json!("4 servings")), Some(4));
        assert_eq!(servings(&json!("Serves 4-6")), Some(4));
        assert_eq!(servings(&json!(["4", "4 portions"])), Some(4));
        assert_eq!(servings(&json!(["Portionen", "12 Stück"])), Some(12));
        assert_eq!(servings(&json!("a loaf")), None);
        assert_eq!(servings(&json!("0")), None);
    }

    #[test]
    fn repairs_json() {
        let broken =
            "{\"name\": \"Line\none\",\t\"x\": 'a', \"t\": \"it\\'s\", \"list\": [1, 2,],}";
        let fixed = parse_lenient(broken);
        assert_eq!(fixed.len(), 0, "single quotes outside strings stay invalid");
        let broken = "<!--{\"name\": \"Line\none\", \"t\": \"it\\'s\", \"list\": [1, 2,],}-->";
        let v = &parse_lenient(broken)[0];
        assert_eq!(v["name"], "Line\none");
        assert_eq!(v["t"], "it's");
        assert_eq!(v["list"], serde_json::json!([1, 2]));
        assert_eq!(parse_lenient("{\"a\":1}\n{\"b\":2}").len(), 2);
    }

    #[test]
    fn strips_step_numbers() {
        assert_eq!(strip_numbering("1. Preheat"), "Preheat");
        assert_eq!(strip_numbering("12) Stir"), "Stir");
        assert_eq!(strip_numbering("Step 3: Serve"), "Serve");
        assert_eq!(strip_numbering("Schritt 2 Rühren"), "Rühren");
        assert_eq!(
            strip_numbering("350 degrees for 10 min"),
            "350 degrees for 10 min"
        );
        assert_eq!(strip_numbering("2 eggs go in"), "2 eggs go in");
    }
}
