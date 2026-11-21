ALTER TABLE accounts
    ADD COLUMN first_name VARCHAR(80),
    ADD COLUMN last_name VARCHAR(80),
    ADD COLUMN contract_type VARCHAR(16) NOT NULL DEFAULT 'FULL_TIME' CHECK (contract_type IN ('FULL_TIME', 'PART_TIME')),
    ADD COLUMN contract_hours_per_week NUMERIC(5,2) NOT NULL DEFAULT 40.00 CHECK (contract_hours_per_week > 0),
    ADD COLUMN annual_leave_days NUMERIC(5,2) NOT NULL DEFAULT 20.00 CHECK (annual_leave_days >= 0);
