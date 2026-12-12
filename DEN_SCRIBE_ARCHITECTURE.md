# Den Scribe

Den Scribe drafts a clinical note from a recording of a dental appointment. The dentist checks the
draft against the transcript, edits it and approves it. Nothing is final until a dentist approves it.

## Flow

1. The dentist confirms the patient has agreed to the recording and starts recording in the browser.
2. When the dentist stops, the audio is uploaded. Den Scribe encrypts it (AES-256-GCM) and stores it.
3. A background worker transcribes it with speaker separation (Deepgram). Each speaker turn gets an id: U1, U2, ...
4. The worker sends the transcript to the note provider (OpenAI or Gemini) with a strict JSON schema. Every entry in the note
   must cite the utterance ids it came from.
5. Den Scribe checks the draft before storing it. It removes unknown fields and drops sources that
   aren't in the transcript. Tooth numbers that aren't valid FDI notation are flagged in "Needs checking".
6. The dentist reviews the draft. Selecting a source highlights it in the transcript. The dentist
   edits entries and adds or removes them, then approves. When "Needs checking" has items, the dentist
   must confirm they checked them.
7. Approving or discarding deletes the audio. Discarding also deletes the transcript and the draft.
   The audit trail (`scribe_events`) is kept and never contains clinical content.

"View full note" shows the finished note in a window. "Copy as text" produces plain text for pasting into
practice management software. "Download Word" builds a .docx in the browser (nothing is sent to a server);
before approval the document is marked as a draft. All three use the same content (`noteOutline` in
`src/lib/scribe-note.ts`) and leave out unresolved "Needs checking" items.

## Appointment language

Before each recording, the dentist chooses the language spoken in the appointment. The page
remembers their last choice. The transcript stays in that language, so sources can be checked
against what was actually said. The note is always written in UK English. For languages other than
English, the model is told to translate faithfully and to put any uncertain translation of a symptom,
medicine or consent in "Needs checking", quoting the original words. The supported languages are
listed in `Languages.java` and served from `GET /api/v1/scribe/config`. Check Deepgram's current
language support before adding one. Mixed-language appointments, and languages common in UK
practice but not yet listed (such as Punjabi, Urdu, Bengali and Arabic), are not supported yet.

## Note structure (UK)

The sections are subjective, examination, assessment, treatment provided and plan, plus "Needs checking".
Each entry is either `{text, sources}` or a tooth entry `{tooth, surfaces, text, sources}`.
An empty list means "not stated". Teeth use FDI two-digit notation (11–48, deciduous 51–85).
Surfaces are M, D, O, B, L, P and I. The definition lives in
`services/denscribe/.../ClinicalNote.java`, and `src/lib/scribe-note.ts` mirrors it.

## Access

- Den Staff answers `GET /api/v1/accounts/me/clinical-access?practiceId=`. Den Scribe calls it with
  the caller's own token.
- Only accounts with the job role **Dentist** at the practice can use Den Scribe. Practice owners and
  managers don't get access unless their job role is Dentist.
- A recording, its transcript and its note are visible only to the dentist who made it. Anyone else
  gets 404.

## API (Den Scribe, port 8086)

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/v1/scribe/config` | Languages the dentist can choose, the default, and the active transcription and note providers |
| POST | `/api/v1/scribe/recordings` | `{practiceId, consentConfirmed: true, language}` → `{id}`. A blank `practiceId` means the dentist's own practice. |
| POST | `/api/v1/scribe/recordings/{id}/audio` | Raw audio body (WebM/Ogg/MP4/MP3/WAV), up to 64 MB |
| GET | `/api/v1/scribe/recordings/{id}` | Status, transcript and note (content only in REVIEW or APPROVED) |
| GET | `/api/v1/scribe/recordings?practiceId=` | The caller's 30 most recent recordings |
| PUT | `/api/v1/scribe/recordings/{id}/note` | `{note}`: save edits while in REVIEW |
| POST | `/api/v1/scribe/recordings/{id}/approve` | `{note}`: approve the final note |
| POST | `/api/v1/scribe/recordings/{id}/discard` | `{reason}`: delete audio, transcript and draft |
| POST | `/api/v1/scribe/recordings/{id}/retry` | Retry a FAILED recording. An existing transcript is reused. |

Statuses: `AWAITING_AUDIO → PROCESSING → REVIEW → APPROVED`, or `FAILED` (retry) or `DISCARDED`.
Recordings still in `PROCESSING` when the service restarts are picked up again at startup.

## Configuration

| Variable | Default | Notes |
| --- | --- | --- |
| `DENSCRIBE_AUDIO_KEY` | — | Base64 of 32 random bytes (`openssl rand -base64 32`). Uploads fail until it is set. |
| `DENSCRIBE_TRANSCRIPTION_PROVIDER` | `fake` | `fake` or `deepgram` |
| `DEEPGRAM_API_KEY`, `DEEPGRAM_MODEL`, `DEEPGRAM_API_URL` | —, `nova-3`, `https://api.deepgram.com` | `DEEPGRAM_MODEL` is the model for English, with dental key terms. Other languages use Nova-2. |
| `DENSCRIBE_NOTES_PROVIDER` | `fake` | `fake`, `openai` or `gemini` |
| `OPENAI_API_KEY`, `OPENAI_MODEL`, `OPENAI_API_URL` | —, —, `https://api.openai.com` | `OPENAI_MODEL` is required. Use a model that supports structured outputs. |
| `GEMINI_API_KEY`, `GEMINI_MODEL`, `GEMINI_API_URL` | —, —, `https://generativelanguage.googleapis.com` | `GEMINI_MODEL` is required. The free tier may use what you send to improve Google's products, so use it only with test conversations, never patient data. |
| `NEXT_PUBLIC_DENSCRIBE_API_URL` | `http://localhost:8086` | Used by the web portal |

The `fake` providers return a fixed sample transcript and note, so the whole flow works offline.
They ignore the audio, and the review screen says so.

## Before using real patient data

- Put data processing agreements in place with Deepgram and OpenAI. Decide where the data is processed
  (both offer regional endpoints, which the `*_API_URL` settings select). Complete a DPIA (data
  protection impact assessment), because this is health data under UK GDPR.
- OpenAI requests are sent with `store: false`. Check retention and zero-data-retention terms on both
  provider accounts.
- Agree a retention period for approved notes and transcripts. Nothing deletes them yet.
- Test transcription accuracy in a real surgery (suction, handpieces, masks).
- Approved notes stay in Den Scribe. There is no integration with practice management software yet.
  Copy as text is the export path.
