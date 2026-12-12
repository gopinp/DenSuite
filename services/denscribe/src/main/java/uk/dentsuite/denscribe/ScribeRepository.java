package uk.dentsuite.denscribe;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Plain JDBC access to the Den Scribe database, in the same style as Den Staff. */
@ApplicationScoped
public class ScribeRepository {

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper json;

    public record Recording(
            UUID id, UUID practiceId, UUID clinicianAccountId, String status, String language, String audioPath,
            String audioContentType, BigDecimal durationSeconds, String failureMessage,
            Instant createdAt, Instant updatedAt) {
    }

    public record Note(String provider, String model, JsonNode currentNote, Instant approvedAt) {
    }

    public record Summary(UUID id, String status, String language, Instant createdAt, BigDecimal durationSeconds,
                          String preview) {
    }

    public void create(UUID id, UUID practiceId, UUID clinicianId, String language) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO scribe_recordings (id, practice_id, clinician_account_id, status, language, "
                             + "consent_confirmed_at) VALUES (?, ?, ?, 'AWAITING_AUDIO', ?, CURRENT_TIMESTAMP)")) {
            statement.setObject(1, id);
            statement.setObject(2, practiceId);
            statement.setObject(3, clinicianId);
            statement.setString(4, language);
            statement.executeUpdate();
        }
        event(id, clinicianId, "CREATED", "Patient consent to recording confirmed by clinician. Language: " + language);
    }

    public Recording find(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT * FROM scribe_recordings WHERE id = ?")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? recording(result) : null;
            }
        }
    }

    public List<Summary> listForClinician(UUID clinicianId, UUID practiceId, int limit) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT r.id, r.status, r.language, r.created_at, r.duration_seconds, "
                             + "n.current_note -> 'subjective' -> 'presenting_complaint' -> 0 ->> 'text' AS preview "
                             + "FROM scribe_recordings r LEFT JOIN scribe_notes n ON n.recording_id = r.id "
                             + "WHERE r.clinician_account_id = ? AND r.practice_id = ? AND r.status <> 'DISCARDED' "
                             + "ORDER BY r.created_at DESC LIMIT ?")) {
            statement.setObject(1, clinicianId);
            statement.setObject(2, practiceId);
            statement.setInt(3, limit);
            try (ResultSet result = statement.executeQuery()) {
                List<Summary> summaries = new ArrayList<>();
                while (result.next()) {
                    summaries.add(new Summary(
                            result.getObject("id", UUID.class),
                            result.getString("status"),
                            result.getString("language"),
                            instant(result, "created_at"),
                            result.getBigDecimal("duration_seconds"),
                            result.getString("preview")));
                }
                return summaries;
            }
        }
    }

    /** Moves AWAITING_AUDIO to PROCESSING. Returns false when audio was already received. */
    public boolean audioReceived(UUID id, String path, String contentType, long bytes) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE scribe_recordings SET status = 'PROCESSING', audio_path = ?, audio_content_type = ?, "
                             + "audio_bytes = ?, updated_at = CURRENT_TIMESTAMP "
                             + "WHERE id = ? AND status = 'AWAITING_AUDIO'")) {
            statement.setString(1, path);
            statement.setString(2, contentType);
            statement.setLong(3, bytes);
            statement.setObject(4, id);
            return statement.executeUpdate() == 1;
        }
    }

    public List<Utterance> transcript(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT utterances FROM scribe_transcripts WHERE recording_id = ?")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return json.readValue(result.getString(1), new TypeReference<List<Utterance>>() {
                });
            }
        } catch (JsonProcessingException exception) {
            throw new SQLException("Stored transcript is not valid JSON.", exception);
        }
    }

    /** Which provider produced the stored transcript ("fake" marks sample data), or null if none. */
    public String transcriptProvider(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT provider FROM scribe_transcripts WHERE recording_id = ?")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    public void saveTranscript(UUID id, String provider, List<Utterance> utterances, Double durationSeconds)
            throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO scribe_transcripts (recording_id, provider, utterances) VALUES (?, ?, CAST(? AS jsonb)) "
                                + "ON CONFLICT (recording_id) DO UPDATE SET provider = EXCLUDED.provider, "
                                + "utterances = EXCLUDED.utterances, created_at = CURRENT_TIMESTAMP")) {
                    statement.setObject(1, id);
                    statement.setString(2, provider);
                    statement.setString(3, json.writeValueAsString(utterances));
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE scribe_recordings SET duration_seconds = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                    if (durationSeconds == null) {
                        statement.setNull(1, Types.NUMERIC);
                    } else {
                        statement.setBigDecimal(1, BigDecimal.valueOf(durationSeconds).setScale(2, java.math.RoundingMode.HALF_UP));
                    }
                    statement.setObject(2, id);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | JsonProcessingException exception) {
                connection.rollback();
                throw exception instanceof SQLException sql ? sql : new SQLException(exception);
            }
        }
        event(id, null, "TRANSCRIBED", provider + ", " + utterances.size() + " utterances");
    }

    /** Stores the draft and moves PROCESSING to REVIEW in one transaction. */
    public void saveDraft(UUID id, String provider, String model, JsonNode note) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String noteJson = json.writeValueAsString(note);
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO scribe_notes (recording_id, provider, model, generated_note, current_note) "
                                + "VALUES (?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)) "
                                + "ON CONFLICT (recording_id) DO UPDATE SET provider = EXCLUDED.provider, "
                                + "model = EXCLUDED.model, generated_note = EXCLUDED.generated_note, "
                                + "current_note = EXCLUDED.current_note, updated_at = CURRENT_TIMESTAMP")) {
                    statement.setObject(1, id);
                    statement.setString(2, provider);
                    statement.setString(3, model);
                    statement.setString(4, noteJson);
                    statement.setString(5, noteJson);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE scribe_recordings SET status = 'REVIEW', failure_message = NULL, "
                                + "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND status = 'PROCESSING'")) {
                    statement.setObject(1, id);
                    if (statement.executeUpdate() != 1) {
                        connection.rollback();
                        return;
                    }
                }
                connection.commit();
            } catch (SQLException | JsonProcessingException exception) {
                connection.rollback();
                throw exception instanceof SQLException sql ? sql : new SQLException(exception);
            }
        }
        event(id, null, "DRAFTED", model == null ? provider : provider + " (" + model + ")");
    }

    public void markFailed(UUID id, String message) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE scribe_recordings SET status = 'FAILED', failure_message = ?, "
                             + "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND status = 'PROCESSING'")) {
            statement.setString(1, message);
            statement.setObject(2, id);
            statement.executeUpdate();
        }
        event(id, null, "FAILED", message);
    }

    public boolean retry(UUID id, UUID accountId) throws SQLException {
        boolean updated;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE scribe_recordings SET status = 'PROCESSING', failure_message = NULL, "
                             + "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND status = 'FAILED' AND audio_path IS NOT NULL")) {
            statement.setObject(1, id);
            updated = statement.executeUpdate() == 1;
        }
        if (updated) {
            event(id, accountId, "RETRIED", null);
        }
        return updated;
    }

    public List<UUID> processing() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id FROM scribe_recordings WHERE status = 'PROCESSING' ORDER BY created_at");
             ResultSet result = statement.executeQuery()) {
            List<UUID> ids = new ArrayList<>();
            while (result.next()) {
                ids.add(result.getObject(1, UUID.class));
            }
            return ids;
        }
    }

    public Note note(UUID id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT provider, model, current_note, approved_at FROM scribe_notes WHERE recording_id = ?")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return new Note(result.getString("provider"), result.getString("model"),
                        json.readTree(result.getString("current_note")), instant(result, "approved_at"));
            }
        } catch (JsonProcessingException exception) {
            throw new SQLException("Stored note is not valid JSON.", exception);
        }
    }

    /** Saves the dentist's edits while the note is in review. */
    public boolean updateNote(UUID id, UUID accountId, JsonNode note) throws SQLException {
        boolean updated;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE scribe_notes n SET current_note = CAST(? AS jsonb), updated_at = CURRENT_TIMESTAMP "
                             + "FROM scribe_recordings r WHERE n.recording_id = r.id AND r.id = ? AND r.status = 'REVIEW'")) {
            statement.setString(1, json.writeValueAsString(note));
            statement.setObject(2, id);
            updated = statement.executeUpdate() == 1;
        } catch (JsonProcessingException exception) {
            throw new SQLException(exception);
        }
        if (updated) {
            event(id, accountId, "EDITED", null);
        }
        return updated;
    }

    /** Finalises the note and forgets the audio path. Returns the audio path to delete, or null if not in review. */
    public String approve(UUID id, UUID accountId, JsonNode note) throws SQLException {
        String audioPath;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                audioPath = lockForDecision(connection, id);
                if (audioPath == null) {
                    connection.rollback();
                    return null;
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE scribe_notes SET current_note = CAST(? AS jsonb), approved_by = ?, "
                                + "approved_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP WHERE recording_id = ?")) {
                    statement.setString(1, json.writeValueAsString(note));
                    statement.setObject(2, accountId);
                    statement.setObject(3, id);
                    statement.executeUpdate();
                }
                setFinalStatus(connection, id, "APPROVED");
                connection.commit();
            } catch (SQLException | JsonProcessingException exception) {
                connection.rollback();
                throw exception instanceof SQLException sql ? sql : new SQLException(exception);
            }
        }
        event(id, accountId, "APPROVED", null);
        return audioPath;
    }

    /** Discards a recording that is not approved: transcript and note are deleted, the audit trail is kept. */
    public String discard(UUID id, UUID accountId, String reason) throws SQLException {
        String audioPath;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String status;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT status, COALESCE(audio_path, '') FROM scribe_recordings WHERE id = ? FOR UPDATE")) {
                    statement.setObject(1, id);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            connection.rollback();
                            return null;
                        }
                        status = result.getString(1);
                        audioPath = result.getString(2);
                    }
                }
                if (status.equals("APPROVED") || status.equals("DISCARDED") || status.equals("PROCESSING")) {
                    connection.rollback();
                    return null;
                }
                for (String sql : List.of(
                        "DELETE FROM scribe_notes WHERE recording_id = ?",
                        "DELETE FROM scribe_transcripts WHERE recording_id = ?")) {
                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        statement.setObject(1, id);
                        statement.executeUpdate();
                    }
                }
                setFinalStatus(connection, id, "DISCARDED");
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        }
        event(id, accountId, "DISCARDED", reason);
        return audioPath;
    }

    private static String lockForDecision(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT status, COALESCE(audio_path, '') FROM scribe_recordings WHERE id = ? FOR UPDATE")) {
            statement.setObject(1, id);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next() || !"REVIEW".equals(result.getString(1))) {
                    return null;
                }
                return result.getString(2);
            }
        }
    }

    private static void setFinalStatus(Connection connection, UUID id, String status) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE scribe_recordings SET status = ?, audio_path = NULL, failure_message = NULL, "
                        + "updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
            statement.setString(1, status);
            statement.setObject(2, id);
            statement.executeUpdate();
        }
    }

    public void event(UUID recordingId, UUID accountId, String action, String detail) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO scribe_events (recording_id, account_id, action, detail) VALUES (?, ?, ?, ?)")) {
            statement.setObject(1, recordingId);
            statement.setObject(2, accountId);
            statement.setString(3, action);
            statement.setString(4, detail);
            statement.executeUpdate();
        }
    }

    private static Recording recording(ResultSet result) throws SQLException {
        return new Recording(
                result.getObject("id", UUID.class),
                result.getObject("practice_id", UUID.class),
                result.getObject("clinician_account_id", UUID.class),
                result.getString("status"),
                result.getString("language"),
                result.getString("audio_path"),
                result.getString("audio_content_type"),
                result.getBigDecimal("duration_seconds"),
                result.getString("failure_message"),
                instant(result, "created_at"),
                instant(result, "updated_at"));
    }

    private static Instant instant(ResultSet result, String column) throws SQLException {
        OffsetDateTime value = result.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
