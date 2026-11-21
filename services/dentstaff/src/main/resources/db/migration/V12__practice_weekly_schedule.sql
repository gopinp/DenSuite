CREATE TABLE practice_weekly_schedule (
    practice_id UUID NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    day_of_week SMALLINT NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    is_working BOOLEAN NOT NULL,
    start_time TIME,
    end_time TIME,
    PRIMARY KEY (practice_id, day_of_week),
    CHECK (
        (NOT is_working AND start_time IS NULL AND end_time IS NULL)
        OR (is_working AND start_time IS NOT NULL AND end_time IS NOT NULL AND start_time <> end_time)
    )
);
