UPDATE accounts
SET practice_id = (
    SELECT p.id
    FROM practices p
    WHERE p.practice_group_id = accounts.practice_group_id
    ORDER BY p.created_at, p.id
    LIMIT 1
)
WHERE account_type = 'EMPLOYER'
  AND practice_id IS NULL
  AND practice_group_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM practices p
      WHERE p.practice_group_id = accounts.practice_group_id
  );

CREATE TABLE leave_entitlements (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL UNIQUE REFERENCES accounts (id) ON DELETE CASCADE,
    practice_group_id UUID NOT NULL REFERENCES practice_groups (id),
    practice_id UUID NOT NULL REFERENCES practices (id),
    annual_leave_days NUMERIC(5,2) NOT NULL DEFAULT 20.00 CHECK (annual_leave_days >= 0),
    annual_leave_hours NUMERIC(5,2) NOT NULL DEFAULT 160.00 CHECK (annual_leave_hours >= 0),
    overtime_hours NUMERIC(5,2) NOT NULL DEFAULT 0.00 CHECK (overtime_hours >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE leave_requests (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts (id) ON DELETE CASCADE,
    practice_group_id UUID NOT NULL REFERENCES practice_groups (id),
    practice_id UUID NOT NULL REFERENCES practices (id),
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    leave_type VARCHAR(20) NOT NULL CHECK (leave_type IN ('ANNUAL', 'TOIL')),
    request_hours NUMERIC(5,2) NOT NULL CHECK (request_hours > 0),
    overtime_hours NUMERIC(5,2) NOT NULL DEFAULT 0.00 CHECK (overtime_hours >= 0),
    comment TEXT,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PENDING_REVIEW', 'APPROVED', 'REJECTED')),
    manager_note TEXT,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    reviewed_by UUID REFERENCES accounts (id),
    reviewed_at TIMESTAMPTZ,
    CHECK (end_date >= start_date)
);

CREATE INDEX leave_requests_practice_idx
    ON leave_requests (practice_id, start_date, end_date, status);

CREATE INDEX leave_requests_account_idx
    ON leave_requests (account_id, requested_at DESC);

INSERT INTO leave_entitlements (id, account_id, practice_group_id, practice_id, annual_leave_days, annual_leave_hours, overtime_hours)
SELECT gen_random_uuid(), a.id, a.practice_group_id, a.practice_id, 20.00, 160.00, 0.00
FROM accounts a
WHERE a.practice_id IS NOT NULL
ON CONFLICT (account_id) DO NOTHING;
