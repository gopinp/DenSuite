package uk.dentsuite.dentstaff;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class RotaSuggestionService {
    private RotaSuggestionService() {}

    record Suggested(RotaResource.Plan plan, List<String> warnings) {}

    static Suggested generate(List<RotaResource.Colleague> colleagues, List<RotaResource.Day> days,
                              List<RotaResource.Absence> absences) {
        Map<String, RotaResource.Colleague> people = new HashMap<>();
        colleagues.forEach(person -> people.put(person.id(), person));
        Map<String, Integer> counts = new HashMap<>();
        Map<String, Integer> pairs = new HashMap<>();
        List<RotaResource.Day> output = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (RotaResource.Day day : days.stream().sorted(Comparator.comparing(RotaResource.Day::date)).toList()) {
            LocalDate date = LocalDate.parse(day.date());
            List<RotaResource.Colleague> available = new ArrayList<>();
            for (RotaResource.Colleague person : colleagues) {
                if ("PART_TIME".equals(person.contractType()) && person.agreedWorkingDays().isEmpty()) {
                    warnings.add(day.date() + ": " + person.name() + ": agreed working days are not set.");
                    continue;
                }
                var leave = absences.stream().filter(absence -> absence.colleagueId().equals(person.id())
                        && absence.startDate().compareTo(day.date()) <= 0 && absence.endDate().compareTo(day.date()) >= 0).toList();
                boolean onLeave = !leave.isEmpty();
                if (onLeave && leave.stream().allMatch(absence -> "AM".equals(absence.period()) || "PM".equals(absence.period())))
                    warnings.add(day.date() + ": " + person.name() + " has half-day leave and was excluded from full-day suggestions; check remaining availability.");
                if (!onLeave && (!"PART_TIME".equals(person.contractType())
                        || person.agreedWorkingDays().contains(date.getDayOfWeek().getValue()))) available.add(person);
            }
            Set<String> used = new HashSet<>();
            List<RotaResource.Assignment> assignments = new ArrayList<>();
            for (int i = 0; i < day.receptionRequired(); i++) {
                RotaResource.Colleague person = choose(free(available, used, "DENTAL_RECEPTIONIST"), null, counts, pairs);
                if (person == null) break;
                assign(assignments, used, counts, pairs, person, "RECEPTION", null);
            }
            List<RotaResource.Colleague> dentists = new ArrayList<>();
            for (String id : day.dentistIds()) {
                RotaResource.Colleague dentist = people.get(id);
                if (available.contains(dentist)) dentists.add(dentist);
                else warnings.add(day.date() + ": " + dentist.name() + ": unavailable; confirm dentist cover.");
            }
            List<RotaResource.Colleague> nurses = match(dentists, free(available, used, "DENTAL_NURSE"), counts, pairs);
            List<String> covered = new ArrayList<>();
            for (int i = 0; i < dentists.size(); i++) {
                RotaResource.Colleague dentist = dentists.get(i);
                RotaResource.Colleague nurse = nurses.get(i);
                if (nurse == null) warnings.add(day.date() + ": " + dentist.name() + ": no qualified nurse assigned.");
                else {
                    assign(assignments, used, counts, pairs, nurse, "SURGERY", dentist.id());
                    covered.add(dentist.id());
                }
            }
            long reception = assignments.stream().filter(a -> "RECEPTION".equals(a.location())).count();
            while (reception < day.receptionRequired()) {
                RotaResource.Colleague nurse = choose(free(available, used, "DENTAL_NURSE"), null, counts, pairs);
                if (nurse == null) break;
                assign(assignments, used, counts, pairs, nurse, "RECEPTION", null);
                reception++;
            }
            if (reception < day.receptionRequired())
                warnings.add(day.date() + ": Reception needs " + (day.receptionRequired() - reception) + " more colleague(s).");
            for (String dentist : covered) {
                RotaResource.Colleague trainee = choose(free(available, used, "TRAINEE_DENTAL_NURSE"), dentist, counts, pairs);
                if (trainee == null) break;
                assign(assignments, used, counts, pairs, trainee, "SURGERY", dentist);
            }
            output.add(new RotaResource.Day(day.date(), day.dentistIds(), day.receptionRequired(), assignments));
        }
        return new Suggested(new RotaResource.Plan(output), warnings);
    }

    private static List<RotaResource.Colleague> free(List<RotaResource.Colleague> people, Set<String> used, String role) {
        return people.stream().filter(person -> role.equals(person.role()) && !used.contains(person.id())).toList();
    }

    private static RotaResource.Colleague choose(List<RotaResource.Colleague> candidates, String dentist,
                                                 Map<String, Integer> counts, Map<String, Integer> pairs) {
        return candidates.stream().min(Comparator
                .comparingInt((RotaResource.Colleague p) -> dentist == null ? 0 : pairs.getOrDefault(p.id() + ":" + dentist, 0))
                .thenComparingInt(p -> counts.getOrDefault(p.id(), 0))
                .thenComparing(RotaResource.Colleague::name).thenComparing(RotaResource.Colleague::id)).orElse(null);
    }

    private static void assign(List<RotaResource.Assignment> assignments, Set<String> used, Map<String, Integer> counts,
                               Map<String, Integer> pairs, RotaResource.Colleague person, String location, String dentist) {
        assignments.add(new RotaResource.Assignment(person.id(), location, dentist));
        used.add(person.id());
        counts.merge(person.id(), 1, Integer::sum);
        if (dentist != null) pairs.merge(person.id() + ":" + dentist, 1, Integer::sum);
    }

    private static List<RotaResource.Colleague> match(List<RotaResource.Colleague> dentists,
            List<RotaResource.Colleague> available, Map<String, Integer> counts, Map<String, Integer> pairs) {
        List<RotaResource.Colleague> candidates = available.stream()
                .sorted(Comparator.comparing(RotaResource.Colleague::name).thenComparing(RotaResource.Colleague::id)).toList();
        int rows = dentists.size(), columns = Math.max(rows, candidates.size());
        long[] u = new long[rows + 1], v = new long[columns + 1];
        int[] matched = new int[columns + 1], previous = new int[columns + 1];
        for (int row = 1; row <= rows; row++) {
            matched[0] = row;
            long[] minimum = new long[columns + 1];
            java.util.Arrays.fill(minimum, Long.MAX_VALUE / 4);
            boolean[] used = new boolean[columns + 1];
            int column = 0;
            do {
                used[column] = true;
                int current = matched[column], nextColumn = 0;
                long delta = Long.MAX_VALUE / 4;
                for (int next = 1; next <= columns; next++) {
                    if (used[next]) continue;
                    long cost;
                    if (next <= candidates.size()) {
                        RotaResource.Colleague nurse = candidates.get(next - 1);
                        cost = pairs.getOrDefault(nurse.id() + ":" + dentists.get(current - 1).id(), 0) * 1000000L
                                + counts.getOrDefault(nurse.id(), 0) * 1000L + next;
                    } else cost = 1000000000L;
                    long reduced = cost - u[current] - v[next];
                    if (reduced < minimum[next]) { minimum[next] = reduced; previous[next] = column; }
                    if (minimum[next] < delta) { delta = minimum[next]; nextColumn = next; }
                }
                for (int next = 0; next <= columns; next++) {
                    if (used[next]) { u[matched[next]] += delta; v[next] -= delta; }
                    else minimum[next] -= delta;
                }
                column = nextColumn;
            } while (matched[column] != 0);
            do {
                int next = previous[column];
                matched[column] = matched[next];
                column = next;
            } while (column != 0);
        }
        List<RotaResource.Colleague> result = new ArrayList<>(java.util.Collections.nCopies(rows, null));
        for (int column = 1; column <= columns; column++)
            if (matched[column] != 0 && column <= candidates.size()) result.set(matched[column] - 1, candidates.get(column - 1));
        return result;
    }
}
