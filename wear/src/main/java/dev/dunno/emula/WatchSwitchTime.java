package dev.dunno.emula;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;

final class WatchSwitchTime {
    static final int ALL_DAYS = 0x7f;
    static final int WEEKDAYS = 0x1f;
    static final int WEEKEND = ALL_DAYS ^ WEEKDAYS;
    private static final String[] DAY_NAMES = {"一", "二", "三", "四", "五", "六", "日"};

    private WatchSwitchTime() {}

    static int bit(DayOfWeek day) {
        return 1 << (day.getValue() - 1);
    }

    static boolean includes(int days, DayOfWeek day) {
        return (days & bit(day)) != 0;
    }

    static LocalDateTime next(ZonedDateTime now, LocalTime time) {
        return next(now, time, ALL_DAYS);
    }

    static LocalDateTime next(ZonedDateTime now, LocalTime time, int days) {
        if (days == 0 || (days & ~ALL_DAYS) != 0) throw new IllegalArgumentException("請至少選擇一個星期");
        for (int offset = 0; offset <= 7; offset++) {
            LocalDateTime candidate = now.toLocalDate().plusDays(offset).atTime(time);
            if (includes(days, candidate.getDayOfWeek()) && candidate.atZone(now.getZone()).isAfter(now))
                return candidate;
        }
        throw new IllegalStateException("No upcoming occurrence");
    }

    static String daysLabel(int days) {
        if (days == ALL_DAYS) return "每天";
        if (days == WEEKDAYS) return "週一至週五";
        if (days == WEEKEND) return "週六、日";
        StringBuilder label = new StringBuilder("週");
        for (int day = 0; day < 7; day++) {
            if ((days & (1 << day)) == 0) continue;
            if (label.length() > 1) label.append("、");
            label.append(DAY_NAMES[day]);
        }
        return label.toString();
    }

    // Zero means one-shot; two repeating cards at the same local time conflict
    // only if they share at least one selected day.
    static boolean conflicts(LocalDateTime a, int aDays, LocalDateTime b, int bDays) {
        if (!a.toLocalTime().equals(b.toLocalTime())) return false;
        if (aDays == 0 && bDays == 0) return a.equals(b);
        if (aDays == 0) return includes(bDays, a.getDayOfWeek());
        if (bDays == 0) return includes(aDays, b.getDayOfWeek());
        return (aDays & bDays) != 0;
    }

    static boolean due(long now, long scheduled) {
        return now >= scheduled && now - scheduled < 15 * 60_000L;
    }

    static boolean allowedOnDispatch(ZonedDateTime now, LocalDateTime scheduled, int days) {
        if (days == 0) return true;
        // A late Friday alarm must not switch an Office card on Saturday.
        return includes(days, scheduled.getDayOfWeek()) && includes(days, now.getDayOfWeek());
    }
}
