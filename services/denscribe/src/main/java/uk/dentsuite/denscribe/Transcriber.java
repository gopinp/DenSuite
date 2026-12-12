package uk.dentsuite.denscribe;

import java.util.List;

/** Speech-to-text with speaker separation. */
public interface Transcriber {

    Result transcribe(byte[] audio, String contentType, Languages.Language language);

    String name();

    record Result(List<Utterance> utterances, Double durationSeconds) {
    }
}
