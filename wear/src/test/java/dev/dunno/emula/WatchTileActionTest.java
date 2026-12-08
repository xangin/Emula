package dev.dunno.emula;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class WatchTileActionTest {
    @Test public void passiveRefreshAndInvalidIdsHaveNoAction() {
        for (String id : new String[]{"", "open", "START:invalid:a", "START:0:", "OTHER:2:a"}) {
            assertNull(WatchTileAction.parse(id));
        }
    }

    @Test public void replayAndStaleCardSelectionCannotStartOrStopAnotherSession() {
        WatchTileAction start = new WatchTileAction(WatchTileAction.Kind.START, 3, "card:a");
        WatchTileAction fromHost = WatchTileAction.parse(start.id());
        assertTrue(fromHost.applies(3, "card:a", null));
        assertFalse(fromHost.applies(3, "card:b", null));
        assertFalse(fromHost.applies(4, "card:a", null));
        WatchNfcSession.Pending active = new WatchNfcSession.Pending(WatchNfcSession.Path.OEM,
                "fw", "", "card:a", true);
        assertFalse(fromHost.applies(3, "card:a", active));
        WatchTileAction stop = new WatchTileAction(WatchTileAction.Kind.STOP, 7, "card:a");
        assertTrue(stop.applies(7, "", active)); // An active, deleted card can still be stopped.
        assertFalse(stop.applies(7, "card:a", null));
        assertFalse(stop.applies(8, "card:a", active));
    }

    @Test public void directSwitchRequiresCurrentRevisionAndHealthySession() {
        WatchTileAction start = new WatchTileAction(WatchTileAction.Kind.START, 7, "b");
        WatchNfcSession.Pending active = new WatchNfcSession.Pending(WatchNfcSession.Path.RAW_UID_ONLY,
                "fw", "snapshot", "a", true);
        assertTrue(start.applies(7, "b", active));
        assertFalse(start.applies(6, "b", active));
        assertFalse(start.applies(7, "", active));
        assertFalse(start.applies(7, "b", new WatchNfcSession.Pending(
                WatchNfcSession.Path.RAW_UID_ONLY, "fw", "snapshot", "a", false)));
        assertNull(WatchTileAction.parse("TIMER:7:a"));
        assertNull(WatchTileAction.parse("SELECT:7:b"));
    }

    @Test public void twoPositionsStayStableAndAlwaysIncludeTheActiveCard() {
        SavedCard a = new SavedCard("a", "A", new byte[4]);
        SavedCard b = new SavedCard("b", "B", new byte[4]);
        SavedCard c = new SavedCard("c", "C", new byte[4]);
        List<SavedCard> cards = List.of(a, b, c);
        assertEquals(List.of(a, b), WatchTileAction.visible(cards, null));
        assertEquals(List.of(a, b), WatchTileAction.visible(cards, new WatchNfcSession.Pending(
                WatchNfcSession.Path.RAW_UID_ONLY, "fw", "snapshot", "b", true)));
        assertEquals(List.of(a, c), WatchTileAction.visible(cards, new WatchNfcSession.Pending(
                WatchNfcSession.Path.RAW_UID_ONLY, "fw", "snapshot", "c", true)));
        assertEquals(List.of(a), WatchTileAction.visible(List.of(a), null));
    }

    @Test public void cachedStartAfterDeadlineRequiresTheOriginalSessionToHaveEnded() {
        long activeRevision = 10;
        WatchTileAction cached = new WatchTileAction(WatchTileAction.Kind.START, activeRevision + 1, "a");
        WatchNfcSession.Pending active = new WatchNfcSession.Pending(WatchNfcSession.Path.OEM,
                "fw", "", "a", true, "alarm", 1000);
        assertFalse(cached.applies(activeRevision, "a", active));
        assertFalse(cached.applies(activeRevision + 1, "a", active));
        assertTrue(cached.applies(activeRevision + 1, "a", null));
        assertFalse(cached.applies(activeRevision + 1, "b", null));
        assertFalse(cached.applies(activeRevision + 2, "a", null));
    }

    @Test public void coarseTileClockRoundsExpiryUpToAWholeSecond() {
        assertEquals(10000L, WatchTileLayout.displayStopMillis(10000L));
        assertEquals(11000L, WatchTileLayout.displayStopMillis(10001L));
        assertEquals(11000L, WatchTileLayout.displayStopMillis(10999L));
    }

    @Test public void delayedPresentationCannotPostponeFeedbackBeyondOneDisplaySecond() {
        assertEquals(250L, WatchTileLayout.feedbackDelayMillis(5000, 5300, 5050));
        assertEquals(950L, WatchTileLayout.feedbackDelayMillis(5000, 9000, 5050));
        assertEquals(0L, WatchTileLayout.feedbackDelayMillis(5000, 5000, 5050));
        assertEquals(0L, WatchTileLayout.feedbackDelayMillis(5000, 5300, 6200));
    }
}
