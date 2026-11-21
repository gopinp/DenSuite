CREATE TABLE employee_hourly_rates (
    account_id UUID PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
    hourly_rate NUMERIC(9,2) NOT NULL CHECK (hourly_rate >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
