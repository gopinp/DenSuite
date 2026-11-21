package uk.dentsuite.dentstaff;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PracticeSchedulePeriodsTest {
    private List<PracticeScheduleResource.ScheduleDay> days() {
        return IntStream.rangeClosed(1, 7).mapToObj(i ->
                new PracticeScheduleResource.ScheduleDay(i, i == 1, i == 1 ? "08:30" : null, i == 1 ? "17:30" : null)).toList();
    }

    @Test
    void acceptsLegacyAndCombinedSchedules() {
        assertNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days())));
        assertNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(), List.of())));
        var period = new RotaPeriodResource.Period(1, "08:30", "12:30", "13:00", "17:30", null);
        assertNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(), List.of(period))));
    }

    @Test
    void rejectsClosedDaysDuplicatesAndInvalidBoundaries() {
        var good = new RotaPeriodResource.Period(1, "08:30", "12:30", "13:00", "17:30", null);
        assertNotNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(), List.of(good, good))));
        assertNotNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(),
                List.of(new RotaPeriodResource.Period(6, "08:30", "12:30", "13:00", "17:30", null)))));
        assertNotNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(),
                List.of(new RotaPeriodResource.Period(1, "09:00", "12:30", "13:00", "17:30", null)))));
        assertNotNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(days(),
                List.of(new RotaPeriodResource.Period(1, "08:30", "13:30", "13:00", "17:30", null)))));
    }

    @Test
    void acceptsOvernightSchedule() {
        var overnight = IntStream.rangeClosed(1, 7).mapToObj(i ->
                new PracticeScheduleResource.ScheduleDay(i, i == 6, i == 6 ? "20:00" : null, i == 6 ? "04:00" : null)).toList();
        var period = new RotaPeriodResource.Period(6, "20:00", "23:00", "00:00", "04:00", null);
        assertNull(PracticeScheduleResource.validate(new PracticeScheduleResource.ScheduleRequest(overnight, List.of(period))));
    }
}
