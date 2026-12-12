package uk.dentsuite.denscribe;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import java.util.List;

/**
 * What the page needs before recording: the languages a dentist can choose, and which providers
 * are active, so a test setup ("fake") is never mistaken for a real transcript.
 */
@Path("/api/v1/scribe/config")
@Produces(MediaType.APPLICATION_JSON)
public class ScribeConfigResource {

    @Inject
    Providers providers;

    @GET
    public ScribeConfig config() {
        return new ScribeConfig(
                Languages.DEFAULT,
                Languages.ALL.stream().map(language -> new LanguageOption(language.code(), language.label())).toList(),
                providers.transcriptionMode(),
                providers.notesMode());
    }

    public record LanguageOption(String code, String label) {
    }

    public record ScribeConfig(String defaultLanguage, List<LanguageOption> languages,
                               String transcriptionProvider, String notesProvider) {
    }
}
