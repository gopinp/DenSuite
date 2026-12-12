package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderResponseTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void deepgramUtterancesBecomeNumberedSpeakerTurns() throws Exception {
        JsonNode body = json.readTree("""
                {"metadata": {"duration": 54.2},
                 "results": {"utterances": [
                   {"start": 0.1, "end": 3.0, "speaker": 0, "transcript": "What's brought you in today?"},
                   {"start": 3.2, "end": 3.4, "speaker": 1, "transcript": "  "},
                   {"start": 4.0, "end": 9.5, "speaker": 1, "transcript": "Pain on the lower left."}
                 ]}}
                """);
        Transcriber.Result result = DeepgramTranscriber.parse(body);

        assertEquals(54.2, result.durationSeconds());
        assertEquals(List.of(
                new Utterance("U1", 0, 0.1, 3.0, "What's brought you in today?"),
                new Utterance("U2", 1, 4.0, 9.5, "Pain on the lower left.")), result.utterances());
    }

    private static final Languages.Language ENGLISH = Languages.find("en-GB").orElseThrow();
    private static final Languages.Language POLISH = Languages.find("pl").orElseThrow();

    @Test
    void deepgramQueryRequestsDiarisationAndDentalKeyterms() {
        String query = new DeepgramTranscriber(HttpClient.newHttpClient(), json, "https://example.test/", "k",
                "nova-3").query(ENGLISH);

        assertTrue(query.contains("model=nova-3"));
        assertTrue(query.contains("diarize=true"));
        assertTrue(query.contains("utterances=true"));
        assertTrue(query.contains("language=en-GB"));
        assertTrue(query.contains("keyterm=scale+and+polish"));
        assertFalse(new DeepgramTranscriber(HttpClient.newHttpClient(), json, "https://example.test", "k",
                "nova-2").query(ENGLISH).contains("keyterm="));
    }

    @Test
    void deepgramNonEnglishUsesTheMultilingualModelWithoutEnglishKeyterms() {
        String query = new DeepgramTranscriber(HttpClient.newHttpClient(), json, "https://example.test", "k",
                "nova-3").query(POLISH);

        assertTrue(query.contains("model=nova-2"));
        assertTrue(query.contains("language=pl"));
        assertTrue(query.contains("diarize=true"));
        assertFalse(query.contains("keyterm="));
    }

    @Test
    void languagesAreUniqueAndDefaultIsEnglish() {
        assertEquals(Languages.ALL.size(), Languages.ALL.stream().map(Languages.Language::code).distinct().count());
        assertTrue(Languages.orDefault(null).english());
        assertEquals("en-GB", Languages.orDefault("not-a-language").code());
        assertTrue(Languages.find("xx").isEmpty());
    }

    @Test
    void openAiIsToldTheSpokenLanguageOnlyWhenNotEnglish() {
        OpenAiNoteWriter writer = new OpenAiNoteWriter(HttpClient.newHttpClient(), json, "https://example.test", "k", "m");
        List<Utterance> transcript = List.of(new Utterance("U1", 1, 0, 1, "Boli mnie ząb."));

        String polish = writer.request(transcript, POLISH).at("/messages/1/content").asText();
        assertTrue(polish.startsWith("The appointment was conducted in Polish"));
        assertTrue(polish.contains("UK English"));
        assertTrue(polish.contains("[U1] Speaker 2 (0:00): Boli mnie ząb."));
        assertTrue(writer.request(transcript, ENGLISH).at("/messages/1/content").asText().startsWith("Transcript:"));
    }

    @Test
    void openAiRequestUsesStrictSchemaAndDoesNotStore() {
        ObjectNode request = new OpenAiNoteWriter(HttpClient.newHttpClient(), json, "https://example.test", "k",
                "test-model").request(List.of(new Utterance("U1", 0, 0, 1, "Hello.")), ENGLISH);

        assertEquals("test-model", request.path("model").asText());
        assertFalse(request.path("store").asBoolean(true));
        assertEquals("json_schema", request.at("/response_format/type").asText());
        assertTrue(request.at("/response_format/json_schema/strict").asBoolean());
        assertTrue(request.at("/messages/1/content").asText().contains("[U1] Speaker 1 (0:00): Hello."));
    }

    @Test
    void openAiContentIsParsedAsTheNote() throws Exception {
        JsonNode body = json.readTree("""
                {"model": "test-model-2026",
                 "choices": [{"finish_reason": "stop",
                              "message": {"role": "assistant", "refusal": null,
                                          "content": "{\\"needs_checking\\": []}"}}]}
                """);
        NoteWriter.Draft draft = OpenAiNoteWriter.parse(json, body);

        assertEquals("test-model-2026", draft.model());
        assertTrue(draft.note().path("needs_checking").isArray());
    }

    @Test
    void openAiRefusalAndTruncationAreReportedSafely() throws Exception {
        JsonNode refusal = json.readTree("""
                {"choices": [{"finish_reason": "stop", "message": {"refusal": "I can't help with that.", "content": null}}]}
                """);
        JsonNode truncated = json.readTree("""
                {"choices": [{"finish_reason": "length", "message": {"refusal": null, "content": "{\\"subj"}}]}
                """);

        assertThrows(ScribeException.class, () -> OpenAiNoteWriter.parse(json, refusal));
        assertThrows(ScribeException.class, () -> OpenAiNoteWriter.parse(json, truncated));
    }

    @Test
    void geminiRequestUsesTheNoteSchemaAndTheLanguageInstruction() {
        ObjectNode request = new GeminiNoteWriter(HttpClient.newHttpClient(), json, "https://example.test", "k", "m")
                .request(List.of(new Utterance("U1", 1, 0, 1, "Boli mnie ząb.")), POLISH);

        assertEquals(ClinicalNote.SYSTEM_PROMPT, request.at("/systemInstruction/parts/0/text").asText());
        String user = request.at("/contents/0/parts/0/text").asText();
        assertTrue(user.startsWith("The appointment was conducted in Polish"));
        assertTrue(user.contains("[U1] Speaker 2 (0:00): Boli mnie ząb."));
        assertEquals("application/json", request.at("/generationConfig/responseMimeType").asText());
        assertEquals(ClinicalNote.jsonSchema(json), request.at("/generationConfig/responseJsonSchema"));
    }

    @Test
    void geminiContentIsParsedAndThoughtPartsAreIgnored() throws Exception {
        JsonNode body = json.readTree("""
                {"modelVersion": "gemini-test-001",
                 "candidates": [{"finishReason": "STOP", "content": {"parts": [
                   {"thought": true, "text": "thinking..."},
                   {"text": "{\\"needs_checking\\": []}"}]}}]}
                """);
        NoteWriter.Draft draft = GeminiNoteWriter.parse(json, body, "configured");

        assertEquals("gemini-test-001", draft.model());
        assertTrue(draft.note().path("needs_checking").isArray());
    }

    @Test
    void geminiBlocksAndTruncationAreReportedSafely() throws Exception {
        JsonNode blocked = json.readTree("""
                {"promptFeedback": {"blockReason": "SAFETY"}}
                """);
        JsonNode truncated = json.readTree("""
                {"candidates": [{"finishReason": "MAX_TOKENS", "content": {"parts": [{"text": "{\\"subj"}]}}]}
                """);
        JsonNode stopped = json.readTree("""
                {"candidates": [{"finishReason": "SAFETY", "content": {"parts": []}}]}
                """);

        assertThrows(ScribeException.class, () -> GeminiNoteWriter.parse(json, blocked, "m"));
        assertThrows(ScribeException.class, () -> GeminiNoteWriter.parse(json, truncated, "m"));
        assertThrows(ScribeException.class, () -> GeminiNoteWriter.parse(json, stopped, "m"));
    }
}
