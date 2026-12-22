package dev.dunno.emula;

import android.content.Context;
import android.nfc.NfcAdapter;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** OEM first, with explicit experimental raw activation and exact snapshot restoration. */
final class WatchHardwareBackend implements WatchNfcSession.Backend {
    private static final int[] MODIFIED_PARAMETERS = {0x85, 0x30, 0x31, 0x32, 0x33, 0x58};
    private final Context context;
    private final StringBuilder evidence;

    WatchHardwareBackend(Context context, StringBuilder evidence) {
        this.context = context;
        this.evidence = evidence;
    }

    @Override
    public String snapshot(WatchNfcSession.Path path, byte[] uid) throws Exception {
        if (WatchActivationPolicy.select(android.os.Build.VERSION.SDK_INT,
                context.getPackageManager().hasSystemFeature("android.hardware.type.watch"),
                false, LegacyNfcDiagnostics.isRawNciApiAvailable(context),
                !"UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context))) == null) {
            throw new IllegalStateException("Experimental NFC requires an Android 15+ watch with raw NFC and polling control");
        }
        if (path == WatchNfcSession.Path.RAW_UID_ONLY) {
            if ("UNAVAILABLE".equals(LegacyNfcController.pollingMethod(context.getApplicationContext()))) {
                throw new IllegalStateException("This firmware does not expose polling control for background recovery");
            }
            return runUidOnly(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG,
                    (io, polling, report) -> WatchUidOnlyProfile.save(
                            WatchUidOnlyProfile.snapshot(io, report, uid), true));
        }
        LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
        evidence.append("\nBEFORE RAW WRITE\n").append(probe.detailedSummary).append('\n');
        if (!LegacyNfcController.isCompleteExperimentalSnapshot(probe.configuration)) {
            throw new IllegalStateException("Original NFC configuration is incomplete; raw write cancelled");
        }
        Map<Integer, byte[]> modified = new LinkedHashMap<>();
        for (int id : MODIFIED_PARAMETERS) modified.put(id, probe.configuration.get(id));
        return RawNciCodec.encodeConfiguration(modified);
    }

    @Override
    public void activate(WatchNfcSession.Path path, byte[] uid, String snapshot) throws Exception {
        if (uid == null || !UidCodec.isSupportedLength(uid.length)) {
            throw new IllegalArgumentException("UID must contain 4, 7, or 10 bytes");
        }
        if (path == WatchNfcSession.Path.RAW_UID_ONLY) {
            runUidOnly(RawOperationReport.Operation.ACTIVATE, (io, polling, report) -> {
                WatchUidOnlyProfile.activate(io, polling, report,
                        WatchUidOnlyProfile.load(snapshot), uid, WatchUidOnlyProfile.controlsRf(snapshot),
                        WatchHardwareBackend::settle);
                return null;
            });
            return;
        }
        if (path == WatchNfcSession.Path.RAW) {
            try {
                LegacyNfcController.setCardEnabled(context, uid, true,
                        RawOperationReport.Operation.ACTIVATE, true,
                        RawNciCodec.decodeConfiguration(snapshot));
            } finally {
                evidence.append("\nEXPERIMENTAL RAW ACTIVATION\n")
                        .append(LegacyNfcController.lastOperationDetailed());
            }
            return;
        }
        try {
            OemNfcController.setCardEnabled(context, uid, true);
            // The AOSP service can return OK without propagating individual SET statuses.
            // Read back when the firmware exposes raw GET; never infer reader activation.
            OemOperationReport report = OemNfcController.getLastOperationReport();
            boolean androidProfile = report != null && report.isCompletedAndroidCall();
            if (androidProfile) report.androidReadbackStatus = "UNAVAILABLE";
            LegacyNfcDiagnostics.ProbeResult readback = null;
            if (LegacyNfcDiagnostics.isRawNciApiAvailable(context)) {
                try {
                    readback = LegacyNfcDiagnostics.runReadOnlyProbe(context);
                    if (androidProfile) report.recordAndroidReadback(readback);
                    else evidence.append("\nOEM READBACK\n").append(readback.detailedSummary);
                } catch (Exception readFailure) {
                    if (readFailure instanceof InterruptedException) Thread.currentThread().interrupt();
                    evidence.append("\nOEM readback unavailable: ").append(readFailure);
                }
            }
            if (readback != null && readback.configuration.containsKey(0x33)
                    && !Arrays.equals(uid, readback.configuration.get(0x33))) {
                throw new IllegalStateException("OEM API reported success, but UID readback did not match");
            }
        } finally {
            evidence.append("\nOEM ACTIVATION\n").append(OemNfcController.lastOperationDetailed());
        }
    }

    void verifyScheduledActive(WatchNfcSession.Pending pending, byte[] uid) throws Exception {
        runUidOnly(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG, (io, polling, report) -> {
            WatchUidOnlyProfile.verifyActive(io, report, WatchUidOnlyProfile.load(pending.snapshot),
                    uid, WatchUidOnlyProfile.controlsRf(pending.snapshot));
            return null;
        });
    }

    @Override
    public void restore(WatchNfcSession.Pending pending) throws Exception {
        if (pending.path == WatchNfcSession.Path.RAW_UID_ONLY) {
            runUidOnly(RawOperationReport.Operation.DEACTIVATE, (io, polling, report) -> {
                WatchUidOnlyProfile.restore(io, polling, report,
                        WatchUidOnlyProfile.load(pending.snapshot), WatchUidOnlyProfile.controlsRf(pending.snapshot),
                        WatchHardwareBackend::settle);
                return null;
            });
            return;
        }
        if (pending.path == WatchNfcSession.Path.OEM) {
            try {
                OemNfcController.restoreDefaults(context);
            } finally {
                evidence.append("\nOEM RESTORE\n").append(OemNfcController.lastOperationDetailed());
            }
            return;
        }
        try {
            Map<Integer, byte[]> original = RawNciCodec.decodeConfiguration(pending.snapshot);
            if (!LegacyNfcController.isCompleteExperimentalSnapshot(original)) {
                throw new IllegalStateException("Saved NFC snapshot is incomplete; restore blocked");
            }
            boolean alreadyRestored = false;
            try {
                LegacyNfcDiagnostics.ProbeResult probe = LegacyNfcDiagnostics.runReadOnlyProbe(context);
                evidence.append("\nBEFORE RESTORE\n").append(probe.detailedSummary);
                alreadyRestored = LegacyNfcController.configurationEquals(original, probe.configuration);
                if (alreadyRestored) LegacyNfcController.recordAlreadyRestored(
                        RawOperationReport.Operation.DEACTIVATE, probe);
            } catch (Exception readFailure) {
                evidence.append("\nRestore pre-read failed: ").append(readFailure);
            }
            if (!alreadyRestored) LegacyNfcController.setCardEnabled(context, new byte[4], false,
                    RawOperationReport.Operation.DEACTIVATE, true, original);
        } finally {
            evidence.append("\nRAW RESTORE\n").append(LegacyNfcController.lastOperationDetailed());
        }
    }

    private <T> T runUidOnly(RawOperationReport.Operation operation, UidOnlyOperation<T> action)
            throws Exception {
        RawOperationReport report = new RawOperationReport(operation);
        report.candidate = RawOperationReport.Candidate.UID_ONLY;
        report.notes.add("Selected Profile: " + context.getString(R.string.profile_uid_only));
        try {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
            if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException("NFC is unavailable");
            LegacyNfcController.PollingControl polling = operation == RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG
                    ? null : LegacyNfcController.PollingControl.resolve(context, adapter, true);
            report.pollingMethod = polling == null ? "UNAVAILABLE" : polling.method;
            try (LegacyNfcController.RawNciSession session = LegacyNfcController.RawNciSession.open(adapter, true)) {
                T result = action.run(session, polling, report);
                report.stage = "COMPLETE";
                return result;
            }
        } catch (Exception failure) {
            report.result = "CONTROLLER_VERIFICATION_FAILED";
            report.primaryFailure = failure.toString();
            throw failure;
        } finally {
            if (operation == RawOperationReport.Operation.DEACTIVATE) {
                report.notes.add("Restore Verification Result: " + report.result);
                report.notes.add("External Reader Restore Verification: measure separately after stop");
            }
            LegacyNfcController.recordOperation(report);
            evidence.append("\nUID ONLY NFC OPERATION\n").append(report.formatDetailed()).append('\n');
        }
    }

    private static void settle() throws InterruptedException { Thread.sleep(500); }

    private interface UidOnlyOperation<T> {
        T run(LegacyNfcController.ConfigurationIo io, LegacyNfcController.PollingControl polling,
                RawOperationReport report) throws Exception;
    }
}
