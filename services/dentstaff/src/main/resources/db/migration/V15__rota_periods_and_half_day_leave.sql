CREATE TABLE practice_rota_periods (
    practice_id UUID NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    day_of_week SMALLINT NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    am_start TIME NOT NULL,
    am_end TIME NOT NULL,
    pm_start TIME NOT NULL,
    pm_end TIME NOT NULL,
    PRIMARY KEY (practice_id, day_of_week)
);

ALTER TABLE leave_requests ADD COLUMN day_period VARCHAR(8) NOT NULL DEFAULT 'FULL_DAY'
    CHECK (day_period IN ('FULL_DAY', 'AM', 'PM'));
ALTER TABLE leave_requests ADD CONSTRAINT leave_half_day_single_date
    CHECK (day_period = 'FULL_DAY' OR start_date = end_date);
