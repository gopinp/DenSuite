CREATE TABLE practice_rotas (
    practice_id UUID NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    week_start DATE NOT NULL CHECK (EXTRACT(ISODOW FROM week_start) = 1),
    revision INTEGER NOT NULL DEFAULT 0,
    draft JSONB,
    published JSONB,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    PRIMARY KEY (practice_id, week_start)
);
