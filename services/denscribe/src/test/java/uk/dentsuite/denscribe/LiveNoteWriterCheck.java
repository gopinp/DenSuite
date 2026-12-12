package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Sends the fixed sample transcript to a real note provider. Skipped unless LIVE_NOTES_PROVIDER is set, e.g.
 * LIVE_NOTES_PROVIDER=gemini GEMINI_API_KEY=... GEMINI_MODEL=... mvn -pl denscribe test -Dtest=LiveNoteWriterCheck
 * Uses only the made-up sample transcript, never patient data.
 */
@EnabledIfEnvironmentVariable(named = "LIVE_NOTES_PROVIDER", matches = "openai|gemini")
class LiveNoteWriterCheck {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void sampleTranscriptProducesAValidNote() {
        HttpClient http = HttpClient.newHttpClient();
        NoteWriter writer = switch (System.getenv("LIVE_NOTES_PROVIDER")) {
            case "openai" -> new OpenAiNoteWriter(http, json, "https://api.openai.com",
                    System.getenv("OPENAI_API_KEY"), System.getenv("OPENAI_MODEL"));
            default -> new GeminiNoteWriter(http, json, "https://generativelanguage.googleapis.com",
                    System.getenv("GEMINI_API_KEY"), System.getenv("GEMINI_MODEL"));
        };
        List<Utterance> transcript = FakeProviders.FakeTranscriber.SAMPLE;
        Set<String> ids = transcript.stream().map(Utterance::id).collect(Collectors.toSet());

        long started = System.currentTimeMillis();
        NoteWriter.Draft draft = writer.write(transcript, Languages.orDefault("en-GB"));
        JsonNode note = ClinicalNote.normalise(json, draft.note(), ids);

        System.out.printf("%n=== %s (%s) in %d ms ===%n%s%n", writer.name(), draft.model(),
                System.currentTimeMillis() - started, note.toPrettyString());
        assertFalse(note.at("/subjective/presenting_complaint").isEmpty(), "presenting complaint should be filled");
    }
}
