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
}
