-- Language spoken in the appointment (transcription language). Notes are always written in UK English.
ALTER TABLE scribe_recordings ADD COLUMN language VARCHAR(20) NOT NULL DEFAULT 'en-GB';
