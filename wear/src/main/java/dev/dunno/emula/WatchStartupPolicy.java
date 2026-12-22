package dev.dunno.emula;

/** Reopening the UI is not a request to stop a verified scheduled session. */
final class WatchStartupPolicy {
    private WatchStartupPolicy() {}

    static boolean mayVerify(WatchNfcSession.Pending pending, int scheduledBoot, int currentBoot,
            String firmware, boolean unlocked, boolean consent, boolean profileSelected,
            boolean recurringConfigured, String currentCardUid) {
        return pending != null && pending.active
                && pending.path == WatchNfcSession.Path.RAW_UID_ONLY
                && pending.timerId.isEmpty()
                && !pending.snapshot.isEmpty()
                && !pending.testUid.isEmpty()
                && scheduledBoot >= 0 && scheduledBoot == currentBoot
                && firmware.equals(pending.firmware)
                && unlocked && consent && profileSelected && recurringConfigured
                && pending.testUid.equals(currentCardUid);
    }
}
