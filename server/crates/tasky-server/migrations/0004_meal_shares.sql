-- Share codes for meals. Redeeming one copies the meal (as it is at that moment) into the
-- redeeming household; the code itself carries no recipe data. Reusable until it expires.
CREATE TABLE meal_shares (
    code_hash     TEXT PRIMARY KEY,
    household_id  TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    meal_id       TEXT NOT NULL,
    created_by    TEXT REFERENCES users(id) ON DELETE SET NULL,
    created_at    INTEGER NOT NULL,
    expires_at    INTEGER NOT NULL
);
CREATE INDEX meal_shares_expires ON meal_shares(expires_at);
