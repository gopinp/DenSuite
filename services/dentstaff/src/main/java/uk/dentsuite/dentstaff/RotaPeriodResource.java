package uk.dentsuite.dentstaff;

import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
@Path("/api/v1/rota-periods/{practiceId}")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER", "EMPLOYEE"})
public class RotaPeriodResource {
    private static final Logger LOG = Logger.getLogger(RotaPeriodResource.class);
    @Inject DataSource dataSource;
    @Inject JsonWebToken token;
    @Inject io.quarkus.security.identity.SecurityIdentity identity;

    @GET
    public Response get(@PathParam("practiceId") String practiceId) { return process(practiceId, null); }

    @PUT
    public Response put(@PathParam("practiceId") String practiceId, Request request) {
        if (!identity.hasRole("EMPLOYER") && !identity.hasRole("PRACTICE_MANAGER"))
            return error(403, "Only the owner or practice manager can configure rota periods.");
        if (request == null || request.days() == null) return error(400, "Provide the rota periods.");
        return process(practiceId, request);
    }

    private Response process(String value, Request request) {
        UUID practice;
        try { practice = UUID.fromString(value); } catch (IllegalArgumentException ex) { return error(400, "Select a valid practice."); }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement access = connection.prepareStatement("""
                        SELECT p.id FROM practices p JOIN accounts a ON a.keycloak_user_id=? AND a.practice_group_id=p.practice_group_id
                        WHERE p.id=? AND (a.account_type='EMPLOYER' OR a.practice_id=p.id)
                          AND (? OR (a.account_type='EMPLOYER' AND ?)
                            OR (a.job_role='PRACTICE_MANAGER' AND ?)) FOR UPDATE OF p
                        """)) {
                    access.setString(1, token.getSubject()); access.setObject(2, practice);
                    access.setBoolean(3, request == null);
                    access.setBoolean(4, identity.hasRole("EMPLOYER"));
                    access.setBoolean(5, identity.hasRole("PRACTICE_MANAGER"));
                    try (ResultSet rs = access.executeQuery()) {
                        if (!rs.next()) { connection.rollback(); return error(403, "You cannot manage this practice."); }
                    }
                }
                if (request != null) {
                    Set<Integer> seen = new HashSet<>();
                    for (Period day : request.days()) {
                        if (day == null || day.dayOfWeek() == null || day.dayOfWeek() < 1 || day.dayOfWeek() > 7 || !seen.add(day.dayOfWeek())) {
                            connection.rollback(); return error(400, "Choose each working day once.");
                        }
                        LocalTime amStart, amEnd, pmStart, pmEnd;
                        try {
                            amStart = LocalTime.parse(day.amStart()); amEnd = LocalTime.parse(day.amEnd());
                            pmStart = LocalTime.parse(day.pmStart()); pmEnd = LocalTime.parse(day.pmEnd());
                            if (List.of(amStart, amEnd, pmStart, pmEnd).stream().anyMatch(t -> t.getSecond() != 0 || t.getNano() != 0)) {
                                connection.rollback(); return error(400, "Rota times must use whole minutes.");
                            }
                        } catch (DateTimeParseException | NullPointerException ex) {
                            connection.rollback(); return error(400, "Enter valid AM and PM times.");
                        }
                        try (PreparedStatement hours = connection.prepareStatement(
                                "SELECT start_time,end_time FROM practice_weekly_schedule WHERE practice_id=? AND day_of_week=? AND is_working")) {
                            hours.setObject(1, practice); hours.setInt(2, day.dayOfWeek());
                            try (ResultSet rs = hours.executeQuery()) {
                                if (!rs.next() || !RotaPeriods.valid(rs.getObject(1, LocalTime.class), rs.getObject(2, LocalTime.class),
                                        amStart, amEnd, pmStart, pmEnd)) {
                                    connection.rollback(); return error(400, "AM and PM must be ordered, non-overlapping and within opening hours.");
                                }
                            }
                        }
                    }
                    try (PreparedStatement delete = connection.prepareStatement("DELETE FROM practice_rota_periods WHERE practice_id=?")) {
                        delete.setObject(1, practice); delete.executeUpdate();
                    }
                    try (PreparedStatement insert = connection.prepareStatement(
                            "INSERT INTO practice_rota_periods (practice_id,day_of_week,am_start,am_end,pm_start,pm_end) VALUES (?,?,?,?,?,?)")) {
                        for (Period day : request.days()) {
                            insert.setObject(1, practice); insert.setInt(2, day.dayOfWeek());
                            insert.setObject(3, LocalTime.parse(day.amStart())); insert.setObject(4, LocalTime.parse(day.amEnd()));
                            insert.setObject(5, LocalTime.parse(day.pmStart())); insert.setObject(6, LocalTime.parse(day.pmEnd())); insert.addBatch();
                        }
                        insert.executeBatch();
                    }
                }
                List<Period> periods = RotaPeriods.load(connection, practice);
                connection.commit();
                return Response.ok(new Request(periods)).header("Cache-Control", "no-store").build();
            } catch (SQLException ex) {
                try { connection.rollback(); } catch (SQLException rollback) { ex.addSuppressed(rollback); }
                throw ex;
            }
        } catch (SQLException ex) {
            LOG.error("Could not manage rota periods.", ex);
            return error(500, "Rota periods could not be processed.");
        }
    }

    private static Response error(int status, String message) { return Response.status(status).entity(Map.of("message", message)).build(); }
    public record Period(Integer dayOfWeek, String amStart, String amEnd, String pmStart, String pmEnd, Boolean valid) {}
    public record Request(List<Period> days) {}
}
