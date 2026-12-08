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

    static String label(Context c, String id) {
        LocalDateTime next = time(c, id);
        if (next == null) return "未設定";
        return prefs(c).getBoolean("daily." + id, false)
                ? "每天 " + next.toLocalTime() : "單次 " + DISPLAY.format(next);
    }

    static void save(Context c, String id, LocalTime time, boolean daily) {
        LocalDateTime next = WatchSwitchTime.next(ZonedDateTime.now(), time);
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX) || key.equals(PREFIX + id)) continue;
            String other = key.substring(PREFIX.length());
            LocalDateTime existing = time(c, other);
            if (existing != null && existing.toLocalTime().equals(time)
                    && (daily || prefs(c).getBoolean("daily." + other, false) || existing.equals(next))) {
                throw new IllegalArgumentException("這個時間已安排其他卡片");
            }
        }
        if (!prefs(c).edit().putString(PREFIX + id, next.toString())
                .putBoolean("daily." + id, daily).commit()) throw new IllegalStateException("無法儲存排程");
        arm(c);
    }

    static void remove(Context c, String id) {
        if (!prefs(c).edit().remove(PREFIX + id).remove("daily." + id).commit())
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

    private static void dispatch(Context c) {
        ZonedDateTime now = ZonedDateTime.now();
        long clock = now.toInstant().toEpochMilli();
        String target = null;
        long latest = Long.MIN_VALUE;
        SharedPreferences.Editor update = prefs(c).edit();
        for (String key : prefs(c).getAll().keySet()) {
            if (!key.startsWith(PREFIX)) continue;
            String id = key.substring(PREFIX.length());
            LocalDateTime next = time(c, id);
            long due = millis(next);
            if (due > clock) continue;
            if (prefs(c).getBoolean("daily." + id, false)) {
                update.putString(key, WatchSwitchTime.next(now, next.toLocalTime()).toString());
            } else update.remove(key).remove("daily." + id);
            if (due > latest) { latest = due; target = id; }
        }
        if (!update.commit()) return;
        arm(c);
        if (target == null) return;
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
            WatchSessionStore store = new WatchSessionStore(c);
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
