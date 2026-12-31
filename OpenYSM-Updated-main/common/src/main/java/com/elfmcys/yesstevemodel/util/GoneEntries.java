package com.elfmcys.yesstevemodel.util;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/**
 * Empties a store of what belongs to entities that are no longer here. They get a minute: an entity that only went out of sight
 * and comes back then still finds its model and settings.
 */
public final class GoneEntries<V> {

    private final long grace;

    /** Not for long: weak, so that an entry replaced meanwhile is not kept by this. */
    private final Map<V, Long> goneSince = new WeakHashMap<>();

    public GoneEntries(long grace) {
        this.grace = grace;
    }

    /** {@code now} in any unit that only grows, the same as the grace. */
    public synchronized void sweep(Map<?, V> store, Predicate<V> gone, long now) {
        store.values().removeIf(value -> {
            if (!gone.test(value)) {
                this.goneSince.remove(value);
                return false;
            }
            Long since = this.goneSince.putIfAbsent(value, now);
            return since != null && now - since >= this.grace;
        });
    }
}
