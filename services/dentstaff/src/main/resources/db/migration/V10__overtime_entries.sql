CREATE TABLE overtime_entries (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    practice_group_id UUID NOT NULL REFERENCES practice_groups(id),
    practice_id UUID NOT NULL REFERENCES practices(id),
    worked_date DATE NOT NULL,
    hours NUMERIC(5,2) NOT NULL CHECK (hours > 0 AND hours <= 24),
    compensation VARCHAR(10) NOT NULL CHECK (compensation IN ('PAY', 'TOIL')),
    notes VARCHAR(1000),
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_at TIMESTAMPTZ,
    reviewed_by UUID REFERENCES accounts(id)
);

CREATE INDEX overtime_entries_practice_status_idx ON overtime_entries(practice_id, status);
CREATE INDEX overtime_entries_account_idx ON overtime_entries(account_id, worked_date);
