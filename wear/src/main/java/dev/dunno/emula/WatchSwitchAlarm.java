package dev.dunno.emula;

import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.nfc.NfcAdapter;
import android.os.Build;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

public final class WatchSwitchAlarm extends BroadcastReceiver {
    private static final String FIRE = "dev.dunno.emula.SWITCH_CARD";
    private static final String PREFIX = "card.";
    private static final String COMPLETED = "completed.";
    private static final String DAYS = "days.";
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("MM/dd HH:mm");

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("watch_switch", Context.MODE_PRIVATE);
    }

    static boolean exact(Context c) {
        return c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static LocalDateTime time(Context c, String id) {
        String value = prefs(c).getString(PREFIX + id, null);
        return value == null ? null : LocalDateTime.parse(value);
    }

    // Completed one-shots are history, never an armed alarm. Retain their time
    // for reopening the editor so a finished schedule does not look unsaved.
    static LocalDateTime configuredTime(Context c, String id) {
        LocalDateTime active = time(c, id);
        if (active != null) return active;
        String value = prefs(c).getString(COMPLETED + id, null);
        return value == null ? null : LocalDateTime.parse(value);
    }

    static int repeatDays(SharedPreferences preferences, String id) {
        // Old versions stored a boolean; migrate implicitly without resetting
        // the saved next occurrence or requiring the user to reselect cards.
        int fallback = preferences.getBoolean("daily." + id, false) ? WatchSwitchTime.ALL_DAYS : 0;
        return preferences.getInt(DAYS + id, fallback);
    }

    static int repeatDays(Context c, String id) {
        return repeatDays(prefs(c), id);
    }

    static String label(Context c, String id) {
        LocalDateTime next = time(c, id);
        if (next == null) {
            LocalDateTime completed = configuredTime(c, id);
            return completed == null ? "未設定" : "單次已結束 " + DISPLAY.format(completed);
        }
        int days = repeatDays(c, id);
        return days != 0 ? WatchSwitchTime.daysLabel(days) + " " + next.toLocalTime()
                : "單次 " + DISPLAY.format(next);
    }

    static void save(Context c, String id, LocalTime time, int days) {
        LocalDateTime next = WatchSwitchTime.next(ZonedDateTime.now(), time,
                days == 0 ? WatchSwitchTime.ALL_DAYS : days);
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX) || key.equals(PREFIX + id)) continue;
            String other = key.substring(PREFIX.length());
            LocalDateTime existing = time(c, other);
            if (existing != null && WatchSwitchTime.conflicts(next, days, existing, repeatDays(c, other))) {
                throw new IllegalArgumentException("這個時間已安排其他卡片");
            }
        }
        if (!prefs(c).edit().putString(PREFIX + id, next.toString())
                .putBoolean("daily." + id, days == WatchSwitchTime.ALL_DAYS)
                .putInt(DAYS + id, days).remove(COMPLETED + id).commit()) throw new IllegalStateException("無法儲存排程");
        arm(c);
    }

    static void remove(Context c, String id) {
        if (!prefs(c).edit().remove(PREFIX + id).remove("daily." + id).remove(DAYS + id).remove(COMPLETED + id).commit())
            throw new IllegalStateException("無法取消排程");
        arm(c);
    }

    private static long millis(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    static void arm(Context c) {
        long first = Long.MAX_VALUE;
        for (String key : prefs(c).getAll().keySet()) {
            if (key.startsWith(PREFIX)) first = Math.min(first, millis(time(c, key.substring(PREFIX.length()))));
        }
        AlarmManager alarms = c.getSystemService(AlarmManager.class);
        PendingIntent alarm = PendingIntent.getBroadcast(c, 0,
                new Intent(c, WatchSwitchAlarm.class).setAction(FIRE), PendingIntent.FLAG_IMMUTABLE);
        if (first == Long.MAX_VALUE) { alarms.cancel(alarm); return; }
        if (exact(c)) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first, alarm);
                return;
            } catch (SecurityException revoked) { /* Permission changed while scheduling. */ }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, first, alarm);
    }

    @Override public void onReceive(Context context, Intent intent) {
        Context c = context.getApplicationContext();
        PendingResult result = goAsync();
        WatchNfcRuntime.WORK.execute(() -> {
            try {
                if (FIRE.equals(intent.getAction())) dispatch(c);
                else arm(c);
                if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) WatchCardTileService.refresh(c);
            } finally { result.finish(); }
        });
    }

    // Persist the result of consuming a due occurrence independently of the
    // NFC operation, which can be skipped or fail. Called on the serialized queue.
    static void consumeDue(SharedPreferences preferences, SharedPreferences.Editor update, String id,
                           LocalDateTime next, ZonedDateTime now) {
        String key = PREFIX + id;
        int days = repeatDays(preferences, id);
        if (days != 0) {
            update.putString(key, WatchSwitchTime.next(now, next.toLocalTime(), days).toString());
        } else {
            // Do not re-arm an expired one-shot, but retain the selection
            // and time until the user explicitly clears or replaces it.
            update.remove(key).remove("daily." + id).remove(DAYS + id)
                    .putString(COMPLETED + id, next.toString());
        }
    }

    private static void dispatch(Context c) {
        ZonedDateTime now = ZonedDateTime.now();
        long clock = now.toInstant().toEpochMilli();
        String target = null;
        long latest = Long.MIN_VALUE;
        boolean skippedDay = false;
        SharedPreferences.Editor update = prefs(c).edit();
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX)) continue;
            String id = key.substring(PREFIX.length());
            LocalDateTime next = time(c, id);
            long due = millis(next);
            if (due > clock) continue;
            consumeDue(prefs(c), update, id, next, now);
            if (!WatchSwitchTime.allowedOnDispatch(now, next, repeatDays(c, id))) {
                skippedDay = true;
                continue;
            }
            if (due > latest) { latest = due; target = id; }
        }
        if (!update.commit()) return;
        arm(c);
        if (target == null) {
            if (skippedDay) prefs(c).edit().putString("last",
                    DISPLAY.format(now) + " 今天未設定切換，已略過").apply();
            return;
        }
        StringBuilder evidence = new StringBuilder();
        Exception failure = null;
        String status;
        try {
            if (!WatchSwitchTime.due(clock, latest)) throw new IllegalStateException("排程逾時，已略過");
            SavedCard card = null;
            for (SavedCard saved : CardStore.getCards(c)) if (saved.id.equals(target)) card = saved;
            if (card == null) throw new IllegalStateException("找不到卡片");
            if (c.getSystemService(KeyguardManager.class).isDeviceLocked())
                throw new IllegalStateException("手錶已鎖定，已略過");
            WatchNfcRuntime.requireNfc(c, NfcAdapter.getDefaultAdapter(c));
            if (!WatchNfcRuntime.hasRawConsent(c) || WatchNfcRuntime.path(c) != WatchNfcSession.Path.RAW_UID_ONLY)
                throw new IllegalStateException("請確認手錶調校版與韌體授權");
            WatchSessionStore store = new WatchSessionStore(c, repeatDays(c, target) != 0);
            WatchNfcSession session = new WatchNfcSession(store, new WatchHardwareBackend(c, evidence), Build.FINGERPRINT);
            WatchNfcSession.Pending current = store.load();
            if (current != null && (!current.active || !Build.FINGERPRINT.equals(current.firmware)))
                throw new IllegalStateException("請先還原 NFC");
            if (current == null || current.path != WatchNfcSession.Path.RAW_UID_ONLY
                    || !current.cardId.equals(target) || !current.timerId.isEmpty() || store.needsStartupRestore()) {
                if (current != null) session.restore();
                session.activate(card.id, card.uid, WatchNfcSession.Path.RAW_UID_ONLY, true);
            }
            status = "已啟用 " + card.name;
        } catch (Exception e) {
            failure = e;
            status = WatchNfcRuntime.userError(e);
        }
        WatchNfcRuntime.recordTileResult(c, "SCHEDULED SWITCH", evidence, failure);
        prefs(c).edit().putString("last", DISPLAY.format(now) + " " + status).apply();
        WatchCardTileService.refresh(c);
    }
}
