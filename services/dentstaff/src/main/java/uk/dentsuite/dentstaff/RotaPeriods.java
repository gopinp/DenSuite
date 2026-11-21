package uk.dentsuite.dentstaff;

import java.time.Duration;
import java.time.LocalTime;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;
import java.math.RoundingMode;

final class RotaPeriods {
    private RotaPeriods() {}

    static int fromStart(LocalTime start, LocalTime time) {
        return (int) ((Duration.between(start, time).toMinutes() + 1440) % 1440);
    }

    static boolean valid(LocalTime start, LocalTime end, LocalTime amStart, LocalTime amEnd,
                         LocalTime pmStart, LocalTime pmEnd) {
        if (start == null || end == null || amStart == null || amEnd == null || pmStart == null || pmEnd == null) return false;
        int closing = fromStart(start, end);
        int a = fromStart(start, amStart), b = fromStart(start, amEnd);
        int c = fromStart(start, pmStart), d = fromStart(start, pmEnd);
        return closing > 0 && a < b && b <= c && c < d && d <= closing;
    }

    static List<RotaPeriodResource.Period> load(Connection connection, UUID practice) throws SQLException {
        List<RotaPeriodResource.Period> periods = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT r.day_of_week,r.am_start,r.am_end,r.pm_start,r.pm_end,
                       s.is_working,s.start_time,s.end_time
                FROM practice_rota_periods r LEFT JOIN practice_weekly_schedule s
                  ON s.practice_id=r.practice_id AND s.day_of_week=r.day_of_week
                WHERE r.practice_id=? ORDER BY r.day_of_week
                """)) {
            query.setObject(1, practice);
            try (ResultSet rs = query.executeQuery()) {
                while (rs.next()) {
                    LocalTime a = rs.getObject(2, LocalTime.class), b = rs.getObject(3, LocalTime.class);
                    LocalTime c = rs.getObject(4, LocalTime.class), d = rs.getObject(5, LocalTime.class);
                    periods.add(new RotaPeriodResource.Period(rs.getInt(1), a.toString(), b.toString(), c.toString(), d.toString(),
                            rs.getBoolean(6) && valid(rs.getObject(7, LocalTime.class), rs.getObject(8, LocalTime.class), a, b, c, d)));
                }
            }
        }
        return periods;
    }

    static BigDecimal hours(RotaPeriodResource.Period period, String part) {
        LocalTime start = LocalTime.parse("AM".equals(part) ? period.amStart() : period.pmStart());
        LocalTime end = LocalTime.parse("AM".equals(part) ? period.amEnd() : period.pmEnd());
        return BigDecimal.valueOf(fromStart(start, end)).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    static boolean overlaps(String first, String second) {
        return first == null || second == null || "FULL_DAY".equals(first) || "FULL_DAY".equals(second) || first.equals(second);
    }
}
