package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/** Drafts a note from a transcript. Output is normalised by {@link ClinicalNote#normalise} before it is stored. */
public interface NoteWriter {

    /** The note is written in UK English whatever language was spoken. */
    Draft write(List<Utterance> utterances, Languages.Language spokenLanguage);

    String name();

    record Draft(JsonNode note, String model) {
    }
}
