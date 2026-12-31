package com.elfmcys.yesstevemodel.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The players whose model this client knows from the server before, and about whom the server of now has said nothing yet. They keep
 * that model for a while, so that nobody is seen in the plain skin until the server tells.
 */
public final class UnconfirmedModels {

    /** So long may a player be in view without a word from the server; for one who has just joined it waits for that client. */
    static final long PATIENCE_NANOS = 30_000_000_000L;

    /** Since when each of them is in view; null for one who is not. */
    private final Map<UUID, Long> inViewSince = new HashMap<>();

    public void serverChanged(Collection<UUID> known) {
        this.inViewSince.clear();
        known.forEach(uuid -> this.inViewSince.put(uuid, null));
    }

    public void confirmed(UUID uuid) {
        this.inViewSince.remove(uuid);
    }

    public boolean isEmpty() {
        return this.inViewSince.isEmpty();
    }

    /** To be asked now and then once the server has sent its list of models. Whoever is named here is not named again. */
    public List<UUID> overdue(Collection<UUID> inView, long now) {
        List<UUID> overdue = new ArrayList<>();
        for (Map.Entry<UUID, Long> entry : this.inViewSince.entrySet()) {
            if (!inView.contains(entry.getKey())) {
                entry.setValue(null);
            } else if (entry.getValue() == null) {
                entry.setValue(now);
            } else if (now - entry.getValue() >= PATIENCE_NANOS) {
                overdue.add(entry.getKey());
            }
        }
        overdue.forEach(this.inViewSince::remove);
        return overdue;
    }
}
