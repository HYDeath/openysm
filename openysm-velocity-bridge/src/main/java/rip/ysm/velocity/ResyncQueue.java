package rip.ysm.velocity;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Funnel for every "start a model sync for this player" request.
 *
 * <p>Before this existed, a reload, a player with a private model joining, and several other paths
 * each called straight into the sync code for every online player, so one event could start a full
 * model sync for the whole server in the same second. Here requests are de-duplicated per player
 * (a player waiting in the queue is never queued twice) and released through two token buckets:
 * a fast one for players who are joining (they need the index to see anything) and a slow one for
 * refreshes of players who are already playing.</p>
 */
final class ResyncQueue {

    enum Reason {
        /** The player just connected / switched backend: needs the index to see models at all. */
        JOIN(0, false),
        /** The client itself asked for a resync. */
        CLIENT(1, false),
        /** The player came from another server while the client was busy with the list of that one. Skipped if it got the new list meanwhile. */
        NEXT_SERVER(1, true),
        /** The model index changed after a reload. Skipped for players whose index would be identical. */
        RELOAD(2, true),
        /** Another player's private model must become downloadable for this viewer. Skipped if it already is. */
        VISIBILITY(2, true),
        /** An operator forced a resync ({@code /ysmbridge reload force}); never skipped, but still paced. */
        FORCED(2, false);

        final int priority;
        private final boolean skippable;

        Reason(int priority, boolean skippable) {
            this.priority = priority;
            this.skippable = skippable;
        }

        boolean urgent() {
            return priority < 2;
        }

        /** Whether one sync for this reason also does what one for the other was to do. */
        private boolean beats(Reason other) {
            return priority < other.priority || priority == other.priority
                    && (!skippable && other.skippable || this == RELOAD && other == VISIBILITY); // which looks only at the models that are worn
        }

        /** True when the work may be dropped if it would not change what the player already has. */
        boolean skippable() {
            return skippable;
        }
    }

    enum Result {
        /** A sync was started. */
        STARTED,
        /** Nothing to do (player gone, index unchanged, ...). Does not use up rate-limit budget. */
        SKIPPED,
        /** Try again shortly (a previous sync is still running). */
        RETRY
    }

    interface Worker {
        Result start(UUID player, Reason reason);
    }

    private static final class Entry {
        final UUID id;
        Reason reason;
        long notBeforeNanos;
        /** Since when a sync that is still running has been in the way; null while none was. */
        final Long busySinceNanos;

        Entry(UUID id, Reason reason, long notBeforeNanos, Long busySinceNanos) {
            this.id = id;
            this.reason = reason;
            this.notBeforeNanos = notBeforeNanos;
            this.busySinceNanos = busySinceNanos;
        }
    }

    /**
     * How long to try again for a player whose last sync is still running. Waiting for one's turn has no limit: with three players
     * a second, everybody after the 90th would otherwise never hear of a reload.
     */
    private static final long MAX_BUSY_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final long RETRY_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(500);

    private final Worker worker;
    private final LongSupplier nanoClock;
    private final TokenBucket urgentBucket;
    private final TokenBucket refreshBucket;
    private final LinkedHashMap<UUID, Entry> pending = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<Long> recentStarts = new ConcurrentLinkedQueue<>();
    private final AtomicLong startedTotal = new AtomicLong();
    private final AtomicLong droppedTotal = new AtomicLong();
    private final ScheduledExecutorService scheduler;

    ResyncQueue(Worker worker, double urgentPerSecond, double refreshPerSecond, ScheduledExecutorService scheduler) {
        this(worker, urgentPerSecond, refreshPerSecond, scheduler, System::nanoTime);
    }

    ResyncQueue(Worker worker, double urgentPerSecond, double refreshPerSecond, ScheduledExecutorService scheduler, LongSupplier nanoClock) {
        this.worker = worker;
        this.nanoClock = nanoClock;
        this.urgentBucket = new TokenBucket(urgentPerSecond, Math.max(2.0d, urgentPerSecond), nanoClock);
        this.refreshBucket = new TokenBucket(refreshPerSecond, Math.max(1.0d, refreshPerSecond), nanoClock);
        this.scheduler = scheduler;
        if (scheduler != null) {
            scheduler.scheduleWithFixedDelay(this::tickQuietly, 100L, 100L, TimeUnit.MILLISECONDS);
        }
    }

    /** Queues a sync for {@code player}. A player that is already waiting keeps its place; the more urgent reason wins. */
    void enqueue(UUID player, Reason reason, long delayMillis) {
        long now = nanoClock.getAsLong();
        long notBefore = now + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, delayMillis));
        synchronized (this) {
            Entry existing = pending.get(player);
            if (existing == null) {
                pending.put(player, new Entry(player, reason, notBefore, null));
                return;
            }
            if (reason.beats(existing.reason)) {
                existing.reason = reason;
            }
            if (notBefore < existing.notBeforeNanos) {
                existing.notBeforeNanos = notBefore;
            }
        }
    }

    synchronized void remove(UUID player) {
        pending.remove(player);
    }

    synchronized int size() {
        return pending.size();
    }

    long startedTotal() {
        return startedTotal.get();
    }

    long droppedTotal() {
        return droppedTotal.get();
    }

    /** Syncs started during the last 60 seconds. */
    int startedLastMinute() {
        long cutoff = System.currentTimeMillis() - 60_000L;
        Long head;
        while ((head = recentStarts.peek()) != null && head < cutoff) {
            recentStarts.poll();
        }
        return recentStarts.size();
    }

    private void tickQuietly() {
        try {
            tick();
        } catch (Throwable ignored) {
            // the scheduler would stop running the task after an exception
        }
    }

    /** One scheduling step; package-private so tests can drive it with a fake clock. */
    void tick() {
        List<Entry> due = new ArrayList<>();
        long now = nanoClock.getAsLong();
        synchronized (this) {
            Iterator<Entry> it = pending.values().iterator();
            while (it.hasNext()) {
                Entry e = it.next();
                if (e.busySinceNanos != null && now - e.busySinceNanos > MAX_BUSY_NANOS) {
                    it.remove();
                    droppedTotal.incrementAndGet();
                }
            }
            // urgent (joining) players first, then refreshes; both limited by their own bucket
            for (int pass = 0; pass < 2; pass++) {
                boolean urgentPass = pass == 0;
                TokenBucket bucket = urgentPass ? urgentBucket : refreshBucket;
                Iterator<Entry> i2 = pending.values().iterator();
                while (i2.hasNext()) {
                    Entry e = i2.next();
                    if (e.reason.urgent() != urgentPass || e.notBeforeNanos > now) {
                        continue;
                    }
                    if (!bucket.tryAcquire(1.0d)) {
                        break;
                    }
                    due.add(e);
                    i2.remove();
                }
            }
        }
        for (Entry e : due) {
            Result result;
            try {
                result = worker.start(e.id, e.reason);
            } catch (Throwable t) {
                result = Result.SKIPPED;
            }
            TokenBucket bucket = e.reason.urgent() ? urgentBucket : refreshBucket;
            switch (result) {
                case STARTED -> {
                    startedTotal.incrementAndGet();
                    recentStarts.add(System.currentTimeMillis());
                }
                case SKIPPED -> bucket.refund(1.0d);
                case RETRY -> {
                    bucket.refund(1.0d);
                    Long busySince = e.busySinceNanos != null ? e.busySinceNanos : Long.valueOf(now);
                    synchronized (this) {
                        Entry newer = pending.get(e.id);
                        if (newer == null) {
                            pending.put(e.id, new Entry(e.id, e.reason, nanoClock.getAsLong() + RETRY_DELAY_NANOS, busySince));
                        } else if (e.reason.beats(newer.reason)) {
                            newer.reason = e.reason;
                        }
                    }
                }
            }
        }
    }

    void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        synchronized (this) {
            pending.clear();
        }
    }
}
