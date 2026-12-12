package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * Offline stand-ins so the whole flow (record, upload, draft, review, approve) runs locally
 * without API keys and without sending audio anywhere. The audio itself is ignored.
 */
final class FakeProviders {
    private FakeProviders() {
    }

    static final class FakeTranscriber implements Transcriber {
        static final List<Utterance> SAMPLE = List.of(
                new Utterance("U1", 0, 0.0, 4.1, "Hello, come on in and take a seat. What's brought you in today?"),
                new Utterance("U2", 1, 4.6, 10.2, "I've had a sharp pain on the lower left when I drink anything cold, for about two weeks."),
                new Utterance("U3", 0, 10.8, 14.0, "Any changes to your medical history or medicines since we last saw you?"),
                new Utterance("U4", 1, 14.3, 15.5, "No, nothing's changed."),
                new Utterance("U5", 0, 16.0, 24.7, "Looking at the lower left, there's a cavity on the distal of the lower left six. Can you note distal caries on three six, please?"),
                new Utterance("U6", 2, 25.0, 27.1, "Noted, distal caries on thirty-six."),
                new Utterance("U7", 0, 27.6, 44.9, "The bitewing shows it's into dentine but clear of the nerve. I'd recommend a white composite filling. The alternative is an amalgam filling, or leaving it, which risks it getting bigger and needing a root canal. Are you happy to go ahead with the white filling?"),
                new Utterance("U8", 1, 45.3, 47.0, "Yes, the white one please."),
                new Utterance("U9", 0, 47.5, 54.2, "Great. We'll book you in for that next week. Keep using a fluoride toothpaste and spit, don't rinse."));

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public Result transcribe(byte[] audio, String contentType, Languages.Language language) {
            return new Result(SAMPLE, 54.2);
        }
    }

    /** Produces a fixed note that matches {@link FakeTranscriber#SAMPLE}; useful only for exercising the UI. */
    static final class FakeNoteWriter implements NoteWriter {
        private final ObjectMapper json;

        FakeNoteWriter(ObjectMapper json) {
            this.json = json;
        }

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public Draft write(List<Utterance> utterances, Languages.Language spokenLanguage) {
            ObjectNode note = json.createObjectNode();
            ObjectNode subjective = note.putObject("subjective");
            statement(subjective.putArray("presenting_complaint"),
                    "Sharp pain lower left on cold drinks for about two weeks.", "U2");
            subjective.putArray("history");
            statement(subjective.putArray("medical_history_updates"), "No changes to medical history or medicines.", "U3", "U4");

            ObjectNode objective = note.putObject("objective");
            objective.putArray("extraoral");
            statement(objective.putArray("intraoral"), "Bitewing: caries into dentine, clear of the pulp.", "U7");
            tooth(objective.putArray("tooth_findings"), "36", List.of("D"), "Caries.", "U5", "U6");

            ObjectNode assessment = note.putObject("assessment");
            tooth(assessment.putArray("diagnoses"), "36", List.of("D"), "Dentine caries.", "U5", "U7");

            ObjectNode treatment = note.putObject("treatment_provided");
            treatment.putArray("procedures");
            treatment.putArray("local_anaesthetic");

            ObjectNode plan = note.putObject("plan");
            statement(plan.putArray("options_discussed"),
                    "Composite filling recommended; amalgam filling and no treatment (risk of progression, possible root canal treatment) discussed.", "U7");
            statement(plan.putArray("consent"), "Patient chose composite filling.", "U8");
            statement(plan.putArray("treatment_plan"), "Composite restoration 36 D.", "U7", "U8");
            statement(plan.putArray("advice_given"), "Fluoride toothpaste; spit, don't rinse.", "U9");
            statement(plan.putArray("next_visit"), "Book next week for the filling.", "U9");

            statement(note.putArray(ClinicalNote.NEEDS_CHECKING),
                    "Drafted by the offline test writer, not a language model. This note does not reflect the recording.");
            return new Draft(note, "fake");
        }

        private void statement(ArrayNode array, String text, String... sources) {
            ObjectNode item = array.addObject().put("text", text);
            ArrayNode cited = item.putArray("sources");
            for (String source : sources) {
                cited.add(source);
            }
        }

        private void tooth(ArrayNode array, String tooth, List<String> surfaces, String text, String... sources) {
            ObjectNode item = array.addObject().put("tooth", tooth);
            ArrayNode surfaceArray = item.putArray("surfaces");
            surfaces.forEach(surfaceArray::add);
            item.put("text", text);
            ArrayNode cited = item.putArray("sources");
            for (String source : sources) {
                cited.add(source);
            }
        }
    }
}
