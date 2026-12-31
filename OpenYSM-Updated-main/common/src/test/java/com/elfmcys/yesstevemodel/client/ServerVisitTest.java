package com.elfmcys.yesstevemodel.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** P21: a model that is picked before the server has sent its list is named once more afterwards. */
class ServerVisitTest {
    private final ServerVisit visit = new ServerVisit();
    private final Object first = "first round", second = "second round";

    @Test
    void anEarlyPickIsNamedOnceMore() {
        visit.picked("a", "x");
        assertNull(visit.takePick());
        visit.roundIsOver(first, true);
        assertEquals(new ServerVisit.Pick("a", "x"), visit.takePick());
        assertNull(visit.takePick());
        visit.roundIsOver(second, true);
        assertNull(visit.takePick());
    }

    @Test
    void onlyTheLastOneCounts() {
        visit.picked("a", "x");
        visit.picked("b", "y");
        visit.roundIsOver(first, true);
        assertEquals(new ServerVisit.Pick("b", "y"), visit.takePick());
    }

    /** During a match the proxy ignores a pick; at the end of a later round it would take it for a choice. */
    @Test
    void aPickAfterTheListIsNeverRepeated() {
        visit.roundIsOver(first, true);
        visit.picked("a", "x");
        visit.roundIsOver(second, true);
        assertNull(visit.takePick());
    }

    @Test
    void aPickIsForOneServer() {
        visit.picked("a", "x");
        visit.leave(first);
        visit.roundIsOver(second, true);
        assertNull(visit.takePick());
    }

    @Test
    void theListOfTheServerBeforeIsNotTheListOfThisOne() {
        visit.roundIsOver(first, true);
        assertTrue(visit.listIsHere());
        visit.leave(second); // a second round was on its way
        assertFalse(visit.listIsHere());
        visit.picked("a", "x");
        visit.roundIsOver(second, true);
        assertFalse(visit.listIsHere());
        assertNull(visit.takePick());
        visit.roundIsOver("third round", true);
        assertTrue(visit.listIsHere());
        assertEquals(new ServerVisit.Pick("a", "x"), visit.takePick());
    }

    @Test
    void noAnswerIsNoList() {
        visit.roundIsOver(first, false);
        assertFalse(visit.listIsHere());
    }
}
