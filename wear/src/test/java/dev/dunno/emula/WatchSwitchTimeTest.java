package dev.dunno.emula;

import org.junit.Test;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import static org.junit.Assert.*;

public class WatchSwitchTimeTest {
    @Test public void nextOccurrenceUsesWatchLocalTime() {
        ZonedDateTime now = ZonedDateTime.parse("2026-12-31T23:58:30+08:00[Asia/Taipei]");
        assertEquals("2026-12-31T23:59", WatchSwitchTime.next(now, LocalTime.of(23,59)).toString());
        assertEquals("2027-01-01T00:00", WatchSwitchTime.next(now, LocalTime.MIDNIGHT).toString());
        assertEquals("2027-01-01T23:58", WatchSwitchTime.next(now, LocalTime.of(23,58)).toString());
    }

    @Test public void skipEarlyAndStaleAlarms() {
        assertFalse(WatchSwitchTime.due(999, 1000));
        assertTrue(WatchSwitchTime.due(1000, 1000));
        assertTrue(WatchSwitchTime.due(900999, 1000));
        assertFalse(WatchSwitchTime.due(901000, 1000));
    }
    @Test public void weekdaysSkipWeekendAndWeekendSkipsWeekdays() {
        ZonedDateTime fridayBefore = ZonedDateTime.parse("2026-12-25T07:59:00+08:00[Asia/Taipei]");
        ZonedDateTime fridayAfter = fridayBefore.plusMinutes(2);
        LocalTime eight = LocalTime.of(8, 0);
        assertEquals("2026-12-25T08:00", WatchSwitchTime.next(fridayBefore, eight, WatchSwitchTime.WEEKDAYS).toString());
        assertEquals("2026-12-28T08:00", WatchSwitchTime.next(fridayAfter, eight, WatchSwitchTime.WEEKDAYS).toString());
        assertEquals("2026-12-26T08:00", WatchSwitchTime.next(fridayAfter, eight, WatchSwitchTime.WEEKEND).toString());
        assertEquals("2027-01-01T08:00", WatchSwitchTime.next(fridayAfter, eight,
                WatchSwitchTime.bit(java.time.DayOfWeek.FRIDAY)).toString());
        assertThrows(IllegalArgumentException.class, () -> WatchSwitchTime.next(fridayAfter, eight, 0));
    }

    @Test public void overlapOnlyConflictsOnSharedDaysAndTime() {
        java.time.LocalDateTime friday = java.time.LocalDateTime.parse("2026-12-25T08:00");
        java.time.LocalDateTime saturday = friday.plusDays(1);
        assertFalse(WatchSwitchTime.conflicts(friday, WatchSwitchTime.WEEKDAYS, saturday, WatchSwitchTime.WEEKEND));
        assertTrue(WatchSwitchTime.conflicts(friday, WatchSwitchTime.WEEKDAYS, saturday, WatchSwitchTime.ALL_DAYS));
        assertFalse(WatchSwitchTime.conflicts(friday, WatchSwitchTime.WEEKDAYS, saturday, 0));
        assertTrue(WatchSwitchTime.conflicts(friday, WatchSwitchTime.WEEKDAYS, friday, 0));
        assertFalse(WatchSwitchTime.conflicts(friday, WatchSwitchTime.WEEKDAYS, friday.plusMinutes(1), WatchSwitchTime.WEEKDAYS));
        assertFalse(WatchSwitchTime.conflicts(friday, 0, saturday, 0));
    }

    @Test public void lateFridayAlarmCannotSwitchOnSaturday() {
        ZonedDateTime saturday = ZonedDateTime.parse("2026-12-26T00:02:00+08:00[Asia/Taipei]");
        java.time.LocalDateTime friday = saturday.minusMinutes(4).toLocalDateTime();
        assertFalse(WatchSwitchTime.allowedOnDispatch(saturday, friday, WatchSwitchTime.WEEKDAYS));
        assertTrue(WatchSwitchTime.allowedOnDispatch(saturday, friday, WatchSwitchTime.ALL_DAYS));
        assertTrue(WatchSwitchTime.allowedOnDispatch(saturday, friday, 0));
    }
}
