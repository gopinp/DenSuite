package uk.dentsuite.dentstaff;

import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RotaPeriodsTest {
    private static LocalTime time(String value) {
        return LocalTime.parse(value);
    }

    @Test
    void allowsAdjacentPeriodsAndGapWithinOpeningHours() {
        assertTrue(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:30"), time("12:30"), time("12:30"), time("17:30")));
        assertTrue(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:30"), time("12:00"), time("13:00"), time("17:30")));
    }

    @Test
    void rejectsOverlapAndPeriodsOutsideOpeningHours() {
        assertFalse(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:30"), time("13:00"), time("12:30"), time("17:30")));
        assertFalse(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:00"), time("12:30"), time("13:00"), time("17:30")));
        assertFalse(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:30"), time("12:30"), time("13:00"), time("18:00")));
        assertFalse(RotaPeriods.valid(time("08:30"), time("17:30"), time("08:30"), time("08:30"), time("13:00"), time("17:30")));
    }

    @Test
    void supportsOvernightOpeningHours() {
        assertTrue(RotaPeriods.valid(time("20:00"), time("04:00"), time("20:00"), time("23:00"), time("00:00"), time("04:00")));
        assertFalse(RotaPeriods.valid(time("20:00"), time("04:00"), time("20:00"), time("01:00"), time("00:00"), time("04:00")));
    }

    @Test
    void calculatesStoredHoursAndOverlap() {
        var periods = new RotaPeriodResource.Period(1, "08:30", "12:45", "13:00", "17:20", true);
        assertEquals(new BigDecimal("4.25"), RotaPeriods.hours(periods, "AM"));
        assertEquals(new BigDecimal("4.33"), RotaPeriods.hours(periods, "PM"));
        assertFalse(RotaPeriods.overlaps("AM", "PM"));
        assertTrue(RotaPeriods.overlaps(null, "AM"));
        assertTrue(RotaPeriods.overlaps("FULL_DAY", "PM"));
    }
}
