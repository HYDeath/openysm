package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.client.model.ModelAssembly;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A model that the server has changed is not the one that is loaded under its name, and what failed is not read all the time. */
class ModelVersionTest {

    private static final UUID OLD = new UUID(1, 1), NEW = new UUID(2, 2);

    private static Field field(String name) throws Exception {
        Field field = ClientModelManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> map(String name) throws Exception {
        return (Map<String, V>) field(name).get(null);
    }

    private static File known(UUID uuid) throws Exception {
        Constructor<?> file = Class.forName(ClientModelManager.class.getName() + "$CachedModelFile").getDeclaredConstructors()[0];
        file.setAccessible(true);
        File at = new File(uuid + ".bin");
        map("cachedModelFilesById").put("m", file.newInstance(uuid, at, false));
        return at;
    }

    private static void loaded(UUID uuid) throws Exception {
        Map<String, ModelAssembly> table = new HashMap<>();
        table.put("m", null);
        field("modelAssemblyMap").set(null, table);
        map("loadedFrom").put("m", uuid);
    }

    @BeforeEach
    void connect() throws Exception {
        field("clientKey").set(null, new byte[56]);
    }

    @AfterEach
    void clear() throws Exception {
        field("clientKey").set(null, null);
        field("modelAssemblyMap").set(null, new HashMap<>());
        for (String name : new String[]{"cachedModelFilesById", "loadedFrom", "loadingCachedModels", "tryAgainAt", "unusableModels"}) map(name).clear();
    }

    @Test
    void anotherHashUnderTheNameIsNotLoaded() throws Exception {
        loaded(OLD);
        known(OLD);
        assertTrue(ClientModelManager.isLoaded("m"));
        assertFalse(ClientModelManager.isWaiting("m"));
        known(NEW);
        assertFalse(ClientModelManager.isLoaded("m"));
        assertTrue(ClientModelManager.isWaiting("m"));
    }

    @Test
    void whileTheNewOneIsDownloadedTheOldOneCounts() throws Exception {
        loaded(OLD);
        assertTrue(ClientModelManager.isLoaded("m"));
        assertFalse(ClientModelManager.isWaiting("m"));
    }

    @Test
    void readingTheOldOneDoesNotHoldTheNewOneBack() throws Exception {
        known(NEW);
        map("loadingCachedModels").put("m", OLD);
        assertTrue(ClientModelManager.isWaiting("m"));
        map("loadingCachedModels").put("m", NEW);
        assertFalse(ClientModelManager.isWaiting("m"));
    }

    @Test
    void whatFailedWaitsAndWhatIsBrokenStaysAway() throws Exception {
        File file = known(NEW);
        map("tryAgainAt").put("m", System.nanoTime() + 1_000_000_000L);
        assertFalse(ClientModelManager.isWaiting("m"));
        map("tryAgainAt").put("m", System.nanoTime() - 1);
        assertTrue(ClientModelManager.isWaiting("m"));
        map("unusableModels").put("m", file);
        assertFalse(ClientModelManager.isWaiting("m"));
    }
}
