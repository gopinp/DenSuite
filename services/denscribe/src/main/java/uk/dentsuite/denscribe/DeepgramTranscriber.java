package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Deepgram pre-recorded transcription (POST /v1/listen) with diarisation and utterance grouping. */
final class DeepgramTranscriber implements Transcriber {
    private static final Logger LOG = Logger.getLogger(DeepgramTranscriber.class);

    /** Boosts recognition of dental vocabulary (keyterm prompting, Nova-3 models). */
    static final List<String> DENTAL_KEYTERMS = List.of(
            "caries", "mesial", "distal", "occlusal", "buccal", "lingual", "palatal", "incisal",
            "composite", "amalgam", "glass ionomer", "bitewing", "periapical", "radiograph", "OPG",
            "pulpitis", "periodontitis", "gingivitis", "BPE", "root canal", "extraction", "crown",
            "articaine", "lidocaine", "local anaesthetic", "fissure sealant", "fluoride varnish",
            "scale and polish", "denture", "abscess");

    private final HttpClient http;
    private final ObjectMapper json;
    private final String apiUrl;
    private final String apiKey;
    private final String englishModel;

    /** englishModel is used for English; other languages use {@link Languages#NON_ENGLISH_MODEL}. */
    DeepgramTranscriber(HttpClient http, ObjectMapper json, String apiUrl, String apiKey, String englishModel) {
        this.http = http;
        this.json = json;
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.englishModel = englishModel;
    }

    @Override
    public String name() {
        return "deepgram";
    }

    @Override
    public Result transcribe(byte[] audio, String contentType, Languages.Language language) {
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(apiUrl + "/v1/listen?" + query(language)))
                            .timeout(Duration.ofMinutes(5))
                            .header("Authorization", "Token " + apiKey)
                            .header("Content-Type", contentType)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(audio))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new ScribeException("Transcription service could not be reached. Try again.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ScribeException("Transcription was interrupted. Try again.", exception);
        }
        if (response.statusCode() != 200) {
            LOG.errorf("Deepgram returned HTTP %d: %s", response.statusCode(), abbreviate(response.body()));
            throw new ScribeException(response.statusCode() == 401 || response.statusCode() == 403
                    ? "Transcription service rejected the API key. Check DEEPGRAM_API_KEY."
                    : "Transcription failed. Try again.");
        }
        try {
            return parse(json.readTree(response.body()));
        } catch (IOException exception) {
            throw new ScribeException("Transcription returned an unreadable response. Try again.", exception);
        }
    }

    String query(Languages.Language language) {
        String model = language.english() ? englishModel : Languages.NON_ENGLISH_MODEL;
        StringBuilder query = new StringBuilder()
                .append("model=").append(encode(model))
                .append("&language=").append(encode(language.code()))
                .append("&diarize=true&smart_format=true&punctuate=true&utterances=true");
        // Key terms are English dental vocabulary; they would mislead other languages.
        if (language.english() && model.startsWith("nova-3")) {
            for (String term : DENTAL_KEYTERMS) {
                query.append("&keyterm=").append(encode(term));
            }
        }
        return query.toString();
    }

    static Result parse(JsonNode body) {
        List<Utterance> utterances = new ArrayList<>();
        for (JsonNode item : body.path("results").path("utterances")) {
            String text = item.path("transcript").asText("").strip();
            if (text.isEmpty()) {
                continue;
            }
            utterances.add(new Utterance(
                    "U" + (utterances.size() + 1),
                    item.path("speaker").asInt(0),
                    item.path("start").asDouble(0),
                    item.path("end").asDouble(0),
                    text));
        }
        JsonNode duration = body.path("metadata").path("duration");
        return new Result(utterances, duration.isNumber() ? duration.asDouble() : null);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static String abbreviate(String value) {
        return value == null || value.length() <= 300 ? value : value.substring(0, 300) + "…";
    }
}
