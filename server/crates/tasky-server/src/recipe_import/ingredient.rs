//! Splits an ingredient line ("1 ½ EL Olivenöl, kalt gepresst") into amount, unit, name and
//! note.
//!
//! - Amounts: integers and decimals with `.` or `,` (a comma is always a decimal mark),
//!   fractions (`1/2`, `1 1/2`), unicode fractions (`½`, `1½`, `1 ½`), and ranges (`2-3`,
//!   `2–3`, `2 to 3`, `2 bis 3`), of which the **upper** bound is used, so a shopping list
//!   built from it has enough. `a`/`an`/`ein`/`eine` before a unit count as 1.
//! - Units map to the apps' codes (`g`, `kg`, `ml`, `l`, `tsp`, `tbsp`, `pcs`; `cl` and `dl`
//!   are converted to `ml`) or to a short English unit (`cup`, `pinch`, `can`, `clove`…), from
//!   English and German spellings. A line without a unit ("2 eggs") gets none; the apps count
//!   that as pieces. In "2 x 400 g cans", the size of each goes into the note.
//! - Text in parentheses and after the first comma becomes the note. German plural endings
//!   like `Zwiebel(n)` are dropped.
//! - A line that can't be split keeps the whole text as the name, without an amount.

use tasky_api::IngredientDraft;

/// Unit spellings (lowercase, without a trailing dot) → (unit, factor to apply to the amount).
const UNITS: &[(&[&str], &str, f64)] = &[
    (
        &["g", "gr", "gram", "grams", "gramm", "gramme", "grammes"],
        "g",
        1.0,
    ),
    (
        &["kg", "kilo", "kilos", "kilogram", "kilograms", "kilogramm"],
        "kg",
        1.0,
    ),
    (&["mg", "milligram", "milligrams", "milligramm"], "mg", 1.0),
    (
        &[
            "ml",
            "milliliter",
            "milliliters",
            "millilitre",
            "millilitres",
        ],
        "ml",
        1.0,
    ),
    (
        &["cl", "centiliter", "centilitre", "zentiliter"],
        "ml",
        10.0,
    ),
    (&["dl", "deciliter", "decilitre", "deziliter"], "ml", 100.0),
    (
        &["l", "ltr", "liter", "liters", "litre", "litres"],
        "l",
        1.0,
    ),
    (
        &["tsp", "tsps", "teaspoon", "teaspoons", "tl", "teelöffel"],
        "tsp",
        1.0,
    ),
    (
        &[
            "tbsp",
            "tbsps",
            "tbs",
            "tbl",
            "tablespoon",
            "tablespoons",
            "el",
            "esslöffel",
            "eßlöffel",
        ],
        "tbsp",
        1.0,
    ),
    (
        &["pcs", "pc", "piece", "pieces", "stück", "stk", "st"],
        "pcs",
        1.0,
    ),
    (&["cup", "cups", "tasse", "tassen"], "cup", 1.0),
    (&["oz", "ounce", "ounces"], "oz", 1.0),
    (&["lb", "lbs", "pound", "pounds"], "lb", 1.0),
    (&["pint", "pints"], "pint", 1.0),
    (&["quart", "quarts", "qt"], "quart", 1.0),
    (
        &["pinch", "pinches", "prise", "prisen", "msp", "messerspitze"],
        "pinch",
        1.0,
    ),
    (&["dash", "dashes", "spritzer", "schuss"], "dash", 1.0),
    (&["drop", "drops", "tropfen"], "drop", 1.0),
    (&["can", "cans", "tin", "tins", "dose", "dosen"], "can", 1.0),
    (&["jar", "jars", "glas", "gläser"], "jar", 1.0),
    (&["clove", "cloves", "zehe", "zehen"], "clove", 1.0),
    (&["bunch", "bunches", "bund"], "bunch", 1.0),
    (&["slice", "slices", "scheibe", "scheiben"], "slice", 1.0),
    (
        &[
            "pack",
            "packs",
            "package",
            "packages",
            "packet",
            "packets",
            "pkg",
            "pck",
            "pk",
            "päckchen",
            "packung",
            "pckg",
        ],
        "pack",
        1.0,
    ),
    (&["handful", "handfuls", "handvoll"], "handful", 1.0),
    (&["sprig", "sprigs", "zweig", "zweige"], "sprig", 1.0),
    (&["stick", "sticks", "stange", "stangen"], "stick", 1.0),
    (&["cube", "cubes", "würfel"], "cube", 1.0),
    (&["sheet", "sheets", "blatt", "blätter"], "sheet", 1.0),
];

/// Words before a spoon that say how full it is; kept as a note.
const SPOON_MODIFIERS: &[&str] = &[
    "gestr",
    "gestrichen",
    "gestrichene",
    "gestrichener",
    "gestrichenen",
    "geh",
    "gehäuft",
    "gehäufte",
    "gehäufter",
    "gehäuften",
    "heaped",
    "heaping",
    "level",
    "rounded",
];

/// Words before an amount that only say it's approximate.
const APPROX: &[&str] = &[
    "ca",
    "ca.",
    "circa",
    "etwa",
    "about",
    "approx",
    "approx.",
    "approximately",
    "~",
];

const ARTICLES: &[&str] = &["a", "an", "ein", "eine", "einen", "einer"];

const FRACTIONS: &[(char, f64)] = &[
    ('½', 1.0 / 2.0),
    ('⅓', 1.0 / 3.0),
    ('⅔', 2.0 / 3.0),
    ('¼', 1.0 / 4.0),
    ('¾', 3.0 / 4.0),
    ('⅕', 1.0 / 5.0),
    ('⅖', 2.0 / 5.0),
    ('⅗', 3.0 / 5.0),
    ('⅘', 4.0 / 5.0),
    ('⅙', 1.0 / 6.0),
    ('⅚', 5.0 / 6.0),
    ('⅐', 1.0 / 7.0),
    ('⅛', 1.0 / 8.0),
    ('⅜', 3.0 / 8.0),
    ('⅝', 5.0 / 8.0),
    ('⅞', 7.0 / 8.0),
    ('⅑', 1.0 / 9.0),
    ('⅒', 1.0 / 10.0),
];

fn vulgar(c: char) -> Option<f64> {
    FRACTIONS.iter().find(|(f, _)| *f == c).map(|(_, v)| *v)
}

/// Looks up a unit word. `T` and `t` (American shorthand) are told apart by case.
fn unit(word: &str) -> Option<(&'static str, f64)> {
    match word {
        "T" | "T." => return Some(("tbsp", 1.0)),
        "t" | "t." => return Some(("tsp", 1.0)),
        _ => {}
    }
    let w = word.trim_end_matches('.').to_lowercase();
    UNITS
        .iter()
        .find(|(spellings, _, _)| spellings.contains(&w.as_str()))
        .map(|(_, code, factor)| (*code, *factor))
}

/// Parses one ingredient line (already plain text).
pub fn parse(line: &str, section: Option<String>) -> IngredientDraft {
    let raw = line.split_whitespace().collect::<Vec<_>>().join(" ");
    let fallback = IngredientDraft {
        raw: raw.clone(),
        name: raw.clone(),
        section: section.clone(),
        ..Default::default()
    };
    let mut notes = Vec::new();
    let text = take_parentheses(&raw, &mut notes);

    let mut rest = text.trim_start();
    let mut word = first_word(rest);
    if APPROX.contains(&word.to_lowercase().as_str()) {
        rest = rest[word.len()..].trim_start();
    }

    let mut amount = None;
    let mut unit_code = None;
    if let Some((value, after)) = parse_amount(rest) {
        amount = Some(value);
        rest = after;
    } else {
        word = first_word(rest);
        let after = rest[word.len()..].trim_start();
        if ARTICLES.contains(&word.to_lowercase().as_str()) && unit(first_word(after)).is_some() {
            amount = Some(1.0);
            rest = after;
        }
    }

    if let Some(value) = amount {
        // "200g" has no space between amount and unit; `first_word` handles both.
        rest = rest.trim_start();
        // "2 x 400 g cans": the size of each goes into the note.
        let word = first_word(rest);
        if word == "x" || word == "×" {
            let after = rest[word.len()..].trim_start();
            if let Some((_, r)) = parse_amount(after) {
                let r = r.trim_start();
                let size_end = match unit(first_word(r)) {
                    Some(_) => after.len() - r.len() + first_word(r).len(),
                    None => after.len() - r.len(),
                };
                notes.insert(0, after[..size_end].trim().to_owned());
                rest = after[size_end..].trim_start();
            }
        }
        let mut word = first_word(rest);
        let mut modifier = None;
        let after_word = rest[word.len()..].trim_start();
        if SPOON_MODIFIERS.contains(&word.trim_end_matches('.').to_lowercase().as_str())
            && unit(first_word(after_word)).is_some()
        {
            modifier = Some(word);
            rest = after_word;
            word = first_word(rest);
        }
        let two_words = {
            let after = rest[word.len()..].trim_start();
            let next = first_word(after);
            (word.trim_end_matches('.').eq_ignore_ascii_case("fl")
                && next.trim_end_matches('.').eq_ignore_ascii_case("oz"))
            .then(|| &after[next.len()..])
        };
        if let Some(after) = two_words {
            unit_code = Some(("fl oz", 1.0));
            rest = after;
        } else if let Some(u) = unit(word) {
            unit_code = Some(u);
            rest = &rest[word.len()..];
        }
        if let Some(m) = modifier {
            notes.insert(0, m.to_owned());
        }
        rest = rest.trim_start();
        if unit_code.is_some() {
            let next = first_word(rest);
            if next.eq_ignore_ascii_case("of") {
                rest = rest[next.len()..].trim_start();
            }
        }
        let factor = unit_code.map_or(1.0, |(_, f)| f);
        amount = Some(round(value * factor));
    }

    let (name, comma_note) = match rest.split_once(',') {
        Some((name, note)) => (name, Some(note)),
        None => (rest, None),
    };
    if let Some(note) = comma_note.map(str::trim).filter(|n| !n.is_empty()) {
        notes.push(note.to_owned());
    }
    let name = name
        .trim()
        .trim_end_matches([':', '-', '–', ';'])
        .trim()
        .to_owned();
    if name.is_empty() || amount.is_some_and(|a| !(0.0..=1e9).contains(&a)) {
        return fallback;
    }
    let note = notes
        .iter()
        .map(|n| n.trim())
        .filter(|n| !n.is_empty())
        .collect::<Vec<_>>()
        .join(", ");
    IngredientDraft {
        raw,
        amount,
        unit: unit_code.map(|(u, _)| u.to_owned()),
        name: name.split_whitespace().collect::<Vec<_>>().join(" "),
        note: Some(note).filter(|n| !n.is_empty()),
        section,
    }
}

fn round(v: f64) -> f64 {
    (v * 1000.0).round() / 1000.0
}

/// The text up to the next space, comma or parenthesis; after a number, the letters directly
/// attached to it ("g" in "200g").
fn first_word(s: &str) -> &str {
    let end = s
        .find(|c: char| c.is_whitespace() || c == ',' || c == '(' || c == ')')
        .unwrap_or(s.len());
    &s[..end]
}

/// Moves `(…)` groups into `notes` and returns the text without them. A short lowercase
/// group glued to a word, like the plural ending in `Zwiebel(n)`, is just dropped.
fn take_parentheses(s: &str, notes: &mut Vec<String>) -> String {
    let mut out = String::with_capacity(s.len());
    let mut chars = s.char_indices().peekable();
    while let Some((i, c)) = chars.next() {
        if c != '(' {
            out.push(c);
            continue;
        }
        let mut depth = 1;
        let mut end = None;
        for (j, d) in chars.by_ref() {
            match d {
                '(' => depth += 1,
                ')' => {
                    depth -= 1;
                    if depth == 0 {
                        end = Some(j);
                        break;
                    }
                }
                _ => {}
            }
        }
        let inner = &s[i + 1..end.unwrap_or(s.len())];
        let glued = out.chars().last().is_some_and(char::is_alphabetic);
        let plural = glued && inner.chars().count() <= 3 && inner.chars().all(|c| c.is_lowercase());
        if !plural {
            notes.push(inner.trim().to_owned());
            out.push(' ');
        }
    }
    out
}

/// A leading amount, possibly a range (upper bound), and the text after it.
fn parse_amount(s: &str) -> Option<(f64, &str)> {
    let (first, rest) = parse_number(s)?;
    let trimmed = rest.trim_start();
    let after_sep = ["-", "–", "—"]
        .iter()
        .find_map(|sep| trimmed.strip_prefix(sep))
        .or_else(|| {
            let w = first_word(trimmed);
            ["to", "bis", "or", "oder"]
                .iter()
                .any(|r| w.eq_ignore_ascii_case(r))
                .then(|| &trimmed[w.len()..])
        });
    if let Some(after) = after_sep
        && let Some((second, rest)) = parse_number(after.trim_start())
    {
        return Some((first.max(second), rest));
    }
    Some((first, rest))
}

/// A number at the start: `2`, `1.5`, `1,5`, `1/2`, `½`, `1½`, `1 ½`, `1 1/2`.
fn parse_number(s: &str) -> Option<(f64, &str)> {
    if let Some(c) = s.chars().next()
        && let Some(v) = vulgar(c)
    {
        return Some((v, &s[c.len_utf8()..]));
    }
    let (whole, rest, is_decimal) = parse_decimal(s)?;
    // A fraction directly: "1/2", "3⁄4".
    if !is_decimal
        && let Some(after) = rest.strip_prefix(['/', '⁄'])
        && let Some((den, rest, false)) = parse_decimal(after)
    {
        return (den > 0.0).then(|| (whole / den, rest));
    }
    // A fraction after the whole number: "1½", "1 ½", "1 1/2".
    if !is_decimal {
        let spaced = rest.strip_prefix(' ').unwrap_or(rest);
        if let Some(c) = spaced.chars().next()
            && let Some(v) = vulgar(c)
        {
            return Some((whole + v, &spaced[c.len_utf8()..]));
        }
        if rest.starts_with(' ')
            && let Some((num, after, false)) = parse_decimal(spaced)
            && let Some(after) = after.strip_prefix(['/', '⁄'])
            && let Some((den, after, false)) = parse_decimal(after)
            && den > 0.0
            && num < den
        {
            return Some((whole + num / den, after));
        }
    }
    Some((whole, rest))
}

/// Digits with an optional decimal part (`.` or `,`). Returns the value, the rest, and whether
/// it had a decimal part.
fn parse_decimal(s: &str) -> Option<(f64, &str, bool)> {
    let int_len = s.find(|c: char| !c.is_ascii_digit()).unwrap_or(s.len());
    if int_len == 0 {
        return None;
    }
    let mut end = int_len;
    let mut decimal = false;
    if let Some(sep) = s[int_len..].chars().next()
        && (sep == '.' || sep == ',')
    {
        let frac = &s[int_len + 1..];
        let frac_len = frac
            .find(|c: char| !c.is_ascii_digit())
            .unwrap_or(frac.len());
        if frac_len > 0 {
            end = int_len + 1 + frac_len;
            decimal = true;
        }
    }
    let value: f64 = s[..end].replace(',', ".").parse().ok()?;
    Some((value, &s[end..], decimal))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[track_caller]
    fn check(line: &str, amount: Option<f64>, unit: Option<&str>, name: &str, note: Option<&str>) {
        let d = parse(line, None);
        assert_eq!(d.raw, line.split_whitespace().collect::<Vec<_>>().join(" "));
        assert_eq!(
            (
                d.amount,
                d.unit.as_deref(),
                d.name.as_str(),
                d.note.as_deref()
            ),
            (amount, unit, name, note),
            "{line}"
        );
    }

    #[test]
    fn metric_amounts() {
        check("200 g Mehl", Some(200.0), Some("g"), "Mehl", None);
        check("200g flour", Some(200.0), Some("g"), "flour", None);
        check(
            "500g Rinderhackfleisch",
            Some(500.0),
            Some("g"),
            "Rinderhackfleisch",
            None,
        );
        check("1,5 l Milch", Some(1.5), Some("l"), "Milch", None);
        check(
            "0,5 l Gemüsebrühe",
            Some(0.5),
            Some("l"),
            "Gemüsebrühe",
            None,
        );
        check("1.5 kg potatoes", Some(1.5), Some("kg"), "potatoes", None);
        check("250 ml water", Some(250.0), Some("ml"), "water", None);
        check("2 grams yeast", Some(2.0), Some("g"), "yeast", None);
        check("1 Liter Wasser", Some(1.0), Some("l"), "Wasser", None);
        check("2 dl Rahm", Some(200.0), Some("ml"), "Rahm", None);
        check("4 cl Rum", Some(40.0), Some("ml"), "Rum", None);
        check("100 Gramm Butter", Some(100.0), Some("g"), "Butter", None);
    }

    #[test]
    fn fractions_and_ranges() {
        check("1/2 cup sugar", Some(0.5), Some("cup"), "sugar", None);
        check("1 1/2 cups flour", Some(1.5), Some("cup"), "flour", None);
        check("½ TL Salz", Some(0.5), Some("tsp"), "Salz", None);
        check(
            "1½ tbsp olive oil",
            Some(1.5),
            Some("tbsp"),
            "olive oil",
            None,
        );
        check("3 ½ cups flour", Some(3.5), Some("cup"), "flour", None);
        check("⅓ cup milk", Some(0.333), Some("cup"), "milk", None);
        check(
            "¾ tsp. baking soda",
            Some(0.75),
            Some("tsp"),
            "baking soda",
            None,
        );
        check("2-3 EL Öl", Some(3.0), Some("tbsp"), "Öl", None);
        check(
            "2–3 cloves garlic, minced",
            Some(3.0),
            Some("clove"),
            "garlic",
            Some("minced"),
        );
        check(
            "1 to 2 tablespoons honey",
            Some(2.0),
            Some("tbsp"),
            "honey",
            None,
        );
        check("2 bis 3 Karotten", Some(3.0), None, "Karotten", None);
        check(
            "1 - 1 1/2 kg Kartoffeln",
            Some(1.5),
            Some("kg"),
            "Kartoffeln",
            None,
        );
        check(
            "1 1/2 tsp. baking soda",
            Some(1.5),
            Some("tsp"),
            "baking soda",
            None,
        );
    }

    #[test]
    fn units_in_english_and_german() {
        check(
            "3 Esslöffel Zucker",
            Some(3.0),
            Some("tbsp"),
            "Zucker",
            None,
        );
        check("2 Teelöffel Zimt", Some(2.0), Some("tsp"), "Zimt", None);
        check("1 EL Senf", Some(1.0), Some("tbsp"), "Senf", None);
        check("1 Prise Salz", Some(1.0), Some("pinch"), "Salz", None);
        check(
            "1 Pck. Vanillezucker",
            Some(1.0),
            Some("pack"),
            "Vanillezucker",
            None,
        );
        check(
            "1 Bund Petersilie",
            Some(1.0),
            Some("bunch"),
            "Petersilie",
            None,
        );
        check("1 Dose Tomaten", Some(1.0), Some("can"), "Tomaten", None);
        check(
            "2 Zehen Knoblauch",
            Some(2.0),
            Some("clove"),
            "Knoblauch",
            None,
        );
        check("3 Stück Eier", Some(3.0), Some("pcs"), "Eier", None);
        check("1 T butter", Some(1.0), Some("tbsp"), "butter", None);
        check("1 t salt", Some(1.0), Some("tsp"), "salt", None);
        check(
            "8 oz cream cheese",
            Some(8.0),
            Some("oz"),
            "cream cheese",
            None,
        );
        check(
            "1 lb ground beef",
            Some(1.0),
            Some("lb"),
            "ground beef",
            None,
        );
        check("2 fl oz milk", Some(2.0), Some("fl oz"), "milk", None);
        check("2 cups of flour", Some(2.0), Some("cup"), "flour", None);
        check("a pinch of salt", Some(1.0), Some("pinch"), "salt", None);
        check(
            "eine Prise Muskat",
            Some(1.0),
            Some("pinch"),
            "Muskat",
            None,
        );
        check(
            "1 gestr. TL Backpulver",
            Some(1.0),
            Some("tsp"),
            "Backpulver",
            Some("gestr."),
        );
        check(
            "1 heaped tbsp cocoa",
            Some(1.0),
            Some("tbsp"),
            "cocoa",
            Some("heaped"),
        );
    }

    #[test]
    fn names_and_notes() {
        check(
            "1 onion, finely chopped",
            Some(1.0),
            None,
            "onion",
            Some("finely chopped"),
        );
        check(
            "2 Zwiebel(n), gewürfelt",
            Some(2.0),
            None,
            "Zwiebel",
            Some("gewürfelt"),
        );
        check(
            "1 (400 g) can chopped tomatoes",
            Some(1.0),
            Some("can"),
            "chopped tomatoes",
            Some("400 g"),
        );
        check(
            "200 g Feta (oder Schafskäse), zerbröselt",
            Some(200.0),
            Some("g"),
            "Feta",
            Some("oder Schafskäse, zerbröselt"),
        );
        check("4 Eier", Some(4.0), None, "Eier", None);
        check(
            "2 x 400g cans chickpeas",
            Some(2.0),
            Some("can"),
            "chickpeas",
            Some("400g"),
        );
        check("4 Ei(er)", Some(4.0), None, "Ei", None);
        check("2 large eggs", Some(2.0), None, "large eggs", None);
        check("2 garlic cloves", Some(2.0), None, "garlic cloves", None);
        check("3 limes", Some(3.0), None, "limes", None);
        check(
            "ca. 500 g Kartoffeln",
            Some(500.0),
            Some("g"),
            "Kartoffeln",
            None,
        );
        check("Salt, to taste", None, None, "Salt", Some("to taste"));
        check("Salz und Pfeffer", None, None, "Salz und Pfeffer", None);
        check("an onion", None, None, "an onion", None);
        check("  Olive oil  ", None, None, "Olive oil", None);
    }

    #[test]
    fn unsplittable_lines_keep_their_text() {
        check("200 g", None, None, "200 g", None);
        check("¼ tsp", None, None, "¼ tsp", None);
        check("(optional)", None, None, "(optional)", None);
    }

    #[test]
    fn keeps_the_section() {
        let d = parse("100 g Butter", Some("Teig".into()));
        assert_eq!(d.section.as_deref(), Some("Teig"));
        let d = parse("100 g", Some("Teig".into()));
        assert_eq!(d.section.as_deref(), Some("Teig"));
    }
}
