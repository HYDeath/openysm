package com.elfmcys.yesstevemodel.client;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Models whose file in the cache held something else and was deleted: when to ask the server for them. All that turn out wrong
 * within a few seconds go together. A server may ignore who asks too often, or not have the file: then a few more times, not for ever.
 */
final class MissingContents {

    static final long FIRST_NANOS = TimeUnit.SECONDS.toNanos(3);

    /** The Folia plugin of 2026-12-27 refuses whoever asks again within 30 seconds, and says so in the chat. */
    static final long AGAIN_NANOS = TimeUnit.SECONDS.toNanos(35);

    static final int TRIES = 3;

    /** How often each was asked for. */
    private final Map<UUID, Integer> tries = new HashMap<>();

    /** Not before this time. */
    private long next = System.nanoTime();

    synchronized void add(UUID uuid, long now) {
        if (!tries.containsValue(0) && now + FIRST_NANOS - next > 0) {
            next = now + FIRST_NANOS;
        }
        tries.putIfAbsent(uuid, 0);
    }

    /** Whether to ask now. The answer yes counts as a try for all that have no file yet, however late they were found. */
    synchronized boolean askNow(long now, boolean asking, Predicate<UUID> hasFile) {
        if (tries.isEmpty() || asking || now - next < 0) {
            return false;
        }
        tries.entrySet().removeIf(entry -> entry.getValue() >= TRIES || hasFile.test(entry.getKey()));
        if (tries.isEmpty()) {
            return false;
        }
        tries.replaceAll((uuid, count) -> count + 1);
        next = now + AGAIN_NANOS;
        return true;
    }

    /** Another server, which nobody has asked yet. */
    synchronized void clear() {
        tries.clear();
        next = System.nanoTime();
    }
}
