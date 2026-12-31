package com.elfmcys.yesstevemodel.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** C13: one player cannot make the server build the whole list again and again. */
class PlayerLimitTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void fiveAtOnceThenOneEveryFiveSeconds() {
        PlayerLimit limit = new PlayerLimit(5, Duration.ofSeconds(5));
        UUID player = new UUID(1, 1);
        long now = Long.MAX_VALUE - SECOND; // System.nanoTime may be anywhere
        int allowed = 0;
        for (int i = 0; i < 1000; i++) if (limit.allow(player, now)) allowed++;
        assertEquals(5, allowed);
        assertTrue(limit.allow(new UUID(1, 2), now));
        assertFalse(limit.allow(player, now + 4 * SECOND));
        assertTrue(limit.allow(player, now + 5 * SECOND));
        assertFalse(limit.allow(player, now + 5 * SECOND));
    }
}
