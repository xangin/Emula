package dev.dunno.emula;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class WatchUidOnlyProfileTest {
    private static final byte[] TEST_UID = {(byte) 0xA1, 0x12, 0x34, (byte) 0xE7};
    private static final int NFCID1 = WatchUidOnlyProfile.NFCID1;

    @Test public void writesOnlyTheTestUidAndRestoresTheOriginalIncludingEmptyUid() throws Exception {
        for (byte[] originalUid : new byte[][] {new byte[0], {0x11, 0x21, 0x43, 0x65}}) {
            Fixture fixture = new Fixture();
            fixture.live.put(NFCID1, originalUid);
            Map<Integer, byte[]> original = fixture.snapshot();
            fixture.activate(original);
            assertEquals("UID_ONLY_CONTROLLER_VERIFIED", fixture.report.result);
            assertArrayEquals(TEST_UID, fixture.live.get(NFCID1));
            assertEquals(1, fixture.writes.size());
            assertArrayEquals(new byte[] {1, NFCID1, 4, (byte) 0xA1, 0x12, 0x34, (byte) 0xE7},
                    fixture.writes.get(0));
            for (int id : original.keySet()) {
                if (id != NFCID1) assertArrayEquals(original.get(id), fixture.live.get(id));
            }
            fixture.restore(original);
            assertEquals(2, fixture.writes.size());
            assertArrayEquals(RawNciCodec.nfcid1Payload(originalUid), fixture.writes.get(1));
            assertEquals("UID_ONLY_CONTROLLER_RESTORED", fixture.report.result);
            assertEquals(List.of("pause", "resume", "pause", "resume"), fixture.pollingCalls);
            for (int id : original.keySet()) assertArrayEquals(original.get(id), fixture.live.get(id));
        }
    }

    @Test public void matchingSnapshotStillRequiresReaderVerification() throws Exception {
        Fixture fixture = new Fixture();
        fixture.live.put(NFCID1, TEST_UID.clone());
        Map<Integer, byte[]> original = fixture.snapshot();
        fixture.activate(original);
        assertEquals("UID_ONLY_CONTROLLER_VERIFIED", fixture.report.result);
        assertTrue(fixture.report.notes.toString().contains("already contains the selected UID"));
        fixture.restore(original);
        assertEquals("ORIGINAL_CONFIG_ALREADY_PRESENT", fixture.report.result);
        assertEquals(1, fixture.writes.size());
    }

    @Test public void uidLengthChangeIsRejectedBeforeWritingAndSameLengthIsSupported() throws Exception {
        for (int size : new int[] {7, 10}) {
            Fixture fixture = new Fixture();
            byte[] selected = new byte[size];
            selected[0] = 0x04;
            fixture.makeReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
            assertThrows(IllegalStateException.class,
                    () -> WatchUidOnlyProfile.snapshot(fixture, fixture.report, selected));
            assertTrue(fixture.writes.isEmpty());
            fixture.live.put(NFCID1, new byte[size]);
            Map<Integer, byte[]> original = WatchUidOnlyProfile.snapshot(fixture, fixture.report, selected);
            fixture.makeReport(RawOperationReport.Operation.ACTIVATE);
            WatchUidOnlyProfile.activate(fixture, fixture.polling, fixture.report, original, selected, false, () -> {});
            assertArrayEquals(selected, fixture.live.get(NFCID1));
            fixture.restore(original);
            assertArrayEquals(new byte[size], fixture.live.get(NFCID1));
        }
    }

    @Test public void atqaDriftFailsEvenWhenSelectedUidMatches() throws Exception {
        for (int id : new int[] {0x30, 0x31}) {
            Fixture fixture = new Fixture();
            Map<Integer, byte[]> original = fixture.snapshot();
            fixture.afterResume = () -> fixture.live.put(id, new byte[] {2});
            assertThrows(IllegalStateException.class, () -> fixture.activate(original));
            assertEquals(1, fixture.writes.size());
            assertArrayEquals(RawNciCodec.nfcid1Payload(TEST_UID), fixture.writes.get(0));
        }
    }

    @Test public void missingOrChangedBaselinePreventsAnySet() throws Exception {
        Fixture missing = new Fixture();
        missing.live.remove(0x5C);
        assertThrows(IllegalStateException.class, missing::snapshot);
        assertTrue(missing.writes.isEmpty());
        Fixture changed = new Fixture();
        Map<Integer, byte[]> original = changed.snapshot();
        changed.live.put(0x5B, new byte[] {2});
        assertThrows(IllegalStateException.class, () -> changed.activate(original));
        assertTrue(changed.writes.isEmpty());
        assertEquals(List.of("pause", "resume"), changed.pollingCalls);
    }

    @Test public void changedNonUidValueAfterResumeFailsAndRecoveryNeverWritesThatValue() throws Exception {
        Fixture fixture = new Fixture();
        Map<Integer, byte[]> original = fixture.snapshot();
        fixture.afterResume = () -> fixture.live.put(0x5C, new byte[] {0x00});
        assertThrows(IllegalStateException.class, () -> fixture.activate(original));
        assertEquals(List.of("pause", "resume"), fixture.pollingCalls);
        assertTrue(fixture.report.notes.toString().contains(
                "Non-UID Parameters Changed (Configuration After Activation): YES"));
        fixture.afterResume = () -> {};
        assertThrows(IllegalStateException.class, () -> fixture.restore(original));
        assertEquals(2, fixture.writes.size());
        assertArrayEquals(new byte[] {1, NFCID1, 0}, fixture.writes.get(1));
        assertEquals(List.of("pause", "resume", "pause", "resume"), fixture.pollingCalls);
    }

    @Test public void missingPostSetParameterAndUidOverwrittenOnResumeFail() throws Exception {
        Fixture missing = new Fixture();
        Map<Integer, byte[]> baseline = missing.snapshot();
        missing.afterWrite = () -> missing.live.remove(0x59);
        assertThrows(IllegalStateException.class, () -> missing.activate(baseline));
        assertEquals(1, missing.writes.size());
        assertEquals(List.of("pause", "resume"), missing.pollingCalls);

        Fixture overwritten = new Fixture();
        Map<Integer, byte[]> original = overwritten.snapshot();
        overwritten.afterResume = () -> overwritten.live.put(NFCID1, original.get(NFCID1));
        assertThrows(IllegalStateException.class, () -> overwritten.activate(original));
        overwritten.restore(original);
        assertEquals("ORIGINAL_CONFIG_ALREADY_PRESENT", overwritten.report.result);
        assertEquals(1, overwritten.writes.size());
    }

    @Test public void reopenVerifiesWithoutWritesOrPollingChangesAndCanStillRestore() throws Exception {
        Fixture f = new Fixture();
        f.controlTrial = true;
        Map<Integer, byte[]> original = f.snapshot();
        f.activate(original);
        int writes = f.writes.size();
        int polling = f.pollingCalls.size();
        f.makeReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
        WatchUidOnlyProfile.verifyActive(f, f.report, original, TEST_UID, true);
        assertEquals(writes, f.writes.size());
        assertEquals(polling, f.pollingCalls.size());
        f.restore(original);
        for (int id : original.keySet()) assertArrayEquals(original.get(id), f.live.get(id));
    }

    @Test public void reopenRejectsMismatchingOrIncompleteReadbackWithoutWriting() throws Exception {
        for (int id : new int[]{NFCID1, 0x85, 0x30, 0x59}) {
            Fixture f = new Fixture();
            f.controlTrial = true;
            Map<Integer, byte[]> original = f.snapshot();
            f.activate(original);
            if (id == 0x59) f.live.remove(id);
            else f.live.put(id, new byte[]{7});
            int writes = f.writes.size();
            int polling = f.pollingCalls.size();
            f.makeReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
            assertThrows(IllegalStateException.class,
                    () -> WatchUidOnlyProfile.verifyActive(f, f.report, original, TEST_UID, true));
            assertEquals(writes, f.writes.size());
            assertEquals(polling, f.pollingCalls.size());
        }
    }

    @Test public void controlTrialRestoresEvenWhenUidAlreadyMatched() throws Exception {
        Fixture f = new Fixture();
        f.controlTrial = true;
        f.live.put(NFCID1, TEST_UID.clone());
        Map<Integer, byte[]> original = f.snapshot();
        String saved = WatchUidOnlyProfile.save(original, true);
        assertTrue(WatchUidOnlyProfile.controlsRf(saved));
        assertTrue(!WatchUidOnlyProfile.controlsRf(RawNciCodec.encodeConfiguration(original)));
        f.activate(original);
        assertArrayEquals(new byte[] {2, (byte) 0x85, 1, 0, NFCID1, 4,
                (byte) 0xA1, 0x12, 0x34, (byte) 0xE7}, f.writes.get(0));
        f.restore(WatchUidOnlyProfile.load(saved));
        assertArrayEquals(RawNciCodec.configPayload(original, 0x85, NFCID1), f.writes.get(1));
        for (int id : original.keySet()) assertArrayEquals(original.get(id), f.live.get(id));
    }

    @Test public void controlTrialPreservesOtherBitsAndRestoresEmptyUid() throws Exception {
        for (byte control : new byte[] {0, 1, 3}) {
            Fixture f = new Fixture();
            f.controlTrial = true;
            f.live.put(0x85, new byte[] {control});
            Map<Integer, byte[]> original = f.snapshot();
            f.activate(original);
            assertEquals(control & ~1, f.live.get(0x85)[0]);
            if (control == 0) assertArrayEquals(RawNciCodec.nfcid1Payload(TEST_UID), f.writes.get(0));
            f.restore(original);
            for (int id : original.keySet()) assertArrayEquals(original.get(id), f.live.get(id));
        }
    }

    @Test public void controlTrialRejectsDriftAfterResumeAndNeverWritesRfFields() throws Exception {
        for (int id : new int[] {0x30, 0x31, 0x32, 0x58, 0x59, 0x5B, 0x5C, 0x85}) {
            Fixture f = new Fixture();
            f.controlTrial = true;
            Map<Integer, byte[]> original = f.snapshot();
            f.afterResume = () -> f.live.put(id, new byte[] {7});
            assertThrows(IllegalStateException.class, () -> f.activate(original));
            f.afterResume = () -> {};
            if (id == 0x85) f.restore(original);
            else assertThrows(IllegalStateException.class, () -> f.restore(original));
            assertArrayEquals(original.get(0x85), f.live.get(0x85));
            assertArrayEquals(original.get(NFCID1), f.live.get(NFCID1));
            assertEquals(List.of("pause", "resume", "pause", "resume"), f.pollingCalls);
        }
    }

    @Test public void failedControlRestoreCannotPassOnUidMatch() throws Exception {
        Fixture f = new Fixture();
        f.controlTrial = true;
        Map<Integer, byte[]> original = f.snapshot();
        f.activate(original);
        f.afterWrite = () -> f.live.put(0x85, new byte[] {0});
        assertThrows(IllegalStateException.class, () -> f.restore(original));
        f.afterWrite = () -> {};
        f.restore(original);
        assertEquals("UID_ONLY_CONTROLLER_RESTORED", f.report.result);
    }

    @Test public void strictReadbackRejectsDuplicateIdsAndTrailingBytes() {
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 2, 0x30, 1, 4, 0x30, 1, 4}, true));
        assertThrows(IllegalArgumentException.class, () -> RawNciCodec.parseGetConfigResponse(
                new byte[] {0, 1, 0x30, 1, 4, 0}, true));
    }

    private static final class Fixture implements LegacyNfcController.ConfigurationIo {
        final Map<Integer, byte[]> live = new LinkedHashMap<>();
        final List<String> pollingCalls = new ArrayList<>();
        final List<byte[]> writes = new ArrayList<>();
        final LegacyNfcController.PollingControl polling = new LegacyNfcController.PollingControl("test") {
            @Override void pause() { pollingCalls.add("pause"); }
            @Override void resume() { pollingCalls.add("resume"); }
        };
        boolean controlTrial;
        Runnable afterResume = () -> {};
        Runnable afterWrite = () -> {};
        RawOperationReport report;

        Fixture() {
            for (int id : new int[] {0x30, 0x31, 0x32, 0x58, 0x5B, 0x5C, 0x85}) {
                live.put(id, new byte[] {1});
            }
            live.put(NFCID1, new byte[0]);
            live.put(0x59, new byte[] {0x02});
        }

        Map<Integer, byte[]> snapshot() throws Exception {
            makeReport(RawOperationReport.Operation.DIAGNOSTIC_GET_CONFIG);
            return WatchUidOnlyProfile.snapshot(this, report, TEST_UID);
        }

        void activate(Map<Integer, byte[]> original) throws Exception {
            makeReport(RawOperationReport.Operation.ACTIVATE);
            WatchUidOnlyProfile.activate(this, polling, report, original, TEST_UID, controlTrial, afterResume::run);
        }

        void restore(Map<Integer, byte[]> original) throws Exception {
            makeReport(RawOperationReport.Operation.DEACTIVATE);
            WatchUidOnlyProfile.restore(this, polling, report, original, controlTrial, afterResume::run);
        }

        private void makeReport(RawOperationReport.Operation operation) {
            report = new RawOperationReport(operation);
            report.candidate = RawOperationReport.Candidate.UID_ONLY;
        }

        @Override public Map<Integer, byte[]> readConfiguration(int[] ids, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) {
            Map<Integer, byte[]> read = new LinkedHashMap<>();
            for (int id : ids) {
                if (live.containsKey(id)) read.put(id, live.get(id).clone());
            }
            return read;
        }

        @Override public void setConfig(byte[] payload, RawOperationReport report,
                RawOperationReport.Operation operation, RawOperationReport.Candidate candidate,
                String stage) {
            writes.add(payload.clone());
            int pos = 1;
            for (int i = 0; i < payload[0]; i++) {
                int id = payload[pos++] & 0xff;
                assertTrue(id == NFCID1 || (controlTrial && id == 0x85));
                int size = payload[pos++] & 0xff;
                live.put(id, java.util.Arrays.copyOfRange(payload, pos, pos + size));
                pos += size;
            }
            assertEquals(payload.length, pos);
            afterWrite.run();
        }
    }
}
