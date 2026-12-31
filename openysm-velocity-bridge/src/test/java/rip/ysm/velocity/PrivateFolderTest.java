package rip.ysm.velocity;

import com.velocitypowered.api.proxy.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A permission for one private folder must not open another one whose name only looks the same without its Chinese letters. */
class PrivateFolderTest {

    private static final List<String> MODELS = List.of("崩铁/one", "原神/two", "鸣潮潮/three", "VIP/four", "my foxes/five", "崩铁/red fox");

    private BridgeHarness harness;
    private BridgeHarness.FakePlayer player;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        BridgeHarness.installTestModel(dir);
        for (int i = 0; i < MODELS.size(); i++) {
            BridgeHarness.installTestModel(dir, "auth/" + MODELS.get(i), "\n".repeat(i + 1));
        }
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena");
        harness.permissions = (player, node) -> false;
        harness.awaitModels();
        player = harness.join(1, "arena");
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private boolean mayUse(String model) {
        try {
            Method allowed = harness.bridge.getClass().getDeclaredMethod("canUseModel", Player.class, String.class);
            allowed.setAccessible(true);
            return (Boolean) allowed.invoke(harness.bridge, player.player, model);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private Set<String> openedBy(String... nodes) throws Exception {
        harness.permissions = (player, node) -> List.of(nodes).contains(node);
        return MODELS.stream().filter(this::mayUse).collect(Collectors.toSet());
    }

    private List<String> warnings() {
        return harness.counters.warnings.stream().filter(line -> line.contains("The permission ")).toList();
    }

    @Test
    void whatFitsTwoFoldersOpensNoneAndIsReportedOnce() throws Exception {
        assertEquals(Set.of(), openedBy("openysm.auth.folder.__"));
        assertEquals(Set.of(), openedBy("openysm.auth.folder.__"));
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("openysm.auth.folder.崩铁") && warnings().get(0).contains("openysm.auth.folder.原神"), warnings().get(0));
        assertEquals(Set.of(), openedBy("openysm.auth.folder.__.*"));
    }

    @Test
    void theExactName() throws Exception {
        assertEquals(Set.of("崩铁/one", "崩铁/red fox"), openedBy("openysm.auth.folder.崩铁"));
        assertEquals(Set.of("原神/two"), openedBy("openysm.auth.folder.原神.*"));
        assertEquals(Set.of("崩铁/one"), openedBy("openysm.auth.崩铁/one"));
        assertEquals(Set.of("崩铁/red fox"), openedBy("openysm.auth.崩铁/red_fox"));
        assertEquals(List.of(), warnings());
    }

    /** What an owner has given before and what fits only one folder goes on. */
    @Test
    void theShortNameOfOnlyOne() throws Exception {
        assertEquals(Set.of("鸣潮潮/three"), openedBy("openysm.auth.folder.___"));
        assertEquals(Set.of("VIP/four"), openedBy("openysm.auth.folder.vip"));
        assertEquals(Set.of("my foxes/five"), openedBy("openysm.auth.folder.my_foxes"));
        assertEquals(Set.of("VIP/four"), openedBy("openysm.auth.vip_four"));
        assertEquals(Set.of("原神/two"), openedBy("openysm.auth.___two"));
        assertEquals(Set.copyOf(MODELS), openedBy("openysm.auth.*"));
        assertEquals(List.of(), warnings());
    }

    /** As LuckPerms does it: the exact entry, yes or no, and without one the next "*" above it. */
    private static Predicate<String> luckPerms(Map<String, Boolean> entries) {
        return node -> {
            Boolean answer = entries.get(node);
            for (int dot = node.lastIndexOf('.'); answer == null && dot >= 0; dot = node.lastIndexOf('.', dot - 1)) {
                answer = entries.get(node.substring(0, dot) + ".*");
            }
            return Boolean.TRUE.equals(answer);
        };
    }

    private Set<String> closedBy(Predicate<String> plugin) throws Exception {
        harness.permissions = (player, node) -> plugin.test(node);
        return MODELS.stream().filter(model -> !mayUse(model)).collect(Collectors.toSet());
    }

    /** All private folders but one: that one stays closed, in whichever form the owner took it out. */
    @Test
    void aFolderTakenOutOfAllStaysClosed() throws Exception {
        String all = "openysm.auth.folder.*";
        Set<String> starRail = Set.of("崩铁/one", "崩铁/red fox");
        assertEquals(Set.of(), closedBy(luckPerms(Map.of(all, true))));
        assertEquals(starRail, closedBy(luckPerms(Map.of(all, true, "openysm.auth.folder.崩铁", false))));
        assertEquals(starRail, closedBy(luckPerms(Map.of(all, true, "openysm.auth.folder.崩铁.*", false))));
        assertEquals(Set.of("鸣潮潮/three"), closedBy(luckPerms(Map.of(all, true, "openysm.auth.folder.___", false))));
        assertEquals(Set.of("崩铁/red fox"), closedBy(luckPerms(Map.of(all, true, "openysm.auth.folder.崩铁", false, "openysm.auth.崩铁/one", true))));
        assertEquals(Set.of(), closedBy(luckPerms(Map.of("openysm.auth.*", true))));
        assertEquals(List.of(), warnings()); // the "*" also says yes to the short form of two folders, but nobody gave that one
        assertEquals(Set.of(), closedBy(Set.of(all)::contains)); // a plugin that does not know "*"
    }

    @Test
    void aNameThatIsAlsoTheShortFormOfAnother() throws Exception {
        BridgeHarness.installTestModel(dir, "auth/my_foxes/six", "\n".repeat(9));
        readAgain();
        assertEquals(Set.of(), openedBy("openysm.auth.folder.my_foxes"));
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("opens only the one of exactly this name"), warnings().get(0));
    }

    private Path folder(String model) {
        return dir.resolve("config/yes_steve_model/auth").resolve(model);
    }

    private void readAgain() throws Exception {
        Object index = harness.field("modelIndex");
        Method reload = index.getClass().getDeclaredMethod("reload");
        reload.setAccessible(true);
        reload.invoke(index);
    }

    private void wear(String model) {
        harness.advance(20_000L); // long enough for a choice
        harness.clientSends(player, BridgeHarness.switchModel(model, "default"));
        harness.advance(1_000L);
    }

    /** What happens after each model sync. */
    private void putBack() throws Exception {
        Method restore = harness.bridge.getClass().getDeclaredMethod("ensureModelState", Player.class);
        restore.setAccessible(true);
        restore.invoke(harness.bridge, player.player);
        harness.advance(1_000L);
    }

    private String worn() throws Exception {
        Object state = ((java.util.Map<?, ?>) harness.field("playerModels")).get(player.id);
        var model = state.getClass().getDeclaredField("modelId");
        model.setAccessible(true);
        return (String) model.get(state);
    }

    /** A model that is there but cannot be used is not in the list. Its folder still has this name. */
    @Test
    void aDamagedFolderStillCounts() throws Exception {
        for (String model : List.of("崩铁/one", "崩铁/red fox")) {
            Files.writeString(folder(model).resolve("ysm.json"), "half a file");
        }
        for (int i = 0; i < 2; i++) { // the second time it is known already
            readAgain();
            assertEquals(Set.of(), openedBy("openysm.auth.folder.__"));
            assertEquals(Set.of("原神/two"), openedBy("openysm.auth.folder.原神"));
            assertEquals(Set.of("鸣潮潮/three"), openedBy("openysm.auth.folder.___"));
        }
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("openysm.auth.folder.崩铁"), warnings().get(0));
    }

    /** Only private names count: this one is not opened by a permission. */
    @Test
    void aDamagedPublicFolderDoesNot() throws Exception {
        Files.createDirectories(folder("x").resolveSibling("../custom/狐狸狐/x"));
        Files.writeString(folder("x").resolveSibling("../custom/狐狸狐/x/ysm.json"), "half a file");
        readAgain();
        assertEquals(Set.of("鸣潮潮/three"), openedBy("openysm.auth.folder.___"));
    }

    private void readable(Path path, boolean readable) throws Exception {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(readable ? "rwxr-xr-x" : "---------"));
    }

    /** Nobody knows what is in it, so only exact names count. Who wears a model by a short one gets it back afterwards. */
    @Test
    void whileAFolderCannotBeRead() throws Exception {
        openedBy("openysm.auth.folder.___");
        wear("鸣潮潮/three");
        assertEquals("鸣潮潮/three", worn());
        Path unread = folder("新的的/new");
        Files.createDirectories(unread);
        readable(unread.getParent(), false);
        try {
            readAgain();
            assertEquals(Set.of(), openedBy("openysm.auth.folder.my_foxes"));
            assertEquals(Set.of("my foxes/five"), openedBy("openysm.auth.folder.my foxes"));
            assertEquals(Set.of("VIP/four"), openedBy("openysm.auth.folder.vip"));
            assertEquals(Set.of(), openedBy("openysm.auth.folder.___"));
            assertEquals(2, warnings().size(), warnings().toString());
            assertTrue(warnings().get(1).contains("cannot be read") && warnings().get(1).contains("openysm.auth.folder.鸣潮潮"), warnings().get(1));
            putBack();
            assertEquals("misc/1_alex", worn());
        } finally {
            readable(unread.getParent(), true);
        }
        readAgain();
        assertEquals(Set.of("鸣潮潮/three"), openedBy("openysm.auth.folder.___"));
        putBack();
        assertEquals("鸣潮潮/three", worn());
    }

    /** After the update a permission may open nothing any more until the owner writes the exact one. */
    @Test
    void anUnclearPermissionCostsNoChoice() throws Exception {
        openedBy("openysm.auth.folder.崩铁");
        wear("崩铁/one");
        openedBy("openysm.auth.folder.__");
        putBack();
        assertEquals("misc/1_alex", worn());
        openedBy("openysm.auth.folder.崩铁");
        putBack();
        assertEquals("崩铁/one", worn());
        openedBy();
        putBack();
        openedBy("openysm.auth.folder.崩铁");
        putBack();
        assertEquals("misc/1_alex", worn(), "taken away for good, as before");
    }
}
