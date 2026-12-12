package uk.dentsuite.dentstaff;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Tells other Den Suite services (Den Scribe) who the signed-in user is and whether they may
 * work with clinical records at a practice. Den Scribe forwards the user's own bearer token here,
 * so this only ever describes the caller.
 */
@Path("/api/v1/accounts/me/clinical-access")
@Produces(MediaType.APPLICATION_JSON)
public class ClinicalAccessResource {
    private static final Logger LOG = Logger.getLogger(ClinicalAccessResource.class);

    @Inject
    DataSource dataSource;

    @Inject
    JsonWebToken accessToken;

    @GET
    public Response clinicalAccess(@QueryParam("practiceId") String practiceIdValue) {
        String subject = accessToken.getSubject();
        if (subject == null || subject.isBlank()) {
            return error(Response.Status.UNAUTHORIZED, "Sign in to continue.");
        }
        try (Connection connection = dataSource.getConnection()) {
            UUID accountId;
            UUID groupId;
            UUID homePracticeId;
            String accountType;
            String jobRole;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id, practice_group_id, practice_id, account_type, job_role "
                            + "FROM accounts WHERE keycloak_user_id = ?")) {
                statement.setString(1, subject);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        return error(Response.Status.FORBIDDEN, "Your Den Suite account could not be found.");
                    }
                    accountId = result.getObject("id", UUID.class);
                    groupId = result.getObject("practice_group_id", UUID.class);
                    homePracticeId = result.getObject("practice_id", UUID.class);
                    accountType = result.getString("account_type");
                    jobRole = result.getString("job_role");
                }
            }

            UUID practiceId;
            if (practiceIdValue == null || practiceIdValue.isBlank()) {
                practiceId = homePracticeId;
            } else {
                try {
                    practiceId = UUID.fromString(practiceIdValue.trim());
                } catch (IllegalArgumentException exception) {
                    return error(Response.Status.BAD_REQUEST, "Choose a valid practice.");
                }
            }

            boolean inPractice = practiceId != null && ("EMPLOYER".equals(accountType)
                    ? practiceBelongsToGroup(connection, practiceId, groupId)
                    : practiceId.equals(homePracticeId));
            boolean canUseScribe = inPractice && "DENTIST".equals(jobRole);

            return Response.ok(new ClinicalAccess(
                    accountId.toString(),
                    practiceId == null ? null : practiceId.toString(),
                    jobRole,
                    inPractice,
                    canUseScribe)).build();
        } catch (SQLException exception) {
            LOG.error("Could not check clinical access for the signed-in account.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Access could not be checked.");
        }
    }

    private static boolean practiceBelongsToGroup(Connection connection, UUID practiceId, UUID groupId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM practices WHERE id = ? AND practice_group_id = ?")) {
            statement.setObject(1, practiceId);
            statement.setObject(2, groupId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).entity(new ErrorResponse(message)).build();
    }

    public record ClinicalAccess(
            String accountId, String practiceId, String jobRole, boolean memberOfPractice, boolean canUseScribe) {
    }

    public record ErrorResponse(String message) {
    }
}
