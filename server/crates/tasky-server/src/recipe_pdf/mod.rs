//! Recipes as PDF, typeset like a page from a traditional cookbook.
//!
//! The layout lives in `recipe.typ` and is compiled with Typst. The meal is turned into a
//! small [`View`] (amounts formatted, ingredients and steps grouped) that the template reads
//! as `/recipe.json`; the dish photo, if there is one, is the file `/photo`. Fonts are the
//! ones bundled with `typst-assets` (New Computer Modern, LaTeX's
//! Computer Modern; Libertinus Serif for the ornaments), so nothing depends on the host.

use std::sync::LazyLock;

use anyhow::anyhow;
use serde::Serialize;
use tasky_api::{Diet, RecipeDifficulty, rest::Meal};
use typst::{
    Library, LibraryExt, World,
    diag::{FileError, FileResult},
    foundations::{Bytes, Datetime},
    syntax::{FileId, RootedPath, Source, VirtualPath, VirtualRoot},
    text::{Font, FontBook},
    utils::LazyHash,
};

const TEMPLATE: &str = include_str!("recipe.typ");

/// Fonts, the font book and the standard library, loaded once.
struct Shared {
    library: LazyHash<Library>,
    book: LazyHash<FontBook>,
    fonts: Vec<Font>,
}

static SHARED: LazyLock<Shared> = LazyLock::new(|| {
    let fonts: Vec<Font> = typst_assets::fonts()
        .flat_map(|data| Font::iter(Bytes::new(data)))
        .collect();
    Shared {
        library: LazyHash::new(Library::builder().build()),
        book: LazyHash::new(FontBook::from_fonts(&fonts)),
        fonts,
    }
});

fn file_id(path: &str) -> FileId {
    RootedPath::new(
        VirtualRoot::Project,
        VirtualPath::new(path).expect("valid path"),
    )
    .intern()
}

struct RecipeWorld {
    main: Source,
    data: Bytes,
    photo: Option<Bytes>,
}

impl World for RecipeWorld {
    fn library(&self) -> &LazyHash<Library> {
        &SHARED.library
    }
    fn book(&self) -> &LazyHash<FontBook> {
        &SHARED.book
    }
    fn main(&self) -> FileId {
        self.main.id()
    }
    fn source(&self, id: FileId) -> FileResult<Source> {
        if id == self.main.id() {
            Ok(self.main.clone())
        } else {
            Err(FileError::NotSource)
        }
    }
    fn file(&self, id: FileId) -> FileResult<Bytes> {
        if id == file_id("/recipe.json") {
            Ok(self.data.clone())
        } else if id == file_id("/photo") {
            self.photo.clone().ok_or(FileError::AccessDenied)
        } else if id == self.main.id() {
            Ok(Bytes::from_string(self.main.clone()))
        } else {
            Err(FileError::AccessDenied)
        }
    }
    fn font(&self, index: usize) -> Option<Font> {
        SHARED.fonts.get(index).cloned()
    }
    fn today(&self, _offset: Option<typst::foundations::Duration>) -> Option<Datetime> {
        None
    }
}

/// Renders the meal as a PDF. `photo` is the image file behind `meal.image_url`, if it could
/// be loaded; an image Typst can't decode is left out rather than failing the export.
/// CPU-bound (tens to hundreds of milliseconds): call it from a blocking task.
pub fn render(meal: &Meal, photo: Option<Vec<u8>>) -> anyhow::Result<Vec<u8>> {
    let pdf = compile(meal, photo.map(Bytes::new));
    let pdf = match pdf {
        Err(_) if meal.image_url.is_some() => compile(meal, None),
        other => other,
    };
    // Typst memoizes across compilations; drop what hasn't been used recently.
    typst::comemo::evict(10);
    pdf
}

/// Scales the ingredient amounts to `servings`.
pub fn scale(meal: &mut Meal, servings: i32) {
    if meal.default_servings > 0 && servings > 0 && servings != meal.default_servings {
        let factor = f64::from(servings) / f64::from(meal.default_servings);
        for i in &mut meal.ingredients {
            i.amount = i.amount.map(|a| a * factor);
        }
    }
    meal.default_servings = servings;
}

fn compile(meal: &Meal, photo: Option<Bytes>) -> anyhow::Result<Vec<u8>> {
    let view = View::new(meal, photo.is_some());
    let world = RecipeWorld {
        main: Source::new(file_id("/recipe.typ"), TEMPLATE.to_owned()),
        data: Bytes::new(serde_json::to_vec(&view)?),
        photo,
    };
    let document = typst::compile::<typst_layout::PagedDocument>(&world)
        .output
        .map_err(|errors| anyhow!("typesetting failed: {}", messages(&errors)))?;
    typst_pdf::pdf(&document, &typst_pdf::PdfOptions::default())
        .map_err(|errors| anyhow!("PDF export failed: {}", messages(&errors)))
}

fn messages(errors: &[typst::diag::SourceDiagnostic]) -> String {
    errors
        .iter()
        .map(|e| e.message.as_str())
        .collect::<Vec<_>>()
        .join("; ")
}

/// What the template reads from `/recipe.json`.
#[derive(Debug, Serialize, PartialEq)]
struct View {
    name: String,
    /// Course and cuisine above the title, e.g. "Main · French".
    kicker: Option<String>,
    /// Servings, times and difficulty under the title.
    facts: Vec<String>,
    /// The meal's notes, one entry per paragraph.
    headnote: Option<Vec<String>>,
    ingredients: Vec<IngredientGroup>,
    method: Vec<StepGroup>,
    tags: Vec<String>,
    /// Host the recipe comes from, e.g. "recipetineats.com".
    source: Option<String>,
    photo: bool,
    /// Text language for hyphenation: "en" or "de".
    lang: &'static str,
}

#[derive(Debug, Serialize, PartialEq)]
struct IngredientGroup {
    title: Option<String>,
    items: Vec<IngredientLine>,
}

#[derive(Debug, Serialize, PartialEq)]
struct IngredientLine {
    qty: String,
    name: String,
    note: Option<String>,
}

#[derive(Debug, Serialize, PartialEq)]
struct StepGroup {
    title: Option<String>,
    steps: Vec<StepLine>,
}

#[derive(Debug, Serialize, PartialEq)]
struct StepLine {
    number: usize,
    text: String,
}

fn nonblank(s: &Option<String>) -> Option<String> {
    s.as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
}

impl View {
    fn new(meal: &Meal, photo: bool) -> Self {
        let mut kicker: Vec<String> = meal.course.iter().map(|c| c.trim().to_owned()).collect();
        kicker.extend(nonblank(&meal.cuisine));
        kicker.retain(|s| !s.is_empty());

        let mut facts = Vec::new();
        if meal.default_servings > 0 {
            facts.push(format!("Serves {}", meal.default_servings));
        }
        if let Some(m) = meal.prep_minutes.filter(|m| *m > 0) {
            facts.push(format!("Prep {}", duration(m)));
        }
        if let Some(m) = meal.cook_minutes.filter(|m| *m > 0) {
            facts.push(format!("Cook {}", duration(m)));
        }
        if let Some(d) = meal.difficulty {
            facts.push(
                match d {
                    RecipeDifficulty::Easy => "Easy",
                    RecipeDifficulty::Medium => "Medium",
                    RecipeDifficulty::Hard => "Challenging",
                }
                .to_owned(),
            );
        }

        let headnote = nonblank(&meal.notes).map(|n| {
            n.lines()
                .map(str::trim)
                .filter(|l| !l.is_empty())
                .map(str::to_owned)
                .collect()
        });

        let mut ingredients: Vec<IngredientGroup> = Vec::new();
        for i in &meal.ingredients {
            let title = nonblank(&i.section);
            let line = IngredientLine {
                qty: quantity(i.amount, i.unit.as_deref()),
                name: i.item_name.clone(),
                note: nonblank(&i.note),
            };
            match ingredients.iter_mut().find(|g| g.title == title) {
                Some(g) => g.items.push(line),
                None => ingredients.push(IngredientGroup {
                    title,
                    items: vec![line],
                }),
            }
        }
        // Ungrouped ingredients come first, as in most cookbooks.
        ingredients.sort_by_key(|g| g.title.is_some());

        let mut method: Vec<StepGroup> = Vec::new();
        let steps = meal.steps.iter().filter(|s| !s.text.trim().is_empty());
        for (n, step) in steps.enumerate() {
            let title = nonblank(&step.section);
            let line = StepLine {
                number: n + 1,
                text: step.text.trim().to_owned(),
            };
            match method.last_mut() {
                Some(g) if g.title == title || title.is_none() => g.steps.push(line),
                _ => method.push(StepGroup {
                    title,
                    steps: vec![line],
                }),
            }
        }

        let mut tags: Vec<String> = meal.diets.iter().map(|d| diet(*d).to_owned()).collect();
        tags.extend(meal.tags.iter().map(|t| t.trim().to_owned()));
        tags.retain(|t| !t.is_empty());
        tags.dedup_by_key(|t| t.to_lowercase());

        let source = nonblank(&meal.url).map(|u| match url::Url::parse(&u) {
            Ok(parsed) => parsed
                .host_str()
                .map(|h| h.trim_start_matches("www.").to_owned())
                .unwrap_or(u),
            Err(_) => u,
        });

        let lang = language(meal);
        View {
            name: meal.name.trim().to_owned(),
            kicker: (!kicker.is_empty()).then(|| kicker.join(" · ")),
            facts,
            headnote,
            ingredients,
            method,
            tags,
            source,
            photo,
            lang,
        }
    }
}

fn diet(d: Diet) -> &'static str {
    match d {
        Diet::Vegetarian => "Vegetarian",
        Diet::Vegan => "Vegan",
        Diet::Pescatarian => "Pescatarian",
        Diet::GlutenFree => "Gluten-free",
        Diet::DairyFree => "Dairy-free",
    }
}

fn duration(minutes: i32) -> String {
    match (minutes / 60, minutes % 60) {
        (0, m) => format!("{m} min"),
        (h, 0) => format!("{h} hr"),
        (h, m) => format!("{h} hr {m} min"),
    }
}

/// "1½ tbsp", "250 g", "" (no amount, no unit). Metric amounts stay decimal; cups and
/// spoons get the fractions a cookbook would print.
fn quantity(amount: Option<f64>, unit: Option<&str>) -> String {
    // "4 pcs eggs" reads as "4 eggs" in a cookbook.
    let unit = unit.map(str::trim).filter(|u| {
        !u.is_empty()
            && !matches!(
                u.to_lowercase().trim_end_matches('.'),
                "pc" | "pcs" | "piece" | "pieces" | "stk" | "stück" | "x"
            )
    });
    let metric = unit.is_some_and(|u| {
        matches!(
            u.to_lowercase().as_str(),
            "g" | "kg" | "mg" | "ml" | "l" | "cl" | "dl"
        )
    });
    let number = amount.filter(|a| a.is_finite() && *a > 0.0).map(|a| {
        if metric {
            // Scaled amounts: "167 g", not "166.67 g".
            decimal(if a >= 10.0 {
                a.round()
            } else {
                (a * 10.0).round() / 10.0
            })
        } else {
            fraction(a)
        }
    });
    match (number, unit) {
        (Some(n), Some(u)) => format!("{n} {u}"),
        (Some(n), None) => n,
        (None, Some(u)) => u.to_owned(),
        (None, None) => String::new(),
    }
}

fn decimal(a: f64) -> String {
    let s = format!("{a:.2}");
    s.trim_end_matches('0').trim_end_matches('.').to_owned()
}

fn fraction(a: f64) -> String {
    const FRACTIONS: [(f64, &str); 7] = [
        (0.125, "⅛"),
        (0.25, "¼"),
        (1.0 / 3.0, "⅓"),
        (0.5, "½"),
        (2.0 / 3.0, "⅔"),
        (0.75, "¾"),
        (0.875, "⅞"),
    ];
    let whole = a.floor();
    let rest = a - whole;
    if rest < 0.02 {
        return decimal(whole);
    }
    if rest > 0.98 {
        return decimal(whole + 1.0);
    }
    match FRACTIONS.iter().find(|(f, _)| (rest - f).abs() < 0.02) {
        Some((_, glyph)) if whole == 0.0 => (*glyph).to_owned(),
        Some((_, glyph)) => format!("{}{glyph}", decimal(whole)),
        None => decimal(a),
    }
}

/// Guesses whether the recipe is written in German (for hyphenation); English otherwise.
fn language(meal: &Meal) -> &'static str {
    const GERMAN: [&str; 14] = [
        "und", "mit", "der", "die", "das", "den", "dem", "ein", "eine", "in", "zu", "im", "bis",
        "auf",
    ];
    const ENGLISH: [&str; 12] = [
        "and", "with", "the", "a", "an", "in", "to", "of", "until", "on", "for", "into",
    ];
    let text = meal
        .steps
        .iter()
        .map(|s| s.text.as_str())
        .chain(meal.notes.as_deref())
        .collect::<Vec<_>>()
        .join(" ")
        .to_lowercase();
    let words: Vec<&str> = text
        .split(|c: char| !c.is_alphabetic())
        .filter(|w| !w.is_empty())
        .collect();
    let count = |list: &[&str]| words.iter().filter(|w| list.contains(w)).count();
    if count(&GERMAN) > count(&ENGLISH) {
        "de"
    } else {
        "en"
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tasky_api::{RecipeStep, rest::Ingredient};
    use uuid::Uuid;

    fn meal() -> Meal {
        Meal {
            id: Uuid::nil(),
            name: "Pancakes".into(),
            default_servings: 4,
            notes: Some("Light and fluffy.\n\nBest eaten warm.".into()),
            url: Some("https://www.example.com/pancakes".into()),
            steps: vec![
                RecipeStep {
                    text: "Whisk the flour and the milk.".into(),
                    section: Some("Batter".into()),
                },
                RecipeStep {
                    text: "Rest for 10 minutes.".into(),
                    section: None,
                },
                RecipeStep {
                    text: "Fry in butter until golden.".into(),
                    section: Some("Cooking".into()),
                },
            ],
            prep_minutes: Some(10),
            cook_minutes: Some(75),
            image_url: None,
            tags: vec!["Breakfast".into()],
            course: vec!["Breakfast".into()],
            cuisine: Some("American".into()),
            diets: vec![Diet::Vegetarian],
            difficulty: Some(RecipeDifficulty::Easy),
            ingredients: vec![
                ingredient("Flour", Some(250.0), Some("g"), None, Some("Batter")),
                ingredient("Butter", Some(1.5), Some("tbsp"), Some("melted"), None),
                ingredient("Milk", Some(0.5), Some("l"), None, Some("Batter")),
                ingredient("Salt", None, Some("pinch"), None, None),
            ],
        }
    }

    fn ingredient(
        name: &str,
        amount: Option<f64>,
        unit: Option<&str>,
        note: Option<&str>,
        section: Option<&str>,
    ) -> Ingredient {
        Ingredient {
            id: Uuid::nil(),
            item_id: Uuid::nil(),
            item_name: name.into(),
            amount,
            unit: unit.map(Into::into),
            note: note.map(Into::into),
            section: section.map(Into::into),
        }
    }

    #[test]
    fn formats_quantities() {
        assert_eq!(quantity(Some(1.5), Some("tbsp")), "1½ tbsp");
        assert_eq!(quantity(Some(0.25), Some("cup")), "¼ cup");
        assert_eq!(quantity(Some(0.333), Some("tsp")), "⅓ tsp");
        assert_eq!(quantity(Some(2.0), None), "2");
        assert_eq!(quantity(Some(1.5), Some("kg")), "1.5 kg");
        assert_eq!(quantity(Some(0.15), Some("cup")), "0.15 cup");
        assert_eq!(quantity(None, Some("pinch")), "pinch");
        assert_eq!(quantity(None, None), "");
        assert_eq!(quantity(Some(4.0), Some("pcs")), "4");
        assert_eq!(quantity(Some(166.666), Some("g")), "167 g");
        assert_eq!(quantity(Some(0.333), Some("l")), "0.3 l");
        assert_eq!(quantity(Some(2.0), Some("Stk.")), "2");
    }

    #[test]
    fn builds_the_view() {
        let v = View::new(&meal(), false);
        assert_eq!(v.kicker.as_deref(), Some("Breakfast · American"));
        assert_eq!(
            v.facts,
            ["Serves 4", "Prep 10 min", "Cook 1 hr 15 min", "Easy"]
        );
        assert_eq!(
            v.headnote,
            Some(vec!["Light and fluffy.".into(), "Best eaten warm.".into()])
        );
        assert_eq!(v.source.as_deref(), Some("example.com"));
        assert_eq!(v.tags, ["Vegetarian", "Breakfast"]);
        assert_eq!(v.lang, "en");
        // Ungrouped first, then sections in order of appearance.
        let groups: Vec<_> = v.ingredients.iter().map(|g| g.title.as_deref()).collect();
        assert_eq!(groups, [None, Some("Batter")]);
        assert_eq!(v.ingredients[1].items[1].qty, "0.5 l");
        // A step without a section continues the one before; numbering runs on.
        assert_eq!(v.method.len(), 2);
        assert_eq!(v.method[0].steps.len(), 2);
        assert_eq!(v.method[1].steps[0].number, 3);
    }

    #[test]
    fn scales_to_servings() {
        let mut m = meal();
        scale(&mut m, 6);
        assert_eq!(m.default_servings, 6);
        let v = View::new(&m, false);
        assert_eq!(v.facts[0], "Serves 6");
        assert_eq!(v.ingredients[0].items[0].qty, "2¼ tbsp");
        assert_eq!(v.ingredients[1].items[0].qty, "375 g");
    }

    #[test]
    fn detects_german() {
        let mut m = meal();
        m.steps = vec![RecipeStep {
            text: "Die Zwiebeln schälen und mit dem Öl in der Pfanne anbraten.".into(),
            section: None,
        }];
        m.notes = None;
        assert_eq!(View::new(&m, false).lang, "de");
    }

    #[test]
    fn renders_a_pdf() {
        let pdf = render(&meal(), None).unwrap();
        assert!(pdf.starts_with(b"%PDF-"));
        // A photo that isn't an image is dropped instead of failing the export.
        let mut with_image = meal();
        with_image.image_url = Some("https://example.com/x.jpg".into());
        let pdf = render(&with_image, Some(b"not an image".to_vec())).unwrap();
        assert!(pdf.starts_with(b"%PDF-"));
    }

    #[test]
    fn renders_an_empty_meal() {
        let mut m = meal();
        m.ingredients.clear();
        m.steps.clear();
        m.notes = None;
        assert!(render(&m, None).unwrap().starts_with(b"%PDF-"));
    }
}
