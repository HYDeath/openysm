package com.elfmcys.yesstevemodel.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** N-2: a model from the server before is worn until the server of now tells, and not for ever when it does not. */
class UnconfirmedModelsTest {
    private static final long SECOND = 1_000_000_000L;
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);
    private final UnconfirmedModels models = new UnconfirmedModels();

    @Test
    void whoIsToldAboutKeepsTheModel() {
        models.serverChanged(Set.of(A, B));
        assertEquals(List.of(), models.overdue(Set.of(A, B), 0));
        models.confirmed(A);
        assertEquals(List.of(), models.overdue(Set.of(A, B), 29 * SECOND));
        assertEquals(List.of(B), models.overdue(Set.of(A, B), 30 * SECOND));
        assertTrue(models.isEmpty());
        assertEquals(List.of(), models.overdue(Set.of(A, B), 99 * SECOND));
    }

    @Test
    void theTimeCountsFromTheMomentThePlayerIsInView() {
        models.serverChanged(Set.of(A));
        assertEquals(List.of(), models.overdue(Set.of(), 160 * SECOND));
        assertEquals(List.of(), models.overdue(Set.of(A), 161 * SECOND)); // just came: the server tells in a moment
        assertEquals(List.of(), models.overdue(Set.of(), 185 * SECOND));
        assertEquals(List.of(), models.overdue(Set.of(A), 195 * SECOND)); // and once more
        assertEquals(List.of(), models.overdue(Set.of(A), 224 * SECOND));
        assertEquals(List.of(A), models.overdue(Set.of(A), 225 * SECOND));
    }

    @Test
    void everyChangeOfTheServerBeginsAnew() {
        models.serverChanged(Set.of(A));
        models.overdue(Set.of(A), 0);
        models.serverChanged(Set.of(A));
        assertEquals(List.of(), models.overdue(Set.of(A), 50 * SECOND));
        assertEquals(List.of(A), models.overdue(Set.of(A), 80 * SECOND));
    }
}
