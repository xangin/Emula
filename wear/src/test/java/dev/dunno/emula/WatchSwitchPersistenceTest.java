package dev.dunno.emula;

import android.content.SharedPreferences;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** Tests the actual preference updates without an alarm or NFC device. */
public class WatchSwitchPersistenceTest {
    private final Map<String, Object> values = new HashMap<>();

    private final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> {
                if (method.getName().equals("getBoolean") || method.getName().equals("getInt"))
                    return values.getOrDefault(args[0], args[1]);
                throw new AssertionError(method.getName());
            });

    private SharedPreferences.Editor editor() {
        return (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "putString": values.put((String) args[0], args[1]); return proxy;
                        case "remove": values.remove(args[0]); return proxy;
                        default: throw new AssertionError(method.getName());
                    }
                });
    }

    private static final ZonedDateTime NOW =
            ZonedDateTime.parse("2026-12-21T18:30:00+08:00[Asia/Taipei]");

    @Test public void oneShotRetainsTimeWithoutRemainingArmed() {
        LocalDateTime time = NOW.toLocalDate().atTime(8, 0);
        values.put("card.once", time.toString());
        values.put("daily.once", false);
        WatchSwitchAlarm.consumeDue(prefs, editor(), "once", time, NOW);
        assertFalse(values.containsKey("card.once"));
        assertFalse(values.containsKey("daily.once"));
        assertEquals(time.toString(), values.get("completed.once"));
    }

    @Test public void twoDailySchedulesRetainModeAndTimeOverThirtyDays() {
        LocalDateTime morning = NOW.toLocalDate().atTime(8, 0);
        LocalDateTime evening = NOW.toLocalDate().atTime(18, 0);
        values.put("card.morning", morning.toString());
        values.put("daily.morning", true);
        values.put("card.evening", evening.toString());
        values.put("daily.evening", true);
        for (int day = 0; day < 30; day++) {
            // Both occurrences are due, even if skipped for lateness.
            WatchSwitchAlarm.consumeDue(prefs, editor(), "morning", morning.plusDays(day), NOW.plusDays(day));
            WatchSwitchAlarm.consumeDue(prefs, editor(), "evening", evening.plusDays(day), NOW.plusDays(day));
            assertEquals(morning.plusDays(day + 1).toString(), values.get("card.morning"));
            assertEquals(evening.plusDays(day + 1).toString(), values.get("card.evening"));
            assertEquals(true, values.get("daily.morning"));
            assertEquals(true, values.get("daily.evening"));
        }
        assertFalse(values.containsKey("completed.morning"));
        assertFalse(values.containsKey("completed.evening"));
    }
    @Test public void selectedDaysSurviveFridayAndWeekendWithoutReturningToDaily() {
        ZonedDateTime friday = ZonedDateTime.parse("2026-12-25T08:01:00+08:00[Asia/Taipei]");
        LocalDateTime time = friday.toLocalDate().atTime(8, 0);
        values.put("card.office", time.toString());
        values.put("daily.office", false);
        values.put("days.office", WatchSwitchTime.WEEKDAYS);
        WatchSwitchAlarm.consumeDue(prefs, editor(), "office", time, friday);
        assertEquals("2026-12-28T08:00", values.get("card.office"));
        assertEquals(WatchSwitchTime.WEEKDAYS, WatchSwitchAlarm.repeatDays(prefs, "office"));
        assertFalse(values.containsKey("completed.office"));
        assertEquals(0, WatchSwitchAlarm.repeatDays(prefs, "legacy"));
        values.put("daily.legacy", true);
        assertEquals(WatchSwitchTime.ALL_DAYS, WatchSwitchAlarm.repeatDays(prefs, "legacy"));
    }
}
