package rip.ysm.velocity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistedStateTest {

    @Test
    void keepsOnlyTheNewestSixteenExpressions() {
        PersistedState state = new PersistedState();
        for (int i = 0; i < 40; i++) {
            assertTrue(state.addExpression("v.x" + i + "=1;"));
        }
        List<String> snapshot = state.expressionsSnapshot();
        assertEquals(PersistedState.MAX_EXPRESSIONS, snapshot.size());
        assertEquals("v.x24=1;", snapshot.get(0));
        assertEquals("v.x39=1;", snapshot.get(15));
    }

    @Test
    void draggingASliderDoesNotPushOutTheOtherSettings() {
        PersistedState state = new PersistedState();
        state.addExpression("v.hat=1");
        for (int i = 0; i < 60; i++) {
            assertTrue(state.addExpression("v.size=" + (i - 30) / 10.0f));
        }
        state.addExpression("v.hat=0;");
        state.addExpression("v.hat=v.hat+1;");
        state.addExpression("v.hat=v.hat+1;");
        state.addExpression("v.size=1;v.hat=1;");
        state.addExpression("v.size=2;v.hat=2;");
        assertEquals(List.of("v.hat=1", "v.size=2.9", "v.hat=0;", "v.hat=v.hat+1;", "v.hat=v.hat+1;", "v.size=1;v.hat=1;", "v.size=2;v.hat=2;"),
                state.expressionsSnapshot());
    }

    @Test
    void rejectsUnusableExpressionsAndTheLiteralNullThatACorruptedListUsedToBePersistedAs() {
        PersistedState state = new PersistedState();
        assertFalse(state.addExpression(null));
        assertFalse(state.addExpression(""));
        assertFalse(state.addExpression("   "));
        assertFalse(state.addExpression("null"));
        assertFalse(state.addExpression("x".repeat(PersistedState.MAX_EXPRESSION_LENGTH + 1)));
        assertEquals(0, state.expressionsSnapshot().size());
        assertTrue(state.addExpression("x".repeat(PersistedState.MAX_EXPRESSION_LENGTH)));
    }

    @Test
    void replaceExpressionsDropsNullsAndKeepsTheLastSixteen() {
        PersistedState state = new PersistedState();
        List<String> input = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            input.add(i % 5 == 0 ? null : "e" + i);
            input.add("null");
        }
        state.replaceExpressions(input);
        List<String> snapshot = state.expressionsSnapshot();
        assertEquals(PersistedState.MAX_EXPRESSIONS, snapshot.size());
        for (String s : snapshot) {
            assertTrue(s != null && !"null".equals(s));
        }
    }

    @Test
    void molangVariablesAreLimitedInCountNameLengthAndValue() {
        PersistedState state = new PersistedState();
        assertFalse(state.putMolangVar(null, 1f));
        assertFalse(state.putMolangVar("", 1f));
        assertFalse(state.putMolangVar("n".repeat(PersistedState.MAX_VAR_NAME_LENGTH + 1), 1f));
        assertFalse(state.putMolangVar("nan", Float.NaN));
        assertFalse(state.putMolangVar("inf", Float.POSITIVE_INFINITY));
        for (int i = 0; i < PersistedState.MAX_MOLANG_VARS; i++) {
            assertTrue(state.putMolangVar("v" + i, i));
        }
        assertFalse(state.putMolangVar("one-too-many", 1f), "new variable beyond the cap");
        assertTrue(state.putMolangVar("v0", 99f), "an existing variable can still be updated");
        assertEquals(99f, state.molangVars.get("v0"));
        assertNull(state.molangVars.get("one-too-many"));
    }

    /**
     * The production bug: replayPersistedState iterated a plain ArrayList while packet handlers added and
     * removed entries, and threw a NullPointerException on a null element. Hammer the same pattern.
     */
    @Test
    void concurrentAddsAndSnapshotsNeverSeeANullOrAnOversizedList() throws Exception {
        PersistedState state = new PersistedState();
        int writers = 6;
        int readers = 4;
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean stop = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int w = 0; w < writers; w++) {
            int id = w;
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 40_000 && failure.get() == null; i++) {
                        state.addExpression("w" + id + "=" + i + ";");
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            });
            threads.add(t);
        }
        for (int r = 0; r < readers; r++) {
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    while (!stop.get() && failure.get() == null) {
                        List<String> snapshot = state.expressionsSnapshot();
                        if (snapshot.size() > PersistedState.MAX_EXPRESSIONS) {
                            throw new AssertionError("list grew past the cap: " + snapshot.size());
                        }
                        for (String s : snapshot) {
                            if (s == null) {
                                throw new AssertionError("null expression in snapshot");
                            }
                        }
                    }
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            });
            threads.add(t);
        }
        threads.forEach(Thread::start);
        start.countDown();
        for (int i = 0; i < writers; i++) {
            threads.get(i).join(60_000);
        }
        stop.set(true);
        for (Thread t : threads) {
            t.join(10_000);
        }
        if (failure.get() != null) {
            throw new AssertionError("concurrent access failed", failure.get());
        }
        assertEquals(PersistedState.MAX_EXPRESSIONS, state.expressionsSnapshot().size());
    }
}
