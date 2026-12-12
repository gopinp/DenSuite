package uk.dentsuite.denscribe;

import java.util.List;
import java.util.Optional;

/**
 * Languages a dentist can choose as the language spoken in the appointment. The note is always
 * written in UK English; the transcript stays in the spoken language so sources can be checked.
 *
 * English uses the configured Deepgram model (Nova-3 with dental key terms). Other languages use
 * Nova-2, which covers all of them. Check Deepgram's current language support before adding one,
 * and move a language to Nova-3 once Deepgram supports it there.
 */
public final class Languages {

    public record Language(String code, String label, boolean english) {
    }

    public static final String DEFAULT = "en-GB";
    static final String NON_ENGLISH_MODEL = "nova-2";

    public static final List<Language> ALL = List.of(
            new Language("en-GB", "English (UK)", true),
            new Language("en", "English (other accents)", true),
            new Language("pl", "Polish", false),
            new Language("ro", "Romanian", false),
            new Language("pt", "Portuguese", false),
            new Language("es", "Spanish", false),
            new Language("it", "Italian", false),
            new Language("fr", "French", false),
            new Language("de", "German", false),
            new Language("lt", "Lithuanian", false),
            new Language("lv", "Latvian", false),
            new Language("bg", "Bulgarian", false),
            new Language("uk", "Ukrainian", false),
            new Language("ru", "Russian", false),
            new Language("tr", "Turkish", false),
            new Language("el", "Greek", false),
            new Language("hu", "Hungarian", false),
            new Language("cs", "Czech", false),
            new Language("sk", "Slovak", false),
            new Language("nl", "Dutch", false),
            new Language("hi", "Hindi", false),
            new Language("zh", "Chinese (Mandarin, simplified)", false));

    private Languages() {
    }

    public static Optional<Language> find(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return ALL.stream().filter(language -> language.code().equals(code.trim())).findFirst();
    }

    public static Language orDefault(String code) {
        return find(code).orElseGet(() -> find(DEFAULT).orElseThrow());
    }
}
