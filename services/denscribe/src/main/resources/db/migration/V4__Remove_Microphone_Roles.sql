-- The two-microphone option was removed: the practice's microphones share one receiver, so the browser
-- sees a single input. V3 has already run on some databases, so it stays and this reverses it.
ALTER TABLE scribe_recordings DROP COLUMN IF EXISTS channel_roles;
