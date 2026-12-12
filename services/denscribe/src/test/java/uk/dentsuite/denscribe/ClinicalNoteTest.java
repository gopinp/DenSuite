package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClinicalNoteTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void schemaMeetsStrictStructuredOutputRules() {
        List<String> problems = new ArrayList<>();
        checkStrict(ClinicalNote.jsonSchema(json), "$", problems);
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** Strict mode requires every object to forbid extra keys and to list every property as required. */
    private static void checkStrict(JsonNode schema, String path, List<String> problems) {
        if ("object".equals(schema.path("type").asText())) {
            if (schema.path("additionalProperties").asBoolean(true)) {
                problems.add(path + " allows additional properties");
            }
            List<String> required = new ArrayList<>();
            schema.path("required").forEach(name -> required.add(name.asText()));
            schema.path("properties").fieldNames().forEachRemaining(name -> {
                if (!required.contains(name)) {
                    problems.add(path + "." + name + " is not required");
                }
                checkStrict(schema.path("properties").path(name), path + "." + name, problems);
            });
        }
        if (schema.has("items")) {
            checkStrict(schema.path("items"), path + "[]", problems);
        }
    }

    @Test
    void normaliseFillsMissingFieldsAndDropsUnknownKeys() throws Exception {
        JsonNode raw = json.readTree("""
                {"subjective": {"presenting_complaint": [{"text": "  Pain lower left. ", "sources": ["U2"]}],
                                "invented_field": [{"text": "x", "sources": []}]},
                 "extra_section": {}}
                """);
        ObjectNode note = ClinicalNote.normalise(json, raw, Set.of("U1", "U2"));

        assertEquals("Pain lower left.", note.at("/subjective/presenting_complaint/0/text").asText());
        assertFalse(note.path("subjective").has("invented_field"));
        assertFalse(note.has("extra_section"));
        ClinicalNote.SECTIONS.forEach((section, fields) -> fields.keySet().forEach(field ->
                assertTrue(note.path(section).path(field).isArray(), section + "." + field)));
        assertTrue(note.path(ClinicalNote.NEEDS_CHECKING).isArray());
    }

    @Test
    void normaliseDropsSourcesThatAreNotInTheTranscript() throws Exception {
        JsonNode raw = json.readTree("""
                {"assessment": {"diagnoses": [{"tooth": "36", "surfaces": ["D", "X", "d"], "text": "Caries.",
                                               "sources": ["U5", "U99", "U5"]}]}}
                """);
        ObjectNode note = ClinicalNote.normalise(json, raw, Set.of("U5"));
        JsonNode diagnosis = note.at("/assessment/diagnoses/0");

        assertEquals("[\"U5\"]", diagnosis.path("sources").toString());
        assertEquals("[\"D\"]", diagnosis.path("surfaces").toString());
    }

    @Test
    void invalidToothNotationIsKeptButFlagged() throws Exception {
        JsonNode raw = json.readTree("""
                {"objective": {"tooth_findings": [{"tooth": "19", "surfaces": [], "text": "Caries.", "sources": ["U1"]}]}}
                """);
        ObjectNode note = ClinicalNote.normalise(json, raw, Set.of("U1"));

        assertEquals("19", note.at("/objective/tooth_findings/0/tooth").asText());
        assertEquals(1, note.path(ClinicalNote.NEEDS_CHECKING).size());
        assertTrue(note.at("/needs_checking/0/text").asText().contains("not valid FDI"));
    }

    @Test
    void fdiNotation() {
        for (String tooth : List.of("", "11", "18", "36", "48", "51", "55", "85")) {
            assertTrue(ClinicalNote.validTooth(tooth), tooth);
        }
        for (String tooth : List.of("10", "19", "49", "56", "90", "3", "LL6", "136")) {
            assertFalse(ClinicalNote.validTooth(tooth), tooth);
        }
    }

    @Test
    void emptyStatementsAreRemoved() throws Exception {
        JsonNode raw = json.readTree("""
                {"plan": {"advice_given": [{"text": "   ", "sources": ["U1"]}, {"text": "Floss daily.", "sources": []}]}}
                """);
        ObjectNode note = ClinicalNote.normalise(json, raw, Set.of("U1"));

        assertEquals(1, note.at("/plan/advice_given").size());
        assertEquals("Floss daily.", note.at("/plan/advice_given/0/text").asText());
    }

    @Test
    void fakeNoteSurvivesNormalisationIntact() {
        List<Utterance> sample = FakeProviders.FakeTranscriber.SAMPLE;
        JsonNode draft = new FakeProviders.FakeNoteWriter(json).write(sample, Languages.orDefault(null)).note();
        Set<String> ids = Set.copyOf(sample.stream().map(Utterance::id).toList());

        assertEquals(draft, ClinicalNote.normalise(json, draft, ids));
    }

    @Test
    void transcriptForModelUsesIdsSpeakersAndTimes() {
        String text = ClinicalNote.transcriptForModel(List.of(
                new Utterance("U1", 0, 0.4, 2, "Hello."),
                new Utterance("U2", 1, 75.6, 80, "Hi.")));

        assertEquals("[U1] Speaker 1 (0:00): Hello.\n[U2] Speaker 2 (1:16): Hi.\n", text);
    }
}
