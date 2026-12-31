package com.elfmcys.yesstevemodel.client;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** R6: a model whose wrong file is found after the others were asked for is asked for as well. */
class MissingContentsTest {

    private static final UUID FIRST = new UUID(1, 1), SECOND = new UUID(2, 2);
    private static final long SECOND_NANOS = 1_000_000_000L;

    private final MissingContents missing = new MissingContents();
    private final Set<UUID> files = new HashSet<>();
    private final long start = System.nanoTime();

    private boolean at(double seconds) {
        return missing.askNow(start + (long) (seconds * SECOND_NANOS), false, files::contains);
    }

    private void found(UUID uuid, double seconds) {
        missing.add(uuid, start + (long) (seconds * SECOND_NANOS));
    }

    @Test
    void oneFoundAfterTheAnswerIsAskedForToo() {
        found(FIRST, 1);
        assertFalse(at(2)); // more may turn up
        assertTrue(at(4));
        files.add(FIRST);
        found(SECOND, 6); // while the server is left in peace
        assertFalse(at(34));
        assertTrue(at(39));
        files.add(SECOND);
        for (int i = 40; i < 200; i++) assertFalse(at(i));
    }

    @Test
    void oneFoundLongAfterTheLastQuestionWaitsForThreeSecondsOnly() {
        found(FIRST, 1);
        assertTrue(at(4));
        files.add(FIRST);
        found(SECOND, 60);
        assertFalse(at(62));
        assertTrue(at(63));
    }

    @Test
    void aServerThatDoesNotAnswerIsAskedThreeTimes() {
        found(FIRST, 1);
        int asked = 0;
        for (int i = 2; i < 300; i++) asked += at(i) ? 1 : 0;
        assertEquals(3, asked);
        found(SECOND, 300);
        assertTrue(at(303));
    }

    @Test
    void neverInTheMiddleOfARound() {
        found(FIRST, 1);
        assertFalse(missing.askNow(start + 50 * SECOND_NANOS, true, files::contains));
        assertTrue(at(51));
        missing.clear();
        assertFalse(at(100));
    }

    @Test
    void anotherServerNeedNotWaitForTheLastOne() {
        found(FIRST, 0);
        assertTrue(at(3));
        missing.clear();
        found(SECOND, 5);
        assertTrue(at(8));
    }
}
