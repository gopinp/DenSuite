package uk.dentsuite.denscribe;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Asks Den Staff, with the caller's own token, whether they are a dentist at a practice.
 * Den Staff owns accounts and job roles; Den Scribe keeps no copy of them.
 */
@ApplicationScoped
public class StaffAccessClient {
    private static final Logger LOG = Logger.getLogger(StaffAccessClient.class);

    @ConfigProperty(name = "denscribe.staff-api-url")
    String staffApiUrl;

    @Inject
    ObjectMapper json;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public Access requireScribeAccess(String rawToken, String practiceId) {
        if (rawToken == null || rawToken.isBlank()) {
            throw failure(Response.Status.UNAUTHORIZED, "Sign in to continue.");
        }
        String url = staffApiUrl.replaceAll("/+$", "") + "/api/v1/accounts/me/clinical-access?practiceId="
                + URLEncoder.encode(practiceId == null ? "" : practiceId, StandardCharsets.UTF_8);
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(10))
                            .header("Authorization", "Bearer " + rawToken)
                            .header("Accept", MediaType.APPLICATION_JSON)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            LOG.error("Den Staff could not be reached to check clinical access.", exception);
            throw failure(Response.Status.SERVICE_UNAVAILABLE, "Access could not be checked. Try again shortly.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw failure(Response.Status.SERVICE_UNAVAILABLE, "Access could not be checked. Try again shortly.");
        }

        if (response.statusCode() == 401) {
            throw failure(Response.Status.UNAUTHORIZED, "Sign in to continue.");
        }
        if (response.statusCode() == 400) {
            throw failure(Response.Status.BAD_REQUEST, "Choose a valid practice.");
        }
        if (response.statusCode() == 403) {
            throw failure(Response.Status.FORBIDDEN, "Your Den Suite account could not be found.");
        }
        if (response.statusCode() != 200) {
            LOG.errorf("Den Staff clinical access check returned HTTP %d.", response.statusCode());
            throw failure(Response.Status.SERVICE_UNAVAILABLE, "Access could not be checked. Try again shortly.");
        }

        try {
            JsonNode body = json.readTree(response.body());
            Access access = new Access(
                    body.path("accountId").asText(null),
                    body.path("practiceId").asText(null),
                    body.path("canUseScribe").asBoolean(false));
            if (!access.canUseScribe() || access.accountId() == null || access.practiceId() == null) {
                throw failure(Response.Status.FORBIDDEN,
                        "Den Scribe is available to dentists working at this practice.");
            }
            return access;
        } catch (IOException exception) {
            LOG.error("Den Staff returned an unreadable clinical access response.", exception);
            throw failure(Response.Status.SERVICE_UNAVAILABLE, "Access could not be checked. Try again shortly.");
        }
    }

    static WebApplicationException failure(Response.Status status, String message) {
        return new WebApplicationException(Response.status(status)
                .type(MediaType.APPLICATION_JSON)
                .entity(new ErrorResponse(message))
                .build());
    }

    public record Access(String accountId, String practiceId, boolean canUseScribe) {
    }

    public record ErrorResponse(String message) {
    }
}
