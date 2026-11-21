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
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
@Path("/api/v1/leave")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER", "EMPLOYEE"})
public class LeaveResource {
    private static final Logger LOG = Logger.getLogger(LeaveResource.class);
    private static final Set<String> MANAGE_ROLES = Set.of("EMPLOYER", "PRACTICE_MANAGER");

    @Inject
    DataSource dataSource;

    @Inject
    SecurityIdentity identity;

    @Inject
    JsonWebToken accessToken;

    @GET
    public Response listRequests(@QueryParam("practiceId") String practiceIdValue) {
        try (Connection connection = dataSource.getConnection()) {
            Account account = findAccount(connection);
            if (account == null) {
                return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
            }
            UUID practiceId = resolvePracticeId(connection, account, practiceIdValue);
            if (practiceId == null) {
                return error(Response.Status.BAD_REQUEST, "Choose a valid practice for your leave calendar.");
            }

            String query = """
                    SELECT lr.id, lr.account_id, a.username, a.email,
                           lr.start_date, lr.end_date, lr.leave_type, lr.request_hours, lr.day_period,
                           lr.overtime_hours, lr.comment, lr.status, lr.manager_note,
                           lr.requested_at, lr.reviewed_at,
                           a2.username AS reviewed_by_name
                    FROM leave_requests lr
                    JOIN accounts a ON a.id = lr.account_id
                    LEFT JOIN accounts a2 ON a2.id = lr.reviewed_by
                    WHERE lr.practice_group_id = ?
                      AND (? IS NULL OR lr.practice_id = ?)
                    ORDER BY lr.start_date ASC, lr.requested_at DESC
                    """;
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                statement.setObject(1, account.practiceGroupId());
                statement.setObject(2, practiceId);
                statement.setObject(3, practiceId);
                try (ResultSet result = statement.executeQuery()) {
                    List<LeaveRequestSummary> requests = new ArrayList<>();
                    while (result.next()) {
                        requests.add(new LeaveRequestSummary(
                                result.getObject("id", UUID.class).toString(),
                                result.getObject("account_id", UUID.class).toString(),
                                result.getString("username"),
                                result.getString("email"),
                                result.getDate("start_date").toLocalDate().toString(),
                                result.getDate("end_date").toLocalDate().toString(),
                                result.getString("leave_type"),
                                result.getBigDecimal("request_hours").doubleValue(),
                                result.getBigDecimal("overtime_hours").doubleValue(),
                                result.getString("comment"),
                                result.getString("status"),
                                result.getString("manager_note"),
                                result.getTimestamp("requested_at") == null ? null : result.getTimestamp("requested_at").toInstant().toString(),
                                result.getString("reviewed_by_name"),
                                result.getTimestamp("reviewed_at") == null ? null : result.getTimestamp("reviewed_at").toInstant().toString(),
                                result.getString("day_period")));
                    }
                    return Response.ok(requests).build();
                }
            }
        } catch (SQLException exception) {
            LOG.error("Could not load leave requests.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Your leave requests could not be loaded.");
        }
    }

    @GET
    @Path("/me")
    public Response personalSummary() {
        try (Connection connection = dataSource.getConnection()) {
            Account account = findAccount(connection);
            if (account == null) {
                return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
            }
            if (account.practiceId() == null || account.practiceGroupId() == null) {
                return error(Response.Status.BAD_REQUEST, "Your account is not linked to a practice. Contact your manager.");
            }
            ensureEntitlement(connection, account);
            String query = """
                    SELECT le.annual_leave_days, le.annual_leave_hours, le.overtime_hours,
                           (SELECT COALESCE(SUM(o.hours), 0) FROM overtime_entries o
                            WHERE o.account_id = le.account_id AND o.compensation = 'TOIL'
                              AND o.status = 'APPROVED') AS approved_overtime,
                           COALESCE(SUM(lr.request_hours) FILTER (
                               WHERE lr.leave_type = 'ANNUAL'
                                 AND lr.start_date >= date_trunc('year', CURRENT_DATE)::date
                                 AND lr.end_date < (date_trunc('year', CURRENT_DATE) + interval '1 year')::date
                                 AND lr.end_date < CURRENT_DATE), 0) AS annual_taken,
                           COALESCE(SUM(lr.request_hours) FILTER (
                               WHERE lr.leave_type = 'ANNUAL'
                                 AND lr.start_date >= date_trunc('year', CURRENT_DATE)::date
                                 AND lr.end_date < (date_trunc('year', CURRENT_DATE) + interval '1 year')::date
                                 AND lr.end_date >= CURRENT_DATE), 0) AS annual_booked,
                           COUNT(*) FILTER (
                               WHERE lr.leave_type = 'ANNUAL'
                                 AND lr.start_date < (date_trunc('year', CURRENT_DATE) + interval '1 year')::date
                                 AND lr.end_date >= date_trunc('year', CURRENT_DATE)::date
                                 AND (lr.start_date < date_trunc('year', CURRENT_DATE)::date
                                   OR lr.end_date >= (date_trunc('year', CURRENT_DATE) + interval '1 year')::date)
                           ) AS cross_year_requests,
                           COALESCE(SUM(lr.request_hours) FILTER (WHERE lr.leave_type = 'TOIL'), 0) AS toil_booked
                    FROM leave_entitlements le
                    LEFT JOIN leave_requests lr ON lr.account_id = le.account_id AND lr.status = 'APPROVED'
                    WHERE le.account_id = ?
                    GROUP BY le.account_id, le.annual_leave_days, le.annual_leave_hours, le.overtime_hours
                    """;
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                statement.setObject(1, account.id());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        return error(Response.Status.NOT_FOUND, "Your leave entitlement has not been set up. Contact your manager.");
                    }
                    return Response.ok(new PersonalSummary(
                            result.getBigDecimal("annual_leave_days"),
                            result.getBigDecimal("annual_leave_hours"),
                            result.getBigDecimal("annual_taken"),
                            result.getBigDecimal("annual_booked"),
                            result.getLong("cross_year_requests") > 0,
                            result.getBigDecimal("overtime_hours").add(result.getBigDecimal("approved_overtime")),
                            result.getBigDecimal("toil_booked"),
                            result.getLong("cross_year_requests") > 0 ? null
                                    : result.getBigDecimal("annual_leave_hours").subtract(result.getBigDecimal("annual_taken")).subtract(result.getBigDecimal("annual_booked")),
                            result.getBigDecimal("overtime_hours").add(result.getBigDecimal("approved_overtime")).subtract(result.getBigDecimal("toil_booked")))).build();
                }
            }
        } catch (SQLException exception) {
            LOG.error("Could not load personal leave summary.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Your leave summary could not be loaded.");
        }
    }

    @GET
    @Path("/balances")
    @RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER"})
    public Response balances(@QueryParam("practiceId") String practiceIdValue) {
        try (Connection connection = dataSource.getConnection()) {
            Account account = findAccount(connection);
            if (account == null) return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
            UUID practice;
            if (practiceIdValue == null || practiceIdValue.isBlank()) {
                practice = account.practiceId();
            } else {
                try { practice = UUID.fromString(practiceIdValue); }
                catch (IllegalArgumentException exception) { return error(Response.Status.BAD_REQUEST, "Choose a valid practice for leave balances."); }
            }
            if (practice == null) return error(Response.Status.BAD_REQUEST, "Choose a valid practice for leave balances.");
            if (!"EMPLOYER".equals(account.accountType()) && !practice.equals(account.practiceId()))
                return error(Response.Status.FORBIDDEN, "You can only view balances for your own practice.");
            try (PreparedStatement access = connection.prepareStatement("SELECT 1 FROM practices WHERE id=? AND practice_group_id=?")) {
                access.setObject(1, practice); access.setObject(2, account.practiceGroupId());
                try (ResultSet rs = access.executeQuery()) {
                    if (!rs.next()) return error(Response.Status.FORBIDDEN, "You cannot view balances for this practice.");
                }
            }
            String query = """
                    SELECT le.account_id, le.annual_leave_hours, le.overtime_hours,
                      (SELECT COALESCE(SUM(hours),0) FROM overtime_entries o WHERE o.account_id=le.account_id
                        AND o.compensation='TOIL' AND o.status='APPROVED') AS approved_overtime,
                      (SELECT COALESCE(SUM(request_hours),0) FROM leave_requests r WHERE r.account_id=le.account_id
                        AND r.status='APPROVED' AND r.leave_type='ANNUAL'
                        AND r.start_date < (date_trunc('year',CURRENT_DATE)+interval '1 year')::date
                        AND r.end_date >= date_trunc('year',CURRENT_DATE)::date) AS annual_booked,
                      (SELECT COUNT(*) FROM leave_requests r WHERE r.account_id=le.account_id
                        AND r.status='APPROVED' AND r.leave_type='ANNUAL'
                        AND r.start_date < (date_trunc('year',CURRENT_DATE)+interval '1 year')::date
                        AND r.end_date >= date_trunc('year',CURRENT_DATE)::date
                        AND (r.start_date < date_trunc('year',CURRENT_DATE)::date
                          OR r.end_date >= (date_trunc('year',CURRENT_DATE)+interval '1 year')::date)) AS cross_year,
                      (SELECT COALESCE(SUM(request_hours),0) FROM leave_requests r WHERE r.account_id=le.account_id
                        AND r.status='APPROVED' AND r.leave_type='TOIL') AS toil_booked
                    FROM leave_entitlements le WHERE le.practice_group_id=? AND le.practice_id=?
                    """;
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                statement.setObject(1, account.practiceGroupId()); statement.setObject(2, practice);
                try (ResultSet rs = statement.executeQuery()) {
                    List<ColleagueBalance> balances = new ArrayList<>();
                    while (rs.next()) {
                        BigDecimal annualBooked = rs.getBigDecimal("annual_booked");
                        BigDecimal toil = rs.getBigDecimal("toil_booked");
                        BigDecimal overtime = rs.getBigDecimal("overtime_hours").add(rs.getBigDecimal("approved_overtime"));
                        boolean crosses = rs.getLong("cross_year") > 0;
                        balances.add(new ColleagueBalance(rs.getObject("account_id", UUID.class).toString(),
                                crosses ? null : rs.getBigDecimal("annual_leave_hours").subtract(annualBooked),
                                annualBooked, crosses, toil, overtime, overtime.subtract(toil)));
                    }
                    return Response.ok(balances).header("Cache-Control", "no-store").build();
                }
            }
        } catch (SQLException exception) {
            LOG.error("Could not load leave balances.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Leave balances could not be loaded.");
        }
    }

    @GET
    @Path("/entitlements")
    public Response listEntitlements(@QueryParam("practiceId") String practiceIdValue) {
        try (Connection connection = dataSource.getConnection()) {
            Account account = findAccount(connection);
            if (account == null) {
                return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
            }
            UUID practiceId = resolvePracticeId(connection, account, practiceIdValue);
            if (practiceId == null) {
                return error(Response.Status.BAD_REQUEST, "Choose a valid practice for leave entitlements.");
            }

            if (!canManage()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT a.id AS employee_id, a.username, le.annual_leave_days, le.annual_leave_hours, le.overtime_hours, "
                                + "(SELECT COALESCE(SUM(o.hours), 0) FROM overtime_entries o WHERE o.account_id = a.id AND o.compensation = 'TOIL' AND o.status = 'APPROVED') AS approved_overtime "
                                + "FROM leave_entitlements le "
                                + "JOIN accounts a ON a.id = le.account_id "
                                + "WHERE le.account_id = ? AND le.practice_group_id = ?")) {
                    statement.setObject(1, account.id());
                    statement.setObject(2, account.practiceGroupId());
                    try (ResultSet result = statement.executeQuery()) {
                        List<EntitlementSummary> entitlements = new ArrayList<>();
                        while (result.next()) {
                            entitlements.add(new EntitlementSummary(
                                    result.getObject("employee_id", UUID.class).toString(),
                                    result.getString("username"),
                                    result.getBigDecimal("annual_leave_days").doubleValue(),
                                    result.getBigDecimal("annual_leave_hours").doubleValue(),
                                    result.getBigDecimal("overtime_hours").doubleValue(),
                                    result.getBigDecimal("approved_overtime").doubleValue()));
                        }
                        return Response.ok(entitlements).build();
                    }
                }
            }

            String query = """
                    SELECT a.id AS employee_id, a.username,
                           le.annual_leave_days, le.annual_leave_hours, le.overtime_hours,
                           (SELECT COALESCE(SUM(o.hours), 0) FROM overtime_entries o
                            WHERE o.account_id = a.id AND o.compensation = 'TOIL' AND o.status = 'APPROVED') AS approved_overtime
                    FROM leave_entitlements le
                    JOIN accounts a ON a.id = le.account_id
                    WHERE le.practice_group_id = ?
                      AND (? IS NULL OR le.practice_id = ?)
                    ORDER BY a.username ASC
                    """;
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                statement.setObject(1, account.practiceGroupId());
                statement.setObject(2, practiceId);
                statement.setObject(3, practiceId);
                try (ResultSet result = statement.executeQuery()) {
                    List<EntitlementSummary> entitlements = new ArrayList<>();
                    while (result.next()) {
                        entitlements.add(new EntitlementSummary(
                                result.getObject("employee_id", UUID.class).toString(),
                                result.getString("username"),
                                result.getBigDecimal("annual_leave_days").doubleValue(),
                                result.getBigDecimal("annual_leave_hours").doubleValue(),
                                result.getBigDecimal("overtime_hours").doubleValue(),
                                result.getBigDecimal("approved_overtime").doubleValue()));
                    }
                    return Response.ok(entitlements).build();
                }
            }
        } catch (SQLException exception) {
            LOG.error("Could not load leave entitlements.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Leave entitlements could not be loaded.");
        }
    }

    @POST
    public Response createRequest(CreateRequest request) {
        if (request == null) {
            return error(Response.Status.BAD_REQUEST, "Complete the leave request details.");
        }
        if (request.startDate() == null || request.endDate() == null) {
            return error(Response.Status.BAD_REQUEST, "Choose both a start and end date.");
        }
        if (request.leaveType() == null || (!request.leaveType().equals("ANNUAL") && !request.leaveType().equals("TOIL"))) {
            return error(Response.Status.BAD_REQUEST, "Choose annual leave or time in lieu.");
        }
        String period = request.dayPeriod() == null ? "FULL_DAY" : request.dayPeriod();
        if (!Set.of("FULL_DAY", "AM", "PM").contains(period)) {
            return error(Response.Status.BAD_REQUEST, "Choose full day, AM or PM.");
        }
        if ("FULL_DAY".equals(period) && (request.requestHours() == null || request.requestHours().signum() <= 0)) {
            return error(Response.Status.BAD_REQUEST, "Enter the number of hours or days requested.");
        }
        LocalDate startDate;
        LocalDate endDate;
        try {
            startDate = LocalDate.parse(request.startDate());
            endDate = LocalDate.parse(request.endDate());
        } catch (Exception exception) {
            return error(Response.Status.BAD_REQUEST, "Choose valid dates for the leave request.");
        }
        if (endDate.isBefore(startDate)) {
            return error(Response.Status.BAD_REQUEST, "The end date must be after the start date.");
        }
        if (!"FULL_DAY".equals(period) && !startDate.equals(endDate)) {
            return error(Response.Status.BAD_REQUEST, "AM or PM leave must be for a single date.");
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Account account = findAccount(connection);
                if (account == null) {
                    connection.rollback();
                    return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
                }
                ensureEntitlement(connection, account);
                BigDecimal hours = request.requestHours();
                if (!"FULL_DAY".equals(period)) {
                    try (PreparedStatement lock = connection.prepareStatement("SELECT id FROM practices WHERE id=? FOR UPDATE")) {
                        lock.setObject(1, account.practiceId());
                        lock.executeQuery().close();
                    }
                    var configured = RotaPeriods.load(connection, account.practiceId()).stream()
                            .filter(p -> p.dayOfWeek() == startDate.getDayOfWeek().getValue() && Boolean.TRUE.equals(p.valid()))
                            .findFirst();
                    if (configured.isEmpty()) {
                        connection.rollback();
                        return error(Response.Status.BAD_REQUEST, "Valid AM and PM times must be configured for this working day before requesting half-day leave.");
                    }
                    hours = RotaPeriods.hours(configured.get(), period);
                }

                if (request.leaveType().equals("TOIL")) {
                    try (PreparedStatement lock = connection.prepareStatement("SELECT id FROM accounts WHERE id = ? FOR UPDATE")) {
                        lock.setObject(1, account.id());
                        lock.executeQuery().close();
                    }
                    try (PreparedStatement balance = connection.prepareStatement("""
                            SELECT le.overtime_hours
                              + (SELECT COALESCE(SUM(hours), 0) FROM overtime_entries
                                 WHERE account_id = ? AND compensation = 'TOIL' AND status = 'APPROVED')
                              - (SELECT COALESCE(SUM(request_hours), 0) FROM leave_requests
                                 WHERE account_id = ? AND leave_type = 'TOIL'
                                   AND status IN ('PENDING', 'PENDING_REVIEW', 'APPROVED'))
                            FROM leave_entitlements le WHERE le.account_id = ?
                            """)) {
                        balance.setObject(1, account.id());
                        balance.setObject(2, account.id());
                        balance.setObject(3, account.id());
                        try (ResultSet result = balance.executeQuery()) {
                            if (!result.next() || result.getBigDecimal(1).compareTo(hours) < 0) {
                                connection.rollback();
                                return error(Response.Status.BAD_REQUEST, "Not enough approved overtime hours are available for this request.");
                            }
                        }
                    }
                }

                long overlaps = countOverlaps(connection, account.practiceId(), account.id(), startDate, endDate, period);
                String status = overlaps >= 2 ? "PENDING_REVIEW" : "PENDING";
                UUID requestId = UUID.randomUUID();
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO leave_requests (id, account_id, practice_group_id, practice_id, start_date, end_date, "
                                + "leave_type, request_hours, overtime_hours, comment, status, day_period) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    statement.setObject(1, requestId);
                    statement.setObject(2, account.id());
                    statement.setObject(3, account.practiceGroupId());
                    statement.setObject(4, account.practiceId());
                    statement.setDate(5, java.sql.Date.valueOf(startDate));
                    statement.setDate(6, java.sql.Date.valueOf(endDate));
                    statement.setString(7, request.leaveType());
                    statement.setBigDecimal(8, hours);
                    statement.setBigDecimal(9, request.overtimeHours() == null ? BigDecimal.ZERO : request.overtimeHours());
                    statement.setString(10, request.comment());
                    statement.setString(11, status);
                    statement.setString(12, period);
                    statement.executeUpdate();
                }
                connection.commit();
                return Response.status(Response.Status.CREATED)
                        .entity(new LeaveRequestSummary(
                                requestId.toString(),
                                account.id().toString(),
                                account.username(),
                                account.email(),
                                startDate.toString(),
                                endDate.toString(),
                                request.leaveType(),
                                hours.doubleValue(),
                                request.overtimeHours() == null ? 0 : request.overtimeHours().doubleValue(),
                                request.comment(),
                                status,
                                null,
                                null,
                                null,
                                null,
                                period))
                        .build();
            } catch (SQLException exception) {
                rollback(connection, exception);
                LOG.error("Could not save the leave request.", exception);
                return error(Response.Status.INTERNAL_SERVER_ERROR, "Your holiday request could not be saved.");
            }
        } catch (SQLException exception) {
            LOG.error("Could not access the leave data store.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "Your holiday request could not be saved.");
        }
    }

    @PUT
    @Path("/requests/{requestId}/status")
    public Response updateRequestStatus(@PathParam("requestId") String requestIdValue, UpdateStatusRequest request) {
        if (request == null || !("APPROVED".equals(request.status()) || "REJECTED".equals(request.status()))) {
            return error(Response.Status.BAD_REQUEST, "Choose a valid decision for this request.");
        }
        if (!canManage()) {
            return error(Response.Status.FORBIDDEN, "Only practice managers and owners can review leave requests.");
        }
        UUID requestId;
        try {
            requestId = UUID.fromString(requestIdValue);
        } catch (IllegalArgumentException exception) {
            return error(Response.Status.BAD_REQUEST, "Choose a valid leave request.");
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Account account = findAccount(connection);
                if (account == null) {
                    connection.rollback();
                    return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
                }
                if (request.status().equals("APPROVED")) {
                    try (PreparedStatement lock = connection.prepareStatement("""
                            SELECT a.id FROM accounts a JOIN leave_requests lr ON lr.account_id = a.id
                            WHERE lr.id = ? AND lr.practice_group_id = ? AND lr.leave_type = 'TOIL'
                            FOR UPDATE OF a
                            """)) {
                        lock.setObject(1, requestId);
                        lock.setObject(2, account.practiceGroupId());
                        try (ResultSet result = lock.executeQuery()) {
                            if (result.next()) {
                                UUID employeeId = result.getObject(1, UUID.class);
                                try (PreparedStatement balance = connection.prepareStatement("""
                                        SELECT le.overtime_hours
                                          + (SELECT COALESCE(SUM(hours), 0) FROM overtime_entries
                                             WHERE account_id = ? AND compensation = 'TOIL' AND status = 'APPROVED')
                                          - (SELECT COALESCE(SUM(request_hours), 0) FROM leave_requests
                                             WHERE account_id = ? AND leave_type = 'TOIL'
                                               AND status IN ('PENDING', 'PENDING_REVIEW', 'APPROVED'))
                                        FROM leave_entitlements le WHERE le.account_id = ?
                                        """)) {
                                    balance.setObject(1, employeeId);
                                    balance.setObject(2, employeeId);
                                    balance.setObject(3, employeeId);
                                    try (ResultSet available = balance.executeQuery()) {
                                        if (!available.next() || available.getBigDecimal(1).signum() < 0) {
                                            connection.rollback();
                                            return error(Response.Status.BAD_REQUEST, "This request exceeds the available overtime balance.");
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE leave_requests lr SET status = ?, manager_note = ?, reviewed_by = ?, reviewed_at = CURRENT_TIMESTAMP "
                                + "FROM accounts employee WHERE lr.id = ? AND lr.practice_group_id = ? "
                                + "AND employee.id = lr.account_id AND lr.status IN ('PENDING','PENDING_REVIEW') "
                                + "AND lr.account_id <> ? AND employee.account_type <> 'EMPLOYER' "
                                + "AND (? OR (lr.practice_id = ? AND employee.job_role IS DISTINCT FROM 'PRACTICE_MANAGER'))")) {
                    statement.setString(1, request.status());
                    statement.setString(2, request.managerNote());
                    statement.setObject(3, account.id());
                    statement.setObject(4, requestId);
                    statement.setObject(5, account.practiceGroupId());
                    statement.setObject(6, account.id());
                    statement.setBoolean(7, identity.hasRole("EMPLOYER"));
                    statement.setObject(8, account.practiceId());
                    if (statement.executeUpdate() == 0) {
                        connection.rollback();
                        return error(Response.Status.FORBIDDEN, "You cannot review this request, or it has already been reviewed.");
                    }
                }
                connection.commit();
                return Response.ok(Map.of("status", request.status(), "requestId", requestId.toString())).build();
            } catch (SQLException exception) {
                rollback(connection, exception);
                LOG.error("Could not update leave request status.", exception);
                return error(Response.Status.INTERNAL_SERVER_ERROR, "The leave request could not be updated.");
            }
        } catch (SQLException exception) {
            LOG.error("Could not update leave request status.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The leave request could not be updated.");
        }
    }

    @PUT
    @Path("/entitlements/{employeeId}")
    public Response updateEntitlement(@PathParam("employeeId") String employeeIdValue, UpdateEntitlementRequest request) {
        if (!canManage()) {
            return error(Response.Status.FORBIDDEN, "Only practice managers and owners can edit leave entitlements.");
        }
        if (request == null) {
            return error(Response.Status.BAD_REQUEST, "Set the leave entitlement values.");
        }
        UUID employeeId;
        try {
            employeeId = UUID.fromString(employeeIdValue);
        } catch (IllegalArgumentException exception) {
            return error(Response.Status.BAD_REQUEST, "Choose a valid employee.");
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Account manager = findAccount(connection);
                if (manager == null) {
                    connection.rollback();
                    return error(Response.Status.UNAUTHORIZED, "Your Den Suite account could not be found.");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT practice_group_id, practice_id FROM accounts WHERE id = ? AND practice_group_id = ?")) {
                    statement.setObject(1, employeeId);
                    statement.setObject(2, manager.practiceGroupId());
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            connection.rollback();
                            return error(Response.Status.NOT_FOUND, "That employee could not be found in this practice.");
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO leave_entitlements (id, account_id, practice_group_id, practice_id, annual_leave_days, annual_leave_hours, overtime_hours, updated_at) "
                                + "VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP) "
                                + "ON CONFLICT (account_id) DO UPDATE SET annual_leave_days = EXCLUDED.annual_leave_days, "
                                + "annual_leave_hours = EXCLUDED.annual_leave_hours, overtime_hours = EXCLUDED.overtime_hours, "
                                + "updated_at = CURRENT_TIMESTAMP")) {
                    statement.setObject(1, employeeId);
                    statement.setObject(2, manager.practiceGroupId());
                    statement.setObject(3, employeePracticeId(connection, employeeId));
                    statement.setBigDecimal(4, request.annualLeaveDays() == null ? BigDecimal.valueOf(20) : request.annualLeaveDays());
                    statement.setBigDecimal(5, request.annualLeaveHours() == null ? BigDecimal.valueOf(160) : request.annualLeaveHours());
                    statement.setBigDecimal(6, request.overtimeHours() == null ? BigDecimal.ZERO : request.overtimeHours());
                    statement.executeUpdate();
                }
                connection.commit();
                return Response.ok(Map.of("employeeId", employeeId.toString(), "updated", true)).build();
            } catch (SQLException exception) {
                rollback(connection, exception);
                LOG.error("Could not update leave entitlements.", exception);
                return error(Response.Status.INTERNAL_SERVER_ERROR, "The entitlement could not be updated.");
            }
        } catch (SQLException exception) {
            LOG.error("Could not update leave entitlements.", exception);
            return error(Response.Status.INTERNAL_SERVER_ERROR, "The entitlement could not be updated.");
        }
    }

    private boolean canManage() {
        return identity.hasRole("EMPLOYER") || identity.hasRole("PRACTICE_MANAGER");
    }

    private static UUID resolvePracticeId(Connection connection, Account account, String practiceIdValue) throws SQLException {
        if (practiceIdValue == null || practiceIdValue.isBlank()) {
            return account.practiceId();
        }
        UUID requestedPracticeId;
        try {
            requestedPracticeId = UUID.fromString(practiceIdValue);
        } catch (IllegalArgumentException exception) {
            return account.practiceId();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM practices WHERE id = ? AND practice_group_id = ?")) {
            statement.setObject(1, requestedPracticeId);
            statement.setObject(2, account.practiceGroupId());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? requestedPracticeId : account.practiceId();
            }
        }
    }

    private static long countOverlaps(Connection connection, UUID practiceId, UUID accountId, LocalDate startDate, LocalDate endDate, String period)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM leave_requests "
                        + "WHERE practice_id = ? AND account_id <> ? "
                        + "AND status IN ('PENDING', 'PENDING_REVIEW', 'APPROVED') "
                        + "AND start_date <= ? AND end_date >= ? AND (? = 'FULL_DAY' OR day_period = 'FULL_DAY' OR day_period = ?)")) {
            statement.setObject(1, practiceId);
            statement.setObject(2, accountId);
            statement.setDate(3, java.sql.Date.valueOf(endDate));
            statement.setDate(4, java.sql.Date.valueOf(startDate));
            statement.setString(5, period);
            statement.setString(6, period);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    private static void ensureEntitlement(Connection connection, Account account) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO leave_entitlements (id, account_id, practice_group_id, practice_id, annual_leave_days, annual_leave_hours, overtime_hours) "
                        + "VALUES (gen_random_uuid(), ?, ?, ?, 20.00, 160.00, 0.00) "
                        + "ON CONFLICT (account_id) DO NOTHING")) {
            statement.setObject(1, account.id());
            statement.setObject(2, account.practiceGroupId());
            statement.setObject(3, account.practiceId());
            statement.executeUpdate();
        }
    }

    private static UUID employeePracticeId(Connection connection, UUID employeeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT practice_id FROM accounts WHERE id = ?")) {
            statement.setObject(1, employeeId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Employee could not be found.");
                }
                return result.getObject("practice_id", UUID.class);
            }
        }
    }

    private Account findAccount(Connection connection) throws SQLException {
        String subject = accessToken.getSubject();
        if (subject == null || subject.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, practice_group_id, practice_id, username, email, account_type FROM accounts WHERE keycloak_user_id = ?")) {
            statement.setString(1, subject);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return new Account(
                        result.getObject("id", UUID.class),
                        result.getObject("practice_group_id", UUID.class),
                        result.getObject("practice_id", UUID.class),
                        result.getString("username"),
                        result.getString("email"),
                        result.getString("account_type"));
            }
        }
    }

    private static void rollback(Connection connection, Exception exception) {
        try {
            connection.rollback();
        } catch (SQLException rollbackException) {
            exception.addSuppressed(rollbackException);
        }
    }

    private static Response error(Response.Status status, String message) {
        return Response.status(status).entity(Map.of("message", message)).build();
    }

    private record Account(UUID id, UUID practiceGroupId, UUID practiceId, String username, String email, String accountType) {
    }

    public record CreateRequest(
            String startDate,
            String endDate,
            String leaveType,
            BigDecimal requestHours,
            BigDecimal overtimeHours,
            String comment,
            String dayPeriod) {
    }

    public record UpdateStatusRequest(String status, String managerNote) {
    }

    public record UpdateEntitlementRequest(BigDecimal annualLeaveDays, BigDecimal annualLeaveHours, BigDecimal overtimeHours) {
    }

    public record LeaveRequestSummary(
            String id,
            String employeeId,
            String employeeName,
            String employeeEmail,
            String startDate,
            String endDate,
            String leaveType,
            double requestHours,
            double overtimeHours,
            String comment,
            String status,
            String managerNote,
            String requestedAt,
            String reviewedByName,
            String reviewedAt,
            String dayPeriod) {
    }

    public record EntitlementSummary(
            String employeeId,
            String employeeName,
            double annualLeaveDays,
            double annualLeaveHours,
            double overtimeHours,
            double approvedOvertimeHours) {
    }

    public record PersonalSummary(
            BigDecimal annualLeaveDays,
            BigDecimal annualLeaveHours,
            BigDecimal annualTakenHours,
            BigDecimal annualBookedHours,
            boolean annualCrossesYear,
            BigDecimal overtimeHours,
            BigDecimal toilBookedHours,
            BigDecimal annualRemainingHours,
            BigDecimal overtimeRemainingHours) {
    }

    public record ColleagueBalance(String employeeId, BigDecimal annualRemainingHours, BigDecimal annualBookedHours,
                                   boolean annualCrossesYear, BigDecimal toilBookedHours, BigDecimal overtimeHours,
                                   BigDecimal overtimeRemainingHours) {}
}
