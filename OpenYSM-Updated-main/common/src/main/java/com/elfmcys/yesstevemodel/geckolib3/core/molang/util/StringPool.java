package com.elfmcys.yesstevemodel.geckolib3.core.molang.util;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public class StringPool {

    public static final int NONE = Integer.MIN_VALUE;

    private static final AtomicInteger COUNTER = new AtomicInteger(0);

    private static final ConcurrentHashMap<String, Integer> POOL = new ConcurrentHashMap<>();

    private static final ConcurrentHashMap<Integer, String> MAP = new ConcurrentHashMap<>();

    /** Set while a text of another client is read: decides whether that client may still bring in a name nobody used before. */
    private static final ThreadLocal<BooleanSupplier> NEW_NAMES = new ThreadLocal<>();

    public static final String EMPTY = "";

    public static final int EMPTY_ID = computeIfAbsent(EMPTY);

    private static final RuntimeException TOO_MANY_NAMES = new IllegalStateException("Too many new names from one player", null) {
        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    };

    /** Runs {@code action}; a new name that {@code allowed} refuses ends it with an exception. Names are kept for as long as the game runs. */
    public static <T, E extends Exception> T withNewNames(BooleanSupplier allowed, ThrowingSupplier<T, E> action) throws E {
        NEW_NAMES.set(allowed);
        try {
            return action.get();
        } finally {
            NEW_NAMES.remove();
        }
    }

    public interface ThrowingSupplier<T, E extends Exception> {
        T get() throws E;
    }

    public static int computeIfAbsent(String str) {
        Integer known = POOL.get(str);
        if (known != null) {
            return known;
        }
        BooleanSupplier allowed = NEW_NAMES.get();
        if (allowed != null && !allowed.getAsBoolean()) {
            throw TOO_MANY_NAMES;
        }
        return POOL.computeIfAbsent(str, k -> {
            int name = COUNTER.incrementAndGet();
            MAP.put(name, k);
            return name;
        });
    }

    public static int getName(String str) {
        return POOL.getOrDefault(str, NONE);
    }

    public static String getString(int name) {
        return MAP.getOrDefault(name, EMPTY);
    }
}