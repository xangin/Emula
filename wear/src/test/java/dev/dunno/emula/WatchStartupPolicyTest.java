package dev.dunno.emula;

import org.junit.Test;
import static org.junit.Assert.*;

public class WatchStartupPolicyTest {
    private static final String UID = "01 02 03 04";
    private static WatchNfcSession.Pending pending(boolean active, WatchNfcSession.Path path, String timer) {
        return new WatchNfcSession.Pending(path, "fw", "snapshot", "card", active, timer, 0, UID);
    }

    @Test public void sameBootDailyScheduledActiveSessionMayBeVerified() {
        assertTrue(WatchStartupPolicy.mayVerify(pending(true, WatchNfcSession.Path.RAW_UID_ONLY, ""),
                12, 12, "fw", true, true, true, true, UID));
    }

    @Test public void manualLegacyOrRebootedSessionRequiresRecovery() {
        WatchNfcSession.Pending p = pending(true, WatchNfcSession.Path.RAW_UID_ONLY, "");
        assertFalse(WatchStartupPolicy.mayVerify(p, -1, 12, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, -1, -1, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 13, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "new-fw", true, true, true, true, UID));
    }

    @Test public void incompleteTimedLockedOrChangedConfigurationRequiresRecovery() {
        WatchNfcSession.Pending p = pending(true, WatchNfcSession.Path.RAW_UID_ONLY, "");
        assertFalse(WatchStartupPolicy.mayVerify(pending(false, WatchNfcSession.Path.RAW_UID_ONLY, ""),
                12, 12, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(pending(true, WatchNfcSession.Path.RAW_UID_ONLY, "timer"),
                12, 12, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(pending(true, WatchNfcSession.Path.OEM, ""),
                12, 12, "fw", true, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "fw", false, true, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "fw", true, false, true, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "fw", true, true, false, true, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "fw", true, true, true, false, UID));
        assertFalse(WatchStartupPolicy.mayVerify(p, 12, 12, "fw", true, true, true, true, "changed"));
    }
}
