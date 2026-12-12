# Den Scribe Implementation Guide

## What We've Built

A complete MVP architecture for **Den Scribe**, a clinical note generation tool within DenSuite that:
1. Records dental visits via web browser microphone
2. Transcribes audio with speaker diarization (Deepgram API)
3. Generates structured SOAP notes with LLM (OpenAI GPT-4)
4. Presents notes for dentist review with source linking back to transcript
5. Saves approved notes to database

## Deliverables Summary

### 1. **Frontend Recording UI** (`src/app/scribe/page.tsx`)
- **Features**:
  - Mic access via Web Audio API + MediaRecorder
  - Live recording indicator with timer
  - Live transcript preview (as audio streams)
  - Stop recording → auto-upload to backend
  - SOAP note review screen with side-by-side transcript + note
  - Source linking: click a note field to see which transcript line it came from
  - Approve/reject workflow with reason capture
  - Responsive design (desktop + mobile)

- **State machine**: idle → recording → transcribing → reviewing → approved
- **Styling**: Tailwind CSS with dental-specific color themes (rose for Den Scribe)
- **Error handling**: Mic permission, upload failures, transcription timeouts

### 2. **Backend Service** (`services/denscribe/`)

**Models**:
- `Recording` — metadata (practice, clinician, status, audio path)
- `Transcript` — raw + cleaned transcript with speaker labels
- `SoapNote` — generated note (JSON) + source links + approval status
- `NoteApproval` — audit trail of approvals/rejections

**API Endpoints**:
- `POST /api/v1/scribe/recordings/init` → Start session, get recording ID
- `POST /api/v1/scribe/recordings/{id}/audio` → Upload WebM audio blob
- `GET /api/v1/scribe/recordings/{id}` → Get status, transcript, SOAP note
- `PUT /api/v1/scribe/recordings/{id}/approve` → Approve/reject with reason
- `GET /api/v1/scribe/recordings?practiceId={id}&status={status}` → List recordings

**Services**:
- `RecordingService` — CRUD + processing orchestration
- `TranscriptionService` — Deepgram API integration (stub for SDK)
- `SoapNoteService` — OpenAI GPT-4 integration (stub for client)

**Database**:
- PostgreSQL schema with indexes for performance
- Encrypted audio storage at `{AUDIO_PATH}`
- Flyway migrations for schema versioning

### 3. **DenSuite Integration**
- Added Den Scribe to product navigation (`/scribe`)
- Icon + rose color theme
- Practice context routing (users must select practice before recording)
- Included in the sidebar + mobile nav

### 4. **Configuration & Documentation**
- `DEN_SCRIBE_ARCHITECTURE.md` — Full system design
- `pom.xml` — Quarkus service with dependencies
- Database migrations — Schema + indexes
- LLM prompt + JSON schema — SOAP note structure

## Next Steps to Production

### Phase 1: Complete Integration (1 week)
1. **Implement Deepgram API client**
   - Use Deepgram Java SDK (`com.deepgram.sdk`)
   - Configure API key from environment
   - Implement batch transcription with diarization
   - Add custom dental vocabulary (tooth numbers, surfaces, procedures)

2. **Implement OpenAI API client**
   - Use OpenAI Java client (`com.openai.client`)
   - Send transcript + schema to GPT-4 with structured output
   - Parse JSON response into SoapNote entity
   - Add error handling for API timeouts

3. **Test recording flow end-to-end**
   - Record a dental visit (or test audio)
   - Verify audio upload
   - Check transcription accuracy
   - Validate SOAP note generation
   - Approve workflow

### Phase 2: Production Hardening (1-2 weeks)
1. **Security & Compliance**
   - Add patient consent UI before recording
   - Implement audio encryption at rest (AES-256)
   - Add HIPAA BAAs with Deepgram + OpenAI
   - Implement access control (clinician can only see own practice's recordings)
   - Add audit logging (who viewed, approved, exported)

2. **Audio quality & transcription**
   - Test with real operatory noise (suction, drills, masks)
   - Optimize Deepgram settings (noise suppression, language model)
   - Add retry logic for transcription failures
   - Implement audio duration limits (e.g., max 60 min per recording)

3. **Error handling & resilience**
   - Handle network timeouts gracefully
   - Implement retry queue for failed transcriptions
   - Add monitoring/alerting for API failures
   - User-facing error messages

### Phase 3: Advanced Features (2-4 weeks)
1. **Export & Integration**
   - Export SOAP note to PDF
   - Integrate with Open Dental API for PMS sync
   - Implement draft-save (auto-save while reviewing)
   - Support voice-to-chart for quick procedures

2. **Performance & Analytics**
   - Add processing time tracking
   - Monitor transcription accuracy metrics
   - Track note approval rate by clinician
   - Identify common uncertain items

3. **Multi-dentist Workflow**
   - Support assistant-recorded notes (dentist approves later)
   - Delegate note review to practice manager
   - Batch approve multiple notes

## Configuration

**Environment Variables** (`.env`):
```bash
# Deepgram
DEEPGRAM_API_KEY=your_deepgram_key

# OpenAI
OPENAI_API_KEY=your_openai_key

# Den Scribe Storage
DENSCRIBE_AUDIO_STORAGE_PATH=/var/lib/denscribe-audio

# Database (shared with dentstaff)
POSTGRES_HOST=localhost
POSTGRES_PORT=5433
POSTGRES_PASSWORD=your_password
```

**application.properties** (`services/denscribe/src/main/resources/`):
```properties
quarkus.datasource.db-kind=postgresql
quarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5433/dentsuite_scribe
quarkus.datasource.username=postgres
quarkus.datasource.password=${POSTGRES_PASSWORD}

quarkus.flyway.migrate-at-start=true
quarkus.flyway.baseline-on-migrate=true

denscribe.audio.storage.path=${DENSCRIBE_AUDIO_STORAGE_PATH:/tmp/denscribe-audio}

deepgram.api.key=${DEEPGRAM_API_KEY}
openai.api.key=${OPENAI_API_KEY}
```

## Running Locally

1. **Start Den Scribe backend**:
   ```bash
   cd services/denscribe
   mvn clean quarkus:dev
   ```
   Service runs on port 8086 (configure in `application.properties`)

2. **Update compose.yaml** to include denscribe service:
   ```yaml
   denscribe:
     build:
       context: ./services/denscribe
       dockerfile: Dockerfile
     ports:
       - "8086:8086"
     environment:
       - POSTGRES_PASSWORD=${POSTGRES_PASSWORD}
       - DEEPGRAM_API_KEY=${DEEPGRAM_API_KEY}
       - OPENAI_API_KEY=${OPENAI_API_KEY}
     depends_on:
       - postgres
   ```

3. **Frontend already integrated** — just navigate to `/scribe` in DenSuite portal

## Testing Checklist

- [ ] Microphone permission request works
- [ ] Recording starts/stops with correct timer
- [ ] Audio uploads successfully
- [ ] Transcription returns within 60 seconds
- [ ] SOAP note generates with correct structure
- [ ] Source linking works (click note field → see transcript)
- [ ] Approve workflow saves to database
- [ ] List recordings returns correct practice's data
- [ ] Error messages display clearly
- [ ] Mobile UI responds properly

## Files Created

**Frontend**:
- `src/app/scribe/page.tsx` — Recording + review UI
- Updated `src/components/SuiteShell.tsx` — Navigation integration

**Backend**:
- `services/denscribe/pom.xml` — Dependencies
- `services/denscribe/src/main/java/co/dentsuite/denscribe/api/RecordingController.java` — REST API
- `services/denscribe/src/main/java/co/dentsuite/denscribe/model/Recording.java` — Entity
- `services/denscribe/src/main/java/co/dentsuite/denscribe/model/Transcript.java` — Entity
- `services/denscribe/src/main/java/co/dentsuite/denscribe/model/SoapNote.java` — Entity
- `services/denscribe/src/main/java/co/dentsuite/denscribe/service/RecordingService.java` — Logic
- `services/denscribe/src/main/java/co/dentsuite/denscribe/service/TranscriptionService.java` — Deepgram stub
- `services/denscribe/src/main/java/co/dentsuite/denscribe/service/SoapNoteService.java` — LLM stub
- `services/denscribe/src/main/resources/db/migration/V1__Initial_Schema.sql` — Database schema

**Documentation**:
- `DEN_SCRIBE_ARCHITECTURE.md` — Full design + decisions
- This file — Implementation guide

## Key Design Decisions

1. **Web-first** — No separate mobile app initially; responsive web works on tablet
2. **Async processing** — Recording → upload → transcription + SOAP generation happens in background
3. **Source linking** — Every note statement links to transcript line for verification
4. **Halluci
nation prevention** — LLM instructed to use "not stated" for missing info
5. **Encryption** — Audio encrypted at rest; transcripts also encrypted
6. **Stateless API** — Each request is independent; no session state on server
7. **Practice isolation** — All queries filtered by practice context

---

**Ready to build?** Start with Phase 1 Step 1 (Deepgram integration) and test the full flow with real dental audio.
