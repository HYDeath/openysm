package rip.ysm.folia;

import com.elfmcys.yesstevemodel.resource.ModelLimits;
import com.elfmcys.yesstevemodel.resource.ModelLimits.Limits;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import rip.ysm.library.ModelFiles;
import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Player model upload + admin review.
 *
 * <p>Flow: a player uploads a {@code .ysm} through the client upload screen (packets 70/72/73). The
 * file is parsed, then stored in {@code config/yes_steve_model/review/待审核/}. That directory is
 * indexed like the other model roots, but its models are only sent to reviewers, so they show up in
 * a {@code 待审核} folder in the reviewer's model screen and can be worn and tested there. A reviewer
 * approves (file moves to {@code custom/<game>/} or {@code auth/<player>/}) or rejects (file is
 * deleted). Either way the bridge reloads; clients only download caches they do not have yet.</p>
 *
 * <p>All state changes run on one IO thread, so handlers never race each other. Only reading an uploaded file, which may take
 * long, happens on a thread of its own.</p>
 */
final class ModelUploadService {
    static final int C2S_UPLOAD_START = 70;
    static final int S2C_UPLOAD_START = 71;
    static final int C2S_UPLOAD_CHUNK = 72;
    static final int C2S_UPLOAD_FINISH = 73;
    static final int S2C_UPLOAD_RESULT = 74;
    static final int C2S_REVIEW = 75;
    static final int S2C_REVIEW = 76;

    static final String PENDING_FOLDER = "待审核";
    static final String OTHER_CATEGORY = "其他";
    static final Path MODEL_ROOT = OpenYSMFoliaBridgePlugin.ysmRoot;
    static final Path REVIEW_DIR = MODEL_ROOT.resolve("review");
    static final Path PENDING_DIR = REVIEW_DIR.resolve(PENDING_FOLDER);
    static final Path CUSTOM_DIR = MODEL_ROOT.resolve("custom");
    static final Path AUTH_DIR = MODEL_ROOT.resolve("auth");
    private static final Path TEMP_DIR = REVIEW_DIR.resolve(".incoming");

    // Start statuses; 1-6 keep the meaning the client already had.
    private static final int START_OK = 0;
    private static final int START_TOO_BIG = 2;
    private static final int START_NO_PERMISSION = 3;
    private static final int START_BUSY = 4;
    private static final int START_INVALID = 5;
    private static final int START_DISABLED = 6;
    private static final int START_OUTDATED_CLIENT = 7;
    private static final int START_QUOTA = 8;
    private static final int START_BAD_FORM = 9;
    // Result statuses; same meaning as in the client.
    private static final int RESULT_OK = 0;
    private static final int RESULT_HASH_MISMATCH = 1;
    private static final int RESULT_PARSE_FAILED = 2;
    private static final int RESULT_STORAGE = 3;
    private static final int RESULT_EXPIRED = 4;
    private static final int RESULT_INCOMPLETE = 5;
    private static final int RESULT_REJECTED = 6;

    private static final int OP_INFO = 0;
    private static final int OP_LIST = 1;
    private static final int OP_APPROVE = 2;
    private static final int OP_REJECT = 3;
    private static final int KIND_INFO = 0;
    private static final int KIND_LIST = 1;
    private static final int KIND_RESULT = 2;
    /** Chunk ack: uploadId, bytes received. The client keeps only a small window unacknowledged. */
    private static final int KIND_UPLOAD_ACK = 3;

    private static final long SESSION_IDLE_MILLIS = 60_000L;
    /** On average, after the first minute: who is slower keeps the place of others, and could do so for good with one byte a minute. */
    private static final long MIN_BYTES_PER_SECOND = 8L * 1024L;
    private static final int MAX_NAME_LENGTH = 40;
    /** The uploader of a model that is in no entry of uploads.json. */
    private static final String NOBODY = new UUID(0L, 0L).toString();
    /** What one player may have waiting for the IO thread: more than the client keeps unconfirmed. */
    private static final int MAX_WAITING_PACKETS = 160;
    /** Uploads one player may send in a row, and how many seconds until there is one more. */
    private static final int UPLOADS_IN_A_ROW = 10;
    private static final double SECONDS_PER_UPLOAD = 10.0d;

    private final OpenYSMFoliaBridgePlugin plugin;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final SecureRandom random = new SecureRandom();
    private final Map<UUID, UploadSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Submission> submissions = new ConcurrentHashMap<>();
    private final Map<String, List<String>> notices = new ConcurrentHashMap<>();
    /** Players whose client speaks packet 75; only they may receive packet 76. */
    private final Map<UUID, Boolean> reviewAwareClients = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Upload-IO");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService checks = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Upload-Check");
        thread.setDaemon(true);
        return thread;
    });
    /** Players whose file is being read. Only touched on the IO thread. */
    private final Map<UUID, UploadSession> checking = new java.util.HashMap<>();
    private final Map<UUID, AtomicInteger> waitingPackets = new ConcurrentHashMap<>();
    private final Map<UUID, TokenBucket> uploadPace = new ConcurrentHashMap<>();

    private volatile boolean enabled;
    private volatile int maxBytes;
    private volatile int maxPendingPerPlayer;
    private volatile int maxPendingTotal;
    private volatile int maxPrivatePerPlayer;
    private volatile int maxConcurrent;
    private volatile int chunkSize;
    private volatile int chunksPerTick;
    private volatile Limits fileLimits = Limits.upload(64L << 20, 30);

    ModelUploadService(OpenYSMFoliaBridgePlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ lifecycle

    void reloadConfig(FileConfiguration config) {
        enabled = config.getBoolean("allow-upload", false);
        maxBytes = plugin.number("upload.max-bytes", 16 << 20, 1024, 64 << 20);
        maxPendingPerPlayer = plugin.number("upload.max-pending-per-player", 3, 1, 100);
        maxPendingTotal = plugin.number("upload.max-pending-total", 200, 1, 10_000);
        maxPrivatePerPlayer = plugin.number("upload.max-private-per-player", 5, 0, 1000);
        maxConcurrent = plugin.number("upload.max-concurrent", 3, 1, 32);
        // Serverbound plugin messages are capped at 32767 bytes; leave room for the packet header.
        chunkSize = plugin.number("upload.chunk-size", 30000, 1024, 32000);
        chunksPerTick = plugin.number("upload.chunks-per-tick", 2, 1, 16);
        fileLimits = Limits.upload(plugin.number("upload.max-unpacked-bytes", 64 << 20, 1 << 20, 256 << 20),
                plugin.number("upload.max-check-seconds", 30, 1, 300));
    }

    void start() {
        io.execute(this::clearIncoming);
        io.execute(this::load);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> io.execute(this::expireIdleSessions), 200L, 200L);
    }

    void shutdown() {
        checks.shutdownNow();
        io.shutdown();
        sessions.clear();
    }

    boolean isEnabled() {
        return enabled;
    }

    static boolean isReviewer(CommandSender sender) {
        return sender.isOp() || sender.hasPermission("openysm.*") || sender.hasPermission("openysm.review");
    }

    void onJoin(Player player) {
        io.execute(() -> {
            List<String> waiting = notices.get(player.getUniqueId().toString());
            List<String> mine = waiting == null ? null : List.copyOf(waiting);
            int pending = submissions.size();
            player.getScheduler().runDelayed(plugin, task -> {
                if (!player.isOnline()) {
                    return;
                }
                if (mine != null) {
                    for (String line : mine) {
                        player.sendMessage(Component.text("[模型上传] ", NamedTextColor.GOLD).append(Component.text(line, NamedTextColor.WHITE)));
                    }
                    io.execute(() -> forgetNotices(player.getUniqueId().toString(), mine));
                }
                if (pending > 0 && isReviewer(player)) {
                    player.sendMessage(Component.text("[模型审核] 当前有 " + pending + " 个模型待审核。打开模型界面，点「审核」查看。", NamedTextColor.GOLD));
                }
            }, null, 100L);
        });
    }

    /** These were shown. One that came in the meantime stays. */
    private void forgetNotices(String uuid, List<String> shown) {
        List<String> waiting = notices.get(uuid);
        if (waiting == null) {
            return;
        }
        shown.forEach(waiting::remove);
        if (waiting.isEmpty()) {
            notices.remove(uuid);
        }
        save();
    }

    void onQuit(Player player) {
        sessions.remove(player.getUniqueId());
        reviewAwareClients.remove(player.getUniqueId());
        waitingPackets.remove(player.getUniqueId());
    }

    /** What was being read when the server stopped; the player was never told that it is there. */
    private void clearIncoming() {
        if (!Files.isDirectory(TEMP_DIR)) {
            return;
        }
        try (Stream<Path> files = Files.list(TEMP_DIR)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                Files.deleteIfExists(file);
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            plugin.getLogger().warning("Could not clear " + TEMP_DIR + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ packets

    /** False: refused, because too much of this player is waiting already. */
    boolean handlePacket(Player player, int packetId, byte[] inner) {
        if (packetId == C2S_UPLOAD_CHUNK && !sessions.containsKey(player.getUniqueId())) {
            return true; // nobody asked for it; it is not even kept
        }
        AtomicInteger waiting = waitingPackets.computeIfAbsent(player.getUniqueId(), id -> new AtomicInteger());
        if (waiting.incrementAndGet() > MAX_WAITING_PACKETS) {
            waiting.decrementAndGet();
            return false;
        }
        io.execute(() -> {
            waiting.decrementAndGet();
            try {
                switch (packetId) {
                    case C2S_UPLOAD_START -> onUploadStart(player, inner);
                    case C2S_UPLOAD_CHUNK -> onUploadChunk(player, inner);
                    case C2S_UPLOAD_FINISH -> onUploadFinish(player, inner);
                    case C2S_REVIEW -> onReviewPacket(player, inner);
                    default -> {
                    }
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Model upload packet " + packetId + " from " + player.getName() + " failed: " + e);
            }
        });
        return true;
    }

    private void onUploadStart(Player player, byte[] inner) {
        int[] offset = {1};
        String requestedName = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
        int totalBytes = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        String sha256 = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
        if (requestedName == null || sha256 == null || totalBytes <= 0) {
            sendStart(player, 0L, START_INVALID, "数据包不完整");
            return;
        }
        if (!enabled) {
            sendStart(player, 0L, START_DISABLED, "");
            return;
        }
        if (offset[0] >= inner.length) {
            sendStart(player, 0L, START_OUTDATED_CLIENT, "请更新 OpenYSM 客户端后再上传");
            return;
        }
        int visibility = inner[offset[0]++] & 0xFF;
        String game = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
        String character = OpenYSMFoliaBridgePlugin.readUtf(inner, offset);
        boolean noAdultContent = offset[0] < inner.length && inner[offset[0]++] != 0;
        if (game == null || character == null) {
            sendStart(player, 0L, START_INVALID, "数据包不完整");
            return;
        }
        if (!player.hasPermission("openysm.upload")) {
            sendStart(player, 0L, START_NO_PERMISSION, "");
            return;
        }
        if (totalBytes > maxBytes) {
            sendStart(player, 0L, START_TOO_BIG, formatBytes(maxBytes));
            return;
        }
        if (!sha256.matches("[0-9a-fA-F]{64}")) {
            sendStart(player, 0L, START_INVALID, "SHA-256 格式错误");
            return;
        }
        if (!noAdultContent) {
            sendStart(player, 0L, START_BAD_FORM, "请确认模型不含 18+ 内容");
            return;
        }
        boolean isPrivate = visibility == 1;
        String name = sanitizeName(requestedName);
        String cleanGame = resolveCategory(game);
        String cleanCharacter = cleanText(character, MAX_NAME_LENGTH);
        if (!isPrivate && (cleanGame.isEmpty() || cleanCharacter.isEmpty())) {
            sendStart(player, 0L, START_BAD_FORM, "公开模型需要填写游戏和角色");
            return;
        }
        long mine = submissions.values().stream().filter(s -> s.uploaderUuid.equals(player.getUniqueId().toString())).count();
        if (mine >= maxPendingPerPlayer) {
            sendStart(player, 0L, START_QUOTA, "待审核的模型已有 " + mine + " 个（上限 " + maxPendingPerPlayer + "），请等审核完成");
            return;
        }
        if (isPrivate && privateCount(player) >= maxPrivatePerPlayer) {
            sendStart(player, 0L, START_QUOTA, "私人模型已达上限 " + maxPrivatePerPlayer + " 个");
            return;
        }
        sessions.remove(player.getUniqueId());
        if (submissions.size() + checking.size() + sessions.size() >= maxPendingTotal) {
            sendStart(player, 0L, START_QUOTA, "服务器上等待审核的模型已满（" + maxPendingTotal + " 个），请等管理员处理一些后再上传");
            return;
        }
        if (checking.containsKey(player.getUniqueId()) || sessions.size() + checking.size() >= maxConcurrent) {
            sendStart(player, 0L, START_BUSY, "");
            return;
        }
        if (!uploadPace.computeIfAbsent(player.getUniqueId(), id -> new TokenBucket(1.0d / SECONDS_PER_UPLOAD, UPLOADS_IN_A_ROW)).tryAcquire(1.0d)) {
            sendStart(player, 0L, START_BUSY, "上传太频繁，请稍后再试");
            return;
        }
        UploadSession session = new UploadSession(random.nextLong() & Long.MAX_VALUE, name, totalBytes, sha256.toLowerCase(),
                isPrivate, isPrivate ? "" : cleanGame, cleanCharacter);
        sessions.put(player.getUniqueId(), session);
        sendStart(player, session.uploadId, START_OK, "");
    }

    private void onUploadChunk(Player player, byte[] inner) {
        int[] offset = {1};
        long uploadId = OpenYSMFoliaBridgePlugin.readVarLong(inner, offset);
        int chunkOffset = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        int length = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        UploadSession session = sessions.get(player.getUniqueId());
        if (session == null || session.uploadId != uploadId) {
            return;
        }
        if (length <= 0 || length > inner.length - offset[0] || chunkOffset != session.received
                || chunkOffset + length > session.total) {
            sessions.remove(player.getUniqueId());
            sendResult(player, uploadId, RESULT_INCOMPLETE, "", "分片顺序错误，请重新上传");
            return;
        }
        session.ensureCapacity(chunkOffset + length);
        System.arraycopy(inner, offset[0], session.data, chunkOffset, length);
        session.received += length;
        session.lastActivity = System.currentTimeMillis();
        ByteArrayOutputStream ack = new ByteArrayOutputStream();
        ack.write(S2C_REVIEW);
        OpenYSMFoliaBridgePlugin.writeVarInt(ack, KIND_UPLOAD_ACK);
        OpenYSMFoliaBridgePlugin.writeVarLong(ack, uploadId);
        OpenYSMFoliaBridgePlugin.writeVarInt(ack, session.received);
        plugin.sendInner(player, ack.toByteArray());
    }

    private void onUploadFinish(Player player, byte[] inner) {
        int[] offset = {1};
        long uploadId = OpenYSMFoliaBridgePlugin.readVarLong(inner, offset);
        UploadSession session = sessions.get(player.getUniqueId());
        if (session == null || session.uploadId != uploadId) {
            sendResult(player, uploadId, RESULT_EXPIRED, "", "");
            return;
        }
        sessions.remove(player.getUniqueId());
        if (session.received != session.total || session.data.length != session.total) {
            sendResult(player, uploadId, RESULT_INCOMPLETE, "", "");
            return;
        }
        if (!sha256Hex(session.data).equals(session.sha256)) {
            sendResult(player, uploadId, RESULT_HASH_MISMATCH, "", "");
            return;
        }
        if (!isYsmFile(session.data)) {
            sendResult(player, uploadId, RESULT_PARSE_FAILED, "", "只接受 .ysm 格式");
            return;
        }
        checking.put(player.getUniqueId(), session);
        checks.execute(() -> check(player, session));
    }

    /** Reads the file and makes what clients would download, both with the limits for strangers. On the check thread. */
    private void check(Player player, UploadSession session) {
        Path temp = TEMP_DIR.resolve(session.uploadId + ".ysm");
        RawYsmModel model = null;
        String refused = null;
        IOException notStored = null;
        try {
            Files.createDirectories(TEMP_DIR);
            Files.write(temp, session.data);
        } catch (IOException e) {
            notStored = e;
        }
        if (notStored == null) {
            try {
                model = ModelFiles.tryOut(temp, plugin.serverKey(), fileLimits.from(player.getUniqueId()));
            } catch (Throwable e) { // whatever is in the file, the player gets an answer and the thread goes on
                refused = ModelLimits.reason(e);
            }
        }
        RawYsmModel read = model;
        String reason = refused;
        IOException storage = notStored;
        try {
            io.execute(() -> {
                checking.remove(player.getUniqueId());
                try {
                    if (storage != null) {
                        throw storage;
                    }
                    if (reason != null) {
                        plugin.getLogger().warning("Refused the model " + session.name + " from " + player.getName() + ": " + reason);
                        sendCheckResult(player, session, RESULT_PARSE_FAILED, "", "无法使用该模型：" + cleanText(reason, 200));
                        return;
                    }
                    accept(player, session, read, temp);
                } catch (Exception e) {
                    plugin.getLogger().warning("Failed to store uploaded model from " + player.getName() + ": " + e);
                    sendCheckResult(player, session, RESULT_STORAGE, "", "");
                } finally {
                    delete(temp);
                }
            });
        } catch (RejectedExecutionException e) {
            delete(temp); // the server stops
        }
    }

    private void delete(Path temp) {
        try {
            Files.deleteIfExists(temp);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not delete " + temp + ": " + e.getMessage());
        }
    }

    private void accept(Player player, UploadSession session, RawYsmModel raw, Path temp) throws IOException {
        String id = newSubmissionId();
        ModelSimilarityIndex.Fingerprint uploaded = ModelSimilarityIndex.of("", ModelLibrary.Kind.PENDING, raw,
                session.name, session.data.length, 0L);
        List<ModelSimilarityIndex.Match> matches = plugin.similarityIndex().find(uploaded);
        String duplicate = duplicateMessage(player, matches, raw.properties.sha256);
        if (duplicate != null) {
            sendCheckResult(player, session, RESULT_REJECTED, "", duplicate);
            return;
        }
        String similarNote = similarNote(player, matches, false);
        String noteForPlayer = similarNote(player, matches, true);
        String fileName = uniqueFileName(PENDING_DIR, session.name + "_" + id.substring(id.length() - 4));
        Files.createDirectories(PENDING_DIR);
        Files.move(temp, PENDING_DIR.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
        Submission submission = new Submission();
        submission.id = id;
        submission.file = fileName;
        submission.name = session.name;
        submission.uploaderUuid = player.getUniqueId().toString();
        submission.uploaderName = player.getName();
        submission.isPrivate = session.isPrivate;
        submission.game = session.game;
        submission.character = session.character;
        submission.size = session.data.length;
        submission.submittedAt = System.currentTimeMillis();
        submission.similarNote = similarNote;
        submissions.put(id, submission);
        save();
        plugin.getLogger().info("Model upload " + id + " from " + player.getName() + ": " + fileName
                + (submission.isPrivate ? " (private)" : " (" + submission.game + " / " + submission.character + ")"));
        sendCheckResult(player, session, RESULT_OK, submission.pendingModelId(), noteForPlayer == null
                ? "已提交，等待管理员审核"
                : "已提交，等待管理员审核。注意：" + noteForPlayer + "，管理员会核对是重复还是新版本");
        notifyReviewers(Component.text("[模型审核] " + player.getName() + " 提交了"
                + (submission.isPrivate ? "私人模型 " : "公开模型 ") + submission.name
                + (submission.isPrivate ? "" : "（" + submission.game + " · " + submission.character + "）")
                + "。打开模型界面，点「审核」查看。", NamedTextColor.GOLD));
        if (similarNote != null) {
            notifyReviewers(Component.text("[模型审核] ⚠ " + submission.name + "：" + similarNote
                    + "。通过前请确认不是重复，或是否要替换旧版本。", NamedTextColor.YELLOW));
        }
        plugin.queueModelReload(() -> {
            plugin.resyncPlayers(ModelUploadService::isReviewer);
            pushInfoToReviewers();
        });
    }

    private void onReviewPacket(Player player, byte[] inner) {
        reviewAwareClients.put(player.getUniqueId(), Boolean.TRUE);
        int[] offset = {1};
        int op = OpenYSMFoliaBridgePlugin.readVarInt(inner, offset);
        String id = nullToEmpty(OpenYSMFoliaBridgePlugin.readUtf(inner, offset));
        String a = nullToEmpty(OpenYSMFoliaBridgePlugin.readUtf(inner, offset));
        String b = nullToEmpty(OpenYSMFoliaBridgePlugin.readUtf(inner, offset));
        switch (op) {
            case OP_INFO -> sendInfo(player);
            case OP_LIST -> {
                if (isReviewer(player)) {
                    sendList(player);
                }
            }
            case OP_APPROVE -> {
                if (!isReviewer(player)) {
                    sendReviewResult(player, false, "没有审核权限");
                    return;
                }
                String message = approve(player.getName(), id, a, b);
                sendReviewResult(player, message.startsWith("已通过"), message);
                sendList(player);
            }
            case OP_REJECT -> {
                if (!isReviewer(player)) {
                    sendReviewResult(player, false, "没有审核权限");
                    return;
                }
                String message = reject(player.getName(), id, a);
                sendReviewResult(player, message.startsWith("已拒绝"), message);
                sendList(player);
            }
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ review actions (IO thread)

    /** Returns a message starting with "已通过" on success. */
    private String approve(String reviewer, String id, String gameOverride, String characterOverride) {
        Submission s = submissions.get(id);
        if (s == null) {
            return "找不到该提交（可能已被其他管理员处理）";
        }
        Path source = PENDING_DIR.resolve(s.file);
        if (!Files.isRegularFile(source)) {
            submissions.remove(id);
            save();
            return "模型文件已丢失，已移除该提交";
        }
        String game = gameOverride.isBlank() ? s.game : resolveCategory(gameOverride);
        String character = characterOverride.isBlank() ? s.character : cleanText(characterOverride, MAX_NAME_LENGTH);
        Path base = s.isPrivate ? AUTH_DIR : CUSTOM_DIR;
        String folder = s.isPrivate ? s.uploaderUuid : game; // a name can go to somebody else
        if (folder.isEmpty() || folder.equals(PENDING_FOLDER)) {
            return "请选择分类" + (s.maybePrivate() ? "。⚠ " + s.warning() : "");
        }
        try {
            Path dir = base.resolve(folder).normalize();
            if (!dir.startsWith(base.normalize())) {
                return "分类名不合法";
            }
            Files.createDirectories(dir);
            if (s.isPrivate) {
                nameFolder(dir, s.uploaderName);
            }
            String fileName = uniqueFileName(dir, s.name);
            Path target = dir.resolve(fileName);
            Files.move(source, target);
            submissions.remove(id);
            String newModelId = folder + "/" + fileName;
            remember(s, reviewer, newModelId, game, character);
            String where = s.isPrivate ? "你的私人文件夹" : "「" + game + "」分类";
            notifyPlayer(s.uploaderUuid, "你的模型 " + s.name + " 已通过审核，已放入" + where + "。");
            save();
            plugin.getLogger().info("Model upload " + id + " approved by " + reviewer + " -> " + (s.isPrivate ? "auth/" : "custom/") + newModelId
                    + (s.isPrivate ? "" : " (character: " + character + ")"));
            String oldModelId = s.pendingModelId();
            String uploader = s.uploaderUuid;
            boolean isPrivate = s.isPrivate;
            plugin.queueModelReload(oldModelId, newModelId, () -> {
                if (isPrivate) {
                    plugin.resyncPlayers(p -> isReviewer(p) || p.getUniqueId().toString().equals(uploader));
                } else {
                    plugin.resyncPlayers(p -> true);
                }
                pushInfoToReviewers();
            });
            return "已通过：" + s.name + " → " + (s.isPrivate ? "auth/" : "custom/") + newModelId
                    + (s.maybePrivate() ? "。⚠ " + s.warning().replace("通过后", "现在") : "");
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to approve model upload " + id + ": " + e.getMessage());
            return "移动文件失败：" + e.getMessage();
        }
    }

    /** One line for each approved model: whose it is, and the game and the character as the reviewer left them. */
    private void remember(Submission s, String reviewer, String modelId, String game, String character) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("time", java.time.OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        line.put("id", s.id);
        line.put("model", (s.isPrivate ? "auth/" : "custom/") + modelId);
        line.put("name", s.name);
        line.put("game", nullToEmpty(game));
        line.put("character", nullToEmpty(character));
        line.put("uploader", s.uploaderName);
        line.put("uploaderUuid", s.uploaderUuid);
        line.put("reviewer", reviewer);
        Path file = storePath().resolveSibling("approved-models.jsonl");
        try {
            Files.writeString(file, new GsonBuilder().disableHtmlEscaping().create().toJson(line) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not write " + file + ": " + e.getMessage());
        }
    }

    /** What the model screen shows instead of the UUID. A file that is there already stays. */
    private void nameFolder(Path dir, String playerName) {
        Path file = dir.resolve("ysm-pack.json");
        try {
            if (!Files.exists(file)) {
                Files.writeString(file, gson.toJson(Map.of("name", playerName + " 的私人模型")), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Could not write " + file + ": " + e.getMessage());
        }
    }

    /** Returns a message starting with "已拒绝" on success. */
    private String reject(String reviewer, String id, String reason) {
        Submission s = submissions.remove(id);
        if (s == null) {
            return "找不到该提交（可能已被其他管理员处理）";
        }
        try {
            Files.deleteIfExists(PENDING_DIR.resolve(s.file));
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to delete rejected model " + s.file + ": " + e.getMessage());
        }
        reason = cleanText(reason, 200);
        String why = reason.isBlank() ? "" : "原因：" + reason;
        notifyPlayer(s.uploaderUuid, "你的模型 " + s.name + " 未通过审核，已删除。" + why);
        save();
        plugin.getLogger().info("Model upload " + id + " rejected by " + reviewer + (why.isEmpty() ? "" : " (" + reason.strip() + ")"));
        String rejectedModelId = s.pendingModelId();
        plugin.queueModelReload(() -> {
            plugin.resetWornModel(rejectedModelId);
            plugin.resyncPlayers(ModelUploadService::isReviewer);
            pushInfoToReviewers();
        });
        return "已拒绝：" + s.name;
    }

    /** Moves an approved model (file or folder model) under custom/ to another game folder. */
    private String move(String reviewer, String modelId, String newGame) {
        String game = resolveCategory(newGame);
        if (game.isEmpty() || game.equals(PENDING_FOLDER)) {
            return "分类名不合法";
        }
        Path base = CUSTOM_DIR.normalize();
        Path source = publicModel(modelId);
        if (source == null) {
            return "在 custom/ 下找不到模型 " + modelId + "（要写完整的模型 ID，不能是文件夹）";
        }
        try {
            Path dir = CUSTOM_DIR.resolve(game).normalize();
            if (!dir.startsWith(base) || dir.startsWith(source)) {
                return "分类名不合法";
            }
            Files.createDirectories(dir);
            Path target = dir.resolve(source.getFileName().toString());
            if (Files.exists(target)) {
                return "目标位置已存在同名模型：" + base.relativize(target);
            }
            Files.move(source, target);
            String newModelId = base.relativize(target).toString().replace('\\', '/');
            plugin.getLogger().info("Model custom/" + modelId + " moved by " + reviewer + " -> custom/" + newModelId);
            plugin.queueModelReload(modelId, newModelId, () -> plugin.resyncPlayers(p -> true));
            return "已移动：" + modelId + " → " + newModelId;
        } catch (IOException e) {
            return "移动失败：" + e.getMessage();
        }
    }

    /** Its file or folder below custom/. Null: that is no model, or it is somewhere else. */
    private static Path publicModel(String modelId) {
        try {
            Path path = CUSTOM_DIR.resolve(modelId).normalize();
            boolean model = Files.isRegularFile(path) ? path.getFileName().toString().endsWith(".ysm") : Files.isRegularFile(path.resolve("ysm.json"));
            boolean exact = CUSTOM_DIR.normalize().relativize(path).toString().replace('\\', '/').equals(modelId); // "a/../b" would not be found again
            return model && exact && path.startsWith(CUSTOM_DIR.normalize()) && !path.equals(CUSTOM_DIR.normalize()) ? path : null;
        } catch (IllegalArgumentException e) { // no path at all, or one from "/" on
            return null;
        }
    }

    // ------------------------------------------------------------------ commands

    /** /openysm review [list|approve <id> [game]|reject <id> [reason...]] */
    void handleReviewCommand(CommandSender sender, String[] args) {
        if (!isReviewer(sender)) {
            sender.sendMessage("你没有审核权限。");
            return;
        }
        String sub = args.length >= 2 ? args[1].toLowerCase() : "list";
        String reviewer = sender.getName();
        io.execute(() -> {
            String reply;
            switch (sub) {
                case "approve", "通过" -> reply = args.length >= 3
                        ? approve(reviewer, args[2], words(args, 3, args.length), "")
                        : "用法：/openysm review approve <编号> [游戏分类]";
                case "reject", "拒绝" -> reply = args.length >= 3
                        ? reject(reviewer, args[2], words(args, 3, args.length))
                        : "用法：/openysm review reject <编号> [原因]";
                default -> {
                    StringBuilder sb = new StringBuilder();
                    List<Submission> list = sortedSubmissions();
                    sb.append("待审核模型：").append(list.size()).append(" 个");
                    for (Submission s : list) {
                        sb.append("\n- ").append(s.id).append("  ").append(s.name).append("  by ").append(s.uploaderName)
                                .append(s.isPrivate ? "  [私人]" : "  [" + s.game + " · " + s.character + "]")
                                .append("  ").append(formatBytes(s.size));
                        if (s.maybePrivate()) {
                            sb.append("\n    ⚠ ").append(s.warning());
                        }
                        if (s.similarNote != null) {
                            sb.append("\n    ⚠ ").append(cleanText(s.similarNote, 400));
                        }
                    }
                    reply = sb.toString();
                }
            }
            String text = reply;
            runFor(sender, () -> sender.sendMessage(text));
        });
    }

    private static String words(String[] args, int from, int to) {
        return String.join(" ", List.of(args).subList(Math.min(from, to), to));
    }

    /** /openysm move <modelId> <game> */
    void handleMoveCommand(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("用法：/openysm move <模型ID，如 崩铁/xxx.ysm> <新游戏分类>");
            return;
        }
        io.execute(() -> {
            // Both names may have blanks in them: the model is the longest beginning that is one.
            int end = args.length - 1;
            while (end > 2 && publicModel(words(args, 1, end)) == null) {
                end--;
            }
            String reply = move(sender.getName(), words(args, 1, end), words(args, end, args.length));
            runFor(sender, () -> sender.sendMessage(reply));
        });
    }

    // ------------------------------------------------------------------ outgoing packets

    /**
     * Why this upload is refused as a copy of a model the server already has, or null. The reply says where to
     * find the existing model in the model screen, never a server path, and never names another player's
     * private model.
     */
    private String duplicateMessage(Player player, List<ModelSimilarityIndex.Match> matches, String contentSha) {
        for (ModelSimilarityIndex.Match match : matches) {
            if (match.reason() != ModelSimilarityIndex.Reason.IDENTICAL) {
                break;
            }
            ModelSimilarityIndex.Fingerprint model = match.model();
            switch (model.source()) {
                case PUBLIC -> {
                    return "服务器已有完全相同的模型，在模型界面 " + plugin.uiLocation(model) + "，可以直接使用";
                }
                case PENDING -> {
                    return "相同的模型已有人提交，正在等待审核";
                }
                case PRIVATE -> {
                    return ownsPrivateModel(player, model.modelId())
                            ? "这是你已有的私人模型「" + model.displayName() + "」"
                            : "服务器已有相同的模型（其他玩家的私人模型），如需公开请联系管理员";
                }
            }
        }
        // The index is built in the background; until it is ready, the cache index still catches exact copies.
        if (plugin.findModelIdBySha(contentSha) != null) {
            return "服务器已有完全相同的模型";
        }
        return null;
    }

    /**
     * A short description of public or pending models that look like another version of the upload, or null.
     *
     * @param forPlayer the player reads it: somebody else's private model that waits for the review is not in it
     */
    private String similarNote(Player player, List<ModelSimilarityIndex.Match> matches, boolean forPlayer) {
        List<String> parts = new ArrayList<>();
        for (ModelSimilarityIndex.Match match : matches) {
            ModelSimilarityIndex.Fingerprint model = match.model();
            String where = switch (model.source()) {
                case PUBLIC -> "模型界面 " + plugin.uiLocation(model);
                case PENDING -> forPlayer && isPrivateOfOthers(player, model.modelId()) ? null : "待审核的「" + model.displayName() + "」";
                case PRIVATE -> ownsPrivateModel(player, model.modelId()) ? "你的私人模型「" + model.displayName() + "」" : null;
            };
            if (where != null) {
                parts.add(where + "（" + match.reason().text + "）");
            }
            if (parts.size() == 3) {
                break;
            }
        }
        return parts.isEmpty() ? null : "已有相似模型：" + String.join("；", parts);
    }

    private boolean isPrivateOfOthers(Player player, String pendingModelId) {
        for (Submission s : submissions.values()) {
            if (s.pendingModelId().equals(pendingModelId)) {
                return (s.isPrivate || s.maybePrivate()) && !s.uploaderUuid.equals(player.getUniqueId().toString());
            }
        }
        return true; // not known whose it is
    }

    private static boolean ownsPrivateModel(Player player, String modelId) {
        int slash = modelId.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String folder = modelId.substring(0, slash);
        return folder.equalsIgnoreCase(player.getName()) || folder.equalsIgnoreCase(player.getUniqueId().toString());
    }

    private void sendStart(Player player, long uploadId, int status, String message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_UPLOAD_START);
        OpenYSMFoliaBridgePlugin.writeVarLong(out, uploadId);
        out.write(status);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, chunkSize);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, maxBytes);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, chunksPerTick);
        OpenYSMFoliaBridgePlugin.writeUtf(out, message);
        plugin.sendInner(player, out.toByteArray());
    }

    /** The end of the check, which may take half a minute: who left meanwhile is told at the next join. */
    private void sendCheckResult(Player player, UploadSession session, int status, String modelId, String message) {
        if (player.equals(Bukkit.getPlayer(player.getUniqueId()))) { // not who joined again meanwhile
            sendResult(player, session.uploadId, status, modelId, message);
            return;
        }
        notifyPlayer(player.getUniqueId().toString(), "你上传的模型 " + session.name + "："
                + (message.isEmpty() ? "服务器保存失败，请重新上传" : message) + "。");
        save();
    }

    private void sendResult(Player player, long uploadId, int status, String modelId, String message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_UPLOAD_RESULT);
        OpenYSMFoliaBridgePlugin.writeVarLong(out, uploadId);
        out.write(status);
        OpenYSMFoliaBridgePlugin.writeUtf(out, modelId);
        OpenYSMFoliaBridgePlugin.writeVarLong(out, 0L);
        OpenYSMFoliaBridgePlugin.writeVarLong(out, 0L);
        OpenYSMFoliaBridgePlugin.writeUtf(out, message);
        plugin.sendInner(player, out.toByteArray());
    }

    private void sendInfo(Player player) {
        boolean reviewer = isReviewer(player);
        String uuid = player.getUniqueId().toString();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_REVIEW);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, KIND_INFO);
        out.write(reviewer ? 1 : 0);
        out.write(enabled && player.hasPermission("openysm.upload") ? 1 : 0);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, maxBytes);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, maxPendingPerPlayer);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, (int) submissions.values().stream().filter(s -> s.uploaderUuid.equals(uuid)).count());
        OpenYSMFoliaBridgePlugin.writeVarInt(out, maxPrivatePerPlayer);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, privateCount(player));
        OpenYSMFoliaBridgePlugin.writeVarInt(out, reviewer ? submissions.size() : 0);
        List<String> categories = categories();
        OpenYSMFoliaBridgePlugin.writeVarInt(out, categories.size());
        for (String category : categories) {
            OpenYSMFoliaBridgePlugin.writeUtf(out, category);
        }
        plugin.sendInner(player, out.toByteArray());
    }

    private void sendList(Player player) {
        List<Submission> list = sortedSubmissions();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_REVIEW);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, KIND_LIST);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, list.size());
        for (Submission s : list) {
            OpenYSMFoliaBridgePlugin.writeUtf(out, s.id);
            OpenYSMFoliaBridgePlugin.writeUtf(out, s.pendingModelId());
            // The warning goes on the name, which the review panel only displays; the character is copied into the
            // editable approval form and must stay what the player typed.
            // A narrow page cuts the end off, so this one stands in front.
            OpenYSMFoliaBridgePlugin.writeUtf(out, (s.maybePrivate() ? "⚠ 可能是私人模型：" : "") + s.name + (s.similarNote == null ? "" : " ⚠ 疑似重复"));
            OpenYSMFoliaBridgePlugin.writeUtf(out, s.maybePrivate() ? (s.uploaderUuid.equals(NOBODY) ? "" : s.uploaderName + "，") + s.warning() : s.uploaderName);
            out.write(s.isPrivate ? 1 : 0);
            OpenYSMFoliaBridgePlugin.writeUtf(out, nullToEmpty(s.game));
            OpenYSMFoliaBridgePlugin.writeUtf(out, nullToEmpty(s.character));
            OpenYSMFoliaBridgePlugin.writeVarInt(out, (int) s.size);
            OpenYSMFoliaBridgePlugin.writeVarLong(out, s.submittedAt);
        }
        plugin.sendInner(player, out.toByteArray());
    }

    private void sendReviewResult(Player player, boolean ok, String message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_REVIEW);
        OpenYSMFoliaBridgePlugin.writeVarInt(out, KIND_RESULT);
        out.write(ok ? 1 : 0);
        OpenYSMFoliaBridgePlugin.writeUtf(out, message);
        plugin.sendInner(player, out.toByteArray());
    }

    private void pushInfoToReviewers() {
        io.execute(() -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (reviewAwareClients.containsKey(p.getUniqueId()) && isReviewer(p)) {
                    sendInfo(p);
                }
            }
        });
    }

    private void notifyReviewers(Component message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (isReviewer(p)) {
                p.getScheduler().run(plugin, task -> p.sendMessage(message), null);
            }
        }
    }

    /** Tells the uploader now if online, otherwise on next join. */
    private void notifyPlayer(String uuid, String message) {
        if (uuid.equals(NOBODY)) {
            return;
        }
        Player online = Bukkit.getPlayer(UUID.fromString(uuid));
        if (online != null && online.isOnline()) {
            online.getScheduler().run(plugin, task -> online.sendMessage(
                    Component.text("[模型上传] ", NamedTextColor.GOLD).append(Component.text(message, NamedTextColor.WHITE))), null);
            if (reviewAwareClients.containsKey(online.getUniqueId())) {
                sendInfo(online);
            }
            return;
        }
        notices.computeIfAbsent(uuid, k -> new ArrayList<>()).add(message);
    }

    // ------------------------------------------------------------------ helpers

    /** Top-level folders of custom/, i.e. the game categories players can pick. */
    List<String> categories() {
        List<String> list = new ArrayList<>();
        if (Files.isDirectory(CUSTOM_DIR)) {
            try (Stream<Path> stream = Files.list(CUSTOM_DIR)) {
                stream.filter(Files::isDirectory)
                        .map(p -> p.getFileName().toString())
                        .filter(n -> !n.startsWith(".") && !n.equals(PENDING_FOLDER))
                        // A folder holding a ysm.json is a model itself, not a category.
                        .filter(n -> !Files.isRegularFile(CUSTOM_DIR.resolve(n).resolve("ysm.json")))
                        .sorted()
                        .forEach(list::add);
            } catch (IOException ignored) {
            }
        }
        return list;
    }

    /** An existing custom/ folder name is kept exactly; anything else is cleaned into a folder name. */
    private String resolveCategory(String raw) {
        String trimmed = raw == null ? "" : raw.strip();
        if (categories().contains(trimmed)) {
            return trimmed;
        }
        return sanitizeName(trimmed);
    }

    private int privateCount(Player player) {
        int count = (int) submissions.values().stream()
                .filter(s -> s.isPrivate && s.uploaderUuid.equals(player.getUniqueId().toString())).count();
        for (String folder : List.of(player.getName(), player.getUniqueId().toString())) {
            Path dir = AUTH_DIR.resolve(folder);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(dir)) {
                count += (int) stream.filter(p -> {
                    String n = p.getFileName().toString();
                    return n.endsWith(".ysm") || n.equals("ysm.json");
                }).count();
            } catch (IOException ignored) {
            }
        }
        return count;
    }

    private void expireIdleSessions() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(entry -> {
            UploadSession session = entry.getValue();
            boolean tooSlow = now - session.begun - SESSION_IDLE_MILLIS > session.received * 1_000L / MIN_BYTES_PER_SECOND;
            if (now - session.lastActivity < SESSION_IDLE_MILLIS && !tooSlow) {
                return false;
            }
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) {
                sendResult(player, entry.getValue().uploadId, RESULT_EXPIRED, "", "");
            }
            return true;
        });
    }

    private List<Submission> sortedSubmissions() {
        List<Submission> list = new ArrayList<>(submissions.values());
        list.sort(Comparator.comparingLong(s -> s.submittedAt));
        return list;
    }

    private void runFor(CommandSender sender, Runnable action) {
        if (sender instanceof Player player) {
            player.getScheduler().run(plugin, task -> action.run(), null);
        } else {
            Bukkit.getGlobalRegionScheduler().run(plugin, task -> action.run());
        }
    }

    private String newSubmissionId() {
        String date = new SimpleDateFormat("MMdd").format(new Date());
        String id;
        do {
            id = date + "-" + HexFormat.of().formatHex(new byte[]{(byte) random.nextInt(), (byte) random.nextInt(), (byte) random.nextInt()});
        } while (submissions.containsKey(id));
        return id;
    }

    /**
     * Free text shown to players and stored in uploads.json: drops control characters (newlines included), legacy '§' colour
     * codes and unpaired surrogates, and cuts at {@code maxCodePoints} whole characters. Cutting by UTF-16 units used to split
     * an emoji, and the leftover half could not be written as UTF-8, so every later save of uploads.json failed.
     */
    static String cleanText(String value, int maxCodePoints) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        value.strip().codePoints()
                .filter(cp -> !Character.isISOControl(cp) && cp != '\u00A7' && !(cp >= 0xD800 && cp <= 0xDFFF))
                .limit(maxCodePoints)
                .forEach(sb::appendCodePoint);
        return sb.toString().strip();
    }

    /** Keeps letters (any script), digits, '_' and '-'; spaces become '_'. Never empty for a model name. */
    static String sanitizeName(String value) {
        if (value == null) {
            return "";
        }
        String stripped = value.length() > 1024 ? value.substring(0, 1024).strip() : value.strip();
        if (stripped.toLowerCase().endsWith(".ysm")) {
            stripped = stripped.substring(0, stripped.length() - 4);
        }
        StringBuilder sb = new StringBuilder();
        stripped.codePoints().forEach(cp -> {
            if (Character.isLetterOrDigit(cp) || cp == '_' || cp == '-') {
                sb.appendCodePoint(cp);
            } else if (Character.isWhitespace(cp) || cp == '.') {
                sb.append('_');
            }
        });
        int start = 0;
        while (start < sb.length() && (sb.charAt(start) == '_' || sb.charAt(start) == '-')) {
            start++;
        }
        String result = sb.substring(start);
        if (result.codePointCount(0, result.length()) > MAX_NAME_LENGTH) {
            result = result.substring(0, result.offsetByCodePoints(0, MAX_NAME_LENGTH));
        }
        return result;
    }

    /** {@code stem}.ysm, or stem_2.ysm, stem_3.ysm … if a file or folder model of that name exists. */
    private static String uniqueFileName(Path dir, String stem) {
        String base = stem.isEmpty() ? "model" : stem;
        String candidate = base;
        for (int i = 2; Files.exists(dir.resolve(candidate + ".ysm")) || Files.exists(dir.resolve(candidate)); i++) {
            candidate = base + "_" + i;
        }
        return candidate + ".ysm";
    }

    private static boolean isYsmFile(byte[] data) {
        if (data.length >= 8 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF
                && data[3] == 0x59 && data[4] == 0x53 && data[5] == 0x47 && data[6] == 0x50) {
            return true;
        }
        return data.length >= 8 && data[0] == 0x59 && data[1] == 0x53 && data[2] == 0x47 && data[3] == 0x50;
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            return "";
        }
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // ------------------------------------------------------------------ persistence

    private Path storePath() {
        return plugin.getDataFolder().toPath().resolve("uploads.json");
    }

    private void load() {
        Path path = storePath();
        if (Files.isRegularFile(path)) {
            readStore(path);
        }
        adoptFiles();
    }

    private void readStore(Path path) {
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Store store = gson.fromJson(reader, new TypeToken<Store>() { }.getType());
            if (store == null) {
                return;
            }
            if (store.submissions != null) {
                for (Submission s : store.submissions) {
                    if (s != null && s.id != null && s.file != null && Files.isRegularFile(PENDING_DIR.resolve(s.file))
                            && s.file.equals(PENDING_DIR.resolve(s.file).getFileName().toString())) {
                        submissions.put(s.id, s.mended());
                    }
                }
            }
            if (store.notices != null) {
                notices.putAll(store.notices);
            }
            plugin.getLogger().info("Loaded " + submissions.size() + " pending model uploads");
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to read " + path + ": " + e.getMessage());
            try {
                plugin.getLogger().warning("It is kept as " + rip.ysm.library.DamagedFile.keep(path).getFileName());
            } catch (IOException notKept) {
                putAside(path, notKept);
            }
        }
    }

    /** It cannot even be read, for example because it belongs to somebody else. The next saving would replace it, and nobody could look into it any more. */
    private void putAside(Path path, IOException notKept) {
        Path aside = path.resolveSibling("uploads.json.unreadable-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()));
        try {
            Files.move(path, aside);
            plugin.getLogger().warning("It could not be copied (" + notKept + ") and is now " + aside.getFileName()
                    + ". To have the list back, stop the server, make the file readable and give it its old name");
        } catch (IOException e) {
            plugin.getLogger().warning("It could not be copied (" + notKept + ") nor put aside: " + e);
        }
    }

    /** Files that wait but are in no entry, because uploads.json was damaged or edited: without one, nobody could approve or reject them. */
    private void adoptFiles() {
        if (!Files.isDirectory(PENDING_DIR)) {
            return;
        }
        Set<String> known = new HashSet<>();
        submissions.values().forEach(s -> known.add(s.file));
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(PENDING_DIR)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".ysm") || !Files.isRegularFile(file) || known.contains(name)) {
                    continue;
                }
                Submission s = new Submission();
                s.id = newSubmissionId();
                s.file = name;
                s.size = Files.size(file);
                s.submittedAt = Files.getLastModifiedTime(file).toMillis();
                submissions.put(s.id, s.mended());
                found.add(name);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Could not look through " + PENDING_DIR + ": " + e.getMessage());
        }
        if (!found.isEmpty()) {
            plugin.getLogger().warning(found.size() + " waiting model(s) were in no entry of uploads.json. They can be reviewed again, but it is not known who sent them, nor whether they were private: "
                    + String.join(", ", found.subList(0, Math.min(10, found.size()))));
            save();
        }
    }

    private void save() {
        Store store = new Store();
        store.submissions = sortedSubmissions();
        store.notices = new LinkedHashMap<>(notices);
        Path path = storePath();
        try {
            Files.createDirectories(path.getParent());
            Path temp = path.resolveSibling("uploads.json.tmp");
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                gson.toJson(store, writer);
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to save " + path + ": " + e.getMessage());
        }
    }

    private static final class Store {
        List<Submission> submissions;
        Map<String, List<String>> notices;
    }

    static final class Submission {
        String id;
        String file;
        String name;
        String uploaderUuid;
        String uploaderName;
        boolean isPrivate;
        String game;
        String character;
        long size;
        long submittedAt;
        /** Set when an existing model looked like this one at upload time; shown to reviewers. */
        String similarNote;

        String pendingModelId() {
            return PENDING_FOLDER + "/" + file;
        }

        /** Its entry was lost or edited: a public model always has a game, and one without an uploader was perhaps the private one of somebody. */
        boolean maybePrivate() {
            return !isPrivate && (uploaderUuid.equals(NOBODY) || game.isBlank());
        }

        /** What a reviewer has to know before the approval, or an empty text. */
        String warning() {
            return !maybePrivate() ? "" : (uploaderUuid.equals(NOBODY) ? "上传者未知，" : "") + "可能是私人模型，通过后所有人可见";
        }

        /** Somebody may have edited the file by hand: what is missing gets a value, so that the entry can be reviewed. */
        Submission mended() {
            try {
                uploaderUuid = UUID.fromString(uploaderUuid).toString();
            } catch (RuntimeException e) {
                uploaderUuid = NOBODY;
                isPrivate = false; // it could not be given to anybody
            }
            name = name == null || name.isBlank() ? file.substring(0, file.length() - (file.endsWith(".ysm") ? 4 : 0)) : name;
            uploaderName = uploaderName == null ? "?" : uploaderName;
            game = nullToEmpty(game);
            character = nullToEmpty(character);
            return this;
        }
    }

    private static final class UploadSession {
        final long uploadId;
        final String name;
        /** Declared size. The buffer grows with the chunks that actually arrive, so a start packet alone costs nothing. */
        final int total;
        byte[] data;
        final String sha256;
        final boolean isPrivate;
        final String game;
        final String character;
        int received;
        final long begun = System.currentTimeMillis();
        long lastActivity = begun;

        UploadSession(long uploadId, String name, int totalBytes, String sha256, boolean isPrivate, String game, String character) {
            this.uploadId = uploadId;
            this.name = name.isEmpty() ? "model" : name;
            this.total = totalBytes;
            this.data = new byte[Math.min(totalBytes, 64 * 1024)];
            this.sha256 = sha256;
            this.isPrivate = isPrivate;
            this.game = game;
            this.character = character;
        }

        void ensureCapacity(int needed) {
            if (needed <= data.length) {
                return;
            }
            int capacity = data.length;
            while (capacity < needed) {
                capacity = (int) Math.min((long) total, Math.max(1024L, capacity * 2L));
            }
            data = java.util.Arrays.copyOf(data, capacity);
        }
    }

}
