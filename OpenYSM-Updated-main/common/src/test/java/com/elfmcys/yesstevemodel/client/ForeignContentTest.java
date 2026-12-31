package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.util.DigestUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** C10 and R1: a wrong file in the cache is noticed, a server with wrong sums costs nobody their model. */
class ForeignContentTest {

    private static final UUID MODEL = new UUID(1, 2);
    private static final byte[] REAL = {1, 2, 3};
    private static final byte[] OTHER = {4, 5, 6};

    private static Field field(String name) throws Exception {
        Field field = ClientModelManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void serverSays(Map<UUID, byte[]> sums) throws Exception {
        field("contentSums").set(null, sums);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, byte[]> downloaded() throws Exception {
        return (Map<UUID, byte[]>) field("downloadedHere").get(null);
    }

    @AfterEach
    void clear() throws Exception {
        serverSays(Map.of());
        downloaded().clear();
        field("serverKey").set(null, null);
        field("wrongSumsFrom").set(null, null);
    }

    @Test
    void onlyAWrongFileFromTheCacheIsForeign() throws Exception {
        assertFalse(ClientModelManager.isForeign("m", MODEL, OTHER)); // the server says nothing
        serverSays(Map.of(MODEL, DigestUtil.sha256(REAL)));
        assertFalse(ClientModelManager.isForeign("m", MODEL, REAL));
        assertTrue(ClientModelManager.isForeign("m", MODEL, OTHER));
    }

    @Test
    void whatThisServerSentIsUsedWhateverItsSumSays() throws Exception {
        serverSays(Map.of(MODEL, DigestUtil.sha256(OTHER)));
        assertTrue(ClientModelManager.isForeign("m", MODEL, REAL));
        downloaded().put(MODEL, DigestUtil.sha256(OTHER));
        for (int i = 0; i < 3; i++) {
            assertFalse(ClientModelManager.isForeign("m", MODEL, REAL));
        }
    }

    @Test
    void aServerWithOneWrongSumIsNotBelievedAnyMore() throws Exception {
        UUID next = new UUID(3, 4);
        field("serverKey").set(null, new byte[]{1});
        serverSays(Map.of(MODEL, DigestUtil.sha256(OTHER), next, DigestUtil.sha256(OTHER)));
        assertTrue(ClientModelManager.isForeign("n", next, REAL));
        downloaded().put(MODEL, DigestUtil.sha256(OTHER));
        assertFalse(ClientModelManager.isForeign("m", MODEL, REAL));
        assertFalse(ClientModelManager.isForeign("n", next, REAL)); // no second download for the rest
        field("serverKey").set(null, new byte[]{2});
        assertTrue(ClientModelManager.isForeign("n", next, REAL)); // another server
    }

    @Test
    void whatAnotherServerSentIsNotTakenForWhatThisOneHas() throws Exception {
        downloaded().put(MODEL, DigestUtil.sha256(OTHER)); // the first server of this session sent OTHER
        serverSays(Map.of(MODEL, DigestUtil.sha256(REAL)));
        assertTrue(ClientModelManager.isForeign("m", MODEL, OTHER));
        assertFalse(ClientModelManager.isForeign("m", MODEL, REAL));
    }
}
