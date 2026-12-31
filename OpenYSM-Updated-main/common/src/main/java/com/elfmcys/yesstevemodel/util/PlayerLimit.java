package com.elfmcys.yesstevemodel.util;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.time.Duration;
import java.util.UUID;

/** How often one player may ask for something: {@code burst} times at once, then once every {@code gap}. */
public final class PlayerLimit {

    private final int burst;

    private final long gapNanos;

    /** When the allowance of a player will be full again. */
    private final Cache<UUID, Long> fullAt;

    public PlayerLimit(int burst, Duration gap) {
        this.burst = burst;
        this.gapNanos = gap.toNanos();
        this.fullAt = CacheBuilder.newBuilder().maximumSize(10_000).expireAfterWrite(gap.multipliedBy(burst + 1L)).build();
    }

    public boolean allow(UUID player) {
        return allow(player, System.nanoTime());
    }

    synchronized boolean allow(UUID player, long now) {
        Long known = this.fullAt.getIfPresent(player);
        long full = known == null || known - now < 0 ? now : known;
        if (full - now > (this.burst - 1) * this.gapNanos) {
            return false;
        }
        this.fullAt.put(player, full + this.gapNanos);
        return true;
    }
}
