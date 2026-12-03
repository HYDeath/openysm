package rip.ysm.folia;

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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
 * <p>All state changes run on one IO thread, so handlers never race each other.</p>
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
    static final Path MODEL_ROOT = Path.of("config", "yes_steve_model");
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
    private static final int MAX_NAME_LENGTH = 40;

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

    private boolean enabled;
    private int maxBytes;
    private int maxPendingPerPlayer;
    private int maxPrivatePerPlayer;
    private int maxConcurrent;
    private int chunkSize;
    private int chunksPerTick;

    ModelUploadService(OpenYSMFoliaBridgePlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ lifecycle

    void reloadConfig(FileConfiguration config) {
        enabled = config.getBoolean("allow-upload", false);
        maxBytes = clamp(config.getInt("upload.max-bytes", 16 * 1024 * 1024), 1024, 64 * 1024 * 1024);
        maxPendingPerPlayer = clamp(config.getInt("upload.max-pending-per-player", 3), 1, 100);
        maxPrivatePerPlayer = clamp(config.getInt("upload.max-private-per-player", 5), 0, 1000);
        maxConcurrent = clamp(config.getInt("upload.max-concurrent", 3), 1, 32);
        // Serverbound plugin messages are capped at 32767 bytes; leave room for the packet header.
        chunkSize = clamp(config.getInt("upload.chunk-size", 30000), 1024, 32000);
        chunksPerTick = clamp(config.getInt("upload.chunks-per-tick", 2), 1, 16);
    }

    void start() {
        io.execute(this::load);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> io.execute(this::expireIdleSessions), 200L, 200L);
    }

    void shutdown() {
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
            List<String> mine = notices.remove(player.getUniqueId().toString());
            if (mine != null) {
                save();
            }
            int pending = submissions.size();
            player.getScheduler().runDelayed(plugin, task -> {
                if (!player.isOnline()) {
                    return;
                }
                if (mine != null) {
                    for (String line : mine) {
                        player.sendMessage(Component.text("[模型上传] ", NamedTextColor.GOLD).append(Component.text(line, NamedTextColor.WHITE)));
                    }
                }
                if (pending > 0 && isReviewer(player)) {
                    player.sendMessage(Component.text("[模型审核] 当前有 " + pending + " 个模型待审核。打开模型界面，点「审核」查看。", NamedTextColor.GOLD));
                }
            }, null, 100L);
        });
    }

    void onQuit(Player player) {
        sessions.remove(player.getUniqueId());
        reviewAwareClients.remove(player.getUniqueId());
    }

    // ------------------------------------------------------------------ packets

    void handlePacket(Player player, int packetId, byte[] inner) {
        io.execute(() -> {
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
        if (sessions.size() >= maxConcurrent) {
            sendStart(player, 0L, START_BUSY, "");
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
        if (length < 0 || length > inner.length - offset[0] || chunkOffset != session.received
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
        String id = newSubmissionId();
        Path temp = TEMP_DIR.resolve(id + ".tmp");
        try {
            Files.createDirectories(TEMP_DIR);
            Files.createDirectories(PENDING_DIR);
            Files.write(temp, session.data);
            RawYsmModel raw;
            try {
                raw = plugin.readModel(temp);
            } catch (Exception e) {
                raw = null;
            }
            if (raw == null || raw.properties == null || raw.properties.sha256 == null || raw.properties.sha256.isEmpty()) {
                Files.deleteIfExists(temp);
                sendResult(player, uploadId, RESULT_PARSE_FAILED, "", "无法解析该模型");
                return;
            }
            String existing = plugin.findModelIdBySha(raw.properties.sha256);
            if (existing != null) {
                Files.deleteIfExists(temp);
                sendResult(player, uploadId, RESULT_REJECTED, "", "服务器已有相同的模型：" + existing);
                return;
            }
            String fileName = uniqueFileName(PENDING_DIR, session.name + "_" + id.substring(id.length() - 4));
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
            submissions.put(id, submission);
            save();
            plugin.getLogger().info("Model upload " + id + " from " + player.getName() + ": " + fileName
                    + (submission.isPrivate ? " (private)" : " (" + submission.game + " / " + submission.character + ")"));
            sendResult(player, uploadId, RESULT_OK, submission.pendingModelId(), "已提交，等待管理员审核");
            notifyReviewers(Component.text("[模型审核] " + player.getName() + " 提交了"
                    + (submission.isPrivate ? "私人模型 " : "公开模型 ") + submission.name
                    + (submission.isPrivate ? "" : "（" + submission.game + " · " + submission.character + "）")
                    + "。打开模型界面，点「审核」查看。", NamedTextColor.GOLD));
            plugin.queueModelReload(() -> {
                plugin.resyncPlayers(ModelUploadService::isReviewer);
                pushInfoToReviewers();
            });
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to store uploaded model from " + player.getName() + ": " + e.getMessage());
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
            sendResult(player, uploadId, RESULT_STORAGE, "", "");
        }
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
        String folder = s.isPrivate ? s.uploaderName : game;
        if (folder.isEmpty() || folder.equals(PENDING_FOLDER)) {
            return "请选择分类";
        }
        try {
            Path dir = base.resolve(folder).normalize();
            if (!dir.startsWith(base.normalize())) {
                return "分类名不合法";
            }
            Files.createDirectories(dir);
            String fileName = uniqueFileName(dir, s.name);
            Path target = dir.resolve(fileName);
            Files.move(source, target);
            submissions.remove(id);
            String newModelId = folder + "/" + fileName;
            String where = s.isPrivate ? "你的私人文件夹「" + folder + "」" : "「" + game + "」分类";
            notifyPlayer(s.uploaderUuid, "你的模型 " + s.name + " 已通过审核，已放入" + where + "。");
            save();
            plugin.getLogger().info("Model upload " + id + " approved by " + reviewer + " -> " + (s.isPrivate ? "auth/" : "custom/") + newModelId
                    + (s.isPrivate ? "" : " (character: " + character + ")"));
            String oldModelId = s.pendingModelId();
            String uploader = s.uploaderUuid;
            boolean isPrivate = s.isPrivate;
            plugin.queueModelReload(() -> {
                plugin.renameWornModel(oldModelId, newModelId);
                if (isPrivate) {
                    plugin.resyncPlayers(p -> isReviewer(p) || p.getUniqueId().toString().equals(uploader));
                } else {
                    plugin.resyncPlayers(p -> true);
                }
                pushInfoToReviewers();
            });
            return "已通过：" + s.name + " → " + (s.isPrivate ? "auth/" : "custom/") + newModelId;
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to approve model upload " + id + ": " + e.getMessage());
            return "移动文件失败：" + e.getMessage();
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
    private String move(String modelId, String newGame) {
        String game = resolveCategory(newGame);
        if (game.isEmpty() || game.equals(PENDING_FOLDER)) {
            return "分类名不合法";
        }
        Path base = CUSTOM_DIR.normalize();
        Path source = CUSTOM_DIR.resolve(modelId).normalize();
        if (!source.startsWith(base) || source.equals(base) || !Files.exists(source)) {
            return "在 custom/ 下找不到模型 " + modelId;
        }
        try {
            Path dir = CUSTOM_DIR.resolve(game).normalize();
            if (!dir.startsWith(base)) {
                return "分类名不合法";
            }
            Files.createDirectories(dir);
            Path target = dir.resolve(source.getFileName().toString());
            if (Files.exists(target)) {
                return "目标位置已存在同名模型：" + base.relativize(target);
            }
            Files.move(source, target);
            String newModelId = base.relativize(target).toString().replace('\\', '/');
            plugin.queueModelReload(() -> {
                plugin.renameWornModel(modelId, newModelId);
                plugin.resyncPlayers(p -> true);
            });
            return "已移动：" + modelId + " → " + newModelId;
        } catch (IOException e) {
            return "移动失败：" + e.getMessage();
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
                        ? approve(reviewer, args[2], args.length >= 4 ? args[3] : "", "")
                        : "用法：/openysm review approve <编号> [游戏分类]";
                case "reject", "拒绝" -> reply = args.length >= 3
                        ? reject(reviewer, args[2], args.length >= 4 ? String.join(" ", List.of(args).subList(3, args.length)) : "")
                        : "用法：/openysm review reject <编号> [原因]";
                default -> {
                    StringBuilder sb = new StringBuilder();
                    List<Submission> list = sortedSubmissions();
                    sb.append("待审核模型：").append(list.size()).append(" 个");
                    for (Submission s : list) {
                        sb.append("\n- ").append(s.id).append("  ").append(s.name).append("  by ").append(s.uploaderName)
                                .append(s.isPrivate ? "  [私人]" : "  [" + s.game + " · " + s.character + "]")
                                .append("  ").append(formatBytes(s.size));
                    }
                    reply = sb.toString();
                }
            }
            String text = reply;
            runFor(sender, () -> sender.sendMessage(text));
        });
    }

    /** /openysm move <modelId> <game> */
    void handleMoveCommand(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("用法：/openysm move <模型ID，如 崩铁/xxx.ysm> <新游戏分类>");
            return;
        }
        io.execute(() -> {
            String reply = move(args[1], args[2]);
            runFor(sender, () -> sender.sendMessage(reply));
        });
    }

    // ------------------------------------------------------------------ outgoing packets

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
            OpenYSMFoliaBridgePlugin.writeUtf(out, s.name);
            OpenYSMFoliaBridgePlugin.writeUtf(out, s.uploaderName);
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
            if (now - entry.getValue().lastActivity < SESSION_IDLE_MILLIS) {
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
        String stripped = value.strip();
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
        String result = sb.toString();
        while (result.startsWith("_") || result.startsWith("-")) {
            result = result.substring(1);
        }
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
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
        if (!Files.isRegularFile(path)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Store store = gson.fromJson(reader, new TypeToken<Store>() { }.getType());
            if (store == null) {
                return;
            }
            if (store.submissions != null) {
                for (Submission s : store.submissions) {
                    if (s != null && s.id != null && s.file != null && Files.isRegularFile(PENDING_DIR.resolve(s.file))) {
                        submissions.put(s.id, s);
                    }
                }
            }
            if (store.notices != null) {
                notices.putAll(store.notices);
            }
            plugin.getLogger().info("Loaded " + submissions.size() + " pending model uploads");
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to read " + path + ": " + e.getMessage());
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

        String pendingModelId() {
            return PENDING_FOLDER + "/" + file;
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
        long lastActivity = System.currentTimeMillis();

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
