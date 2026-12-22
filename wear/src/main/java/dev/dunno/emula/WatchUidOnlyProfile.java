package dev.dunno.emula;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** Verifies NFC-A settings when activating or restoring a saved card. */
final class WatchUidOnlyProfile {
    static final int NFCID1 = 0x33;
    private static final int CONTROL = 0x85;
    private static final String CONTROL_TRIAL = "rf-control:";
    private static final int[] CONFIGURATION_IDS = {
            0x30, 0x31, 0x32, NFCID1, 0x58, 0x59, 0x5B, 0x5C, CONTROL
    };

    private WatchUidOnlyProfile() {}

    // Persist the write scope with the snapshot so recovery also understands older UID-only trials.
    static String save(Map<Integer, byte[]> original, boolean controlTrial) {
        return (controlTrial ? CONTROL_TRIAL : "") + RawNciCodec.encodeConfiguration(original);
    }

    static boolean controlsRf(String snapshot) {
        return snapshot.startsWith(CONTROL_TRIAL);
    }

    static Map<Integer, byte[]> load(String snapshot) {
        return RawNciCodec.decodeConfiguration(controlsRf(snapshot)
                ? snapshot.substring(CONTROL_TRIAL.length()) : snapshot);
    }

    private static void requireCompatibleSize(Map<Integer, byte[]> original, byte[] uid) {
        requireComplete(original);
        // UID size affects the cascade bits advertised in ATQA. An empty NFCID1
        // delegates identifier generation to the controller (single-size on this watch).
        int originalSize = original.get(NFCID1).length;
        int expectedSize = originalSize == 0 ? 4 : originalSize;
        if (uid == null || uid.length != expectedSize) {
            throw new IllegalStateException("Changing UID length may change ATQA. Select a "
                    + expectedSize + "-byte card for this snapshot.");
        }
    }

    static Map<Integer, byte[]> snapshot(LegacyNfcController.ConfigurationIo io,
            RawOperationReport report, byte[] uid) throws Exception {
        Map<Integer, byte[]> original = read(io, report, "ORIGINAL_CONFIGURATION");
        logConfiguration(report, "Original Configuration", original);
        requireCompatibleSize(original, uid);
        report.result = "ORIGINAL_CONFIGURATION_CAPTURED";
        return original;
    }

    static void activate(LegacyNfcController.ConfigurationIo io,
            LegacyNfcController.PollingControl polling, RawOperationReport report,
            Map<Integer, byte[]> original, byte[] uid, boolean controlTrial,
            LegacyNfcController.CheckedAction settle)
            throws Exception {
        requireCompatibleSize(original, uid);
        if (polling == null) throw new IllegalStateException("NFC polling control is required");
        logConfiguration(report, "Original Configuration", original);
        report.notes.add("Selected card UID: " + RawNciCodec.hex(uid));
        if (Arrays.equals(original.get(NFCID1), uid)) {
            report.notes.add("Snapshot already contains the selected UID. Only the reader can confirm RF output.");
        }
        report.notes.add("External Reader Verification: pending separate measurement");
        byte savedControl = original.get(CONTROL)[0];
        // Only bit 0 governs NFCC management. Preserve all other bits from the snapshot.
        byte activeControl = controlTrial ? (byte) (savedControl & ~1) : savedControl;
        boolean changeControl = activeControl != savedControl;
        if (controlTrial) report.notes.add(String.format(Locale.US,
                "Expected NFCC_CONFIG_CONTROL (0x85): %02X -> %02X; verify RF separately",
                savedControl, activeControl));
        LegacyNfcController.executeWithPollingPaused(polling, report, () -> {
            verify(io, report, original, original.get(NFCID1), savedControl,
                    "BEFORE_ACTIVATION", "Configuration Before Activation");
            write(io, report, uid, activeControl, changeControl,
                    changeControl ? "SET_CONTROL_AND_UID" : "SET_TEST_UID");
            verify(io, report, original, uid, activeControl, "AFTER_SET", "Configuration After SET");
        });
        settle.run();
        verify(io, report, original, uid, activeControl, "AFTER_ACTIVATION", "Configuration After Activation");
        report.result = "UID_ONLY_CONTROLLER_VERIFIED";
    }

    // Read-only verification for a previously completed scheduled session.
    // No polling pause, SET, new snapshot, or activation is performed.
    static void verifyActive(LegacyNfcController.ConfigurationIo io, RawOperationReport report,
            Map<Integer, byte[]> original, byte[] uid, boolean controlTrial) throws Exception {
        requireCompatibleSize(original, uid);
        byte savedControl = original.get(CONTROL)[0];
        byte expectedControl = controlTrial ? (byte) (savedControl & ~1) : savedControl;
        verify(io, report, original, uid, expectedControl,
                "STARTUP_READBACK", "Configuration On Reopen");
        report.result = "UID_ONLY_CONTROLLER_VERIFIED";
    }

    static void restore(LegacyNfcController.ConfigurationIo io,
            LegacyNfcController.PollingControl polling, RawOperationReport report,
            Map<Integer, byte[]> original, boolean controlTrial,
            LegacyNfcController.CheckedAction settle)
            throws Exception {
        requireComplete(original);
        logConfiguration(report, "Original Configuration", original);
        Map<Integer, byte[]> current = null;
        Exception readFailure = null;
        try {
            current = read(io, report, "BEFORE_RESTORE");
            logConfiguration(report, "Configuration Before Restore", current);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failure) {
            readFailure = failure;
        }

        byte[] originalUid = original.get(NFCID1);
        byte savedControl = original.get(CONTROL)[0];
        boolean restoreControl = controlTrial && (current == null
                || !Arrays.equals(original.get(CONTROL), current.get(CONTROL)));
        if (!restoreControl && current != null && Arrays.equals(originalUid, current.get(NFCID1))) {
            verify(report, original, current, originalUid, savedControl, "Configuration Before Restore");
            report.result = "ORIGINAL_CONFIG_ALREADY_PRESENT";
            return;
        }

        if (polling == null) throw new IllegalStateException("NFC polling control is required for recovery");
        try {
            LegacyNfcController.executeWithPollingPaused(polling, report,
                    () -> write(io, report, originalUid, savedControl, restoreControl,
                            restoreControl ? "RESTORE_UID_AND_CONTROL" : "RESTORE_SAVED_NFCID1"));
            settle.run();
        } catch (Exception restoreFailure) {
            if (readFailure != null) restoreFailure.addSuppressed(readFailure);
            throw restoreFailure;
        }
        if (readFailure != null) {
            // A late GET response has no request ID. Leave the snapshot pending for a fresh check.
            throw new IllegalStateException("Restore SET accepted; retry NFC recovery to verify",
                    readFailure);
        }
        verify(io, report, original, originalUid, savedControl, "AFTER_RESTORE", "Configuration After Restore");
        report.result = "UID_ONLY_CONTROLLER_RESTORED";
    }

    private static void write(LegacyNfcController.ConfigurationIo io, RawOperationReport report,
            byte[] uid, byte control, boolean includeControl, String stage) throws Exception {
        report.stage = stage;
        byte[] payload = includeControl
                ? RawNciCodec.configPayload(Map.of(CONTROL, new byte[] {control}, NFCID1, uid),
                        CONTROL, NFCID1)
                : RawNciCodec.nfcid1Payload(uid);
        io.setConfig(payload, report, report.operation, report.candidate, stage);
    }

    private static Map<Integer, byte[]> read(LegacyNfcController.ConfigurationIo io,
            RawOperationReport report, String stage) throws Exception {
        report.stage = stage;
        return io.readConfiguration(CONFIGURATION_IDS.clone(), report, report.operation,
                report.candidate, stage);
    }

    private static void verify(LegacyNfcController.ConfigurationIo io, RawOperationReport report,
            Map<Integer, byte[]> original, byte[] expectedUid, byte expectedControl, String stage, String label)
            throws Exception {
        Map<Integer, byte[]> current;
        try {
            current = read(io, report, stage);
        } catch (Exception failure) {
            report.notes.add(label + ": unavailable");
            report.notes.add("Configuration Difference: unverified");
            report.notes.add("UID Verification Result: unverified");
            report.notes.add("Non-UID Parameters Changed: unverified");
            throw failure;
        }
        logConfiguration(report, label, current);
        verify(report, original, current, expectedUid, expectedControl, label);
    }

    private static void verify(RawOperationReport report, Map<Integer, byte[]> original,
            Map<Integer, byte[]> current, byte[] expectedUid, byte expectedControl, String label) {
        TreeSet<Integer> ids = new TreeSet<>(original.keySet());
        ids.addAll(current.keySet());
        StringBuilder difference = new StringBuilder();
        boolean nonUidChanged = false;
        boolean nonUidMissing = false;
        boolean otherChanged = false;
        for (int id : ids) {
            byte[] before = original.get(id);
            byte[] after = current.get(id);
            if (Arrays.equals(before, after)) continue;
            if (id != NFCID1) {
                otherChanged |= id != CONTROL;
                nonUidMissing |= before == null || after == null;
                nonUidChanged |= before != null && after != null;
            }
            if (difference.length() > 0) difference.append(", ");
            difference.append(String.format(Locale.US, "0x%02X [%s] -> [%s]", id,
                    RawNciCodec.hex(before), RawNciCodec.hex(after)));
        }
        report.notes.add("Configuration Difference (" + label + "): "
                + (difference.length() == 0 ? "none" : difference));
        byte[] actualUid = current.get(NFCID1);
        boolean uidMatches = Arrays.equals(expectedUid, actualUid);
        report.notes.add("UID Verification Result (" + label + "): "
                + (actualUid == null ? "UNVERIFIED" : uidMatches ? "MATCH" : "MISMATCH"));
        boolean complete = isComplete(current);
        report.notes.add("Non-UID Parameters Changed (" + label + "): "
                + (nonUidChanged ? "YES" : nonUidMissing || !complete ? "UNVERIFIED" : "NO"));
        requireComplete(current);
        if (current.get(CONTROL)[0] != expectedControl) {
            throw new IllegalStateException("NFCC_CONFIG_CONTROL readback differs from the expected value");
        }
        if (otherChanged || nonUidMissing) {
            throw new IllegalStateException("Non-UID NFC configuration differs from the saved baseline");
        }
        if (!uidMatches) {
            throw new IllegalStateException("Controller UID readback differs from the expected value");
        }
    }

    private static void logConfiguration(RawOperationReport report, String label,
            Map<Integer, byte[]> configuration) {
        report.notes.add(label + ": " + RawNciCodec.encodeConfiguration(configuration));
    }

    private static void requireComplete(Map<Integer, byte[]> configuration) {
        if (!isComplete(configuration)) {
            throw new IllegalStateException("The complete NFC-A configuration could not be verified");
        }
    }

    private static boolean isComplete(Map<Integer, byte[]> configuration) {
        for (int id : CONFIGURATION_IDS) {
            byte[] value = configuration.get(id);
            if (value == null) return false;
            if (id == NFCID1) {
                if (value.length != 0 && !UidCodec.isSupportedLength(value.length)) return false;
            } else if (id == 0x59) {
                if (value.length > 15) return false;
            } else if (value.length != 1) {
                return false;
            }
        }
        return true;
    }
}
