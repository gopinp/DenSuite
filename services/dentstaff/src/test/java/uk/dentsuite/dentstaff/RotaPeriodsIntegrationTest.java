package uk.dentsuite.dentstaff;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RotaPeriodsIntegrationTest {
    private final RotaResource resource = new RotaResource();
    private final LocalDate monday = LocalDate.of(2026, 11, 23);
    private final List<RotaResource.Colleague> people = List.of(
            new RotaResource.Colleague("d", "Dentist", "DENTIST", "FULL_TIME", List.of()),
            new RotaResource.Colleague("n1", "Nurse one", "DENTAL_NURSE", "FULL_TIME", List.of()),
            new RotaResource.Colleague("n2", "Nurse two", "DENTAL_NURSE", "FULL_TIME", List.of()),
            new RotaResource.Colleague("t", "Trainee", "TRAINEE_DENTAL_NURSE", "FULL_TIME", List.of()),
            new RotaResource.Colleague("r", "Reception", "DENTAL_RECEPTIONIST", "FULL_TIME", List.of()));
    private final List<RotaResource.Schedule> schedule = java.util.stream.IntStream.rangeClosed(1, 7)
            .mapToObj(i -> new RotaResource.Schedule(i, i == 1, i == 1 ? "08:30" : null, i == 1 ? "17:30" : null)).toList();
    private final RotaPeriodResource.Period times = new RotaPeriodResource.Period(1, "08:30", "12:30", "13:00", "17:30", true);
    private RotaResource.Data data(List<RotaResource.Absence> leave) {
        return new RotaResource.Data(people, schedule, leave, List.of(times));
    }
    private RotaResource.Assignment assignment(String id, String location, String dentist, String period) {
        return new RotaResource.Assignment(id, location, dentist, period);
    }
    private RotaResource.Plan plan(RotaResource.Assignment... assignments) {
        return new RotaResource.Plan(List.of(new RotaResource.Day(monday.toString(), List.of("d"), 1, List.of(assignments))));
    }

    @Test
    void allowsDifferentNonOverlappingAssignmentsAndChecksEachPeriod() {
        var plan = plan(assignment("n1", "SURGERY", "d", "AM"), assignment("n2", "SURGERY", "d", "PM"),
                assignment("r", "RECEPTION", null, "FULL_DAY"), assignment("t", "SURGERY", "d", "AM"));
        assertNull(resource.validate(plan, data(List.of()), monday));
        assertTrue(resource.conflicts(plan, data(List.of())).isEmpty());
        var missing = plan(assignment("n1", "SURGERY", "d", "AM"), assignment("r", "RECEPTION", null, "AM"),
                assignment("t", "SURGERY", "d", "PM"));
        var warnings = resource.conflicts(missing, data(List.of()));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("PM") && w.contains("qualified")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("PM") && w.contains("reception")));
    }

    @Test
    void rejectsOverlapsAndRespectsHalfDayAbsence() {
        var valid = plan(assignment("n1", "SURGERY", "d", "AM"), assignment("n1", "RECEPTION", null, "PM"),
                assignment("n2", "SURGERY", "d", "PM"), assignment("r", "RECEPTION", null, "AM"));
        assertNull(resource.validate(valid, data(List.of()), monday));
        var leave = List.of(new RotaResource.Absence("n1", monday.toString(), monday.toString(), "PM"));
        assertTrue(resource.conflicts(valid, data(leave)).stream().anyMatch(w -> w.contains("PM") && w.contains("Nurse one")));
        assertFalse(resource.conflicts(valid, data(leave)).stream().anyMatch(w -> w.contains("AM") && w.contains("Nurse one")));
        var overlap = plan(assignment("n1", "SURGERY", "d", "FULL_DAY"), assignment("n1", "RECEPTION", null, "PM"));
        assertNotNull(resource.validate(overlap, data(List.of()), monday));
    }

    @Test
    void oldJsonIsFullDayAndSuggestionsAvoidHalfDayLeave() throws Exception {
        var old = new ObjectMapper().readValue("{\"days\":[{\"date\":\"2026-11-23\",\"dentistIds\":[\"d\"],\"receptionRequired\":1,\"assignments\":[{\"colleagueId\":\"n1\",\"location\":\"SURGERY\",\"dentistId\":\"d\"},{\"colleagueId\":\"r\",\"location\":\"RECEPTION\",\"dentistId\":null}]}]}", RotaResource.Plan.class);
        assertTrue(resource.conflicts(old, data(List.of())).isEmpty());
        var leave = List.of(new RotaResource.Absence("n1", monday.toString(), monday.toString(), "AM"));
        var suggested = RotaSuggestionService.generate(people, old.days(), leave);
        assertTrue(suggested.plan().days().get(0).assignments().stream().noneMatch(a -> a.colleagueId().equals("n1")));
        assertTrue(suggested.warnings().stream().anyMatch(w -> w.contains("Nurse one") && w.contains("half-day leave")));
    }

    @Test
    void flagsChangedOrMissingSavedPeriodTimes() {
        var saved = new RotaResource.Plan(List.of(new RotaResource.Day(monday.toString(), List.of("d"), 1,
                List.of(assignment("n1", "SURGERY", "d", "AM"), assignment("n2", "SURGERY", "d", "PM"),
                        assignment("r", "RECEPTION", null, "FULL_DAY")), times)));
        assertTrue(resource.conflicts(saved, data(List.of())).isEmpty());
        var changed = new RotaPeriodResource.Period(1, "08:30", "12:00", "13:00", "17:30", true);
        assertTrue(resource.conflicts(saved, new RotaResource.Data(people, schedule, List.of(), List.of(changed)))
                .stream().anyMatch(w -> w.contains("times have changed")));
        assertTrue(resource.conflicts(saved, new RotaResource.Data(people, schedule, List.of(), List.of()))
                .stream().anyMatch(w -> w.contains("times are missing")));
    }
}
