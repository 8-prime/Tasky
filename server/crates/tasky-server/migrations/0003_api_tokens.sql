-- API tokens for scripts and LLM tools are sessions too, so the bearer-token lookup accepts
-- them everywhere. `device_name` holds the token's name.
ALTER TABLE sessions ADD COLUMN kind TEXT NOT NULL DEFAULT 'device'; -- 'device' | 'api'
ALTER TABLE sessions ADD COLUMN read_only INTEGER NOT NULL DEFAULT 0;
