package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The structure of a Den Scribe note (UK general dental practice, FDI tooth notation).
 *
 * Every entry is either a statement {text, sources} or a tooth entry {tooth, surfaces, text, sources}.
 * "sources" lists the transcript utterance ids (U1, U2, ...) that support the entry. An empty list
 * for a field means "not stated". The same definition produces the model's JSON schema and checks
 * whatever comes back, from the model or from the dentist's edits.
 */
public final class ClinicalNote {

    enum Kind { STATEMENT, TOOTH }

    /** Section -> field -> kind. Order here is the order shown to the dentist. */
    static final Map<String, Map<String, Kind>> SECTIONS = new LinkedHashMap<>();
    static final String NEEDS_CHECKING = "needs_checking";

    static {
        SECTIONS.put("subjective", fields(
                "presenting_complaint", Kind.STATEMENT,
                "history", Kind.STATEMENT,
                "medical_history_updates", Kind.STATEMENT));
        SECTIONS.put("objective", fields(
                "extraoral", Kind.STATEMENT,
                "intraoral", Kind.STATEMENT,
                "tooth_findings", Kind.TOOTH));
        SECTIONS.put("assessment", fields(
                "diagnoses", Kind.TOOTH));
        SECTIONS.put("treatment_provided", fields(
                "procedures", Kind.TOOTH,
                "local_anaesthetic", Kind.STATEMENT));
        SECTIONS.put("plan", fields(
                "options_discussed", Kind.STATEMENT,
                "consent", Kind.STATEMENT,
                "treatment_plan", Kind.STATEMENT,
                "advice_given", Kind.STATEMENT,
                "next_visit", Kind.STATEMENT));
    }

    /** Mesial, distal, occlusal, buccal, lingual, palatal, incisal. */
    static final List<String> SURFACES = List.of("M", "D", "O", "B", "L", "P", "I");

    /** FDI: permanent 11-18 ... 41-48, deciduous 51-55 ... 81-85. */
    private static final Pattern FDI_TOOTH = Pattern.compile("[1-4][1-8]|[5-8][1-5]");
    private static final int MAX_TEXT = 2000;
    private static final int MAX_ITEMS_PER_FIELD = 60;

    static final String SYSTEM_PROMPT = """
            You draft clinical notes for UK general dental practice from a transcript of an appointment.
            A dentist will review, edit and approve your draft before it is used.

            The transcript is a list of utterances. Each line starts with an id in square brackets, then
            the speaker number and the time. Speaker numbers come from automatic speaker separation:
            work out from context who is the dentist, the dental nurse and the patient, and do not
            treat a speaker's role as certain.

            Rules:
            - Record only what was said in the transcript. Do not add findings, diagnoses, treatment,
              doses, materials or advice that were not stated. Do not fill gaps with typical practice.
            - Cite every entry: "sources" must list the id(s) of the utterance(s) it comes from.
            - When nothing was said for a field, return an empty array for it.
            - Use FDI two-digit tooth notation (e.g. "lower left six" is 36, "upper right one" is 11,
              deciduous "lower left E" is 75). Use "" for tooth when an entry is not about one tooth.
            - Surfaces use M, D, O, B, L, P (palatal) and I (incisal).
            - Use UK spelling and UK dental terms (e.g. "local anaesthetic", "scale and polish", "BPE").
            - Record options discussed, risks and benefits explained and the patient's consent when they
              were stated. Do not state that consent was given unless the patient agreed in the transcript.
            - Put anything unclear, inaudible, contradictory or that the dentist should confirm (for
              example a tooth number you are unsure of) in "needs_checking", citing the utterances.
            - Write concise clinical statements, not a story of the conversation. Leave out small talk.
            """;

    private ClinicalNote() {
    }

    private static Map<String, Kind> fields(Object... pairs) {
        Map<String, Kind> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], (Kind) pairs[i + 1]);
        }
        return result;
    }

    /** JSON schema in the strict subset used by OpenAI structured outputs. */
    public static ObjectNode jsonSchema(ObjectMapper json) {
        ObjectNode root = object(json);
        ObjectNode properties = (ObjectNode) root.get("properties");
        ArrayNode required = (ArrayNode) root.get("required");
        SECTIONS.forEach((section, sectionFields) -> {
            ObjectNode sectionSchema = object(json);
            sectionFields.forEach((field, kind) -> {
                ObjectNode array = json.createObjectNode().put("type", "array");
                array.set("items", kind == Kind.TOOTH ? toothSchema(json) : statementSchema(json));
                ((ObjectNode) sectionSchema.get("properties")).set(field, array);
                ((ArrayNode) sectionSchema.get("required")).add(field);
            });
            properties.set(section, sectionSchema);
            required.add(section);
        });
        ObjectNode needsChecking = json.createObjectNode().put("type", "array");
        needsChecking.set("items", statementSchema(json));
        properties.set(NEEDS_CHECKING, needsChecking);
        required.add(NEEDS_CHECKING);
        return root;
    }

    private static ObjectNode object(ObjectMapper json) {
        ObjectNode node = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        node.putObject("properties");
        node.putArray("required");
        return node;
    }

    private static ObjectNode statementSchema(ObjectMapper json) {
        ObjectNode node = object(json);
        ObjectNode properties = (ObjectNode) node.get("properties");
        properties.putObject("text").put("type", "string");
        properties.set("sources", stringArray(json));
        ((ArrayNode) node.get("required")).add("text").add("sources");
        return node;
    }

    private static ObjectNode toothSchema(ObjectMapper json) {
        ObjectNode node = object(json);
        ObjectNode properties = (ObjectNode) node.get("properties");
        properties.putObject("tooth").put("type", "string");
        ObjectNode surfaces = json.createObjectNode().put("type", "array");
        ArrayNode allowed = surfaces.putObject("items").put("type", "string").putArray("enum");
        SURFACES.forEach(allowed::add);
        properties.set("surfaces", surfaces);
        properties.putObject("text").put("type", "string");
        properties.set("sources", stringArray(json));
        ((ArrayNode) node.get("required")).add("tooth").add("surfaces").add("text").add("sources");
        return node;
    }

    private static ObjectNode stringArray(ObjectMapper json) {
        ObjectNode node = json.createObjectNode().put("type", "array");
        node.putObject("items").put("type", "string");
        return node;
    }

    /** Tells the model which language was spoken. Empty for English. */
    public static String languageInstruction(Languages.Language spoken) {
        if (spoken.english()) {
            return "";
        }
        return "The appointment was conducted in " + spoken.label() + ", and the transcript is in "
                + spoken.label() + ". Write every note entry in UK English, translating faithfully. "
                + "Do not translate tooth numbers, drug names or doses loosely. When the meaning of a "
                + "clinical term, symptom, medicine or the patient's consent is uncertain in translation, "
                + "add an entry to needs_checking quoting the original words and citing the utterance.\n\n";
    }

    /** Renders the transcript the way the model sees it. */
    public static String transcriptForModel(List<Utterance> utterances) {
        StringBuilder text = new StringBuilder();
        for (Utterance utterance : utterances) {
            long seconds = Math.round(utterance.start());
            text.append('[').append(utterance.id()).append("] Speaker ").append(utterance.speaker() + 1)
                    .append(" (").append(seconds / 60).append(':').append(String.format("%02d", seconds % 60))
                    .append("): ").append(utterance.text()).append('\n');
        }
        return text.toString();
    }

    /**
     * Rebuilds a note into the exact expected shape: unknown keys dropped, text trimmed and capped,
     * sources limited to utterances that exist, surfaces limited to the allowed set. Tooth numbers that
     * are not valid FDI notation are kept but flagged in needs_checking. Used for model output and for
     * the dentist's edits alike.
     */
    public static ObjectNode normalise(ObjectMapper json, JsonNode input, Set<String> utteranceIds) {
        JsonNode source = input == null || !input.isObject() ? json.createObjectNode() : input;
        ObjectNode note = json.createObjectNode();
        ArrayNode flags = json.createArrayNode();

        SECTIONS.forEach((section, sectionFields) -> {
            ObjectNode out = note.putObject(section);
            JsonNode in = source.path(section);
            sectionFields.forEach((field, kind) -> {
                ArrayNode items = out.putArray(field);
                for (JsonNode item : iterable(in.path(field))) {
                    if (items.size() >= MAX_ITEMS_PER_FIELD) {
                        break;
                    }
                    ObjectNode clean = kind == Kind.TOOTH
                            ? cleanTooth(json, item, utteranceIds, flags)
                            : cleanStatement(json, item, utteranceIds);
                    if (clean != null) {
                        items.add(clean);
                    }
                }
            });
        });

        ArrayNode needsChecking = note.putArray(NEEDS_CHECKING);
        for (JsonNode item : iterable(source.path(NEEDS_CHECKING))) {
            if (needsChecking.size() >= MAX_ITEMS_PER_FIELD) {
                break;
            }
            ObjectNode clean = cleanStatement(json, item, utteranceIds);
            if (clean != null) {
                needsChecking.add(clean);
            }
        }
        for (JsonNode flag : flags) {
            boolean alreadyListed = false;
            for (JsonNode existing : needsChecking) {
                if (existing.path("text").asText().equals(flag.path("text").asText())) {
                    alreadyListed = true;
                    break;
                }
            }
            if (!alreadyListed) {
                needsChecking.add(flag);
            }
        }
        return note;
    }

    /** True when a tooth value is valid FDI notation, or blank (not about a single tooth). */
    public static boolean validTooth(String tooth) {
        return tooth.isEmpty() || FDI_TOOTH.matcher(tooth).matches();
    }

    private static ObjectNode cleanStatement(ObjectMapper json, JsonNode item, Set<String> utteranceIds) {
        String text = text(item.path("text"));
        if (text.isEmpty()) {
            return null;
        }
        ObjectNode clean = json.createObjectNode().put("text", text);
        clean.set("sources", sources(json, item.path("sources"), utteranceIds));
        return clean;
    }

    private static ObjectNode cleanTooth(ObjectMapper json, JsonNode item, Set<String> utteranceIds, ArrayNode flags) {
        String text = text(item.path("text"));
        if (text.isEmpty()) {
            return null;
        }
        String tooth = item.path("tooth").isTextual() ? item.path("tooth").asText().trim() : "";
        if (tooth.length() > 10) {
            tooth = tooth.substring(0, 10);
        }
        Set<String> surfaces = new LinkedHashSet<>();
        for (JsonNode surface : iterable(item.path("surfaces"))) {
            String value = surface.asText("").trim().toUpperCase();
            if (SURFACES.contains(value)) {
                surfaces.add(value);
            }
        }
        ObjectNode clean = json.createObjectNode().put("tooth", tooth);
        ArrayNode surfaceArray = clean.putArray("surfaces");
        surfaces.forEach(surfaceArray::add);
        clean.put("text", text);
        ArrayNode cited = sources(json, item.path("sources"), utteranceIds);
        clean.set("sources", cited);
        if (!validTooth(tooth)) {
            ObjectNode flag = json.createObjectNode()
                    .put("text", "Tooth \"" + tooth + "\" is not valid FDI notation. Check: " + text);
            flag.set("sources", cited.deepCopy());
            flags.add(flag);
        }
        return clean;
    }

    private static ArrayNode sources(ObjectMapper json, JsonNode value, Set<String> utteranceIds) {
        Set<String> kept = new LinkedHashSet<>();
        for (JsonNode source : iterable(value)) {
            String id = source.asText("").trim();
            if (utteranceIds.contains(id)) {
                kept.add(id);
            }
        }
        ArrayNode result = json.createArrayNode();
        kept.forEach(result::add);
        return result;
    }

    private static String text(JsonNode value) {
        if (!value.isTextual()) {
            return "";
        }
        String text = value.asText().strip();
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
    }

    private static Iterable<JsonNode> iterable(JsonNode value) {
        return value != null && value.isArray() ? value : List.of();
    }
}
