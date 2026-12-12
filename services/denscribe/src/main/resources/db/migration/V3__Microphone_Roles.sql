-- One microphone per person: the role of each audio channel in order, e.g. 'DENTIST,PATIENT'.
-- NULL means a single microphone with automatic speaker separation.
ALTER TABLE scribe_recordings ADD COLUMN channel_roles VARCHAR(80);
