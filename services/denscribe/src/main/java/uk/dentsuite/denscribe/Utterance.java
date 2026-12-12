package uk.dentsuite.denscribe;

/**
 * One speaker turn in a transcript. The id (U1, U2, ...) is what note statements cite as their source.
 * Speakers are numbered by the transcription service; roles (dentist, nurse, patient) are not assumed.
 */
public record Utterance(String id, int speaker, double start, double end, String text) {
}
