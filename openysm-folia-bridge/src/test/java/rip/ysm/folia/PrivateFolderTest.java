package rip.ysm.folia;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    private PluginHarness harness;
    private PluginHarness.FakePlayer player;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        harness = new PluginHarness(dir, "");
        harness.installModel("built/misc/1_alex", "");
        for (int i = 0; i < MODELS.size(); i++) {
            harness.installModel("auth/" + MODELS.get(i), "\n".repeat(i + 1));
        }
        harness.loadModels();
        player = harness.join("Somebody");
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private boolean mayUse(String model) {
        try {
            return (Boolean) harness.call("canUseModel", new Class<?>[]{Player.class, String.class}, player.player, model);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Set<String> openedBy(String... nodes) {
        player.permissions.clear();
        player.permissions.addAll(List.of(nodes));
        return MODELS.stream().filter(this::mayUse).collect(Collectors.toSet());
    }

    private List<String> warnings() {
        return harness.log.stream().filter(line -> line.contains("The permission ")).toList();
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

    private Set<String> closedBy(Predicate<String> plugin) {
        player.permissions.clear();
        player.rights = plugin;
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
        harness.installModel("auth/my_foxes/six", "\n".repeat(9));
        readAgain();
        assertEquals(Set.of(), openedBy("openysm.auth.folder.my_foxes"));
        assertEquals(1, warnings().size(), warnings().toString());
        assertTrue(warnings().get(0).contains("opens only the one of exactly this name"), warnings().get(0));
    }

    private Path folder(String model) {
        return harness.root.resolve("auth").resolve(model);
    }

    private void readAgain() throws Exception {
        harness.loadModels();
    }

    private void wear(String model) throws Exception {
        harness.tick(400);
        harness.wear(player, model, "default");
        harness.tick(20);
    }

    /** What happens after each model sync. */
    private void putBack() throws Exception {
        harness.call("replayPersistedState", new Class<?>[]{Player.class}, player.player);
        harness.tick(20);
    }

    private String worn() throws Exception {
        String state = ((java.util.Map<?, ?>) harness.field("playerModels")).get(player.id).toString();
        return state.substring(state.indexOf("modelId=") + 8, state.indexOf(','));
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
