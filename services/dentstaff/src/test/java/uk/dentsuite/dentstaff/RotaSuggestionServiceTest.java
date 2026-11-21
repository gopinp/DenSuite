package uk.dentsuite.dentstaff;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class RotaSuggestionServiceTest {
    private RotaResource.Colleague person(String id, String role, String contract, List<Integer> days) {
        return new RotaResource.Colleague(id, id, role, contract, days);
    }

    @Test
    void rotatesNursesAndAllowsOneOrTwoReceptionists() {
        List<RotaResource.Colleague> people = new ArrayList<>();
        List<String> dentists = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            dentists.add("d" + i);
            people.add(person("d" + i, "DENTIST", "FULL_TIME", List.of()));
            people.add(person("n" + i, "DENTAL_NURSE", "FULL_TIME", List.of()));
        }
        people.add(person("reception", "DENTAL_RECEPTIONIST", "FULL_TIME", List.of()));
        people.add(person("head", "HEAD_NURSE", "FULL_TIME", List.of()));
        List<RotaResource.Day> days = new ArrayList<>();
        for (int i = 0; i < 5; i++) days.add(new RotaResource.Day(LocalDate.of(2026, 11, 23).plusDays(i).toString(), dentists, 2, List.of()));
        var result = RotaSuggestionService.generate(people, days, List.of());
        assertEquals(5, result.plan().days().size());
        for (var day : result.plan().days()) {
            assertEquals(6, day.assignments().size());
            assertEquals(5, day.assignments().stream().filter(a -> "SURGERY".equals(a.location())).count());
            assertTrue(day.assignments().stream().noneMatch(a -> "head".equals(a.colleagueId())));
            assertEquals(6, day.assignments().stream().map(RotaResource.Assignment::colleagueId).distinct().count());
        }
        assertEquals(5, result.warnings().size());
        for (String dentist : dentists) {
            var nurses = new HashSet<String>();
            for (var day : result.plan().days()) day.assignments().stream()
                    .filter(a -> dentist.equals(a.dentistId())).forEach(a -> nurses.add(a.colleagueId()));
            assertEquals(5, nurses.size());
        }
        var one = RotaSuggestionService.generate(people,
                List.of(new RotaResource.Day("2026-11-23", dentists, 1, List.of())), List.of());
        assertTrue(one.warnings().isEmpty());
        people.add(person("extra", "DENTAL_NURSE", "FULL_TIME", List.of()));
        var two = RotaSuggestionService.generate(people, List.of(days.get(0)), List.of());
        assertEquals(2, two.plan().days().get(0).assignments().stream().filter(a -> "RECEPTION".equals(a.location())).count());
        assertTrue(two.warnings().isEmpty());
    }

    @Test
    void respectsPartTimeLeaveAndTraineeSupervision() {
        var people = List.of(person("dentist", "DENTIST", "FULL_TIME", List.of()),
                person("nurse", "DENTAL_NURSE", "PART_TIME", List.of(1)),
                person("unset", "DENTAL_NURSE", "PART_TIME", List.of()),
                person("trainee", "TRAINEE_DENTAL_NURSE", "FULL_TIME", List.of()),
                person("reception", "DENTAL_RECEPTIONIST", "FULL_TIME", List.of()));
        var days = List.of(new RotaResource.Day("2026-11-23", List.of("dentist"), 1, List.of()),
                new RotaResource.Day("2026-11-24", List.of("dentist"), 1, List.of()));
        var result = RotaSuggestionService.generate(people, days, List.of());
        assertTrue(result.plan().days().get(0).assignments().stream().anyMatch(a -> "trainee".equals(a.colleagueId())));
        assertTrue(result.plan().days().get(1).assignments().stream().noneMatch(a -> "trainee".equals(a.colleagueId())));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("agreed working days are not set")));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("no qualified nurse assigned")));
        var absent = RotaSuggestionService.generate(people, List.of(days.get(0)),
                List.of(new RotaResource.Absence("nurse", "2026-11-23", "2026-11-23")));
        assertTrue(absent.plan().days().get(0).assignments().stream().noneMatch(a -> "nurse".equals(a.colleagueId()) || "trainee".equals(a.colleagueId())));
    }
}
