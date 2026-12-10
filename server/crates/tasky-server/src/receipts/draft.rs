//! The model's answer (JSON matching [`super::prompt::SCHEMA`]) → [`ReceiptDraft`].

use serde::Deserialize;
use serde_json::Number;
use tasky_api::{MinorUnits, ReceiptDraft, ReceiptDraftLine};

/// Largest amount accepted, in minor units (like expenses: 10 billion).
const MAX_AMOUNT_MINOR: i64 = 1_000_000_000_000;
/// Longest line name kept (like expense lines).
const MAX_NAME_CHARS: usize = 200;
const MAX_MERCHANT_CHARS: usize = 200;

/// The answer as the schema describes it. Lenient where it costs nothing (missing merchant,
/// date or currency); amounts and names must be there.
#[derive(Debug, Deserialize)]
struct Answer {
    #[serde(default)]
    merchant: Option<String>,
    #[serde(default)]
    date: Option<String>,
    #[serde(default)]
    currency: Option<String>,
    total: Number,
    lines: Vec<AnswerLine>,
}

#[derive(Debug, Deserialize)]
struct AnswerLine {
    name: String,
    amount: Number,
}

/// Why an answer isn't a receipt. Logged, never shown to the user as is.
#[derive(Debug, thiserror::Error)]
pub enum DraftError {
    #[error("no JSON object in the answer")]
    NoJson,
    #[error("answer doesn't match the schema: {0}")]
    Schema(#[from] serde_json::Error),
    #[error("amount {0} out of range")]
    Amount(String),
}

/// Reads the model's answer. Tolerates text or code fences around the JSON object.
pub fn parse(content: &str) -> Result<ReceiptDraft, DraftError> {
    let start = content.find('{').ok_or(DraftError::NoJson)?;
    let end = content.rfind('}').ok_or(DraftError::NoJson)?;
    if end < start {
        return Err(DraftError::NoJson);
    }
    let answer: Answer = serde_json::from_str(&content[start..=end])?;
    to_draft(answer)
}

fn to_draft(answer: Answer) -> Result<ReceiptDraft, DraftError> {
    let total_minor = minor_units(&answer.total)?;
    let mut lines = Vec::with_capacity(answer.lines.len());
    for line in answer.lines {
        let amount_minor = minor_units(&line.amount)?;
        if amount_minor == 0 {
            continue;
        }
        let name = truncate(line.name.trim(), MAX_NAME_CHARS);
        lines.push(ReceiptDraftLine {
            name: if name.is_empty() { "?".into() } else { name },
            amount_minor,
        });
    }
    let sum: i64 = lines.iter().map(|l| l.amount_minor).sum();
    let currency = answer
        .currency
        .map(|c| c.trim().to_ascii_uppercase())
        .filter(|c| c.len() == 3 && c.bytes().all(|b| b.is_ascii_uppercase()))
        .unwrap_or_else(|| "EUR".into());
    let date = answer
        .date
        .map(|d| d.trim().to_owned())
        .filter(|d| chrono::NaiveDate::parse_from_str(d, "%Y-%m-%d").is_ok());
    let merchant = answer
        .merchant
        .map(|m| truncate(m.trim(), MAX_MERCHANT_CHARS))
        .filter(|m| !m.is_empty());
    Ok(ReceiptDraft {
        merchant,
        date,
        currency,
        total_minor,
        lines,
        sum_mismatch_minor: Some(sum - total_minor).filter(|d| *d != 0),
    })
}

fn truncate(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}

/// An amount in major units (e.g. `10.16`) → minor units (`1016`), exactly: from the number's
/// shortest decimal form, never by truncating `f64 * 100`. More than two decimals are rounded
/// half away from zero.
pub fn minor_units(n: &Number) -> Result<MinorUnits, DraftError> {
    let out_of_range = || DraftError::Amount(n.to_string());
    if let Some(i) = n.as_i64() {
        return i
            .checked_mul(100)
            .filter(|m| m.abs() <= MAX_AMOUNT_MINOR)
            .ok_or_else(out_of_range);
    }
    let text = n.to_string();
    let minor = decimal_to_minor(&text).ok_or_else(out_of_range)?;
    if minor.abs() > MAX_AMOUNT_MINOR {
        return Err(out_of_range());
    }
    Ok(minor)
}

/// `"-1.255"` → `-126`; also handles exponents (`"1.5e-7"`, `"1e21"`). `None` if too large.
fn decimal_to_minor(text: &str) -> Option<i64> {
    let (negative, text) = match text.strip_prefix('-') {
        Some(rest) => (true, rest),
        None => (false, text),
    };
    let (mantissa, exponent) = match text.find(['e', 'E']) {
        Some(i) => (&text[..i], text[i + 1..].parse::<i64>().ok()?),
        None => (text, 0),
    };
    let (int_part, frac_part) = mantissa.split_once('.').unwrap_or((mantissa, ""));
    let digits = format!("{int_part}{frac_part}");
    if digits.is_empty() || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    // Where the decimal point goes in `digits` once the amount is in minor units.
    let point = int_part.len() as i64 + exponent + 2;
    let len = digits.len() as i64;
    let (kept, first_dropped) = if point <= 0 {
        (
            "",
            if point == 0 {
                digits.bytes().next()
            } else {
                None
            },
        )
    } else if point >= len {
        (digits.as_str(), None)
    } else {
        let (kept, dropped) = digits.split_at(point as usize);
        (kept, dropped.bytes().next())
    };
    let kept = kept.trim_start_matches('0');
    let zeros = (point - len).max(0);
    if kept.len() as i64 + zeros > 18 {
        return None;
    }
    let mut value = if kept.is_empty() {
        0
    } else {
        kept.parse::<i64>().ok()?
    };
    value *= 10i64.pow(zeros as u32);
    // Round half away from zero.
    if first_dropped.is_some_and(|d| d >= b'5') {
        value += 1;
    }
    Some(if negative { -value } else { value })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cents(json: &str) -> i64 {
        minor_units(&serde_json::from_str::<Number>(json).unwrap()).unwrap()
    }

    #[test]
    fn converts_amounts_exactly() {
        assert_eq!(cents("10.16"), 1016);
        assert_eq!(cents("-1.25"), -125);
        assert_eq!(cents("4.20"), 420);
        assert_eq!(cents("0.29"), 29); // 0.29 * 100 = 28.999999999999996
        assert_eq!(cents("1.15"), 115); // 1.15 * 100 = 114.99999999999999
        assert_eq!(cents("19.99"), 1999);
        assert_eq!(cents("98.65"), 9865);
        assert_eq!(cents("5"), 500);
        assert_eq!(cents("-1"), -100);
        assert_eq!(cents("0.0"), 0);
        assert_eq!(cents("1.005"), 101);
        assert_eq!(cents("-1.255"), -126);
        assert_eq!(cents("0.004"), 0);
        assert_eq!(cents("0.1"), 10);
        assert_eq!(cents("1e2"), 10000);
        assert_eq!(cents("1.5e-7"), 0);
        assert_eq!(cents("1.5e1"), 1500);
        assert_eq!(cents("123456.789"), 12345679);
    }

    #[test]
    fn every_cent_value_round_trips() {
        for c in -100_000i64..=100_000 {
            let text = format!(
                "{}{}.{:02}",
                if c < 0 { "-" } else { "" },
                c.abs() / 100,
                c.abs() % 100
            );
            let n: Number = serde_json::from_str(&text).unwrap();
            assert_eq!(minor_units(&n).unwrap(), c, "{text}");
        }
    }

    #[test]
    fn refuses_huge_amounts() {
        for json in ["1e30", "20000000000", "-1e12"] {
            let n: Number = serde_json::from_str(json).unwrap();
            assert!(minor_units(&n).is_err(), "{json}");
        }
    }

    #[test]
    fn builds_a_draft() {
        let draft = parse(
            r#"```json
            {"merchant": " REWE ", "date": "2026-11-28", "currency": "eur", "total": 12.91,
             "lines": [{"name": "STEAKHUEFTE", "amount": 10.16}, {"name": "GRATIS", "amount": 0.00},
                       {"name": " PFAND ", "amount": 0.25}, {"name": "LEERGUT", "amount": -1.25}]}
            ```"#,
        )
        .unwrap();
        assert_eq!(draft.merchant.as_deref(), Some("REWE"));
        assert_eq!(draft.date.as_deref(), Some("2026-11-28"));
        assert_eq!(draft.currency, "EUR");
        assert_eq!(draft.total_minor, 1291);
        let lines: Vec<_> = draft
            .lines
            .iter()
            .map(|l| (l.name.as_str(), l.amount_minor))
            .collect();
        assert_eq!(
            lines,
            [("STEAKHUEFTE", 1016), ("PFAND", 25), ("LEERGUT", -125)]
        );
        assert_eq!(draft.sum_mismatch_minor, Some(916 - 1291));
    }

    #[test]
    fn sum_mismatch_is_null_when_the_lines_add_up() {
        let draft = parse(
            r#"{"merchant": null, "date": "28.11.2026", "currency": "€", "total": 1.5,
            "lines": [{"name": "A", "amount": 1}, {"name": "B", "amount": 0.5}]}"#,
        )
        .unwrap();
        assert_eq!(draft.sum_mismatch_minor, None);
        assert_eq!(draft.date, None);
        assert_eq!(draft.currency, "EUR");
        assert_eq!(draft.merchant, None);
    }

    #[test]
    fn refuses_non_receipts() {
        assert!(parse("I can't read this image.").is_err());
        assert!(parse(r#"{"lines": []}"#).is_err());
        assert!(parse(r#"{"total": "12,00", "lines": []}"#).is_err());
        assert!(parse(r#"{"total": 1, "lines": [{"name": "A", "amount": "1"}]}"#).is_err());
    }
}
