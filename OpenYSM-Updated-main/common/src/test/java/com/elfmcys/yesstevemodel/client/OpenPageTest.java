package com.elfmcys.yesstevemodel.client;

import com.elfmcys.yesstevemodel.client.gui.ShowsModels;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** C23: what the open page draws is not put away, and is asked for once a second when it is missing, and only then. */
class OpenPageTest {

    private static final List<String> PAGE = List.of("a", "b", "c");

    private static Field field(String name) throws Exception {
        Field field = ClientModelManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> map(String name) throws Exception {
        return (Map<String, V>) field(name).get(null);
    }

    @SuppressWarnings("unchecked")
    private static Queue<Object> read() throws Exception {
        return (Queue<Object>) field("pendingModelQueue").get(null);
    }

    private static Object newOf(String name, Object... values) throws Exception {
        Constructor<?> made = Class.forName(ClientModelManager.class.getName() + "$" + name).getDeclaredConstructors()[0];
        made.setAccessible(true);
        return made.newInstance(values);
    }

    private static UUID uuid(String id) {
        return UUID.nameUUIDFromBytes(id.getBytes());
    }

    private static void loaded(String... ids) throws Exception {
        Map<String, Object> table = new HashMap<>();
        for (String id : ids) {
            table.put(id, null);
            map("loadedFrom").put(id, uuid(id));
        }
        field("modelAssemblyMap").set(null, table);
    }

    @BeforeEach
    void threeModelsOfTheServer() throws Exception {
        field("clientKey").set(null, new byte[56]);
        for (String id : PAGE) map("cachedModelFilesById").put(id, newOf("CachedModelFile", uuid(id), new File(id + ".bin"), false));
    }

    @AfterEach
    void clear() throws Exception {
        field("clientKey").set(null, null);
        field("modelAssemblyMap").set(null, new HashMap<>());
        for (String name : new String[]{"cachedModelFilesById", "loadedFrom", "loadingCachedModels", "tryAgainAt", "unusableModels"}) map(name).clear();
        read().clear();
    }

    @Test
    void onlyWhatIsMissing() throws Exception {
        assertEquals(PAGE, ClientModelManager.missingOf(PAGE));
        loaded("a", "c");
        assertEquals(List.of("b"), ClientModelManager.missingOf(PAGE));
        loaded("a", "b", "c");
        assertEquals(List.of(), ClientModelManager.missingOf(PAGE));
    }

    @Test
    void notWhileItIsReadAndNotBeforeItIsTakenOver() throws Exception {
        map("loadingCachedModels").put("a", uuid("a"));
        assertEquals(List.of("b", "c"), ClientModelManager.missingOf(PAGE));
        read().add(newOf("PendingModel", null, "a", uuid("a")));
        map("loadingCachedModels").remove("a");
        assertEquals(List.of("b", "c"), ClientModelManager.missingOf(PAGE));
        read().clear(); // came in, and went while the page was turned
        assertEquals(PAGE, ClientModelManager.missingOf(PAGE));
    }

    @Test
    void anOlderOneThatWasReadIsNotTheOneThatIsMissing() throws Exception {
        read().add(newOf("PendingModel", null, "a", new UUID(1, 1)));
        assertEquals(PAGE, ClientModelManager.missingOf(PAGE));
    }

    @Test
    void whatFailedKeepsItsPause() throws Exception {
        map("tryAgainAt").put("a", System.nanoTime() + 30_000_000_000L);
        assertEquals(List.of("b", "c"), ClientModelManager.missingOf(PAGE));
        map("tryAgainAt").put("a", System.nanoTime() - 1);
        assertEquals(PAGE, ClientModelManager.missingOf(PAGE));
    }

    @Test
    void whatIsBrokenRefusedOrGoneIsNeverAskedFor() throws Exception {
        map("unusableModels").put("a", new File("a.bin"));
        map("cachedModelFilesById").remove("b");
        assertEquals(List.of("c"), ClientModelManager.missingOf(PAGE));
    }

    @Test
    void whatThePageDrawsStaysHoweverManyAreWorn() {
        Set<String> pinned = new HashSet<>(Set.of("default", "w1", "w2", "w3", "w4", "w5", "w6", "w7")), loaded = new HashSet<>(pinned);
        loaded.addAll(List.of("shown", "old"));
        assertEquals(Set.of("shown", "old"), Set.copyOf(ClientModelManager.surplusModels(loaded, 8, pinned))); // before: it went with the others
        ClientModelManager.pinShown((ShowsModels) () -> List.of("shown"), pinned);
        assertEquals(List.of("old"), ClientModelManager.surplusModels(loaded, 8, pinned));
    }

    @Test
    void aPageWithoutModelsKeepsNothing() {
        Set<String> pinned = new HashSet<>();
        ClientModelManager.pinShown(null, pinned);
        ClientModelManager.pinShown("another page", pinned);
        ClientModelManager.pinShown((ShowsModels) List::of, pinned);
        assertEquals(Set.of(), pinned);
    }

    @Test
    void aPageMaySayAnything() throws Exception {
        List<String> odd = Arrays.asList(null, "", "  ", "a");
        Set<String> pinned = new HashSet<>();
        ClientModelManager.pinShown((ShowsModels) () -> odd, pinned);
        ClientModelManager.pinShown((ShowsModels) () -> null, pinned);
        assertEquals(Set.of("a"), pinned);
        assertEquals(List.of("a"), ClientModelManager.missingOf(odd));
        assertEquals(List.of(), ClientModelManager.missingOf(null));
    }

    @Test
    void aPreviewWithoutAModelShowsNone() {
        assertEquals(List.of(), ShowsModels.of(null));
        assertEquals(List.of(), ShowsModels.of(" "));
        assertEquals(List.of("a"), ShowsModels.of("a"));
        assertEquals(List.of(), ShowsModels.ofPreview(null));
    }

    @Test
    void nothingWithoutAServer() throws Exception {
        field("clientKey").set(null, null);
        assertEquals(List.of(), ClientModelManager.missingOf(PAGE));
    }
}
