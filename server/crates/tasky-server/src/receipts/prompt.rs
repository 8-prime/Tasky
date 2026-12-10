//! The prompt and JSON schema for reading receipts. Both are **exactly** `PROMPT` and `SCHEMA`
//! of `scripts/receipt-eval/eval.py`, the version that read the test receipts perfectly with
//! the recommended models. Change them only together with the eval script, and re-run it.

/// `json.dumps(SCHEMA)` of the eval script, byte for byte (Python's separators).
macro_rules! schema {
    () => {
        r#"{"type": "object", "additionalProperties": false, "required": ["merchant", "date", "currency", "total", "lines"], "properties": {"merchant": {"type": ["string", "null"]}, "date": {"type": ["string", "null"], "description": "YYYY-MM-DD, null if not legible"}, "currency": {"type": "string", "description": "ISO 4217, e.g. EUR"}, "total": {"type": "number", "description": "The final amount paid, as printed"}, "lines": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["name", "amount"], "properties": {"name": {"type": "string", "description": "Item text exactly as printed"}, "amount": {"type": "number", "description": "Line total as printed; negative for returns/discounts"}}}}}}"#
    };
}

/// JSON schema of the answer, sent as `response_format.json_schema.schema` and appended to
/// the prompt.
pub const SCHEMA: &str = schema!();

/// The text part of the request.
pub const PROMPT: &str = concat!(
    r#"Extract the line items from this shopping receipt.

Rules:
- One entry per priced line, in receipt order. Copy the item text exactly as printed.
- `amount` is the line total in the right-hand price column (not the unit price). Use a dot as the decimal separator.
- Lines like "3 Stk x 0,95" or "Handeingabe E-Bon 0,364 kg" are details of the neighbouring item, not items of their own.
- Include deposit lines (e.g. PFAND) and negative lines (e.g. LEERGUT, discounts) as their own entries; negative amounts stay negative.
- Do not include the total, payment, tax or change lines as items.
- `total` is the final sum (e.g. SUMME).

Reply with JSON only, matching this schema:
"#,
    schema!()
);

#[cfg(test)]
mod tests {
    use sha2::{Digest, Sha256};

    use super::*;

    /// SHA-256 of `PROMPT` as the eval script builds it
    /// (`python3 -c 'import eval, hashlib; print(hashlib.sha256(eval.PROMPT.encode()).hexdigest())'`).
    const EVAL_PROMPT_SHA256: &str =
        "b5000466630f47a68fdb4f2bd2e123ad1fa3ab57e8f65c0d6522a39c285819bc";

    #[test]
    fn prompt_matches_the_eval_script() {
        assert_eq!(hex::encode(Sha256::digest(PROMPT)), EVAL_PROMPT_SHA256);
        assert!(PROMPT.ends_with(SCHEMA));
        let schema: serde_json::Value = serde_json::from_str(SCHEMA).unwrap();
        assert_eq!(schema["required"][3], "total");
    }
}
