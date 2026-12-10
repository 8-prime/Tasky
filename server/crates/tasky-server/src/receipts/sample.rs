//! The bundled sample receipt for `POST …/receipt-provider/test`, and scoring a draft against
//! its ground truth like `scripts/receipt-eval/eval.py` does.

use std::sync::LazyLock;

use serde::Deserialize;
use tasky_api::{MinorUnits, ReceiptDraft};

/// A REWE receipt with 44 lines, deposits and returns.
pub const JPEG: &[u8] = include_bytes!("../../tests/fixtures/receipts/rewe-bremen.jpg");
const TRUTH_JSON: &str = include_str!("../../tests/fixtures/receipts/rewe-bremen.json");

#[derive(Deserialize)]
pub struct Truth {
    pub total_minor: MinorUnits,
    pub lines: Vec<(String, MinorUnits)>,
}

pub static TRUTH: LazyLock<Truth> =
    LazyLock::new(|| serde_json::from_str(TRUTH_JSON).expect("sample ground truth is valid"));

/// How well a draft matches the sample.
#[derive(Debug, PartialEq)]
pub struct Score {
    /// Expected lines found in the draft (same amount, similar name).
    pub lines_matched: usize,
    pub lines_expected: usize,
    /// Every line and the total right, nothing extra.
    pub ok: bool,
}

/// Matches each expected line, in order, to an unused draft line with the same amount and the
/// most similar name (similarity ≥ 0.6, as in the eval script).
pub fn score(draft: &ReceiptDraft, truth: &Truth) -> Score {
    let got: Vec<(Vec<char>, MinorUnits)> = draft
        .lines
        .iter()
        .map(|l| (normalize(&l.name), l.amount_minor))
        .collect();
    let mut used = vec![false; got.len()];
    let mut matched = 0;
    for (name, amount) in &truth.lines {
        let want = normalize(name);
        let mut best: Option<(usize, f64)> = None;
        for (i, (got_name, got_amount)) in got.iter().enumerate() {
            if used[i] || got_amount != amount {
                continue;
            }
            let r = similarity(&want, got_name);
            if r >= 0.6 && best.is_none_or(|(_, b)| r > b) {
                best = Some((i, r));
            }
        }
        if let Some((i, _)) = best {
            used[i] = true;
            matched += 1;
        }
    }
    Score {
        lines_matched: matched,
        lines_expected: truth.lines.len(),
        ok: matched == truth.lines.len()
            && got.len() == truth.lines.len()
            && draft.total_minor == truth.total_minor,
    }
}

/// Lowercase letters and digits only.
fn normalize(s: &str) -> Vec<char> {
    s.chars()
        .flat_map(char::to_lowercase)
        .filter(char::is_ascii_alphanumeric)
        .collect()
}

/// 2 × longest common subsequence / total length: close to Python's
/// `difflib.SequenceMatcher.ratio()` for short names.
fn similarity(a: &[char], b: &[char]) -> f64 {
    if a.is_empty() && b.is_empty() {
        return 1.0;
    }
    let mut prev = vec![0usize; b.len() + 1];
    for ca in a {
        let mut cur = vec![0usize; b.len() + 1];
        for (j, cb) in b.iter().enumerate() {
            cur[j + 1] = if ca == cb {
                prev[j] + 1
            } else {
                cur[j].max(prev[j + 1])
            };
        }
        prev = cur;
    }
    2.0 * prev[b.len()] as f64 / (a.len() + b.len()) as f64
}

#[cfg(test)]
mod tests {
    use tasky_api::ReceiptDraftLine;

    use super::*;

    fn truth_draft() -> ReceiptDraft {
        ReceiptDraft {
            currency: "EUR".into(),
            total_minor: TRUTH.total_minor,
            lines: TRUTH
                .lines
                .iter()
                .map(|(name, amount_minor)| ReceiptDraftLine {
                    name: name.clone(),
                    amount_minor: *amount_minor,
                })
                .collect(),
            ..Default::default()
        }
    }

    #[test]
    fn the_truth_scores_perfectly() {
        assert!(JPEG.starts_with(&[0xFF, 0xD8, 0xFF]));
        let score = score(&truth_draft(), &TRUTH);
        assert_eq!(score.lines_expected, 44);
        assert_eq!(score.lines_matched, 44);
        assert!(score.ok);
    }

    #[test]
    fn small_typos_still_match_but_wrong_amounts_dont() {
        let mut draft = truth_draft();
        draft.lines[3].name = "ROSTBRATW. BACO".into();
        assert!(score(&draft, &TRUTH).ok);
        draft.lines[4].amount_minor = 399;
        let s = score(&draft, &TRUTH);
        assert_eq!(s.lines_matched, 43);
        assert!(!s.ok);
    }

    #[test]
    fn a_wrong_total_or_an_extra_line_fails() {
        let mut draft = truth_draft();
        draft.total_minor += 1;
        assert!(!score(&draft, &TRUTH).ok);
        let mut draft = truth_draft();
        draft.lines.push(ReceiptDraftLine {
            name: "EXTRA".into(),
            amount_minor: 1,
        });
        let s = score(&draft, &TRUTH);
        assert_eq!(s.lines_matched, 44);
        assert!(!s.ok);
    }
}
