package dev.dunno.emula;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZonedDateTime;

final class WatchSwitchTime {
    private WatchSwitchTime() {}

    static LocalDateTime next(ZonedDateTime now, LocalTime time) {
        LocalDateTime today = now.toLocalDate().atTime(time);
        return today.atZone(now.getZone()).isAfter(now) ? today : today.plusDays(1);
    }

    static boolean due(long now, long scheduled) {
        return now >= scheduled && now - scheduled < 15 * 60_000L;
    }
}
