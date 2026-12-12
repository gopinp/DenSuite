package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jboss.logging.Logger;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Den Scribe API. Only dentists at the practice may record, and a recording, its transcript and its
 * note are visible only to the dentist who made it.
 */
@Path("/api/v1/scribe/recordings")
@Produces(MediaType.APPLICATION_JSON)
public class RecordingResource {
    private static final Logger LOG = Logger.getLogger(RecordingResource.class);
    private static final Set<String> AUDIO_TYPES = Set.of(
            "audio/webm", "audio/ogg", "audio/mp4", "audio/mpeg", "audio/wav", "audio/x-wav", "audio/aac");
    private static final int MIN_AUDIO_BYTES = 1024;

    @Inject
    JsonWebToken token;
    @Inject
    StaffAccessClient staffAccess;
    @Inject
    ScribeRepository repository;
    @Inject
    AudioVault audioVault;
    @Inject
    ScribeProcessor processor;
    @Inject
    ObjectMapper json;

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public Response create(CreateRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.consentConfirmed())) {
            return error(Response.Status.BAD_REQUEST, "Confirm the patient has agreed to the appointment being recorded.");
        }
        Languages.Language language;
        if (request.language() == null || request.language().isBlank()) {
            language = Languages.orDefault(null);
        } else {
            language = Languages.find(request.language()).orElse(null);
            if (language == null) {
                return error(Response.Status.BAD_REQUEST, "Choose a supported language for the appointment.");
            }
        }
        // A blank practice means the dentist's own practice; Den Staff resolves it, as for the list.
        String practiceId = request.practiceId() == null ? "" : request.practiceId().trim();
        StaffAccessClient.Access access = staffAccess.requireScribeAccess(token.getRawToken(), practiceId);
        UUID id = UUID.randomUUID();
        try {
            repository.create(id, UUID.fromString(access.practiceId()), UUID.fromString(access.accountId()),
                    language.code());
            return Response.status(Response.Status.CREATED).entity(new Created(id.toString())).build();
        } catch (SQLException exception) {
            LOG.error("Could not create a Den Scribe recording.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The recording could not be started.");
        }
    }

    @GET
    public Response list(@QueryParam("practiceId") String practiceId) {
        StaffAccessClient.Access access = staffAccess.requireScribeAccess(token.getRawToken(), practiceId);
        try {
            return Response.ok(repository.listForClinician(
                    UUID.fromString(access.accountId()), UUID.fromString(access.practiceId()), 30)).build();
        } catch (SQLException exception) {
            LOG.error("Could not list Den Scribe recordings.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Recordings could not be loaded.");
        }
    }

    @POST
    @Path("/{id}/audio")
    @Consumes(MediaType.WILDCARD)
    public Response uploadAudio(@PathParam("id") String idValue, @HeaderParam("Content-Type") String contentType,
                                byte[] audio) {
        String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!AUDIO_TYPES.contains(type)) {
            return error(Response.Status.UNSUPPORTED_MEDIA_TYPE, "Upload the recording as WebM, Ogg, MP4, MP3 or WAV audio.");
        }
        if (audio == null || audio.length < MIN_AUDIO_BYTES) {
            return error(Response.Status.BAD_REQUEST, "The recording is empty. Check the microphone and record again.");
        }
        try {
            ScribeRepository.Recording recording = ownedRecording(idValue);
            if (!"AWAITING_AUDIO".equals(recording.status())) {
                return error(Response.Status.CONFLICT, "Audio for this recording has already been received.");
            }
            java.nio.file.Path file = audioVault.store(recording.id().toString(), audio);
            if (!repository.audioReceived(recording.id(), file.toString(), type, audio.length)) {
                return error(Response.Status.CONFLICT, "Audio for this recording has already been received.");
            }
            repository.event(recording.id(), recording.clinicianAccountId(), "AUDIO_RECEIVED", audio.length + " bytes, " + type);
            processor.submit(recording.id());
            return Response.accepted(view(repository.find(recording.id()))).build();
        } catch (ScribeException exception) {
            LOG.error("Could not store Den Scribe audio.", exception);
            return error(Response.Status.SERVICE_UNAVAILABLE, exception.getMessage());
        } catch (SQLException exception) {
            LOG.error("Could not record Den Scribe audio upload.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The recording could not be saved.");
        }
    }

    @GET
    @Path("/{id}")
    public Response get(@PathParam("id") String idValue) {
        try {
            return Response.ok(view(ownedRecording(idValue))).build();
        } catch (SQLException exception) {
            LOG.error("Could not load a Den Scribe recording.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The recording could not be loaded.");
        }
    }

    @PUT
    @Path("/{id}/note")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response saveNote(@PathParam("id") String idValue, NoteRequest request) {
        try {
            ScribeRepository.Recording recording = ownedRecording(idValue);
            JsonNode note = cleanEdits(recording.id(), request);
            if (!repository.updateNote(recording.id(), recording.clinicianAccountId(), note)) {
                return error(Response.Status.CONFLICT, "This note is no longer in review.");
            }
            return Response.ok(view(repository.find(recording.id()))).build();
        } catch (SQLException exception) {
            LOG.error("Could not save Den Scribe note edits.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Your changes could not be saved.");
        }
    }

    @POST
    @Path("/{id}/approve")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response approve(@PathParam("id") String idValue, NoteRequest request) {
        try {
            ScribeRepository.Recording recording = ownedRecording(idValue);
            JsonNode note = cleanEdits(recording.id(), request);
            String audioPath = repository.approve(recording.id(), recording.clinicianAccountId(), note);
            if (audioPath == null) {
                return error(Response.Status.CONFLICT, "This note is no longer in review.");
            }
            audioVault.delete(audioPath);
            return Response.ok(view(repository.find(recording.id()))).build();
        } catch (SQLException exception) {
            LOG.error("Could not approve a Den Scribe note.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The note could not be approved.");
        }
    }

    @POST
    @Path("/{id}/discard")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response discard(@PathParam("id") String idValue, DiscardRequest request) {
        String reason = request == null || request.reason() == null ? null : request.reason().strip();
        if (reason != null && reason.length() > 500) {
            reason = reason.substring(0, 500);
        }
        try {
            ScribeRepository.Recording recording = ownedRecording(idValue);
            String audioPath = repository.discard(recording.id(), recording.clinicianAccountId(), reason);
            if (audioPath == null) {
                return error(Response.Status.CONFLICT, "This recording cannot be discarded now.");
            }
            audioVault.delete(audioPath);
            return Response.ok(view(repository.find(recording.id()))).build();
        } catch (SQLException exception) {
            LOG.error("Could not discard a Den Scribe recording.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The recording could not be discarded.");
        }
    }

    @POST
    @Path("/{id}/retry")
    public Response retry(@PathParam("id") String idValue) {
        try {
            ScribeRepository.Recording recording = ownedRecording(idValue);
            if (!repository.retry(recording.id(), recording.clinicianAccountId())) {
                return error(Response.Status.CONFLICT, "This recording cannot be retried. Record the appointment again.");
            }
            processor.submit(recording.id());
            return Response.accepted(view(repository.find(recording.id()))).build();
        } catch (SQLException exception) {
            LOG.error("Could not retry a Den Scribe recording.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The recording could not be retried.");
        }
    }

    /** Loads a recording and checks the caller is still a dentist at its practice and made it. */
    private ScribeRepository.Recording ownedRecording(String idValue) throws SQLException {
        UUID id;
        try {
            id = UUID.fromString(idValue);
        } catch (IllegalArgumentException exception) {
            throw notFound();
        }
        ScribeRepository.Recording recording = repository.find(id);
        if (recording == null) {
            throw notFound();
        }
        StaffAccessClient.Access access = staffAccess.requireScribeAccess(
                token.getRawToken(), recording.practiceId().toString());
        if (!recording.clinicianAccountId().toString().equals(access.accountId())) {
            throw notFound();
        }
        return recording;
    }

    private JsonNode cleanEdits(UUID recordingId, NoteRequest request) throws SQLException {
        if (request == null || request.note() == null || !request.note().isObject()) {
            throw new WebApplicationException(error(Response.Status.BAD_REQUEST, "Send the note to save."));
        }
        List<Utterance> utterances = repository.transcript(recordingId);
        Set<String> ids = utterances == null ? Set.of()
                : utterances.stream().map(Utterance::id).collect(Collectors.toSet());
        return ClinicalNote.normalise(json, request.note(), ids);
    }

    private RecordingView view(ScribeRepository.Recording recording) throws SQLException {
        boolean showContent = "REVIEW".equals(recording.status()) || "APPROVED".equals(recording.status());
        List<Utterance> transcript = showContent ? repository.transcript(recording.id()) : null;
        ScribeRepository.Note note = showContent ? repository.note(recording.id()) : null;
        return new RecordingView(
                recording.id().toString(),
                recording.practiceId().toString(),
                recording.status(),
                recording.language(),
                recording.createdAt(),
                recording.updatedAt(),
                recording.durationSeconds(),
                recording.failureMessage(),
                transcript,
                showContent ? repository.transcriptProvider(recording.id()) : null,
                note == null ? null : note.currentNote(),
                note == null ? null : note.provider(),
                note == null ? null : note.approvedAt());
    }

    private static WebApplicationException notFound() {
        return StaffAccessClient.failure(Response.Status.NOT_FOUND, "Recording not found.");
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).type(MediaType.APPLICATION_JSON)
                .entity(new StaffAccessClient.ErrorResponse(message)).build();
    }

    public record CreateRequest(String practiceId, Boolean consentConfirmed, String language) {
    }

    public record Created(String id) {
    }

    public record NoteRequest(JsonNode note) {
    }

    public record DiscardRequest(String reason) {
    }

    public record RecordingView(
            String id, String practiceId, String status, String language, Instant createdAt, Instant updatedAt,
            BigDecimal durationSeconds, String failureMessage, List<Utterance> transcript, String transcriptProvider,
            JsonNode note,
            String noteProvider, Instant approvedAt) {
    }
}
