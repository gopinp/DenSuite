package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/** Chooses the transcription and note providers from configuration ("fake", "deepgram", "openai", "gemini"). */
@ApplicationScoped
public class Providers {
    private static final Logger LOG = Logger.getLogger(Providers.class);

    @Inject
    ObjectMapper json;

    @ConfigProperty(name = "denscribe.transcription.provider")
    String transcriptionProvider;
    @ConfigProperty(name = "denscribe.deepgram.api-url")
    String deepgramUrl;
    @ConfigProperty(name = "denscribe.deepgram.api-key")
    Optional<String> deepgramKey;
    @ConfigProperty(name = "denscribe.deepgram.model")
    String deepgramModel;

    @ConfigProperty(name = "denscribe.notes.provider")
    String notesProvider;
    @ConfigProperty(name = "denscribe.openai.api-url")
    String openAiUrl;
    @ConfigProperty(name = "denscribe.openai.api-key")
    Optional<String> openAiKey;
    @ConfigProperty(name = "denscribe.openai.model")
    Optional<String> openAiModel;
    @ConfigProperty(name = "denscribe.gemini.api-url")
    String geminiUrl;
    @ConfigProperty(name = "denscribe.gemini.api-key")
    Optional<String> geminiKey;
    @ConfigProperty(name = "denscribe.gemini.model")
    Optional<String> geminiModel;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    void logConfiguration(@Observes StartupEvent event) {
        LOG.infof("Den Scribe providers: transcription=%s, notes=%s",
                transcriptionProvider.toLowerCase(Locale.ROOT), notesProvider.toLowerCase(Locale.ROOT));
    }

    /** Configured transcription provider name, e.g. "fake" or "deepgram". */
    public String transcriptionMode() {
        return transcriptionProvider.trim().toLowerCase(Locale.ROOT);
    }

    /** Configured notes provider name, e.g. "fake", "openai" or "gemini". */
    public String notesMode() {
        return notesProvider.trim().toLowerCase(Locale.ROOT);
    }

    public Transcriber transcriber() {
        return switch (transcriptionProvider.trim().toLowerCase(Locale.ROOT)) {
            case "fake" -> new FakeProviders.FakeTranscriber();
            case "deepgram" -> new DeepgramTranscriber(http, json, deepgramUrl,
                    required(deepgramKey, "DEEPGRAM_API_KEY"), deepgramModel);
            default -> throw new ScribeException("Den Scribe is not configured: unknown transcription provider \""
                    + transcriptionProvider + "\".");
        };
    }

    public NoteWriter noteWriter() {
        return switch (notesProvider.trim().toLowerCase(Locale.ROOT)) {
            case "fake" -> new FakeProviders.FakeNoteWriter(json);
            case "openai" -> new OpenAiNoteWriter(http, json, openAiUrl,
                    required(openAiKey, "OPENAI_API_KEY"), required(openAiModel, "OPENAI_MODEL"));
            case "gemini" -> new GeminiNoteWriter(http, json, geminiUrl,
                    required(geminiKey, "GEMINI_API_KEY"), required(geminiModel, "GEMINI_MODEL"));
            default -> throw new ScribeException("Den Scribe is not configured: unknown notes provider \""
                    + notesProvider + "\".");
        };
    }

    private static String required(Optional<String> value, String variable) {
        String text = value.map(String::trim).orElse("");
        if (text.isEmpty()) {
            throw new ScribeException("Den Scribe is not configured: " + variable + " is missing.");
        }
        return text;
    }
}
