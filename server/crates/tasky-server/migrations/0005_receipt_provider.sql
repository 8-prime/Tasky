-- Receipt scanning: the household's OpenRouter key and model, set by the owner.
-- Not a synced entity; the key never leaves the server (stored in plain text).
CREATE TABLE household_receipt_provider (
  household_id   TEXT PRIMARY KEY REFERENCES households(id) ON DELETE CASCADE,
  api_key        TEXT NOT NULL,
  model          TEXT NOT NULL,
  fallback_model TEXT,
  updated_at     INTEGER NOT NULL,
  updated_by     TEXT NOT NULL
);
