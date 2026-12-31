package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Models that players send: whatever is in the file, they get an answer, others can go on, and nobody's models are lost. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UploadTest {

    private static final int OK = 0;
    private static final int PARSE_FAILED = 2;

    private record Result(int status, String message) { }

    private PluginHarness harness;
    private PluginHarness.FakePlayer player;
    private PluginHarness.FakePlayer other;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        harness = new PluginHarness(dir, "allow-upload: true\nupload:\n  max-pending-per-player: 100\n");
        harness.installModel("built/misc/1_alex", "");
        harness.loadModels();
        player = harness.join("Uploader");
        other = harness.join("Other");
        player.permissions.add("openysm.upload");
        other.permissions.add("openysm.upload");
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private static byte[] first(PluginHarness.FakePlayer from, int packet) {
        return from.uploadPackets.stream().filter(inner -> (inner[0] & 0xFF) == packet).findFirst().orElse(null);
    }

    private static byte[] start(String name, byte[] file, boolean isPrivate) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(70);
        YsmWire.writeUtf(out, name);
        YsmWire.writeVarInt(out, file.length);
        YsmWire.writeUtf(out, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file)));
        out.write(isPrivate ? 1 : 0);
        YsmWire.writeUtf(out, "game");
        YsmWire.writeUtf(out, "character");
        out.write(1);
        return out.toByteArray();
    }

    /** The whole way of an upload, like the client goes it. Null: no answer. */
    private Result upload(PluginHarness.FakePlayer from, String name, byte[] file, boolean isPrivate) throws Exception {
        from.uploadPackets.clear();
        harness.clientSends(from, start(name, file, isPrivate));
        if (!harness.within(1_000, () -> first(from, 71) != null)) {
            return null;
        }
        int[] at = {1};
        long id = YsmWire.readVarLong(first(from, 71), at);
        assertEquals(OK, first(from, 71)[at[0]], new String(first(from, 71), StandardCharsets.UTF_8));
        for (int sent = 0; sent < file.length; sent += 30_000) {
            byte[] piece = Arrays.copyOfRange(file, sent, Math.min(file.length, sent + 30_000));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(72);
            YsmWire.writeVarLong(out, id);
            YsmWire.writeVarInt(out, sent);
            YsmWire.writeVarInt(out, piece.length);
            out.writeBytes(piece);
            harness.clientSends(from, out.toByteArray());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(73);
        YsmWire.writeVarLong(out, id);
        harness.clientSends(from, out.toByteArray());
        if (!harness.within(4_000, () -> first(from, 74) != null)) {
            return null;
        }
        byte[] answer = first(from, 74);
        at = new int[]{1};
        YsmWire.readVarLong(answer, at);
        int status = answer[at[0]++];
        YsmWire.readUtf(answer, at);
        YsmWire.readVarLong(answer, at);
        YsmWire.readVarLong(answer, at);
        return new Result(status, YsmWire.readUtf(answer, at));
    }

    private List<Path> files(String folder) throws Exception {
        Path path = harness.root.resolve(folder);
        if (!Files.isDirectory(path)) {
            return List.of();
        }
        try (Stream<Path> all = Files.walk(path)) {
            return all.filter(Files::isRegularFile).toList();
        }
    }

    private int models() throws Exception {
        return ((List<?>) harness.field("serverModels")).size();
    }

    private void assertRefused(byte[] bad, String reason) throws Exception {
        Result result = upload(player, "bad", bad, false);
        assertTrue(result != null, "the uploader waits for an answer");
        assertEquals(PARSE_FAILED, result.status(), result.message());
        assertTrue(result.message().contains(reason), result.message());
        assertEquals(List.of(), files("review"));
        assertEquals(OK, upload(other, "good", BadModels.good(1), false).status()); // the next one goes on
        assertTrue(harness.within(2_000, () -> {
            try {
                return models() == 2;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }), harness.log.toString());
    }

    @Test
    void aGoodModelIsTakenAndOffered() throws Exception {
        assertEquals(OK, upload(player, "good", BadModels.good(1), false).status());
        assertEquals(1, files("review").size());
    }

    @Test
    void aFileThatWantsADictionary() throws Exception {
        assertRefused(BadModels.wantsDictionary(), "dictionary");
    }

    @Test
    void aFileThatClaimsTwoGigabytes() throws Exception {
        assertRefused(BadModels.claimsTwoGigabytes(), "2000000000 bytes");
    }

    @Test
    void aFileThatUnpacksToALot() throws Exception {
        assertRefused(BadModels.bomb(600), "bytes unpacked");
    }

    @Test
    void onePictureUsedVeryOften() throws Exception {
        assertRefused(BadModels.oneAvatarForMany(400), "used so often");
    }

    /** Looking at the picture once takes 50 ms, at 7,645 of them 6 minutes, in which nobody else can upload. */
    @Test
    void oneLargePictureForThousandsOfAuthors() throws Exception {
        long start = System.nanoTime();
        assertRefused(BadModels.largeAvatarForMany(7_645), "pixels together");
        assertTrue(System.nanoTime() - start < 10_000_000_000L, (System.nanoTime() - start) / 1_000_000L + " ms");
    }

    /** When nobody waits for it any more, the thread that reads a file is interrupted: it does not look at one more picture. */
    @Test
    void noPictureIsLookedAtAfterTheTimeIsOver() throws Exception {
        Path file = dir.resolve("good.ysm");
        Files.write(file, BadModels.good(1));
        var model = rip.ysm.library.ModelFiles.read(file, com.elfmcys.yesstevemodel.resource.ModelLimits.Limits.OWN);
        Thread.currentThread().interrupt();
        try {
            org.junit.jupiter.api.Assertions.assertThrows(com.elfmcys.yesstevemodel.resource.ModelLimits.NotNowException.class,
                    () -> com.elfmcys.yesstevemodel.resource.ModelLimits.check(model));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void tooManyBones() throws Exception {
        assertRefused(BadModels.bones(4_100, false), "bones, at most");
    }

    @Test
    void bonesTooDeep() throws Exception {
        assertRefused(BadModels.bones(600, true), "levels deep");
    }

    @Test
    void bonesInALoop() throws Exception {
        assertRefused(BadModels.boneLoop(), "above itself");
    }

    @Test
    void aPictureThatIsTooLarge() throws Exception {
        assertRefused(BadModels.picture(BadModels.png(8_193, 16)), "8193");
    }

    @Test
    void aPictureThatCannotBeDecoded() throws Exception {
        byte[] picture = BadModels.png(64, 64);
        Arrays.fill(picture, 41, picture.length - 12, (byte) 7);
        assertRefused(BadModels.picture(picture), "picture");
    }

    @Test
    void listsInLists() throws Exception {
        assertRefused(BadModels.deepJson(200_000), "levels");
    }

    @Test
    void aWebpThatLeadsBackToItsBeginning() throws Exception {
        assertRefused(BadModels.picture(BadModels.endlessWebp()), "damaged");
    }

    @Test
    void aJpegThatDrawsItsPictureTooOften() throws Exception {
        assertRefused(BadModels.picture(BadModels.jpegDrawnOften(3_000)), "damaged");
    }

    /** The reader takes ; for a comma, and what looks like a quotation mark may be in a comment. */
    @Test
    void valuesThatDoNotLookLikeValues() throws Exception {
        assertRefused(BadModels.json("//\"\n[" + "1;".repeat(2_100_000) + "1]"), "values in its JSON files");
    }

    @Test
    void theReasonStaysShort() throws Exception {
        assertRefused(BadModels.json("[" + "'§4\\n',".repeat(50_000) + "1]"), "no object");
        assertTrue(harness.log.stream().allMatch(line -> line.length() < 700), harness.log.toString().substring(0, 500));
    }

    /** It is read well within the time, and again at each start of the server. */
    @Test
    void aTableThatFitsNothing() throws Exception {
        long start = System.nanoTime();
        assertTrue(upload(player, "table", BadModels.tableWithoutItsFiles(30_000), false) != null);
        assertTrue(System.nanoTime() - start < 3_000_000_000L, (System.nanoTime() - start) / 1_000_000L + " ms");
    }

    /** The names go into the chat of players and reviewers. */
    @Test
    void aLongNameIsCut() throws Exception {
        String name = "MyLongName" + "\nx".repeat(5_000);
        assertEquals(OK, upload(player, "one", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", name)), true).status());
        assertTrue(harness.within(2_000, () -> harness.log.stream().anyMatch(line -> line.contains("2 models"))), harness.log.toString());
        assertEquals(OK, upload(other, "copy", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", "Copy")), false).status());
        String stored = Files.readString(dir.resolve("uploads.json"));
        assertTrue(stored.contains("「MyLongName"), stored.substring(0, Math.min(2_000, stored.length())));
        assertTrue(stored.length() < 5_000, stored.length() + " characters");
    }

    /** P13 */
    @Test
    void nobodyLearnsTheNameOfAPrivateModelThatWaits() throws Exception {
        assertEquals(OK, upload(player, "MySecretName", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", "MySecretName")), true).status());
        assertTrue(harness.within(2_000, () -> harness.log.stream().filter(line -> line.contains("2 models")).count() > 0), harness.log.toString());
        Result result = upload(other, "copy", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", "Copy")), false);
        assertEquals(OK, result.status(), result.message());
        assertFalse(result.message().contains("MySecretName"), result.message());
        assertTrue(Files.readString(dir.resolve("uploads.json")).contains("「MySecretName」"), "the reviewers are still told");
    }

    /** P12 */
    @Test
    void aPrivateModelBelongsToThePlayerNotToTheName() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), true).status());
        String id = com.google.gson.JsonParser.parseString(Files.readString(dir.resolve("uploads.json"))).getAsJsonObject()
                .getAsJsonArray("submissions").get(0).getAsJsonObject().get("id").getAsString();
        PluginHarness.FakePlayer admin = harness.join("Admin");
        admin.op = true;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(75);
        YsmWire.writeVarInt(out, 2);
        YsmWire.writeUtf(out, id);
        YsmWire.writeUtf(out, "");
        YsmWire.writeUtf(out, "");
        harness.clientSends(admin, out.toByteArray());
        assertTrue(harness.within(2_000, () -> harness.log.stream().anyMatch(line -> line.contains("approved by"))), harness.log.toString());
        assertEquals(1, files("auth/" + player.id).stream().filter(file -> file.toString().endsWith(".ysm")).count(), files("auth").toString());
        assertEquals(List.of(), files("auth/Uploader"));
    }

    private long startOf(PluginHarness.FakePlayer from) throws Exception {
        from.uploadPackets.clear();
        harness.clientSends(from, start("slow", BadModels.good(1), false));
        assertTrue(harness.within(1_000, () -> first(from, 71) != null));
        return YsmWire.readVarLong(first(from, 71), new int[]{1});
    }

    private static byte[] piece(long id, int offset, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(72);
        YsmWire.writeVarLong(out, id);
        YsmWire.writeVarInt(out, offset);
        YsmWire.writeVarInt(out, data.length);
        out.writeBytes(data);
        return out.toByteArray();
    }

    private Map<?, ?> uploadsUnderWay() throws Exception {
        Object uploads = harness.field("uploads");
        var field = uploads.getClass().getDeclaredField("sessions");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(uploads);
    }

    @Test
    void anEmptyPieceKeepsNoPlace() throws Exception {
        long id = startOf(player);
        harness.clientSends(player, piece(id, 0, new byte[0]));
        assertTrue(harness.within(200, () -> first(player, 74) != null), "no answer");
        assertEquals(Map.of(), uploadsUnderWay());
    }

    @Test
    void aByteNowAndThenKeepsNoPlace() throws Exception {
        long id = startOf(player);
        harness.clientSends(player, piece(id, 0, new byte[1]));
        Object uploads = harness.field("uploads");
        var expire = uploads.getClass().getDeclaredMethod("expireIdleSessions");
        expire.setAccessible(true);
        harness.within(50, () -> false);
        expire.invoke(uploads);
        assertEquals(1, uploadsUnderWay().size(), "it has only begun");
        Object session = uploadsUnderWay().get(player.id);
        for (var field : session.getClass().getDeclaredFields()) {
            if (field.getName().equals("begun")) {
                field.setAccessible(true);
                field.set(session, System.currentTimeMillis() - 90_000L);
            }
        }
        expire.invoke(uploads);
        assertEquals(Map.of(), uploadsUnderWay());
    }

    /** P14 */
    @Test
    void whatARestartInterruptedIsRemoved() throws Exception {
        Path left = harness.root.resolve("review/.incoming/123.tmp");
        Files.createDirectories(left.getParent());
        Files.write(left, new byte[10]);
        startUploads();
        assertTrue(harness.within(500, () -> !Files.exists(left)));
    }

    private void startUploads() throws Exception {
        Object uploads = harness.field("uploads");
        var start = uploads.getClass().getDeclaredMethod("start");
        start.setAccessible(true);
        start.invoke(uploads);
    }

    private void command(PluginHarness.FakePlayer from, String words) throws Exception {
        harness.call("handleOpenYsmCommand", new Class<?>[]{org.bukkit.command.CommandSender.class, String.class, String[].class}, from.player, "openysm", words.split(" "));
    }

    private PluginHarness.FakePlayer admin() throws Exception {
        PluginHarness.FakePlayer admin = harness.join("Admin");
        admin.op = true;
        return admin;
    }

    private String waitingId() throws Exception {
        return com.google.gson.JsonParser.parseString(Files.readString(dir.resolve("uploads.json"))).getAsJsonObject()
                .getAsJsonArray("submissions").get(0).getAsJsonObject().get("id").getAsString();
    }

    private void review(PluginHarness.FakePlayer admin, int op, String id, String a, String b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(75);
        YsmWire.writeVarInt(out, op);
        YsmWire.writeUtf(out, id);
        YsmWire.writeUtf(out, a);
        YsmWire.writeUtf(out, b);
        harness.clientSends(admin, out.toByteArray());
    }

    private boolean logged(String text) throws InterruptedException {
        return harness.within(2_000, () -> harness.log.stream().anyMatch(line -> line.contains(text)));
    }

    /** The notice is shown five seconds after the join; who is gone again before that has not seen it. */
    @Test
    void aNoticeStaysUntilItWasSeen() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        harness.quit(player);
        PluginHarness.FakePlayer admin = admin();
        review(admin, 3, waitingId(), "too small", "");
        assertTrue(logged("rejected by"), harness.log.toString());
        PluginHarness.FakePlayer again = harness.join("Uploader");
        harness.within(30, () -> false);
        harness.quit(again);
        harness.within(150, () -> false);
        PluginHarness.FakePlayer third = harness.join("Uploader");
        assertTrue(harness.within(300, () -> third.chat.stream().anyMatch(line -> line.contains("too small"))), "the notice is lost");
        harness.within(50, () -> false);
        harness.quit(third);
        PluginHarness.FakePlayer fourth = harness.join("Uploader");
        harness.within(150, () -> false);
        assertEquals(1, third.chat.stream().filter(line -> line.contains("too small")).count());
        assertFalse(fourth.chat.stream().anyMatch(line -> line.contains("too small")), "shown twice");
        assertFalse(Files.readString(dir.resolve("uploads.json")).contains("too small"));
    }

    /** Sends the file and leaves before the answer: the check begins when the returned one is counted down. */
    private java.util.concurrent.CountDownLatch uploadAndQuit(byte[] file) throws Exception {
        var checks = harness.field("uploads").getClass().getDeclaredField("checks");
        checks.setAccessible(true);
        var mayBegin = new java.util.concurrent.CountDownLatch(1);
        ((java.util.concurrent.ExecutorService) checks.get(harness.field("uploads"))).execute(() -> {
            try {
                mayBegin.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        player.uploadPackets.clear();
        harness.clientSends(player, start("mine", file, false));
        assertTrue(harness.within(1_000, () -> first(player, 71) != null));
        long id = YsmWire.readVarLong(first(player, 71), new int[]{1});
        harness.clientSends(player, piece(id, 0, file));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(73);
        YsmWire.writeVarLong(out, id);
        harness.clientSends(player, out.toByteArray());
        var checking = harness.field("uploads").getClass().getDeclaredField("checking");
        checking.setAccessible(true);
        Map<?, ?> waiting = (Map<?, ?>) checking.get(harness.field("uploads"));
        assertTrue(harness.within(2_000, () -> waiting.containsKey(player.id)), "the whole file has not come");
        harness.quit(player);
        return mayBegin;
    }

    @Test
    void whoLeavesDuringTheCheckIsToldTheResultLater() throws Exception {
        uploadAndQuit(BadModels.picture(BadModels.png(8_193, 16))).countDown();
        assertTrue(logged("Refused the model"), harness.log.toString());
        harness.within(20, () -> false);
        PluginHarness.FakePlayer again = harness.join("Uploader");
        assertTrue(harness.within(300, () -> again.chat.stream().anyMatch(line -> line.contains("mine") && line.contains("8193"))), again.chat.toString());
    }

    @Test
    void whoJoinsAgainDuringTheCheckIsToldAtOnce() throws Exception {
        var mayBegin = uploadAndQuit(BadModels.good(1));
        PluginHarness.FakePlayer again = harness.join("Uploader");
        mayBegin.countDown();
        assertTrue(harness.within(2_000, () -> again.chat.stream().anyMatch(line -> line.contains("mine") && line.contains("已提交"))), again.chat.toString());
    }

    @Test
    void allTogetherMayHaveOnlySoManyWaiting() throws Exception {
        harness.close();
        Files.createDirectory(dir.resolve("limited"));
        harness = new PluginHarness(dir.resolve("limited"), "allow-upload: true\nupload:\n  max-pending-per-player: 100\n  max-pending-total: 2\n");
        harness.installModel("built/misc/1_alex", "");
        harness.loadModels();
        for (int i = 1; i <= 2; i++) {
            PluginHarness.FakePlayer one = harness.join("Player" + i);
            one.permissions.add("openysm.upload");
            assertEquals(OK, upload(one, "model" + i, BadModels.good(i), false).status());
        }
        PluginHarness.FakePlayer last = harness.join("Player3");
        last.permissions.add("openysm.upload");
        harness.clientSends(last, start("model3", BadModels.good(3), false));
        assertTrue(harness.within(1_000, () -> first(last, 71) != null));
        int[] at = {1};
        YsmWire.readVarLong(first(last, 71), at);
        assertEquals(8, first(last, 71)[at[0]]);
        assertTrue(new String(first(last, 71), StandardCharsets.UTF_8).contains("2 个"));
    }

    /** What the reviewer entered on the page is written down, not only the game that gives the folder. */
    @Test
    void theCharacterThatTheReviewerEnteredIsKept() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        PluginHarness.FakePlayer admin = admin();
        review(admin, 2, waitingId(), "崩铁", "黑天鹅");
        assertTrue(logged("approved by"), harness.log.toString());
        Path file = dir.resolve("approved-models.jsonl");
        assertTrue(harness.within(200, () -> Files.isRegularFile(file)), "nothing is written down");
        var line = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals("黑天鹅", line.get("character").getAsString());
        assertEquals("崩铁", line.get("game").getAsString());
        assertEquals("custom/崩铁/mine.ysm", line.get("model").getAsString());
        assertEquals("Uploader", line.get("uploader").getAsString());
        assertEquals("Admin", line.get("reviewer").getAsString());
    }

    @Test
    void onlyAModelIsMoved() throws Exception {
        harness.installModel("custom/foxes/one", "\n");
        harness.installModel("custom/foxes/two words", "\n\n");
        Files.writeString(harness.root.resolve("custom/foxes/notes.txt"), "mine");
        PluginHarness.FakePlayer admin = admin();
        for (String wrong : new String[]{"foxes", "foxes/notes.txt", "foxes/one/models", "foxes/../foxes/one", "../built/misc/1_alex", "."}) {
            admin.chat.clear();
            command(admin, "move " + wrong + " birds");
            assertTrue(harness.within(500, () -> !admin.chat.isEmpty()));
            assertTrue(admin.chat.get(0).contains("找不到模型"), wrong + ": " + admin.chat);
        }
        assertTrue(Files.isDirectory(harness.root.resolve("custom/foxes/one")));
        admin.chat.clear();
        command(admin, "move foxes/one birds");
        assertTrue(harness.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("已移动"))), admin.chat.toString());
        assertTrue(Files.isRegularFile(harness.root.resolve("custom/birds/one/ysm.json")));
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("custom/foxes/one") && line.contains("Admin") && line.contains("custom/birds/one")), harness.log.toString());
    }

    /** On a server the folder of the models is a relative path, in these tests it is not. */
    @Test
    void aWholePathIsNoModel() throws Exception {
        var find = ModelUploadService.class.getDeclaredMethod("publicModel", String.class);
        find.setAccessible(true);
        assertEquals(null, find.invoke(null, "/崩铁/foo.ysm"));
        assertEquals(null, find.invoke(null, dir.toAbsolutePath() + "/one"));
    }

    @Test
    void namesWithBlanks() throws Exception {
        harness.installModel("custom/my foxes/two words", "\n\n");
        Files.createDirectories(harness.root.resolve("custom/Honkai Star Rail"));
        PluginHarness.FakePlayer admin = admin();
        command(admin, "move my foxes/two words Honkai Star Rail");
        assertTrue(harness.within(500, () -> !admin.chat.isEmpty()));
        assertTrue(Files.isRegularFile(harness.root.resolve("custom/Honkai Star Rail/two words/ysm.json")), admin.chat.toString());
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        command(admin, "review approve " + waitingId() + " Honkai Star Rail");
        assertTrue(logged("approved by"), harness.log.toString());
        assertEquals(1, files("custom/Honkai Star Rail").stream().filter(file -> file.endsWith("mine.ysm")).count(), files("custom").toString());
    }

    private void restart(String uploads) throws Exception {
        harness.close();
        Files.writeString(dir.resolve("uploads.json"), uploads);
        startAgain();
    }

    private void startAgain() throws Exception {
        harness = new PluginHarness(dir, "allow-upload: true\nupload:\n  max-pending-per-player: 100\n");
        startUploads();
        harness.loadModels();
        harness.within(20, () -> false);
    }

    /** The files of the waiting models are there, but their list is not. */
    @Test
    void waitingModelsWithoutAnEntryCanBeReviewed() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        String good = Files.readString(dir.resolve("uploads.json"));
        restart(good.substring(0, good.length() / 2));
        PluginHarness.FakePlayer admin = admin();
        review(admin, 2, waitingId(), "崩铁", "");
        assertTrue(logged("approved by"), harness.log.toString());
        assertEquals(1, files("custom/崩铁").size());
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("1 waiting model")), harness.log.toString());
    }

    /** It only belongs to somebody else, for example. What is in it must not be lost, and what waits can be reviewed all the same. */
    @Test
    void aListThatCannotBeReadIsKept() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        Path list = dir.resolve("uploads.json");
        String good = Files.readString(list);
        harness.close();
        Files.setPosixFilePermissions(list, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        startAgain();
        List<Path> aside;
        try (var files = Files.list(dir)) {
            aside = files.filter(file -> file.getFileName().toString().startsWith("uploads.json.unreadable-")).toList();
        }
        assertEquals(1, aside.size(), harness.log.toString());
        Files.setPosixFilePermissions(aside.get(0), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertEquals(good, Files.readString(aside.get(0)));
        review(admin(), 2, waitingId(), "崩铁", "");
        assertTrue(logged("approved by"), harness.log.toString());
    }

    /** One entry without its lines must not stop the uploads of everybody. */
    @Test
    void anEntryThatWasEditedByHand() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        String file = com.google.gson.JsonParser.parseString(Files.readString(dir.resolve("uploads.json"))).getAsJsonObject()
                .getAsJsonArray("submissions").get(0).getAsJsonObject().get("file").getAsString();
        restart("{\"submissions\": [{\"id\": \"1230-aaaaaa\", \"file\": \"" + file + "\"}, null, {\"id\": \"x\"}, {\"id\": \"y\", \"file\": \"../../ysm.json\"}]}");
        player = harness.join("Uploader");
        player.permissions.add("openysm.upload");
        assertEquals(OK, upload(player, "second", BadModels.good(2), false).status());
        PluginHarness.FakePlayer admin = admin();
        review(admin, 3, "1230-aaaaaa", "no", "");
        assertTrue(logged("1230-aaaaaa rejected by"), harness.log.toString());
        assertEquals(1, com.google.gson.JsonParser.parseString(Files.readString(dir.resolve("uploads.json"))).getAsJsonObject().getAsJsonArray("submissions").size());
    }

    private String secret() throws Exception {
        assertEquals(OK, upload(player, "MySecretName", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", "MySecretName")), true).status());
        return Files.readString(dir.resolve("uploads.json"));
    }

    /** A private model whose entry is lost can only be approved for everybody: who reviews has to know that before. */
    @Test
    void aLostEntryOfAPrivateModelIsMarked() throws Exception {
        secret();
        restart("rubbish");
        PluginHarness.FakePlayer admin = admin();
        review(admin, 1, "", "", "");
        assertTrue(harness.within(500, () -> first(admin, 76) != null));
        assertTrue(harness.within(500, () -> admin.uploadPackets.stream().map(inner -> new String(inner, StandardCharsets.UTF_8))
                .anyMatch(list -> list.contains("⚠ 可能是私人模型：") && list.contains("上传者未知，可能是私人模型，通过后所有人可见"))), "not on the page");
        command(admin, "review");
        assertTrue(harness.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("上传者未知，可能是私人模型，通过后所有人可见"))), admin.chat.toString());
        admin.chat.clear();
        command(admin, "review approve " + waitingId());
        assertTrue(harness.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("请选择分类") && line.contains("通过后所有人可见"))), admin.chat.toString());
        assertEquals(1, files("review").size());
        admin.chat.clear();
        command(admin, "review approve " + waitingId() + " foxes");
        assertTrue(harness.within(1_000, () -> admin.chat.stream().anyMatch(line -> line.startsWith("已通过") && line.contains("现在所有人可见"))), admin.chat.toString());
    }

    /** Nor do others learn its name from the note about a similar model. */
    @Test
    void theNameInALostEntryStaysSecret() throws Exception {
        secret();
        restart("rubbish");
        assertTrue(harness.within(2_000, () -> harness.log.stream().anyMatch(line -> line.contains("2 models"))), harness.log.toString());
        other = harness.join("Other");
        other.permissions.add("openysm.upload");
        Result result = upload(other, "copy", BadModels.changed("ysm.json", json -> json.getAsJsonObject("metadata").addProperty("name", "Copy")), false);
        assertEquals(OK, result.status(), result.message());
        assertFalse(result.message().contains("MySecretName"), result.message());
        assertTrue(Files.readString(dir.resolve("uploads.json")).contains("「MySecretName」"), "the reviewers are still told");
    }

    /** Somebody took the line isPrivate out: the uploader is known, but there is no game, which a public one always has. */
    @Test
    void anEntryWithoutTheLineAboutPrivateIsMarked() throws Exception {
        String entry = secret();
        assertTrue(entry.contains("\"isPrivate\": true,"), entry);
        restart(entry.replace("\"isPrivate\": true,", ""));
        PluginHarness.FakePlayer admin = admin();
        command(admin, "review");
        assertTrue(harness.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("by Uploader") && line.contains("可能是私人模型，通过后所有人可见"))), admin.chat.toString());
    }

    @Test
    void anOrdinaryModelIsNotMarked() throws Exception {
        assertEquals(OK, upload(player, "mine", BadModels.good(1), false).status());
        assertEquals(OK, upload(player, "own", BadModels.good(2), true).status());
        restart(Files.readString(dir.resolve("uploads.json")));
        PluginHarness.FakePlayer admin = admin();
        review(admin, 1, "", "", "");
        command(admin, "review");
        assertTrue(harness.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("待审核模型：2 个"))), admin.chat.toString());
        assertFalse(admin.chat.stream().anyMatch(line -> line.contains("可能是私人")), admin.chat.toString());
        assertFalse(admin.uploadPackets.stream().anyMatch(inner -> new String(inner, StandardCharsets.UTF_8).contains("可能是私人")));
    }
}
