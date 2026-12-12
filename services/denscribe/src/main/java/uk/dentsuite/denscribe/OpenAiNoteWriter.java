package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** OpenAI Chat Completions with a strict JSON schema (structured outputs). */
final class OpenAiNoteWriter implements NoteWriter {
    private static final Logger LOG = Logger.getLogger(OpenAiNoteWriter.class);

    private final HttpClient http;
    private final ObjectMapper json;
    private final String apiUrl;
    private final String apiKey;
    private final String model;

    OpenAiNoteWriter(HttpClient http, ObjectMapper json, String apiUrl, String apiKey, String model) {
        this.http = http;
        this.json = json;
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public String name() {
        return "openai";
    }

    @Override
    public Draft write(List<Utterance> utterances, Languages.Language spokenLanguage) {
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(apiUrl + "/v1/chat/completions"))
                            .timeout(Duration.ofMinutes(3))
                            .header("Authorization", "Bearer " + apiKey)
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
            LOG.errorf("OpenAI returned HTTP %d: %s", response.statusCode(),
                    DeepgramTranscriber.abbreviate(response.body()));
            throw new ScribeException(response.statusCode() == 401 || response.statusCode() == 403
                    ? "Note drafting service rejected the API key. Check OPENAI_API_KEY."
                    : "Note drafting failed. Try again.");
        }
        try {
            return parse(json, json.readTree(response.body()));
        } catch (IOException exception) {
            throw new ScribeException("Note drafting returned an unreadable response. Try again.", exception);
        }
    }

    ObjectNode request(List<Utterance> utterances, Languages.Language spokenLanguage) {
        ObjectNode body = json.createObjectNode().put("model", model).put("store", false);
        body.putArray("messages")
                .add(json.createObjectNode().put("role", "system").put("content", ClinicalNote.SYSTEM_PROMPT))
                .add(json.createObjectNode().put("role", "user")
                        .put("content", ClinicalNote.languageInstruction(spokenLanguage)
                                + "Transcript:\n" + ClinicalNote.transcriptForModel(utterances)));
        ObjectNode schema = body.putObject("response_format").put("type", "json_schema").putObject("json_schema");
        schema.put("name", "dental_visit_note").put("strict", true);
        schema.set("schema", ClinicalNote.jsonSchema(json));
        return body;
    }

    static Draft parse(ObjectMapper json, JsonNode body) throws IOException {
        JsonNode choice = body.path("choices").path(0);
        JsonNode message = choice.path("message");
        if (message.hasNonNull("refusal")) {
            LOG.warnf("OpenAI declined to draft a note: %s", DeepgramTranscriber.abbreviate(message.path("refusal").asText()));
            throw new ScribeException("The note drafting service declined this transcript. Write this note manually.");
        }
        if ("length".equals(choice.path("finish_reason").asText())) {
            throw new ScribeException("The appointment was too long to draft in one note.");
        }
        String content = message.path("content").asText("");
        if (content.isBlank()) {
            throw new ScribeException("Note drafting returned an empty note. Try again.");
        }
        return new Draft(json.readTree(content), body.path("model").asText(null));
    }
}
