package com.elfmcys.yesstevemodel.geckolib3.core.util;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** A match puts all players in view in the same frame. Their animations must not be worked out together from then on. */
class RateLimiterTest {

    private static final int PLAYERS = 21;
    private static final float FRAME = 0.005f; // 200 frames a second

    private static RateLimiter[] crowd(int rate) {
        RateLimiter[] crowd = new RateLimiter[PLAYERS];
        Arrays.setAll(crowd, i -> new RateLimiter());
        for (RateLimiter one : crowd) one.setRefreshRate(rate);
        return crowd;
    }

    /** How many are worked out in each frame; time goes on from the frame {@code from}. */
    private static int[] run(RateLimiter[] crowd, int from, int frames, boolean spread, int rate) {
        int[] granted = new int[frames];
        for (int f = 0; f < frames; f++) {
            for (RateLimiter one : crowd) {
                one.setRefreshRate(rate);
                if (one.request((from + f) * FRAME, spread)) granted[f]++;
            }
        }
        return granted;
    }

    private static int most(int[] granted, int from) {
        return Arrays.stream(granted, from, granted.length).max().orElse(0);
    }

    @Test
    void thePlayersOfOneFrameAreSpreadOverTheNext() {
        int[] together = run(crowd(30), 0, 400, false, 30);
        assertEquals(PLAYERS, most(together, 1), "without it they come all at once, as before");
        int[] apart = run(crowd(30), 0, 400, true, 30);
        assertEquals(PLAYERS, apart[0], "the first frame shows everybody in the right pose");
        assertTrue(most(apart, 1) <= 5, "at most " + most(apart, 1) + " in one frame"); // 21 players, 6.7 frames in an interval
        assertEquals(Arrays.stream(together).sum(), Arrays.stream(apart).sum(), PLAYERS, "as often as before");
    }

    @Test
    void nobodyWaitsLongerThanOneInterval() {
        for (int rate : new int[]{8, 10, 15, 30}) {
            RateLimiter[] crowd = crowd(rate);
            for (RateLimiter one : crowd) {
                int last = 0;
                assertTrue(one.request(0.0f, true));
                for (int f = 1; f < 2000; f++) {
                    if (one.request(f * FRAME, true)) {
                        assertTrue((f - last) * FRAME < 1.0f / rate + FRAME, rate + " a second, waited " + (f - last) + " frames");
                        last = f;
                    }
                }
            }
        }
    }

    @Test
    void whoWalksAwayAndComesBackStaysApart() {
        RateLimiter[] crowd = crowd(30);
        run(crowd, 0, 100, true, 30);
        int[] far = run(crowd, 100, 400, true, 8);
        assertTrue(most(far, 0) <= 3, "far away: " + most(far, 0) + " in one frame"); // 25 frames in an interval
        int[] near = run(crowd, 500, 400, true, 30);
        assertTrue(most(near, 0) <= 5, "near again: " + most(near, 0) + " in one frame");
    }

    @Test
    void aNewModelIsWorkedOutAtOnceAndApartAgain() {
        RateLimiter[] crowd = crowd(30);
        run(crowd, 0, 77, true, 30);
        for (RateLimiter one : crowd) one.reset();
        int[] again = run(crowd, 0, 200, true, 15); // farther away than before the reset: the first frame is due all the same
        assertEquals(PLAYERS, again[0]);
        assertTrue(most(again, 1) <= 4, "at most " + most(again, 1) + " in one frame");
    }

    @Test
    void theOwnPlayerAndThePreviewAreAsBefore() {
        for (int rate : new int[]{20, 60, 120, 144}) {
            RateLimiter one = new RateLimiter();
            one.setRefreshRate(rate);
            float interval = 1.0f / rate, aggregate = 1.0f, last = 0.0f; // the way it was counted until ysm-n6
            for (int f = 0; f < 3000; f++) {
                float time = f * 0.0037f;
                aggregate += time - last;
                last = time;
                boolean before = aggregate >= interval;
                if (before) aggregate %= interval;
                one.setRefreshRate(rate);
                assertEquals(before, one.request(time, false), rate + " a second, frame " + f);
            }
        }
    }

    @Test
    void theSharesOfAnyNumbersInARowLieApart() {
        for (int first : new int[]{0, 1000, Integer.MAX_VALUE - 10}) {
            float[] shares = new float[PLAYERS];
            for (int i = 0; i < PLAYERS; i++) {
                shares[i] = RateLimiter.share(first + i);
                assertTrue(shares[i] >= 0.0f && shares[i] <= 1.0f);
            }
            if (first == Integer.MAX_VALUE - 10) continue; // the counter begins anew in the middle of these
            Arrays.sort(shares);
            for (int i = 1; i < PLAYERS; i++) assertTrue(shares[i] - shares[i - 1] > 0.02f, "two shares lie together: " + shares[i]);
        }
    }
}
