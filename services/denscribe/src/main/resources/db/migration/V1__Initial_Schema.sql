-- One recording per appointment. Clinical content belongs to the dentist who recorded it.
CREATE TABLE scribe_recordings (
    id UUID PRIMARY KEY,
    practice_id UUID NOT NULL,
    clinician_account_id UUID NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN
        ('AWAITING_AUDIO', 'PROCESSING', 'REVIEW', 'APPROVED', 'DISCARDED', 'FAILED')),
    consent_confirmed_at TIMESTAMPTZ NOT NULL,
    audio_path TEXT,
    audio_content_type VARCHAR(80),
    audio_bytes BIGINT,
    duration_seconds NUMERIC(8, 2),
    failure_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_scribe_recordings_clinician ON scribe_recordings (clinician_account_id, practice_id, created_at DESC);
CREATE INDEX idx_scribe_recordings_status ON scribe_recordings (status);

-- Speaker-separated transcript: [{"id":"U1","speaker":0,"start":0.0,"end":3.2,"text":"..."}]
CREATE TABLE scribe_transcripts (
    recording_id UUID PRIMARY KEY REFERENCES scribe_recordings (id) ON DELETE CASCADE,
    provider VARCHAR(40) NOT NULL,
    utterances JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- generated_note is what the model produced; current_note holds the dentist's edits and is what gets approved.
CREATE TABLE scribe_notes (
    recording_id UUID PRIMARY KEY REFERENCES scribe_recordings (id) ON DELETE CASCADE,
    provider VARCHAR(40) NOT NULL,
    model VARCHAR(120),
    generated_note JSONB NOT NULL,
    current_note JSONB NOT NULL,
    approved_by UUID,
    approved_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Audit trail. Never holds clinical content.
CREATE TABLE scribe_events (
    id BIGSERIAL PRIMARY KEY,
    recording_id UUID NOT NULL REFERENCES scribe_recordings (id) ON DELETE CASCADE,
    account_id UUID,
    action VARCHAR(30) NOT NULL,
    detail TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_scribe_events_recording ON scribe_events (recording_id, created_at);
