package uk.dentsuite.dentstaff;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
@Path("/api/v1/overtime")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER", "EMPLOYEE"})
public class OvertimeResource {
    private static final Logger LOG = Logger.getLogger(OvertimeResource.class);
    @Inject DataSource dataSource;
    @Inject SecurityIdentity identity;
    @Inject JsonWebToken token;

    @GET
    public Response list(@QueryParam("practiceId") String practiceId) {
        try (Connection connection = dataSource.getConnection()) {
            Account account = account(connection);
            if (account == null) return error(Response.Status.FORBIDDEN, "Your account could not be found.");
            boolean manager = canManage();
            UUID selected = account.practiceId();
            if (manager && practiceId != null && !practiceId.isBlank()) {
                try {
                    selected = UUID.fromString(practiceId);
                } catch (IllegalArgumentException ex) {
                    return error(Response.Status.BAD_REQUEST, "Choose a valid practice.");
                }
            }
            if (selected == null || (!identity.hasRole("EMPLOYER") && !selected.equals(account.practiceId()))) {
                return error(Response.Status.FORBIDDEN, "You cannot access that practice.");
            }
            String sql = """
                    SELECT o.id, o.account_id, a.username, o.worked_date, o.hours, o.compensation,
                           o.notes, o.status, o.submitted_at, o.reviewed_at,
                           (o.account_id <> ? AND a.account_type <> 'EMPLOYER'
                             AND (? OR (o.practice_id = ? AND a.job_role IS DISTINCT FROM 'PRACTICE_MANAGER'))) AS can_review
                    FROM overtime_entries o JOIN accounts a ON a.id = o.account_id
                    WHERE o.practice_group_id = ? AND o.practice_id = ?
                      AND (? OR o.account_id = ?)
                    ORDER BY o.worked_date DESC, o.submitted_at DESC
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, account.id());
                statement.setBoolean(2, identity.hasRole("EMPLOYER"));
                statement.setObject(3, account.practiceId());
                statement.setObject(4, account.groupId());
                statement.setObject(5, selected);
                statement.setBoolean(6, manager);
                statement.setObject(7, account.id());
                try (ResultSet rs = statement.executeQuery()) {
                    List<Entry> entries = new ArrayList<>();
                    while (rs.next()) {
                        entries.add(new Entry(rs.getString("id"), rs.getString("account_id"), rs.getString("username"),
                                rs.getDate("worked_date").toString(), rs.getBigDecimal("hours"),
                                rs.getString("compensation"), rs.getString("notes"), rs.getString("status"),
                                rs.getTimestamp("submitted_at").toInstant().toString(),
                                rs.getTimestamp("reviewed_at") == null ? null : rs.getTimestamp("reviewed_at").toInstant().toString(),
                                manager && rs.getBoolean("can_review")));
                    }
                    return Response.ok(entries).build();
                }
            }
        } catch (SQLException ex) {
            LOG.error("Could not load overtime entries.", ex);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Overtime entries could not be loaded.");
        }
    }

    @POST
    public Response create(CreateEntry request) {
        if (request == null || request.workedDate() == null || request.hours() == null
                || request.hours().compareTo(BigDecimal.ZERO) <= 0
                || request.hours().compareTo(BigDecimal.valueOf(24)) > 0
                || request.hours().stripTrailingZeros().scale() > 2
                || !("PAY".equals(request.compensation()) || "TOIL".equals(request.compensation()))
                || (request.notes() != null && request.notes().length() > 1000)) {
            return error(Response.Status.BAD_REQUEST, "Enter valid overtime details and up to 24 hours.");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(request.workedDate());
        } catch (DateTimeParseException ex) {
            return error(Response.Status.BAD_REQUEST, "Enter a valid date worked.");
        }
        if (date.isAfter(LocalDate.now(java.time.ZoneId.of("Europe/London")))) {
            return error(Response.Status.BAD_REQUEST, "Overtime must already have been worked.");
        }
        try (Connection connection = dataSource.getConnection()) {
            Account account = account(connection);
            if (account == null || account.practiceId() == null || account.groupId() == null) {
                return error(Response.Status.FORBIDDEN, "Your account is not linked to a practice.");
            }
            UUID id = UUID.randomUUID();
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO overtime_entries (id, account_id, practice_group_id, practice_id, worked_date, hours, compensation, notes) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                statement.setObject(1, id);
                statement.setObject(2, account.id());
                statement.setObject(3, account.groupId());
                statement.setObject(4, account.practiceId());
                statement.setDate(5, java.sql.Date.valueOf(date));
                statement.setBigDecimal(6, request.hours());
                statement.setString(7, request.compensation());
                statement.setString(8, request.notes());
                statement.executeUpdate();
            }
            return Response.status(Response.Status.CREATED).entity(Map.of("id", id.toString(), "status", "PENDING")).build();
        } catch (SQLException ex) {
            LOG.error("Could not record overtime.", ex);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Overtime could not be recorded.");
        }
    }

    @PUT
    @Path("/{id}/decision")
    public Response decide(@PathParam("id") String idValue, Decision decision) {
        if (!canManage()) return error(Response.Status.FORBIDDEN, "Only managers and owners can review overtime.");
        if (decision == null || !("APPROVED".equals(decision.status()) || "REJECTED".equals(decision.status()))) {
            return error(Response.Status.BAD_REQUEST, "Choose approve or reject.");
        }
        UUID id;
        try {
            id = UUID.fromString(idValue);
        } catch (IllegalArgumentException ex) {
            return error(Response.Status.BAD_REQUEST, "Choose a valid overtime entry.");
        }
        try (Connection connection = dataSource.getConnection()) {
            Account reviewer = account(connection);
            if (reviewer == null) return error(Response.Status.FORBIDDEN, "Your account could not be found.");
            String sql = """
                    UPDATE overtime_entries o SET status = ?, reviewed_by = ?, reviewed_at = CURRENT_TIMESTAMP
                    FROM accounts employee
                    WHERE o.id = ? AND employee.id = o.account_id AND o.practice_group_id = ?
                      AND o.status = 'PENDING' AND o.account_id <> ?
                      AND employee.account_type <> 'EMPLOYER'
                      AND (? OR (o.practice_id = ? AND employee.job_role IS DISTINCT FROM 'PRACTICE_MANAGER'))
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, decision.status());
                statement.setObject(2, reviewer.id());
                statement.setObject(3, id);
                statement.setObject(4, reviewer.groupId());
                statement.setObject(5, reviewer.id());
                statement.setBoolean(6, identity.hasRole("EMPLOYER"));
                statement.setObject(7, reviewer.practiceId());
                if (statement.executeUpdate() != 1) {
                    return error(Response.Status.FORBIDDEN, "You cannot review this entry, or it has already been reviewed.");
                }
                return Response.ok(Map.of("status", decision.status())).build();
            }
        } catch (SQLException ex) {
            LOG.error("Could not review overtime.", ex);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Overtime could not be reviewed.");
        }
    }

    private Account account(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, practice_group_id, practice_id FROM accounts WHERE keycloak_user_id = ?")) {
            statement.setString(1, token.getSubject());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new Account(result.getObject("id", UUID.class),
                        result.getObject("practice_group_id", UUID.class), result.getObject("practice_id", UUID.class)) : null;
            }
        }
    }

    private boolean canManage() {
        return identity.hasRole("EMPLOYER") || identity.hasRole("PRACTICE_MANAGER");
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).entity(Map.of("message", message)).build();
    }

    private record Account(UUID id, UUID groupId, UUID practiceId) {}
    public record CreateEntry(String workedDate, BigDecimal hours, String compensation, String notes) {}
    public record Decision(String status) {}
    public record Entry(String id, String employeeId, String employeeName, String workedDate, BigDecimal hours,
                        String compensation, String notes, String status, String submittedAt, String reviewedAt, boolean canReview) {}
}
