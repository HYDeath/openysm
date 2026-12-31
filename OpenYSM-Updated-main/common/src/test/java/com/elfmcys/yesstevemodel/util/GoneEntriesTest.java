package com.elfmcys.yesstevemodel.util;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/** C4: players, vehicles and arrows that are gone do not stay for the rest of the session. */
class GoneEntriesTest {

    @Test
    void goneOnesLeaveAfterAMinuteOthersStay() {
        Map<Integer, Object> store = new ConcurrentHashMap<>();
        for (int i = 0; i < 100; i++) store.put(i, new Object());
        Set<Object> gone = new HashSet<>();
        for (int i = 10; i < 100; i++) gone.add(store.get(i));
        GoneEntries<Object> entries = new GoneEntries<>(60);

        entries.sweep(store, gone::contains, 1000);
        entries.sweep(store, gone::contains, 1059);
        assertEquals(100, store.size());

        gone.remove(store.get(10)); // came back in time ...
        entries.sweep(store, gone::contains, 1060);
        assertEquals(11, store.size());

        gone.add(store.get(10)); // ... and when it leaves again its minute starts anew
        entries.sweep(store, gone::contains, 1061);
        entries.sweep(store, gone::contains, 1120);
        assertEquals(11, store.size());
        entries.sweep(store, gone::contains, 1121);
        assertEquals(10, store.size());
    }
}
