CREATE TABLE employee_agreed_working_days (
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    day_of_week SMALLINT NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
    PRIMARY KEY (account_id, day_of_week)
);
