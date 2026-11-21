package uk.dentsuite.dentstaff;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@ApplicationScoped
@Path("/api/v1/rotas")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"EMPLOYER", "PRACTICE_MANAGER", "EMPLOYEE"})
public class RotaResource {
    private static final Logger LOG = Logger.getLogger(RotaResource.class);
    @Inject DataSource dataSource;
    @Inject JsonWebToken token;
    @Inject SecurityIdentity identity;
    @Inject ObjectMapper mapper;

    @GET
    @Path("/{week}")
    public Response get(@PathParam("week") String weekValue, @QueryParam("practiceId") String practiceValue) {
        LocalDate week = week(weekValue);
        if (week == null) return error(400, "Choose a Monday as the start of the week.");
        try (Connection connection = dataSource.getConnection()) {
            Scope scope = scope(connection, practiceValue);
            if (scope == null) return error(403, "You cannot access this practice's rota.");
            Data data = loadData(connection, scope.practiceId(), week);
            Plan draft = null;
            Plan published = null;
            int revision = 0;
            String publishedAt = null;
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT draft::text, published::text, revision, published_at FROM practice_rotas WHERE practice_id=? AND week_start=?")) {
                statement.setObject(1, scope.practiceId());
                statement.setObject(2, week);
                try (ResultSet rs = statement.executeQuery()) {
                    if (rs.next()) {
                        if (scope.manage() && rs.getString(1) != null) draft = mapper.readValue(rs.getString(1), Plan.class);
                        if (rs.getString(2) != null) published = mapper.readValue(rs.getString(2), Plan.class);
                        revision = rs.getInt(3);
                        if (rs.getTimestamp(4) != null) publishedAt = rs.getTimestamp(4).toInstant().toString();
                    }
                }
            }
            List<String> conflicts = published == null ? List.of() : conflicts(published, data);
            List<Colleague> visible = scope.manage() ? data.colleagues() : data.colleagues().stream()
                    .map(p -> new Colleague(p.id(), p.name(), p.role(), null, List.of())).toList();
            return Response.ok(new RotaResponse(scope.practiceId().toString(), scope.practiceName(), scope.manage(),
                    revision, draft, published, publishedAt, visible, data.schedule(),
                    scope.manage() ? data.absences() : List.of(), conflicts, data.periods()))
                    .header("Cache-Control", "no-store").build();
        } catch (SQLException | JsonProcessingException exception) {
            LOG.error("Could not load rota.", exception);
            return error(500, "The rota could not be loaded.");
        }
    }

    @PUT
    @Path("/{week}")
    public Response save(@PathParam("week") String weekValue, @QueryParam("practiceId") String practiceValue, SaveRequest request) {
        LocalDate week = week(weekValue);
        if (week == null || request == null || request.plan() == null || request.revision() == null || request.publish() == null)
            return error(400, "Provide a Monday, rota, revision and publish choice.");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                Scope scope = scope(connection, practiceValue);
                if (scope == null || !scope.manage()) {
                    connection.rollback();
                    return error(403, "Only the owner, practice manager or head nurse can manage this rota.");
                }

                try (PreparedStatement lock = connection.prepareStatement("SELECT id FROM practices WHERE id=? FOR UPDATE")) {
                    lock.setObject(1, scope.practiceId());
                    lock.executeQuery().close();
                }
                Data data = loadData(connection, scope.practiceId(), week);
                String validation = validate(request.plan(), data, week);
                if (validation != null) {
                    connection.rollback();
                    return error(400, validation);
                }
                Plan snapshot = new Plan(request.plan().days().stream().map(day -> {
                    if (day.assignments().stream().noneMatch(a -> a.period() != null && !"FULL_DAY".equals(a.period())))
                        return new Day(day.date(), day.dentistIds(), day.receptionRequired(), day.assignments());
                    int weekday = LocalDate.parse(day.date()).getDayOfWeek().getValue();
                    RotaPeriodResource.Period times = data.periods().stream().filter(p -> p.dayOfWeek() == weekday).findFirst().orElseThrow();
                    return new Day(day.date(), day.dentistIds(), day.receptionRequired(), day.assignments(), times);
                }).toList());
                List<String> conflicts = conflicts(snapshot, data);
                if (request.publish() && !conflicts.isEmpty()) {
                    connection.rollback();
                    return Response.status(409).entity(Map.of("message", "Resolve rota conflicts before publishing.", "conflicts", conflicts)).build();
                }
                int revision = 0;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT revision FROM practice_rotas WHERE practice_id=? AND week_start=?")) {
                    statement.setObject(1, scope.practiceId());
                    statement.setObject(2, week);
                    try (ResultSet rs = statement.executeQuery()) { if (rs.next()) revision = rs.getInt(1); }
                }
                if (revision != request.revision()) {
                    connection.rollback();
                    return error(409, "This rota changed since you opened it. Reload before saving.");
                }
                String json = mapper.writeValueAsString(snapshot);
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO practice_rotas (practice_id, week_start, revision, draft, published, published_at)
                        VALUES (?, ?, 1, CAST(? AS jsonb), CASE WHEN ? THEN CAST(? AS jsonb) ELSE NULL END,
                                CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END)
                        ON CONFLICT (practice_id, week_start) DO UPDATE SET revision=practice_rotas.revision+1,
                          draft=EXCLUDED.draft, published=CASE WHEN ? THEN EXCLUDED.draft ELSE practice_rotas.published END,
                          published_at=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE practice_rotas.published_at END, updated_at=CURRENT_TIMESTAMP
                        """)) {
                    statement.setObject(1, scope.practiceId()); statement.setObject(2, week); statement.setString(3, json);
                    statement.setBoolean(4, request.publish()); statement.setString(5, json); statement.setBoolean(6, request.publish());
                    statement.setBoolean(7, request.publish()); statement.setBoolean(8, request.publish()); statement.executeUpdate();
                }
                connection.commit();
                return Response.ok(Map.of("revision", revision + 1, "conflicts", conflicts)).build();
            } catch (SQLException | JsonProcessingException exception) {
                try { connection.rollback(); } catch (SQLException rollback) { exception.addSuppressed(rollback); }
                throw exception;
            }
        } catch (SQLException | JsonProcessingException exception) {
            LOG.error("Could not save rota.", exception);
            return error(500, "The rota could not be saved.");
        }
    }

    @POST
    @Path("/{week}/suggestions")
    public Response suggestions(@PathParam("week") String weekValue, @QueryParam("practiceId") String practiceValue,
                                SuggestionRequest request) {
        LocalDate week = week(weekValue);
        if (week == null) return error(400, "Choose a Monday as the start of the week.");
        try (Connection connection = dataSource.getConnection()) {
            Scope scope = scope(connection, practiceValue);
            if (scope == null || !scope.manage())
                return error(403, "Only the owner, practice manager or head nurse can generate a rota.");
            Data data = loadData(connection, scope.practiceId(), week);
            if (data.schedule().size() != 7) return error(400, "Configure all practice working days before generating the rota.");
            List<Day> days;
            if (request == null || request.days() == null) {
                List<String> dentists = data.colleagues().stream().filter(p -> "DENTIST".equals(p.role())).map(Colleague::id).toList();
                days = data.schedule().stream().filter(Schedule::working)
                        .map(day -> new Day(week.plusDays(day.dayOfWeek() - 1).toString(), dentists, 2, List.of())).toList();
            } else {
                days = new ArrayList<>();
                for (SuggestionDay day : request.days()) {
                    if (day == null) return error(400, "Invalid rota day.");
                    days.add(new Day(day.date(), day.dentistIds(), day.receptionRequired(), List.of()));
                }
            }
            String validation = validate(new Plan(days), data, week);
            if (validation != null) return error(400, validation);
            RotaSuggestionService.Suggested result = RotaSuggestionService.generate(data.colleagues(), days, data.absences());
            return Response.ok(new SuggestionResponse(result.plan(), result.warnings()))
                    .header("Cache-Control", "no-store").build();
        } catch (SQLException exception) {
            LOG.error("Could not generate rota suggestions.", exception);
            return error(500, "Rota suggestions could not be generated.");
        }
    }

    private Scope scope(Connection connection, String requested) throws SQLException {
        UUID requestedId = null;
        if (requested != null && !requested.isBlank()) {
            try { requestedId = UUID.fromString(requested); } catch (IllegalArgumentException ex) { return null; }
        }
        String query = """
                SELECT p.id, p.name, a.account_type, a.job_role
                FROM accounts a JOIN practices p ON p.practice_group_id=a.practice_group_id
                WHERE a.keycloak_user_id=? AND p.id=COALESCE(CAST(? AS uuid), a.practice_id)
                  AND (a.account_type='EMPLOYER' OR p.id=a.practice_id)
                """;
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            statement.setString(1, token.getSubject()); statement.setObject(2, requestedId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) return null;
                boolean manage = ("EMPLOYER".equals(rs.getString(3)) && identity.hasRole("EMPLOYER"))
                        || (identity.hasRole("PRACTICE_MANAGER") && "PRACTICE_MANAGER".equals(rs.getString(4)))
                        || ("HEAD_NURSE".equals(rs.getString(4)) && identity.hasRole("EMPLOYEE"));
                return new Scope(rs.getObject(1, UUID.class), rs.getString(2), manage);
            }
        }
    }

    private Data loadData(Connection connection, UUID practice, LocalDate week) throws SQLException {
        List<Colleague> colleagues = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT id, COALESCE(NULLIF(TRIM(CONCAT(first_name, ' ', last_name)), ''), username) AS name,
                       job_role, contract_type, ARRAY(SELECT d.day_of_week FROM employee_agreed_working_days d
                       WHERE d.account_id=a.id ORDER BY d.day_of_week) AS days
                FROM accounts a WHERE practice_id=? AND account_type='EMPLOYEE' AND job_role IN
                    ('DENTIST','DENTAL_NURSE','TRAINEE_DENTAL_NURSE','HEAD_NURSE','DENTAL_RECEPTIONIST')
                ORDER BY name,id
                """)) {
            statement.setObject(1, practice);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) colleagues.add(new Colleague(rs.getObject(1, UUID.class).toString(), rs.getString(2),
                        rs.getString(3), rs.getString(4), java.util.Arrays.stream((Short[]) rs.getArray(5).getArray()).map(Short::intValue).toList()));
            }
        }
        List<Schedule> schedule = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT day_of_week,is_working,start_time,end_time FROM practice_weekly_schedule WHERE practice_id=? ORDER BY day_of_week")) {
            statement.setObject(1, practice);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) schedule.add(new Schedule(rs.getInt(1), rs.getBoolean(2),
                        rs.getTime(3) == null ? null : rs.getTime(3).toString(), rs.getTime(4) == null ? null : rs.getTime(4).toString()));
            }
        }
        List<Absence> absences = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT account_id,start_date,end_date,day_period FROM leave_requests WHERE practice_id=? AND status='APPROVED'
                  AND start_date<=? AND end_date>=?
                """)) {
            statement.setObject(1, practice); statement.setObject(2, week.plusDays(6)); statement.setObject(3, week);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) absences.add(new Absence(rs.getObject(1, UUID.class).toString(), rs.getDate(2).toString(), rs.getDate(3).toString(), rs.getString(4)));
            }
        }
        return new Data(colleagues, schedule, absences, RotaPeriods.load(connection, practice));
    }

    String validate(Plan plan, Data data, LocalDate week) {
        if (plan.days() == null || plan.days().size() > 7 || data.schedule().size() != 7) return "Configure all practice working days before saving the rota.";
        Map<String, Colleague> people = new HashMap<>();
        data.colleagues().forEach(p -> people.put(p.id(), p));
        Set<String> dates = new HashSet<>();
        for (Day day : plan.days()) {
            if (day == null || day.date() == null || day.dentistIds() == null || day.assignments() == null
                    || day.receptionRequired() == null || day.receptionRequired() < 0 || day.receptionRequired() > 100)
                return "Invalid rota day or reception requirement.";
            LocalDate date;
            try { date = LocalDate.parse(day.date()); } catch (DateTimeParseException ex) { return "Invalid rota date."; }
            if (date.isBefore(week) || date.isAfter(week.plusDays(6)) || !dates.add(day.date())
                    || data.schedule().stream().noneMatch(s -> s.dayOfWeek() == date.getDayOfWeek().getValue() && s.working()))
                return "Rota days must be unique and within the practice's working week.";
            if (new HashSet<>(day.dentistIds()).size() != day.dentistIds().size()) return "A dentist cannot be listed twice.";
            for (String id : day.dentistIds()) if (!people.containsKey(id) || !"DENTIST".equals(people.get(id).role())) return "Select dentists from this practice.";
            Map<String, Set<String>> assigned = new HashMap<>();
            for (Assignment assignment : day.assignments()) {
                if (assignment == null || !people.containsKey(assignment.colleagueId())) return "Select a valid colleague.";
                String period = assignment.period() == null ? "FULL_DAY" : assignment.period();
                if (!Set.of("FULL_DAY", "AM", "PM").contains(period)) return "Choose full day, AM or PM.";
                if (!"FULL_DAY".equals(period) && data.periods().stream().noneMatch(p -> p.dayOfWeek() == date.getDayOfWeek().getValue() && Boolean.TRUE.equals(p.valid())))
                    return "Configure valid AM and PM times for " + day.date() + " before adding half-day assignments.";
                Set<String> occupied = assigned.computeIfAbsent(assignment.colleagueId(), id -> new HashSet<>());
                if ((!"PM".equals(period) && !occupied.add("AM")) || (!"AM".equals(period) && !occupied.add("PM")))
                    return "A colleague cannot have overlapping assignments.";
                String role = people.get(assignment.colleagueId()).role();
                if ("RECEPTION".equals(assignment.location())) {
                    if (assignment.dentistId() != null || !Set.of("DENTAL_RECEPTIONIST", "DENTAL_NURSE", "HEAD_NURSE").contains(role)) return "Invalid reception assignment.";
                } else if ("SURGERY".equals(assignment.location())) {
                    if (!Set.of("DENTAL_NURSE", "TRAINEE_DENTAL_NURSE", "HEAD_NURSE").contains(role)
                            || !day.dentistIds().contains(assignment.dentistId())) return "Invalid surgery assignment.";
                } else if (!("ADMIN".equals(assignment.location()) && "HEAD_NURSE".equals(role) && assignment.dentistId() == null)) return "Invalid assignment.";
            }
        }
        long working = data.schedule().stream().filter(Schedule::working).count();
        return dates.size() == working ? null : "Include every configured practice working day.";
    }

    List<String> conflicts(Plan plan, Data data) {
        Map<String, Colleague> people = new HashMap<>();
        data.colleagues().forEach(p -> people.put(p.id(), p));
        List<String> warnings = new ArrayList<>();
        for (Day day : plan.days()) {
            LocalDate date = LocalDate.parse(day.date());
            if (data.schedule().stream().noneMatch(s -> s.dayOfWeek() == date.getDayOfWeek().getValue() && s.working()))
                warnings.add(day.date() + ": practice is no longer scheduled to be open.");
            if (day.assignments().stream().anyMatch(a -> a.period() != null && !"FULL_DAY".equals(a.period()))
                    && data.periods().stream().noneMatch(p -> p.dayOfWeek() == date.getDayOfWeek().getValue() && Boolean.TRUE.equals(p.valid())))
                warnings.add(day.date() + ": AM and PM times are missing or invalid.");
            if (day.periodTimes() != null) {
                var current = data.periods().stream().filter(p -> p.dayOfWeek() == date.getDayOfWeek().getValue()).findFirst();
                if (current.isEmpty() || !sameTimes(day.periodTimes(), current.get()))
                    warnings.add(day.date() + ": AM and PM times have changed since this rota was saved.");
            }
            for (String id : day.dentistIds()) checkAvailability(people.get(id), date, "FULL_DAY", data.absences(), warnings);
            for (Assignment assignment : day.assignments()) {
                Colleague person = people.get(assignment.colleagueId());
                checkAvailability(person, date, assignment.period(), data.absences(), warnings);
                if (person != null && (("SURGERY".equals(assignment.location()) && !Set.of("DENTAL_NURSE", "TRAINEE_DENTAL_NURSE", "HEAD_NURSE").contains(person.role()))
                        || ("RECEPTION".equals(assignment.location()) && !Set.of("DENTAL_RECEPTIONIST", "DENTAL_NURSE", "HEAD_NURSE").contains(person.role()))
                        || ("ADMIN".equals(assignment.location()) && !"HEAD_NURSE".equals(person.role()))))
                    warnings.add(day.date() + ": " + person.name() + " no longer has the role for this assignment.");
            }
            for (String period : List.of("AM", "PM")) {
                long reception = day.assignments().stream().filter(a -> "RECEPTION".equals(a.location()) && RotaPeriods.overlaps(a.period(), period)).count();
                if (reception < day.receptionRequired()) warnings.add(day.date() + " " + period + ": reception needs " + (day.receptionRequired() - reception) + " more colleague(s).");
                for (String dentist : day.dentistIds()) {
                    long qualified = day.assignments().stream().filter(a -> "SURGERY".equals(a.location()) && dentist.equals(a.dentistId())
                            && RotaPeriods.overlaps(a.period(), period)
                            && people.containsKey(a.colleagueId()) && Set.of("DENTAL_NURSE", "HEAD_NURSE").contains(people.get(a.colleagueId()).role())).count();
                    long trainees = day.assignments().stream().filter(a -> "SURGERY".equals(a.location()) && dentist.equals(a.dentistId())
                            && RotaPeriods.overlaps(a.period(), period)
                            && people.containsKey(a.colleagueId()) && "TRAINEE_DENTAL_NURSE".equals(people.get(a.colleagueId()).role())).count();
                    String name = people.containsKey(dentist) ? people.get(dentist).name() : "Former colleague";
                    if (people.containsKey(dentist) && !"DENTIST".equals(people.get(dentist).role()))
                        warnings.add(day.date() + ": " + name + " is no longer a dentist.");
                    if (qualified != 1) warnings.add(day.date() + " " + period + ": " + name + " requires exactly one qualified nurse.");
                    if (trainees > 1) warnings.add(day.date() + " " + period + ": " + name + " has more than one trainee.");
                }
            }
        }
        return warnings;
    }

    private static boolean sameTimes(RotaPeriodResource.Period a, RotaPeriodResource.Period b) {
        return java.time.LocalTime.parse(a.amStart()).equals(java.time.LocalTime.parse(b.amStart()))
                && java.time.LocalTime.parse(a.amEnd()).equals(java.time.LocalTime.parse(b.amEnd()))
                && java.time.LocalTime.parse(a.pmStart()).equals(java.time.LocalTime.parse(b.pmStart()))
                && java.time.LocalTime.parse(a.pmEnd()).equals(java.time.LocalTime.parse(b.pmEnd()));
    }

    private void checkAvailability(Colleague person, LocalDate date, String period, List<Absence> absences, List<String> warnings) {
        if (person == null) { warnings.add(date + ": an assigned colleague is no longer in this practice."); return; }
        if ("PART_TIME".equals(person.contractType()) && !person.agreedWorkingDays().contains(date.getDayOfWeek().getValue()))
            warnings.add(date + ": " + person.name() + " is not available on this agreed working day.");
        if (absences.stream().anyMatch(a -> a.colleagueId().equals(person.id()) && a.startDate().compareTo(date.toString()) <= 0 && a.endDate().compareTo(date.toString()) >= 0 && RotaPeriods.overlaps(a.period(), period)))
            warnings.add(date + " " + (period == null ? "FULL_DAY" : period) + ": " + person.name() + " is unavailable.");
    }
    private static LocalDate week(String value) {
        try { LocalDate date = LocalDate.parse(value); return date.getDayOfWeek() == DayOfWeek.MONDAY ? date : null; }
        catch (DateTimeParseException | NullPointerException ex) { return null; }
    }
    private static Response error(int status, String message) { return Response.status(status).entity(Map.of("message", message)).build(); }
    private record Scope(UUID practiceId, String practiceName, boolean manage) {}
    record Data(List<Colleague> colleagues, List<Schedule> schedule, List<Absence> absences, List<RotaPeriodResource.Period> periods) {}
    public record Colleague(String id, String name, String role, String contractType, List<Integer> agreedWorkingDays) {}
    public record Schedule(int dayOfWeek, boolean working, String startTime, String endTime) {}
    public record Absence(String colleagueId, String startDate, String endDate, String period) {
        public Absence(String colleagueId, String startDate, String endDate) { this(colleagueId, startDate, endDate, "FULL_DAY"); }
    }
    public record Assignment(String colleagueId, String location, String dentistId, String period) {
        public Assignment(String colleagueId, String location, String dentistId) { this(colleagueId, location, dentistId, "FULL_DAY"); }
    }
    public record Day(String date, List<String> dentistIds, Integer receptionRequired, List<Assignment> assignments,
                      RotaPeriodResource.Period periodTimes) {
        public Day(String date, List<String> dentistIds, Integer receptionRequired, List<Assignment> assignments) {
            this(date, dentistIds, receptionRequired, assignments, null);
        }
    }
    public record Plan(List<Day> days) {}
    public record SaveRequest(Integer revision, Boolean publish, Plan plan) {}
    public record SuggestionDay(String date, List<String> dentistIds, Integer receptionRequired) {}
    public record SuggestionRequest(List<SuggestionDay> days) {}
    public record SuggestionResponse(Plan plan, List<String> warnings) {}
    public record RotaResponse(String practiceId, String practiceName, boolean canManage, int revision, Plan draft,
                               Plan published, String publishedAt, List<Colleague> colleagues, List<Schedule> schedule,
                               List<Absence> absences, List<String> publishedConflicts, List<RotaPeriodResource.Period> periods) {}
}
