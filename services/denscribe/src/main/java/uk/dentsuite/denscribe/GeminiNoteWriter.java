package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/** Google Gemini API (generateContent) with a JSON schema for structured output. */
final class GeminiNoteWriter implements NoteWriter {
    private static final Logger LOG = Logger.getLogger(GeminiNoteWriter.class);

    private final HttpClient http;
    private final ObjectMapper json;
    private final String apiUrl;
    private final String apiKey;
    private final String model;

    GeminiNoteWriter(HttpClient http, ObjectMapper json, String apiUrl, String apiKey, String model) {
        this.http = http;
        this.json = json;
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public String name() {
        return "gemini";
    }

    @Override
    public Draft write(List<Utterance> utterances, Languages.Language spokenLanguage) {
        HttpResponse<String> response;
        try {
            URI uri = URI.create(apiUrl + "/v1beta/models/" + URLEncoder.encode(model, StandardCharsets.UTF_8)
                    + ":generateContent");
            response = http.send(HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofMinutes(3))
                            .header("x-goog-api-key", apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    json.writeValueAsString(request(utterances, spokenLanguage))))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new ScribeException("Note drafting service could not be reached. Try again.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ScribeException("Note drafting was interrupted. Try again.", exception);
        }
        if (response.statusCode() != 200) {
            LOG.errorf("Gemini returned HTTP %d: %s", response.statusCode(),
                    DeepgramTranscriber.abbreviate(response.body()));
            throw new ScribeException(switch (response.statusCode()) {
                case 400, 401, 403 -> response.body().contains("API_KEY")
                        ? "Note drafting service rejected the API key. Check GEMINI_API_KEY."
                        : "Note drafting failed. Try again.";
                case 404 -> "Note drafting model not found. Check GEMINI_MODEL.";
                case 429 -> "Note drafting usage limit reached. Wait a minute, then retry.";
                default -> "Note drafting failed. Try again.";
            });
        }
        try {
            return parse(json, json.readTree(response.body()), model);
        } catch (IOException exception) {
            throw new ScribeException("Note drafting returned an unreadable response. Try again.", exception);
        }
    }

    ObjectNode request(List<Utterance> utterances, Languages.Language spokenLanguage) {
        ObjectNode body = json.createObjectNode();
        body.putObject("systemInstruction").putArray("parts")
                .add(json.createObjectNode().put("text", ClinicalNote.SYSTEM_PROMPT));
        ObjectNode user = json.createObjectNode().put("role", "user");
        user.putArray("parts").add(json.createObjectNode().put("text",
                ClinicalNote.languageInstruction(spokenLanguage)
                        + "Transcript:\n" + ClinicalNote.transcriptForModel(utterances)));
        body.putArray("contents").add(user);
        ObjectNode config = body.putObject("generationConfig").put("responseMimeType", "application/json");
        config.set("responseJsonSchema", ClinicalNote.jsonSchema(json));
        return body;
    }

    static Draft parse(ObjectMapper json, JsonNode body, String configuredModel) throws IOException {
        String blocked = body.at("/promptFeedback/blockReason").asText("");
        if (!blocked.isEmpty()) {
            LOG.warnf("Gemini blocked the transcript: %s", blocked);
            throw new ScribeException("The note drafting service declined this transcript. Write this note manually.");
        }
        JsonNode candidate = body.path("candidates").path(0);
        String finish = candidate.path("finishReason").asText("");
        if ("MAX_TOKENS".equals(finish)) {
            throw new ScribeException("The appointment was too long to draft in one note.");
        }
        if (!finish.isEmpty() && !"STOP".equals(finish)) {
            LOG.warnf("Gemini stopped drafting: %s", finish);
            throw new ScribeException("The note drafting service declined this transcript. Write this note manually.");
        }
        StringBuilder content = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false)) {
                content.append(part.path("text").asText(""));
            }
        }
        if (content.toString().isBlank()) {
            throw new ScribeException("Note drafting returned an empty note. Try again.");
        }
        return new Draft(json.readTree(content.toString()), body.path("modelVersion").asText(configuredModel));
    }
}
