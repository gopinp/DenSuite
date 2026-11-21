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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@ApplicationScoped
@Path("/api/v1/practice-schedules/{practiceId}")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER"})
public class PracticeScheduleResource {
    private static final Logger LOG = Logger.getLogger(PracticeScheduleResource.class);

    @Inject
    DataSource dataSource;

    @Inject
    JsonWebToken accessToken;

    @GET
    public Response get(@PathParam("practiceId") String practiceIdValue) {
        return handle(practiceIdValue, null, false);
    }

    @PUT
    public Response put(@PathParam("practiceId") String practiceIdValue, ScheduleRequest request) {
        String validation = validate(request);
        if (validation != null) {
            return error(Response.Status.BAD_REQUEST, validation);
        }
        return handle(practiceIdValue, request, true);
    }

    static String validate(ScheduleRequest request) {
        if (request == null || request.days() == null || request.days().size() != 7) {
            return "Provide all seven days of the week.";
        }
        boolean[] seen = new boolean[7];
        for (ScheduleDay day : request.days()) {
            if (day == null || day.dayOfWeek() == null || day.dayOfWeek() < 1 || day.dayOfWeek() > 7
                    || seen[day.dayOfWeek() - 1] || day.working() == null) {
                return "Provide each day of the week once and specify whether it is a working day.";
            }
            seen[day.dayOfWeek() - 1] = true;
            if (!day.working()) {
                if (day.startTime() != null || day.endTime() != null) {
                    return "Closed days cannot have working times.";
                }
                continue;
            }
            try {
                if (day.startTime() == null || day.endTime() == null
                        || !day.startTime().matches("\\d{2}:\\d{2}")
                        || !day.endTime().matches("\\d{2}:\\d{2}")
                        || LocalTime.parse(day.startTime()).equals(LocalTime.parse(day.endTime()))) {
                    return "Working days need different valid start and end times in HH:mm format.";
                }
            } catch (DateTimeParseException exception) {
                return "Working days need different valid start and end times in HH:mm format.";
            }
        }
        if (request.periods() != null) {
            var seenPeriods = new HashSet<Integer>();
            for (RotaPeriodResource.Period period : request.periods()) {
                if (period == null || period.dayOfWeek() == null || !seenPeriods.add(period.dayOfWeek()))
                    return "Provide each rota period once.";
                ScheduleDay day = request.days().stream().filter(d -> d.dayOfWeek().equals(period.dayOfWeek())).findFirst().orElse(null);
                if (day == null || !day.working()) return "Rota periods can only be set for working days.";
                try {
                    LocalTime opening = LocalTime.parse(day.startTime()), closing = LocalTime.parse(day.endTime());
                    LocalTime amStart = LocalTime.parse(period.amStart()), amEnd = LocalTime.parse(period.amEnd());
                    LocalTime pmStart = LocalTime.parse(period.pmStart()), pmEnd = LocalTime.parse(period.pmEnd());
                    if (List.of(amStart, amEnd, pmStart, pmEnd).stream().anyMatch(t -> t.getSecond() != 0 || t.getNano() != 0)
                            || !opening.equals(amStart) || !closing.equals(pmEnd)
                            || !RotaPeriods.valid(opening, closing, amStart, amEnd, pmStart, pmEnd))
                        return "AM must start at opening, PM must end at closing, and lunch times must be ordered within working hours.";
                } catch (DateTimeParseException | NullPointerException exception) {
                    return "Enter valid AM, PM and lunch times.";
                }
            }
        }
        return null;
    }

    private Response handle(String practiceIdValue, ScheduleRequest request, boolean update) {
        UUID practiceId;
        try {
            practiceId = UUID.fromString(practiceIdValue);
        } catch (IllegalArgumentException exception) {
            return error(Response.Status.BAD_REQUEST, "Select a valid practice.");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String query = "SELECT 1 FROM practices p JOIN accounts a ON a.keycloak_user_id = ? "
                        + "AND a.practice_group_id = p.practice_group_id "
                        + "WHERE p.id = ? AND (a.account_type = 'EMPLOYER' "
                        + "OR (a.account_type = 'EMPLOYEE' AND a.practice_id = p.id))"
                        + (update ? " FOR UPDATE OF p" : "");
                try (PreparedStatement statement = connection.prepareStatement(query)) {
                    statement.setString(1, accessToken.getSubject());
                    statement.setObject(2, practiceId);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            connection.rollback();
                            return error(Response.Status.FORBIDDEN, "You cannot manage this practice.");
                        }
                    }
                }
                if (update) {
                    for (RotaPeriodResource.Period period : request.periods() == null ? RotaPeriods.load(connection, practiceId) : List.<RotaPeriodResource.Period>of()) {
                        ScheduleDay day = request.days().stream().filter(d -> d.dayOfWeek().equals(period.dayOfWeek())).findFirst().orElseThrow();
                        if (!day.working() || !RotaPeriods.valid(LocalTime.parse(day.startTime()), LocalTime.parse(day.endTime()),
                                LocalTime.parse(period.amStart()), LocalTime.parse(period.amEnd()),
                                LocalTime.parse(period.pmStart()), LocalTime.parse(period.pmEnd()))) {
                            connection.rollback();
                            return error(Response.Status.CONFLICT, "Update or remove the rota periods before changing these opening hours.");
                        }
                    }
                    try (PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO practice_weekly_schedule (practice_id, day_of_week, is_working, start_time, end_time) "
                                    + "VALUES (?, ?, ?, ?, ?) ON CONFLICT (practice_id, day_of_week) DO UPDATE "
                                    + "SET is_working = EXCLUDED.is_working, start_time = EXCLUDED.start_time, "
                                    + "end_time = EXCLUDED.end_time")) {
                        for (ScheduleDay day : request.days()) {
                            statement.setObject(1, practiceId);
                            statement.setInt(2, day.dayOfWeek());
                            statement.setBoolean(3, day.working());
                            statement.setObject(4, day.working() ? LocalTime.parse(day.startTime()) : null);
                            statement.setObject(5, day.working() ? LocalTime.parse(day.endTime()) : null);
                            statement.addBatch();
                        }
                        statement.executeBatch();
                    }
                    if (request.periods() != null) {
                        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM practice_rota_periods WHERE practice_id=?")) {
                            delete.setObject(1, practiceId);
                            delete.executeUpdate();
                        }
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO practice_rota_periods (practice_id,day_of_week,am_start,am_end,pm_start,pm_end) VALUES (?,?,?,?,?,?)")) {
                            for (RotaPeriodResource.Period period : request.periods()) {
                                insert.setObject(1, practiceId); insert.setInt(2, period.dayOfWeek());
                                insert.setObject(3, LocalTime.parse(period.amStart())); insert.setObject(4, LocalTime.parse(period.amEnd()));
                                insert.setObject(5, LocalTime.parse(period.pmStart())); insert.setObject(6, LocalTime.parse(period.pmEnd()));
                                insert.addBatch();
                            }
                            insert.executeBatch();
                        }
                    }
                }
                List<ScheduleDay> days = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT day_of_week, is_working, start_time, end_time FROM practice_weekly_schedule "
                                + "WHERE practice_id = ? ORDER BY day_of_week")) {
                    statement.setObject(1, practiceId);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            LocalTime start = result.getObject("start_time", LocalTime.class);
                            LocalTime end = result.getObject("end_time", LocalTime.class);
                            days.add(new ScheduleDay(result.getInt("day_of_week"), result.getBoolean("is_working"),
                                    start == null ? null : start.toString(), end == null ? null : end.toString()));
                        }
                    }
                }
                if (!days.isEmpty() && days.size() != 7) {
                    throw new SQLException("Incomplete weekly schedule for practice " + practiceId);
                }
                List<RotaPeriodResource.Period> periods = RotaPeriods.load(connection, practiceId);
                connection.commit();
                return Response.ok(new ScheduleResponse(!days.isEmpty(), days, periods))
                        .header("Cache-Control", "no-store").build();
            } catch (SQLException exception) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackException) {
                    exception.addSuppressed(rollbackException);
                }
                throw exception;
            }
        } catch (SQLException exception) {
            LOG.error("Could not access practice weekly schedule.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The weekly schedule could not be processed.");
        }
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).entity(Map.of("message", message)).build();
    }

    public record ScheduleDay(Integer dayOfWeek, Boolean working, String startTime, String endTime) {
    }

    public record ScheduleRequest(List<ScheduleDay> days, List<RotaPeriodResource.Period> periods) {
        public ScheduleRequest(List<ScheduleDay> days) { this(days, null); }
    }

    public record ScheduleResponse(boolean configured, List<ScheduleDay> days, List<RotaPeriodResource.Period> periods) {
    }
}
